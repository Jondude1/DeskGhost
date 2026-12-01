package com.jondude.deskghost

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.jondude.deskghost.update.Updater
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.Executors

class MainActivity : Activity(), SensorEventListener {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val engine = FaceEngine()
    private val sound = SoundSense()
    private lateinit var face: FaceView
    private lateinit var root: FrameLayout
    private lateinit var panel: CardPanel
    private lateinit var status: TextView
    /** True while the card on screen is the live listening/answer card for a conversation. */
    private var talkCard = false
    /** Listening for a follow-up question after an answer, without the wake word. */
    private var inFollowUp = false
    /** Cards waiting their turn, so nothing gets cut off mid-read. */
    private val queue = ArrayDeque<Card>()
    private var ears: Ears? = null
    /** Jon's Pixel beacon (from ATLAS) tells us whether he's at the desk. */
    private val presence = PresenceTracker()
    private var scanner: BeaconScanner? = null
    /** Speaks answers, only ever into headphones. */
    private var voice: Voice? = null
    /** Knocks on the box, and the office lights. */
    private val motion = MotionSense()
    private val light = LightSense()
    private var lux = -1f
    private var lightsOut = false
    private var groggyUntil = 0L
    private var reminders = mutableListOf<Reminder>()
    private var lastNag = 0L
    private var recognizer: SpeechRecognizer? = null

    private var lastPhase: DayPhase? = null
    private var wasDozing = false
    private var earlyWokeOn: LocalDate? = null
    private var napUntil = 0L
    private var awakeUntil = 0L
    private var nextYawn = 0L
    private var pendingUpdate: Updater.Release? = null
    private var announcedTag = ""
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        immersive()
        voice = Voice(this)
        reminders = Reminders.load(Prefs.reminders)
        val missing = wanted().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        main.post(dayLoop)
    }

    // ───────── UI ─────────

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        face = FaceView(this, engine)
        root.addView(face, FrameLayout.LayoutParams(-1, -1))
        face.setOnLongClickListener { showInfo(); true }
        face.setOnClickListener { if (panel.visibility == View.VISIBLE) dismissCard() else engine.perform(Trick.BOUNCE, now()) }

        panel = CardPanel(this)
        panel.setOnClickListener { dismissCard() }
        root.addView(panel, FrameLayout.LayoutParams(0, -1))

        // A small, quiet line for live status ("listening…", what it heard). Big cards are for answers.
        status = TextView(this).apply {
            setTextColor(Color.argb(200, 170, 210, 225)); textSize = 22f; gravity = Gravity.CENTER
            maxLines = 2; visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(24), 0, dp(24), dp(14)) })
        setContentView(root)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutPanel() }
        applyMirror()
    }

    /** The card takes the viewer's right ~60%; the eyes keep the rest, with room to look around. */
    private fun layoutPanel() {
        val w = root.width; if (w == 0) return
        val lp = panel.layoutParams as FrameLayout.LayoutParams
        val want = (w * 0.62f).toInt()
        val g = if (mirroredX()) Gravity.START else Gravity.END
        if (lp.width != want || lp.gravity != g) {
            lp.width = want; lp.gravity = g
            lp.setMargins(dp(10), dp(10), dp(10), dp(10))
            panel.layoutParams = lp
        }
    }

    private fun mirroredX() = Prefs.mirror == 1 || Prefs.mirror == 2

    /** The phone lies at the top of a Pepper's ghost box, so the whole picture is drawn mirrored. */
    private fun applyMirror() {
        val m = Prefs.mirror
        root.scaleY = if (m == 0 || m == 2) -1f else 1f
        root.scaleX = if (m == 1 || m == 2) -1f else 1f
        face.mirroredX = mirroredX(); panel.mirroredX = mirroredX()
        layoutPanel()
    }

    // ───────── Cards ─────────

    private val dismissRunnable = Runnable { dismissCard() }

    /** Present a card: the eyes glance over, shrink and step aside, then the card slides in from the right. */
    private fun present(c: Card) {
        if (talkCard && panel.visibility == View.VISIBLE) {
            talkCard = false
            panel.update(c)
            main.removeCallbacks(dismissRunnable)
            main.postDelayed(dismissRunnable, CardPanel.secondsFor(c) * 1000)
            return
        }
        if (panel.visibility == View.VISIBLE) { queue.addLast(c); return }
        hideStatus()
        val n = now()
        engine.glance(if (mirroredX()) -0.9f else 0.9f, 0f, n, 900)
        face.presenting = true
        main.postDelayed({
            panel.show(c)
            main.removeCallbacks(dismissRunnable)
            main.postDelayed(dismissRunnable, CardPanel.secondsFor(c) * 1000)
        }, 260)
    }

    /** Slide it out, then the eyes grow back, unless another card is waiting. */
    private fun dismissCard() {
        if (inFollowUp) { recognizer?.cancel(); endFollowUp() }
        talkCard = false
        main.removeCallbacks(dismissRunnable)
        panel.hide {
            val next = queue.removeFirstOrNull()
            if (next != null) main.postDelayed({ panel.show(next); main.postDelayed(dismissRunnable, CardPanel.secondsFor(next) * 1000) }, 200)
            else { face.presenting = false; engine.glance(0f, 0f, now(), 1500) }
        }
    }

    private fun showCard(title: String, body: String, @Suppress("UNUSED_PARAMETER") seconds: Long = 0, asked: String = "") =
        present(Card(title, body, null, asked))

    private fun showStatus(text: String) {
        status.text = text
        if (status.visibility != View.VISIBLE) { status.alpha = 0f; status.visibility = View.VISIBLE; status.animate().alpha(1f).setDuration(200).start() }
    }

    private fun hideStatus() {
        if (status.visibility == View.VISIBLE) status.animate().alpha(0f).setDuration(250).withEndAction { status.visibility = View.GONE }.start()
    }

    private fun showInfo() {
        val mirror = listOf("top-bottom", "left-right", "both", "off")[Prefs.mirror]
        present(Card("DeskGhost ${BuildConfig.VERSION_NAME}", "Brain: Hermes via Athena\nEars: ${ears?.status ?: "off"}\nMirror: $mirror\nJon: ${presence.state.name.lowercase()}${presence.rssi?.let { " (${it.toInt()} dBm)" } ?: ""}${if (scanner == null) " — beacon scan off" else ""}\nHub: ${Hub.status}\nLight: ${if (lux < 0) "no sensor" else "${lux.toInt()} lux (room ~${light.dayLevel.toInt()})"}${if (lightsOut) " — lights out" else ""}\nVoice: ${if (voice?.headphonesIn() == true) "headphones in · ${voice?.lastEngine}" else "silent (no headphones)"}"))
        checkUpdate(force = true, announce = true)
    }

    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    // ───────── Lifecycle ─────────

    override fun onResume() {
        super.onResume()
        immersive()
        startEars()
        startBeacon()
        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        checkUpdate(force = false, announce = false)
    }

    // ───────── Bumps and lights ─────────

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
                when (motion.feed(kotlin.math.sqrt(x * x + y * y + z * z), now())) {
                    MotionSense.Bump.TAP -> onTap()
                    MotionSense.Bump.SHAKE -> onShake()
                    MotionSense.Bump.NONE -> {}
                }
            }
            Sensor.TYPE_LIGHT -> lux = e.values[0]
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun sleepingNow() = engine.phase == DayPhase.ASLEEP || engine.dozing

    /** A knock on the box: asleep, it jolts awake for a while; awake, it just jumps. */
    private fun onTap() {
        if (engine.busy != null) return
        val n = now()
        if (sleepingNow()) {
            napUntil = 0; awakeUntil = n + 10 * 60_000
            tickDay()
            main.postDelayed({ engine.hear(SoundEvent.STARTLE, now()) }, 150)
        } else engine.hear(SoundEvent.STARTLE, n)
    }

    /** Jostled: dizzy. */
    private fun onShake() {
        if (engine.busy != null || sleepingNow()) return
        engine.perform(Trick.SPIRAL, now())
    }

    private fun onLights(c: LightSense.Change) {
        val n = now()
        when (c) {
            LightSense.Change.DARK -> lightsOut = true
            LightSense.Change.LIGHT -> {
                lightsOut = false
                // Lights back on: groggy for a minute, a yawn, then the usual stretch.
                groggyUntil = n + 60_000
                main.postDelayed({ if (!sleepingNow()) engine.perform(Trick.YAWN, now()) }, 4000)
            }
            LightSense.Change.NONE -> {}
        }
    }

    // ───────── Reminders ─────────

    private fun saveReminders() { Prefs.reminders = Reminders.save(reminders) }

    /**
     * Jon's away from the desk: give the reminder to ATLAS as urgent so it finds him wherever he is.
     * Once the hub has it, the desk stops nagging; if the hub can't be reached, the desk keeps it.
     */
    private fun handOff(list: List<Reminder>) {
        work.execute {
            val sent = list.filter { Hub.report("Reminder", it.what, urgent = true, key = "reminder-${it.at}") }
            if (sent.isNotEmpty()) main.post {
                reminders.removeAll { r -> sent.any { it.at == r.at && it.what == r.what } }; saveReminders()
            }
        }
    }

    private fun tickReminders(n: Long) {
        val due = reminders.filter { !it.fired && it.at <= n }
        if (due.isNotEmpty()) {
            reminders = reminders.map { if (it in due) it.copy(fired = true, firedAt = n) else it }.toMutableList()
            saveReminders()
            awakeUntil = maxOf(awakeUntil, n + 10 * 60_000)
            lastNag = n
            val text = due.joinToString("\n") { it.what }
            if (presence.state == PresenceTracker.State.AWAY) handOff(due)
            engine.notice(n)
            present(Card("Reminder", text, null, "Say “Atlas, done” when it's handled"))
            if (engine.busy == null) voice?.say("Reminder. $text")
            return
        }
        // Still open: keep giving looks, and bring the card back every few minutes. Give up after an hour.
        val open = reminders.filter { it.fired }
        if (open.isEmpty()) return
        val stale = open.filter { n - it.firedAt > 60 * 60_000 }
        if (stale.isNotEmpty()) { reminders.removeAll(stale); saveReminders(); return }
        if (engine.busy != null || panel.visibility == View.VISIBLE) return
        if (n - lastNag >= 5 * 60_000) {
            lastNag = n
            present(Card("Still on your list", open.joinToString("\n") { it.what }, null, "Say “Atlas, done” when it's handled"))
        } else if ((n - lastNag) % 45_000 < 1000 && n - lastNag > 1000 && !sleepingNow()) {
            engine.glance(0f, 0f, n, 1500); engine.notice(n)
        }
    }

    override fun onDestroy() {
        voice?.release(); voice = null
        super.onDestroy()
    }

    private fun wanted(): List<String> = listOf(Manifest.permission.RECORD_AUDIO) +
        if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    override fun onPause() {
        ears?.stop(); ears = null
        scanner?.stop(); scanner = null
        getSystemService(SensorManager::class.java).unregisterListener(this)
        voice?.stop()
        recognizer?.destroy(); recognizer = null
        engine.busy = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startEars()
        else showCard("I can't hear", "Allow the microphone so I can hear “Atlas” and the room.")
        startBeacon()
    }

    // ───────── Jon at the desk ─────────

    private fun startBeacon() {
        if (scanner != null) return
        if (wanted().drop(1).any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return
        val s = BeaconScanner(applicationContext) { rssi -> main.post { onBeacon(rssi) } }
        if (s.start()) scanner = s
    }

    private fun onBeacon(rssi: Int) {
        val n = now()
        val awayFor = presence.awayFor(n)
        if (presence.seen(rssi, n) == PresenceTracker.Change.ARRIVED) onArrive(awayFor)
    }

    private fun clockNow() = LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("h:mm a"))

    /** Tell the hub (and so the rest of Atlas) that Jon left the desk. */
    private fun onLeft() {
        val c = clockNow()
        work.execute { Hub.report("Desk", "Jon left his desk at $c.", key = "desk-presence") }
    }

    /** Jon just sat down. A small hello if he's been gone a while; nothing for a quick trip. */
    private fun onArrive(awayFor: Long) {
        val t = LocalDateTime.now()
        val n = now()
        if (DayArc.earlyWakeWindow(t)) earlyWokeOn = t.toLocalDate()
        val c = clockNow()
        work.execute { Hub.atDesk(); Hub.report("Desk", "Jon got to his desk at $c.", key = "desk-presence") }
        if (awayFor >= 5 * 60_000 && effectivePhase(t) != DayPhase.ASLEEP && engine.busy == null) {
            engine.glance(0f, 0f, n, 1200)
            engine.cheer(n)
        }
    }

    private fun startEars() {
        if (ears != null || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        ears = Ears(applicationContext,
            onLevel = { rms -> val e = sound.feed(rms); if (e != SoundEvent.NONE) main.post { onSound(e) } },
            onWake = { main.post { onWake() } }
        ).also { it.start() }
    }

    // ───────── The room ─────────

    private fun onSound(e: SoundEvent) {
        val t = LocalDateTime.now()
        // The office can wake it early, from 7:30: the first real voices of the morning.
        if (DayArc.earlyWakeWindow(t) && earlyWokeOn != t.toLocalDate() && (e == SoundEvent.VOICE || e == SoundEvent.LAUGH)) {
            earlyWokeOn = t.toLocalDate()
        }
        engine.hear(e, now())
    }

    // ───────── The day ─────────

    private val dayLoop = object : Runnable {
        override fun run() {
            tickDay()
            main.postDelayed(this, 1000)
        }
    }

    private fun effectivePhase(t: LocalDateTime): DayPhase {
        val n = now()
        if (n < napUntil) return DayPhase.ASLEEP
        if (n < awakeUntil) return DayPhase.AWAKE
        if (lightsOut) return DayPhase.ASLEEP
        val p = DayArc.phase(t)
        if (p == DayPhase.ASLEEP && earlyWokeOn == t.toLocalDate() && DayArc.earlyWakeWindow(t)) return DayPhase.AWAKE
        return p
    }

    private fun tickDay() {
        val t = LocalDateTime.now()
        val n = now()
        val p = effectivePhase(t)
        engine.phase = p
        if (lux >= 0) light.feed(lux, n).let { if (it != LightSense.Change.NONE) onLights(it) }
        engine.energy = if (n < awakeUntil && DayArc.phase(t) == DayPhase.ASLEEP) 0.6f else DayArc.energy(t)
        if (n < groggyUntil) engine.energy = minOf(engine.energy, 0.4f)
        engine.stirring = DayArc.stirring(t)

        // Doze when Jon's been away a while, or the office has gone quiet with no sign of him.
        // If his beacon says he's here, stay awake — he's just working quietly. Perk up when he's back.
        if (presence.tick(n) == PresenceTracker.Change.LEFT) onLeft()
        val drowsy = when (presence.state) {
            PresenceTracker.State.HERE -> false
            PresenceTracker.State.AWAY -> presence.awayFor(n) > 10 * 60_000 || sound.roomEmpty
            PresenceTracker.State.UNKNOWN -> sound.roomEmpty
        }
        val dozing = (p == DayPhase.AWAKE) && drowsy && n >= awakeUntil
        if (wasDozing && !dozing && p == DayPhase.AWAKE) engine.perform(Trick.BOUNCE, n)
        wasDozing = dozing
        engine.dozing = dozing

        val prev = lastPhase
        if (prev != null && prev != p) {
            when {
                prev == DayPhase.ASLEEP && (p == DayPhase.WAKING || p == DayPhase.AWAKE) -> {
                    engine.perform(Trick.STRETCH, n)
                    if (DayArc.morningCardDue(t, Prefs.lastMorningCard) || (p == DayPhase.AWAKE && earlyWokeOn == t.toLocalDate() && Prefs.lastMorningCard != t.toLocalDate().toString()))
                        main.postDelayed({ morningCard() }, 2500)
                }
                p == DayPhase.WINDING_DOWN -> {
                    engine.perform(Trick.YAWN, n)
                    val bye = if (t.dayOfWeek == DayOfWeek.FRIDAY) "Have a good weekend, Jon." else "See you tomorrow, Jon."
                    showCard("Winding down", bye, 60)
                }
            }
        }
        lastPhase = p

        // The yawns start a few minutes before 4:58.
        if (DayArc.yawny(t) && p != DayPhase.ASLEEP && n >= nextYawn && !engine.performing && engine.busy == null) {
            engine.perform(Trick.YAWN, n); nextYawn = n + 60_000 + (Math.random() * 60_000).toLong()
        }

        // Dim the screen while it sleeps.
        val lp = window.attributes
        val want = if (p == DayPhase.ASLEEP || dozing) 0.03f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (lp.screenBrightness != want) { lp.screenBrightness = want; window.attributes = lp }

        // Weather in the corner, refreshed now and then.
        if (t.second == 0 && t.minute % 20 == 0 || face.corner.isBlank() && t.second % 30 == 5) {
            work.execute { Weather.refresh()?.let { w -> main.post { face.corner = "${w.glyph} ${w.tempF}°" } } }
        }
        // Updates: quietly, at most every 30 minutes.
        if (t.second == 30) checkUpdate(force = false, announce = false)
        // Bluetooth may have been off when we started; try the beacon again now and then.
        if (scanner == null && t.second == 15) startBeacon()
        tickReminders(n)
    }

    private fun morningCard() {
        val t = LocalDateTime.now()
        Prefs.lastMorningCard = t.toLocalDate().toString()
        work.execute {
            val w = Weather.refresh(force = true)
            val line = if (w == null) "" else "\n${w.glyph}  ${w.tempF}° and ${w.words}. High ${w.highF}°, low ${w.lowF}°."
            val day = t.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
            main.post { showCard("Good morning, Jon", "Happy $day.$line", 120) }
        }
    }

    // ───────── Talking ─────────

    private fun onWake() {
        val n = now()
        voice?.stop()
        engine.notice(n)
        engine.busy = Mood.LISTENING
        hideStatus()
        // The eyes step aside right away and a big listening card comes in; it becomes the answer.
        main.removeCallbacks(dismissRunnable)
        queue.clear()
        if (panel.visibility == View.VISIBLE) panel.update(Card("Listening", "Ask anything…"))
        else { engine.glance(if (mirroredX()) -0.9f else 0.9f, 0f, n, 900); face.presenting = true; main.postDelayed({ panel.show(Card("Listening", "Ask anything…")) }, 200) }
        talkCard = true
        main.postDelayed({ listen() }, 400)
    }

    /** After an answer: keep listening a few seconds for a follow-up, with a quiet hint on the card. */
    private fun startFollowUp() {
        if (ears == null || isFinishing) { doneTalking(); return }
        inFollowUp = true
        engine.busy = Mood.LISTENING
        panel.footer("Listening for a follow-up…")
        main.postDelayed({ if (inFollowUp) listen(followUp = true) }, 700)
    }

    private fun endFollowUp() {
        if (!inFollowUp) return
        inFollowUp = false
        panel.footer("")
        doneTalking()
    }

    private fun listen(followUp: Boolean = false) {
        recognizer?.destroy()
        val r = if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(b: Bundle?) {
                b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { panel.live("“$it”") }
            }
            override fun onResults(b: Bundle?) {
                val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (followUp) {
                    if (text.isBlank()) endFollowUp() else { inFollowUp = false; talkCard = true; handle(text) }
                } else if (text.isBlank()) done("", "I didn't catch that.", 4) else handle(text)
            }
            override fun onError(error: Int) {
                // A quiet follow-up window just ends; the answer stays up for its normal time.
                if (followUp) { endFollowUp(); return }
                done("", if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "I didn't catch that." else "My ears hiccuped ($error).", 4)
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {
                if (followUp) { main.removeCallbacks(dismissRunnable); talkCard = true; panel.footer("") }
            }
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { engine.busy = Mood.THINKING }
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L))
    }

    private fun handle(text: String) {
        engine.busy = Mood.THINKING
        if (talkCard) panel.update(Card("Thinking…", "“$text”"))
        lastAsked = text
        work.execute {
            val reply = Brain.local(text) ?: Brain.ask(text, whereNow())
            // Into the shared log on Obelisk, so the rest of Atlas knows what was said at the desk.
            Hub.log("Jon", text)
            when (reply) {
                is Reply.Card -> Hub.log("Atlas", listOf(reply.title, reply.body).filter { it.isNotBlank() }.joinToString(": "))
                is Reply.Remind -> if (reply.r.at > 0) Hub.log("Atlas", "Reminder set for ${Reminders.clock(reply.r.at)}: ${reply.r.what}")
                else -> {}
            }
            // Fetch any picture before presenting, so the card arrives whole.
            val img = (reply as? Reply.Card)?.imageUrl?.let { Net.bitmap(it) }
            main.post { apply(reply, img) }
        }
    }

    private var lastAsked = ""

    private fun whereNow(): String {
        val t = LocalDateTime.now()
        val at = when (presence.state) {
            PresenceTracker.State.HERE -> "Jon is at his desk at the office."
            PresenceTracker.State.AWAY -> "Jon just asked from his office desk."
            PresenceTracker.State.UNKNOWN -> "Jon is at his office desk."
        }
        return "$at It's ${t.format(java.time.format.DateTimeFormatter.ofPattern("h:mm a 'on' EEEE"))}."
    }

    private fun apply(reply: Reply, img: android.graphics.Bitmap? = null) {
        val n = now()
        when (reply) {
            is Reply.Card -> {
                val conversational = talkCard
                present(Card(reply.title, reply.body, img, lastAsked))
                // Spoken too, but only if headphones are in. The card stays up while it talks,
                // and the follow-up window opens when it's finished.
                val speaking = conversational && voice?.say(reply.body) {
                    main.removeCallbacks(dismissRunnable)
                    main.postDelayed(dismissRunnable, 5000)
                    startFollowUp()
                } == true
                if (speaking) main.removeCallbacks(dismissRunnable)
                else if (conversational) startFollowUp() else doneTalking()
            }
            is Reply.DoTrick -> { doneTalking(); closeTalk(); main.postDelayed({ engine.perform(reply.trick, now()) }, 500) }
            Reply.Cheer -> { doneTalking(); closeTalk(); main.postDelayed({ engine.cheer(now()) }, 500) }
            Reply.Cancel -> { voice?.stop(); doneTalking(); closeTalk() }
            is Reply.Remind -> {
                if (reply.r.at == 0L) done("Reminder", "When? Try “remind me at 2 to call Andrew” or “in 20 minutes”.", 6)
                else {
                    reminders.add(reply.r); saveReminders()
                    engine.perform(Trick.NOD, n)
                    done("Reminder set", "${reply.r.what}\n${Reminders.clock(reply.r.at)}", 6)
                    voice?.say("Okay. ${Reminders.clock(reply.r.at)}.")
                }
            }
            Reply.Done -> {
                val had = reminders.any { it.fired }
                reminders.removeAll { it.fired }; saveReminders()
                doneTalking(); closeTalk()
                if (had) main.postDelayed({ engine.cheer(now()) }, 400)
            }
            Reply.Snooze -> {
                val open = reminders.filter { it.fired }
                reminders = reminders.map { if (it.fired) it.copy(at = n + 10 * 60_000, fired = false) else it }.toMutableList(); saveReminders()
                done("", if (open.isEmpty()) "Nothing to snooze." else "Okay, ten more minutes.", 4)
            }
            Reply.ListReminders -> {
                val list = reminders.sortedBy { it.at }
                done("Reminders", if (list.isEmpty()) "Nothing on the list." else list.joinToString("\n") { (if (it.fired) "Now" else Reminders.clock(it.at)) + " · " + it.what }, 8)
            }
            Reply.Flip -> { doneTalking(); closeTalk(); Prefs.mirror = (Prefs.mirror + 1) % 4; applyMirror()
                present(Card("Mirror", listOf("Flipped top to bottom", "Flipped left to right", "Flipped both ways", "Not flipped")[Prefs.mirror] + ". Say “flip the screen” again to try the next way.")) }
            Reply.Nap -> { doneTalking(); napUntil = n + 30 * 60_000; awakeUntil = 0; done("", "Napping for half an hour. Say “Atlas” if you need me.", 6) }
            Reply.WakeUp -> { doneTalking(); closeTalk(); napUntil = 0; awakeUntil = n + 30 * 60_000; engine.perform(Trick.STRETCH, n) }
            Reply.Update -> { doneTalking(); closeTalk(); if (pendingUpdate != null) startUpdate() else checkUpdate(force = true, announce = true) }
        }
    }

    /** End the conversation card if nothing else is going to fill it. */
    private fun closeTalk() { hideStatus(); if (talkCard) dismissCard() }

    private fun doneTalking() { engine.busy = null; ears?.resume() }

    private fun done(title: String, body: String, @Suppress("UNUSED_PARAMETER") seconds: Long) {
        doneTalking()
        if (talkCard && panel.visibility == View.VISIBLE) {
            panel.update(Card(title, body)); main.removeCallbacks(dismissRunnable); main.postDelayed(dismissRunnable, 3500); talkCard = false
        } else if (title.isBlank() && body.length < 40) { showStatus(body); main.postDelayed({ hideStatus() }, 3000) }
        else showCard(title, body)
    }

    // ───────── Updates ─────────

    private fun checkUpdate(force: Boolean, announce: Boolean) {
        val n = System.currentTimeMillis()
        if (!force && n - Prefs.lastUpdateCheck < 30 * 60_000) return
        Prefs.lastUpdateCheck = n
        work.execute {
            val r = Updater.check()
            main.post {
                pendingUpdate = r
                if (r != null) {
                    if (announce || r.tag != announcedTag) { announcedTag = r.tag; showCard("Update ready", "${r.tag} is here. Say “Atlas, update”.") }
                } else if (announce) showCard("Up to date", "DeskGhost ${BuildConfig.VERSION_NAME} is the latest.", 8)
            }
        }
    }

    private fun startUpdate() {
        val r = pendingUpdate ?: return
        if (updating) return
        if (!Updater.canInstall(this)) { showCard("One-time step", "Allow DeskGhost to install updates, then say “Atlas, update” again."); return }
        updating = true
        showStatus("Downloading ${r.tag}…")
        work.execute {
            val f = Updater.download(this, r) { pct -> main.post { status.text = "Downloading ${r.tag}… $pct%" } }
            main.post {
                updating = false
                if (f == null) showCard("Update", "The download didn't finish. I'll try again later.", 10)
                else { hideStatus(); Updater.install(this, f) }
            }
        }
    }

    private fun now() = System.currentTimeMillis()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
