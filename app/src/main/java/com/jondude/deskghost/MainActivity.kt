package com.jondude.deskghost

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
    /** The research board and its report (ATLAS issue 5), in the same slot as a card. */
    private lateinit var research: ResearchPanel
    /** Research calls to Nexus, kept off [work] so a long answer never holds up a poll. */
    private val researchIo = Executors.newSingleThreadExecutor()
    private var tracked = mutableListOf<Research.Tracked>()
    /** The latest state of each job the desk is watching. */
    private val jobs = HashMap<String, Research.Job>()
    /** The report Jon is looking at (or just put away), so "what about…" updates it. */
    private var reportJob = ""
    private var reportTopic = ""
    private var reportSeenAt = 0L
    private var researchPolling = false
    private var nextPoll = 0L
    private lateinit var status: TextView
    private lateinit var holo: HologramView
    private lateinit var hmodel: HoloModelView
    private var lastHolo: HoloModel? = null
    private var lastSheet: android.graphics.Bitmap? = null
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
    /** Things it does on its own. */
    private val planner = MomentPlanner()
    private var momentBusy = false
    private var hushUntil = 0L
    private var checkIn: String? = null
    private var weatherBefore: String? = null
    /** Today at the desk, for the diary and the handoff note. */
    private var day = DayLog()
    private var lastJoke = ""
    private var lastJokeAt = 0L
    /** Last time Jon did anything with it; long gaps make it bored. */
    private var lastInteraction = System.currentTimeMillis()
    private var nextFidget = 0L
    private var boredNudged = false
    private var nextDream = 0L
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
        day = DayLog.parse(Prefs.dayLog)
        tracked = Research.loadTracked(Prefs.researchJobs)
        val missing = wanted().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        main.post(dayLoop)
    }

    /** Copy an Anthropic API key, then long-press the eyes: it's saved once, only on this phone. */
    private fun takeKeyFromClipboard(): Boolean {
        val clip = getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        if (clip == null || !clip.startsWith("sk-ant-") || clip == Prefs.claudeKey) return false
        Prefs.claudeKey = clip
        showCard("Backup brain", "Claude key saved. If Athena can't be reached, I'll talk to Claude directly.")
        return true
    }

    // ───────── UI ─────────

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        face = FaceView(this, engine)
        saver = ScreensaverView(this, engine, face)
        saver.gatherSystems = { Status.gather(applicationContext, whereLabel()).also { lastSystems = it } }
        root.addView(saver, FrameLayout.LayoutParams(-1, -1))
        root.addView(face, FrameLayout.LayoutParams(-1, -1))
        face.setOnLongClickListener { if (!takeKeyFromClipboard()) showInfo(); true }
        face.setOnClickListener {
            lastInteraction = now(); if (endSaver()) return@setOnClickListener
            when {
                research.showing -> snapResearch()
                panel.visibility == View.VISIBLE -> dismissCard()
                else -> engine.perform(Trick.BOUNCE, now())
            }
        }

        panel = CardPanel(this)
        panel.setOnClickListener { dismissCard() }
        root.addView(panel, FrameLayout.LayoutParams(0, -1))
        research = ResearchPanel(this)
        research.onOpen = { url -> openLink(url) }
        research.onActivity = { lastInteraction = now(); reportSeenAt = now() }
        research.loadImage = { url, done -> researchIo.execute { val b = Net.bitmap(url); main.post { done(b) } } }
        root.addView(research, FrameLayout.LayoutParams(0, -1))

        // A small, quiet line for live status ("listening…", what it heard). Big cards are for answers.
        status = TextView(this).apply {
            setTextColor(Color.argb(200, 170, 210, 225)); textSize = 22f; gravity = Gravity.CENTER
            maxLines = 2; visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(24), 0, dp(24), dp(14)) })
        holo = HologramView(this)
        root.addView(holo, FrameLayout.LayoutParams(-1, -1))
        hmodel = HoloModelView(this)
        root.addView(hmodel, FrameLayout.LayoutParams(-1, -1))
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
        val rp = research.layoutParams as FrameLayout.LayoutParams
        if (rp.width != want || rp.gravity != g) {
            rp.width = want; rp.gravity = g
            rp.setMargins(dp(10), dp(10), dp(10), dp(10))
            research.layoutParams = rp
        }
    }

    private fun mirroredX() = Prefs.mirror == 1 || Prefs.mirror == 2

    /** The phone lies at the top of a Pepper's ghost box, so the whole picture is drawn mirrored. */
    private fun applyMirror() {
        val m = Prefs.mirror
        root.scaleY = if (m == 0 || m == 2) -1f else 1f
        root.scaleX = if (m == 1 || m == 2) -1f else 1f
        face.mirroredX = mirroredX(); panel.mirroredX = mirroredX(); research.mirroredX = mirroredX()
        layoutPanel()
    }

    // ───────── Cards ─────────

    private val dismissRunnable = Runnable { dismissCard() }

    /** Present a card: the eyes glance over, shrink and step aside, then the card slides in from the right. */
    private fun present(c: Card) {
        endSaver()
        // A card needs the slot: the research board steps aside (the job keeps running on Nexus).
        if (research.showing) { if (research.mode == ResearchPanel.Mode.REPORT) reportSeenAt = now(); research.hideNow() }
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
        present(Card("DeskGhost ${BuildConfig.VERSION_NAME}", "Brain: ${Brain.lastRoute}${if (Prefs.claudeKey.isBlank()) " (no backup key)" else " (backup key saved)"}\nEars: ${ears?.status ?: "off"}\nMirror: $mirror\nJon: ${presence.state.name.lowercase()}${presence.rssi?.let { " (${it.toInt()} dBm)" } ?: ""}${if (scanner == null) " — beacon scan off" else ""}\nHub: ${Hub.status}\nOn its own: ${planner.countToday} today, next in ~${((planner.nextAt - now()) / 60_000).coerceAtLeast(0)} min${if (now() < hushUntil) " (hushed)" else ""}\nLight: ${if (lux < 0) "no sensor" else "${lux.toInt()} lux (room ~${light.dayLevel.toInt()})"}${if (lightsOut) " — lights out" else ""}\nVoice: ${if (voice?.headphonesIn() == true) "headphones in · ${voice?.lastEngine}" else "silent (no headphones)"}"))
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
        nextPoll = 0 // catch up on any research that finished while it was paused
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
        lastInteraction = n
        if (endSaver()) return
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
        planner.holdOff(n, 10, 20)
        val c = clockNow()
        work.execute { Hub.atDesk(); Hub.report("Desk", "Jon got to his desk at $c.", key = "desk-presence") }
        if (effectivePhase(t) == DayPhase.AWAKE && (awayFor >= 30 * 60_000 || Prefs.lastArrivalDate != t.toLocalDate().toString())) welcomeQuestion(awayFor)
        if (awayFor >= 5 * 60_000 && effectivePhase(t) != DayPhase.ASLEEP && engine.busy == null) {
            engine.glance(0f, 0f, n, 1200)
            engine.cheer(n)
        }
    }

    private fun startEars() {
        if (ears != null || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        ears = Ears(applicationContext,
            onLevel = { rms -> roomLevel(rms); val e = sound.feed(rms); if (e != SoundEvent.NONE) main.post { onSound(e) } },
            onWake = { main.post { onWake() } },
            onSnaps = { k -> main.post { if (k == 1) onSnapWake() else onTripleSnap() } }
        ).also { it.start() }
    }

    // ───────── The room ─────────

    private fun onSound(e: SoundEvent) {
        val t = LocalDateTime.now()
        // The office can wake it early, from 7:30: the first real voices of the morning.
        if (DayArc.earlyWakeWindow(t) && earlyWokeOn != t.toLocalDate() && (e == SoundEvent.VOICE || e == SoundEvent.LAUGH)) {
            earlyWokeOn = t.toLocalDate()
        }
        val n = now()
        if (e == SoundEvent.LAUGH && n - lastJokeAt < 25_000 && lastJoke.isNotBlank()) {
            // It got a laugh. It'll remember that one.
            logDay { it.copy(laughs = it.laughs + 1, laughedAt = lastJoke) }
            lastJoke = ""
            main.postDelayed({ engine.cheer(now()) }, 300)
        }
        engine.hear(e, n)
    }

    // ───────── The day ─────────

    private val dayLoop = object : Runnable {
        override fun run() {
            tickDay()
            tickResearch(now())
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
        tickSaver(n, t, p, drowsy)
        val dozing = (p == DayPhase.AWAKE) && drowsy && n >= awakeUntil && !saver.active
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
                    diary(t)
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
        val want = when {
            n < brightUntil -> 1f
            p == DayPhase.ASLEEP || dozing -> 0.03f
            else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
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
        tickMoments(n, t)
        tickLife(n, t, p)
    }

    private fun logDay(f: (DayLog) -> DayLog) {
        val today = LocalDate.now().toString()
        day = f(if (day.date == today) day else DayLog(date = today))
        Prefs.dayLog = day.json()
    }

    private var lookApplied = ""

    private fun tickLife(n: Long, t: LocalDateTime, p: DayPhase) {
        // Time at the desk, for the diary.
        if (presence.state == PresenceTracker.State.HERE) {
            val sit = n - presence.since
            if (day.date != t.toLocalDate().toString() || t.second == 0)
                logDay { it.copy(hereMs = it.hereMs + if (t.second == 0) 60_000 else 0, longestSitMs = maxOf(it.longestSitMs, sit)) }
        }

        // Dressed for the day: holiday colours, a Santa hat, snow in December or when it's snowing out.
        val key = "${t.toLocalDate()}|${Weather.latest?.words}"
        if (key != lookApplied) {
            lookApplied = key
            val look = Seasons.look(t.toLocalDate(), Weather.latest?.words?.contains("snow", true) == true)
            face.eyeColor = look.eyeColor ?: android.graphics.Color.rgb(120, 230, 255)
            face.hat = look.hat; face.snow = look.snow
        }

        // Bored: Jon's here but hasn't paid it any attention for over an hour. It fidgets.
        val boredFor = n - lastInteraction
        if (presence.state == PresenceTracker.State.HERE && boredFor > 75 * 60_000 && canPipeUp(n) && n >= nextFidget && !saver.active) {
            nextFidget = n + (12 + (Math.random() * 14).toInt()) * 60_000L
            when ((0..4).random()) {
                0 -> { face.balanceUntil = n + 7000; engine.glance(0f, -0.6f, n, 7000) }      // balancing the weather on its head
                1 -> { engine.glance(0f, 0.7f, n, 3500) }                                      // a long sigh at the floor
                2 -> engine.perform(Trick.CROSS, n)                                            // making faces to pass the time
                3 -> engine.perform(Trick.LOOK_AROUND, n)
                else -> engine.perform(Trick.BOUNCE, n)                                        // tap tap, anyone there?
            }
            if (boredFor > 150 * 60_000 && !boredNudged) {
                boredNudged = true
                main.postDelayed({ if (canPipeUp(now())) present(Card("I'm bored", "Say “Atlas, surprise me” and I'll draw you something.")) }, 2500)
            }
        }
        if (boredFor < 60_000) boredNudged = false

        // Asleep (nights, weekends, lights out): now and then a little dream drifts by.
        if (p == DayPhase.ASLEEP && n >= napUntil) {
            if (nextDream == 0L) nextDream = n + (5 + (Math.random() * 10).toInt()) * 60_000L
            if (n >= nextDream) {
                nextDream = n + (12 + (Math.random() * 20).toInt()) * 60_000L
                val pick = (Sketches.load(Prefs.sketches) + Doodles.BUILT_IN).random()
                face.dream(pick.second)
                Prefs.lastDream = pick.first
            }
        } else nextDream = 0L
    }

    // ───────── Screensavers ─────────

    private lateinit var saver: ScreensaverView
    @Volatile private var lastSystems: List<Sys> = emptyList()
    private val saverRecent = ArrayList<Scene>()
    private var saverStarted = 0L
    private var saverCooldownUntil = 0L
    private var lastBusy = 0L
    @Volatile private var lively = 0f

    private fun whereLabel() = when (presence.state) {
        PresenceTracker.State.HERE -> "at your desk"
        PresenceTracker.State.AWAY -> "away"
        PresenceTracker.State.UNKNOWN -> "no beacon"
    }

    /** The room's loudness, 0 … 1 on a log scale (quiet office ≈ 0, talking/music ≈ 0.5+), smoothed. */
    private fun roomLevel(rms: Double) {
        val v = (kotlin.math.log10((rms / 250).coerceAtLeast(1.0)) / kotlin.math.log10(40.0)).toFloat().coerceIn(0f, 1f)
        saver.level += (v - saver.level) * (if (v > saver.level) 0.3f else 0.05f)
        lively += (v - lively) * 0.002f
    }

    /**
     * After five minutes without Jon directly interacting (a snap, a tap or knock, "Atlas", a card; room noise
     * and him coming and going don't count) it fades into a hologram scene, one per session, never the one
     * it just showed. Anything at all (a snap, a tap, "Atlas", a card, Jon arriving) ends it. A scene runs at most
     * 30 minutes before it hands over to a different one; while Jon's away, a session ends in a doze.
     */
    private fun tickSaver(n: Long, t: LocalDateTime, p: DayPhase, drowsy: Boolean) {
        val busy = panel.visibility == View.VISIBLE || research.showing || holo.visibility == View.VISIBLE || hmodel.visibility == View.VISIBLE || engine.busy != null ||
            status.visibility == View.VISIBLE || momentBusy || p != DayPhase.AWAKE
        if (busy) { lastBusy = n; if (saver.active) endSaver(); return }
        if (saver.active) {
            if (lastInteraction > saverStarted) { endSaver(); return }
            val len = n - saverStarted
            if (drowsy && len > 20 * 60_000) { endSaver(); saverCooldownUntil = n + 10 * 60_000; return }
            if (len > 30 * 60_000) { saver.stop(); main.postDelayed({ if (!saver.active) beginSaver(LocalDateTime.now()) }, 1200) }
            return
        }
        val idle = n - maxOf(lastInteraction, lastBusy)
        if (n >= saverCooldownUntil && idle >= 5 * 60_000 && (!drowsy || n < awakeUntil || presence.awayFor(n) < 60 * 60_000)) beginSaver(t)
    }

    private fun beginSaver(t: LocalDateTime) {
        val ctx = SceneContext(t, Weather.latest?.words, lastSystems.any { it.state == Sys.State.DOWN }, lively > 0.3f)
        val s = ScenePicker.pick(ctx, saverRecent)
        saverRecent += s; while (saverRecent.size > 4) saverRecent.removeAt(0)
        saverStarted = now()
        face.balanceUntil = 0
        saver.start(s)
    }

    /** Ends a running screensaver. True if one was running (so the caller can treat the poke as just "wake up"). */
    private fun endSaver(): Boolean {
        if (!saver.active) return false
        saver.stop()
        saverCooldownUntil = now() + 60_000
        lastBusy = now()
        return true
    }

    // ───────── Status hologram ─────────

    private fun runStatus() {
        val n = now()
        lastInteraction = n
        endSaver()
        engine.busy = Mood.THINKING
        face.animate().alpha(0.12f).setDuration(400).start()
        holo.onDone = {
            face.animate().alpha(1f).setDuration(500).start()
            engine.busy = null; engine.glance(0f, 0f, now(), 1200)
            ears?.resume()
        }
        holo.scan()
        val where = when (presence.state) {
            PresenceTracker.State.HERE -> "at your desk"
            PresenceTracker.State.AWAY -> "away"
            PresenceTracker.State.UNKNOWN -> "no beacon"
        }
        work.execute {
            val list = Status.gather(applicationContext, where)
            main.post {
                holo.show(list)
                voice?.say(Status.spoken(list))
                Hub.logAsync("Atlas", "Status: " + list.joinToString("; ") { "${it.name} ${it.detail}" })
            }
        }
    }

    // ───────── Holograms on request ─────────

    /** "Atlas, show me a hologram of a dragon": designs it (or builds a common shape locally) and projects it, spinning. */
    private fun runHologram(subject: String?) {
        val n = now()
        lastInteraction = n
        endSaver()
        val again = if (subject == null) (lastSheet ?: lastHolo) else null
        if (subject == null && again == null) { done("", "Ask me for one first.", 3); return }
        engine.busy = Mood.THINKING
        face.animate().alpha(0.12f).setDuration(400).start()
        hmodel.onDone = {
            face.animate().alpha(1f).setDuration(500).start()
            engine.busy = null; engine.glance(0f, 0f, now(), 1200)
            ears?.resume()
        }
        showStatus("Asking Gemini for a hologram… about a minute")
        val where = whereNow()
        work.execute {
            val sheet = if (again == null) Brain.hologramSheet(subject ?: "") else null
            // Gemini first; if the hub or Gemini isn't available, the wireframe model still works.
            val m = if (sheet != null) null else if (again is HoloModel) again else if (again != null) null else Brain.hologram(subject ?: "", where)
            val replaySheet = again as? android.graphics.Bitmap
            main.post {
                hideStatus()
                val pic = sheet ?: replaySheet
                if (pic != null) {
                    lastSheet = pic; lastHolo = null
                    hmodel.showSheet(pic)
                    engine.glance(0f, -0.2f, now(), 3000)
                    voice?.say(if (replaySheet != null) "Here it is again." else "Here you go.")
                    Hub.logAsync("Atlas", "Hologram (Gemini): $subject")
                } else if (m == null) {
                    face.animate().alpha(1f).setDuration(300).start()
                    done("", "I couldn't build that one.", 4)
                } else {
                    lastHolo = m; lastSheet = null
                    hmodel.show(m)
                    engine.glance(0f, -0.2f, now(), 3000)
                    voice?.say(if (again != null) "Here it is again." else "Here's ${m.title.ifBlank { "your hologram" }}.")
                    Hub.logAsync("Atlas", "Hologram: ${m.title}")
                }
            }
        }
    }

    /** Full brightness until then (one snap). */
    private var brightUntil = 0L

    /**
     * One snap does the obvious thing for the moment: closes the hologram, marks a nagging reminder done,
     * brushes away a card (and hushes it if it's talking). With nothing going on, it wakes it up.
     */
    private fun onSnapWake() {
        val n = now()
        lastInteraction = n
        when {
            endSaver() -> { engine.notice(n); return }
            holo.visibility == View.VISIBLE -> { voice?.stop(); holo.close(); return }
            hmodel.visibility == View.VISIBLE -> { voice?.stop(); hmodel.close(); return }
            research.showing && panel.visibility != View.VISIBLE -> { voice?.stop(); snapResearch(); return }
            reminders.any { it.fired } -> {
                reminders.removeAll { it.fired }; saveReminders()
                voice?.stop(); if (panel.visibility == View.VISIBLE) dismissCard()
                main.postDelayed({ engine.cheer(now()) }, 400)
                Hub.logAsync("Jon", "(snapped) done with the reminder")
                return
            }
            panel.visibility == View.VISIBLE && engine.busy == null -> {
                voice?.stop(); queue.clear(); dismissCard()
                engine.perform(Trick.NOD, n)
                return
            }
            voice?.speaking == true -> { voice?.stop(); return }
        }
        // Nothing to answer: wide awake, screen at full brightness, for the next half hour.
        val wasAsleep = sleepingNow()
        napUntil = 0; awakeUntil = n + 30 * 60_000; brightUntil = n + 30 * 60_000
        tickDay()
        if (wasAsleep) main.postDelayed({ engine.hear(SoundEvent.STARTLE, now()) }, 150)
        else { engine.notice(n); engine.glance(0f, 0f, n, 1500) }
    }

    /** Three snaps: check for an update, and install it if there is one. */
    private fun onTripleSnap() {
        if (engine.busy != null || updating) return
        val n = now()
        lastInteraction = n
        engine.perform(Trick.NOD, n)
        present(Card("Updates", "Checking…"))
        work.execute {
            val r = Updater.check()
            main.post {
                pendingUpdate = r
                val c = if (r == null) Card("Up to date", "DeskGhost ${BuildConfig.VERSION_NAME} is the latest.") else Card("Updating", "Getting ${r.tag}…")
                if (panel.visibility == View.VISIBLE) { panel.update(c); main.removeCallbacks(dismissRunnable); main.postDelayed(dismissRunnable, 5000) } else present(c)
                if (r != null) startUpdate()
            }
        }
    }

    /** At wind-down: the day's diary on a card (and in his ears), and a note for the rest of Atlas. */
    private fun diary(t: LocalDateTime) {
        val d = if (day.date == t.toLocalDate().toString()) day else DayLog(date = t.toLocalDate().toString())
        val text = Diary.text(d, t.dayOfWeek)
        showCard("Today", text, 60)
        voice?.say(text)
        val note = Diary.handoff(d)
        if (note.isNotBlank()) work.execute { Hub.report("From the desk", note, key = "desk-day") }
    }

    /** Back at the desk: it asks about where you've been, sometimes using what the rest of Atlas saw. */
    private fun welcomeQuestion(awayFor: Long) {
        val t = LocalDateTime.now()
        val firstToday = Prefs.lastArrivalDate != t.toLocalDate().toString()
        Prefs.lastArrivalDate = t.toLocalDate().toString()
        work.execute {
            val seen = if (awayFor >= 30 * 60_000) Hub.where() else null
            val outWith = seen?.takeIf { now() - it.second < awayFor + 5 * 60_000 }?.first
            val q = when {
                firstToday && t.hour < 11 -> "Morning! How was the drive in?"
                awayFor < 30 * 60_000 -> null
                t.hour in 11..13 -> "Welcome back! Good lunch?"
                outWith == "glasses" || outWith == "earbuds" -> "Welcome back. How was it out there?"
                else -> if (Math.random() < 0.5) "Welcome back. Where'd you get off to?" else null
            } ?: return@execute
            main.postDelayed({ if (canPipeUp(now())) { momentBusy = true; askCheckIn(q) } }, 6000)
        }
    }

    // ───────── On its own ─────────

    private fun momentLog(): MutableList<String> = try {
        val a = org.json.JSONArray(Prefs.momentLog); MutableList(a.length()) { a.getString(it) }
    } catch (_: Exception) { mutableListOf() }

    private fun logMoment(text: String) {
        val l = momentLog(); l += text.take(120); while (l.size > 25) l.removeAt(0)
        Prefs.momentLog = org.json.JSONArray(l).toString()
    }

    /** Fine to pipe up right now? Awake, Jon around, nothing else going on, not told to hush. */
    private fun canPipeUp(n: Long) =
        engine.phase == DayPhase.AWAKE && !engine.dozing && !lightsOut && n >= hushUntil &&
            engine.busy == null && panel.visibility != View.VISIBLE && !research.showing && !inFollowUp && !momentBusy &&
            presence.state != PresenceTracker.State.AWAY &&
            !(presence.state == PresenceTracker.State.UNKNOWN && sound.roomEmpty) &&
            reminders.none { it.fired }

    private fun tickMoments(n: Long, t: LocalDateTime) {
        if (!planner.due(n, t.toLocalDate().toString())) return
        if (!canPipeUp(n)) return
        runMoment(planner.pick(canAsk = presence.state == PresenceTracker.State.HERE), asked = false)
    }

    /** Do something on its own (or because Jon said "surprise me" / "draw me something": [asked]). */
    private fun runMoment(kind: MomentKind, asked: Boolean) {
        momentBusy = true
        val n = now()
        when (kind) {
            MomentKind.CHECKIN -> { askCheckIn(); return }
            MomentKind.REMARK -> work.execute {
                val w = Weather.refresh()?.words
                val lt = LocalDateTime.now()
                val here = if (presence.state == PresenceTracker.State.HERE) (now() - presence.since) / 60_000 else 0
                val m = Moments.remark(here, lt.dayOfWeek, lt.hour, engine.energy, w, weatherBefore)
                weatherBefore = w
                main.post { showMoment(m, asked) }
            }
            else -> {
                val where = whereNow()
                val avoid = momentLog()
                val cur = Curiosity.parse(Prefs.curiosity)
                val today = LocalDate.now()
                val curious = kind == MomentKind.RESEARCH && !asked && (cur.week != Curiosity.weekOf(today) || Math.random() < 0.6)
                work.execute {
                    val m = if (!curious) Brain.moment(kind, avoid, where) else {
                        val newWeek = cur.week != Curiosity.weekOf(today)
                        val dayN = cur.dayFor(today)
                        Brain.curiosity(if (newWeek) "" else cur.topic, dayN, if (newWeek) emptyList() else cur.shared, where)?.let { (topic, mm) ->
                            Prefs.curiosity = Curiosity(Curiosity.weekOf(today), topic, dayN, today.toString(),
                                (if (newWeek) emptyList() else cur.shared) + mm.body.take(80)).json()
                            mm
                        } ?: Brain.moment(kind, avoid, where)
                    }
                    val img = m?.imageUrl?.let { Net.bitmap(it) }
                    main.post {
                        if (m == null) {
                            // Hermes is busy or unreachable: something of its own instead, or own up if asked.
                            if (asked) { momentBusy = false; done("", "My mind's blank right now. Ask me again in a bit.", 4) }
                            else runMoment(MomentKind.REMARK, false)
                        } else showMoment(m, asked, img)
                    }
                }
            }
        }
        if (!asked) engine.glance(if (Math.random() < 0.5) 0.5f else -0.5f, -0.4f, n, 2500) // a thoughtful look while it comes up with something
    }

    private fun showMoment(m: Moment?, asked: Boolean, img: android.graphics.Bitmap? = null) {
        val n = now()
        if (m == null || (!asked && !canPipeUpIgnoringSelf(n))) { momentBusy = false; planner.holdOff(n, 3, 8); return }
        planner.did(m.kind, n)
        logMoment(if (m.kind == MomentKind.JOKE) m.body else m.title)
        when (m.kind) {
            MomentKind.JOKE -> { lastJoke = m.body; lastJokeAt = n + 3000; logDay { it.copy(jokes = it.jokes + 1) } }
            MomentKind.DRAWING -> m.art?.let { art ->
                val subject = Sketches.subject(m.title)
                logDay { it.copy(drawings = it.drawings + subject) }
                Prefs.sketches = Sketches.save(Sketches.load(Prefs.sketches).apply { add(subject to art) })
            }
            else -> {}
        }
        Hub.logAsync("Atlas", "(on its own) " + listOf(m.title, m.body).filter { it.isNotBlank() }.joinToString(": "))
        val card = Card(m.title, m.body, img, "", m.art)
        val go = {
            present(card)
            if (asked) doneTalking()
            val say = when (m.kind) { MomentKind.DRAWING -> m.title; else -> listOf(m.title, m.body).filter { it.isNotBlank() }.joinToString(". ") }
            voice?.say(say)
            if (m.trick != Trick.NONE) main.postDelayed({ if (engine.busy == null) engine.perform(m.trick, now()) }, if (m.kind == MomentKind.JOKE) 3500 else 1500)
            momentBusy = false
        }
        if (asked) go() else {
            // It perks up and looks at you first, as if it just thought of something.
            engine.notice(n); engine.glance(0f, 0f, n, 1500)
            main.postDelayed({ go() }, 700)
        }
    }

    private fun canPipeUpIgnoringSelf(n: Long): Boolean { momentBusy = false; return canPipeUp(n).also { momentBusy = true } }

    /** It asks you something and listens for the answer, no wake word needed. */
    private fun askCheckIn(custom: String? = null) {
        val recent = momentLog()
        val q = custom ?: Moments.CHECKINS.filter { it !in recent }.ifEmpty { Moments.CHECKINS }.random()
        val n = now()
        planner.did(MomentKind.CHECKIN, n); logMoment(q)
        Hub.logAsync("Atlas", "(on its own) $q")
        engine.notice(n); engine.glance(0f, 0f, n, 3000)
        main.postDelayed({
            ears?.pause()
            engine.busy = Mood.LISTENING
            present(Card("", q))
            checkIn = q
            momentBusy = false
            val startListening = {
                if (checkIn == q) {
                    talkCard = true; inFollowUp = true
                    panel.footer("I'm listening…")
                    listen(followUp = true)
                }
            }
            if (voice?.say(q) { main.postDelayed(startListening, 300) } != true) main.postDelayed(startListening, 1200)
        }, 700)
    }


    private fun morningCard() {
        val t = LocalDateTime.now()
        Prefs.lastMorningCard = t.toLocalDate().toString()
        work.execute {
            val w = Weather.refresh(force = true)
            val line = if (w == null) "" else "\n${w.glyph}  ${w.tempF}° and ${w.words}. High ${w.highF}°, low ${w.lowF}°."
            val day = t.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
            // It tells you what it dreamed about, if anything.
            val dream = Prefs.lastDream.takeIf { it.isNotBlank() }?.let { "\nI dreamed about $it last night." } ?: ""
            Prefs.lastDream = ""
            main.post { showCard("Good morning, Jon", "Happy $day.$line$dream", 120) }
        }
    }

    // ───────── Talking ─────────

    private fun onWake() {
        val n = now()
        lastInteraction = n
        endSaver()
        voice?.stop()
        engine.notice(n)
        engine.busy = Mood.LISTENING
        hideStatus()
        // The eyes step aside right away and a big listening card comes in; it becomes the answer.
        main.removeCallbacks(dismissRunnable)
        queue.clear()
        if (research.showing) { if (research.mode == ResearchPanel.Mode.REPORT) reportSeenAt = n; research.hideNow() }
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
        checkIn = null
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
        Research.classify(text, reportOpen(), Prefs.researchPending.isNotBlank())?.let { onResearch(it, text); return }
        engine.busy = Mood.THINKING
        if (talkCard) panel.update(Card("Thinking…", "“$text”"))
        lastAsked = text
        val q = checkIn; checkIn = null
        lastInteraction = now()
        if (q != null) logDay { it.copy(answer = "it asked \"$q\" and he said \"$text\"") }
        planner.holdOff(now(), 6, 12) // just talked; no need to pipe up again right away
        work.execute {
            val reply = Brain.local(text) ?: Brain.ask(text, if (q == null) whereNow()
                else whereNow() + " A moment ago, on your own, you asked him: \"$q\". What he just said is his answer: respond warmly and briefly, like a friend would.")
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
            is Reply.DoMoment -> {
                val k = reply.kind ?: listOf(MomentKind.RESEARCH, MomentKind.JOKE, MomentKind.DRAWING).random()
                if (talkCard) panel.update(Card(if (k == MomentKind.DRAWING) "Drawing…" else "Hmm…", "Let me think of something."))
                runMoment(k, asked = true)
            }
            Reply.Status -> { closeTalk(); runStatus() }
            is Reply.Hologram -> { closeTalk(); runHologram(reply.subject) }
            Reply.Hush -> { hushUntil = n + 2 * 60 * 60_000; done("", "Okay. I'll keep to myself for a couple of hours.", 4) }
            Reply.Unhush -> { hushUntil = 0; engine.cheer(n); done("", "Yay. I've got things to tell you.", 4) }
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

    // ───────── Research (ATLAS issue 5: ask, watch the work, get a report you can look at) ─────────

    /** True while Jon is looking at a report, or put it away in the last two minutes: a question then updates it. */
    private fun reportOpen() =
        research.mode == ResearchPanel.Mode.REPORT || (reportJob.isNotBlank() && now() - reportSeenAt < 2 * 60_000)

    private fun onResearch(ask: Research.Ask, text: String) {
        lastInteraction = now()
        checkIn = null
        planner.holdOff(now(), 6, 12)
        Hub.logAsync("Jon", text)
        when (ask) {
            is Research.Ask.Start -> startResearch(ask.topic)
            is Research.Ask.FollowUp -> startResearch(reportTopic, followUp = ask.text, base = reportJob)
            Research.Ask.Retry -> {
                val p = try { org.json.JSONObject(Prefs.researchPending) } catch (_: Exception) { null }
                Prefs.researchPending = ""
                val topic = p?.optString("topic").orEmpty()
                val follow = p?.optString("follow_up").orEmpty()
                if (topic.isBlank() && follow.isBlank()) done("", "There's nothing waiting to try again.", 4)
                else startResearch(topic, follow.ifBlank { null }, p?.optString("base")?.ifBlank { null })
            }
            is Research.Ask.Status -> answerResearch(ask.about, show = false)
            is Research.Ask.Show -> answerResearch(ask.about, show = true)
            is Research.Ask.Cancel -> cancelResearch(ask.about)
        }
    }

    /**
     * Post a job and put the board up right away; the eyes watch it work. Silent: the board is the confirmation.
     * With [base], it's a follow-up ([followUp] is what Jon asked) that updates that report.
     */
    private fun startResearch(topic: String, followUp: String? = null, base: String? = null) {
        val n = now()
        val update = !base.isNullOrBlank() && !followUp.isNullOrBlank()
        val shown = Research.Job("posting-$n", topic, Research.State.WORKING, "Planning", 0, 0, null, "", startedAt = n,
            title = if (update) reportTitleFor(base!!) else "", followUp = if (update) followUp!! else "", base = base.orEmpty())
        openBoard(shown)
        Hub.logAsync("Atlas", if (update) "Updating the research on ${Research.shortTopic(topic)}: $followUp" else "Researching: $topic")
        researchIo.execute {
            val posted = Research.Client.start(topic, followUp, base)
            main.post {
                val onBoard = research.mode == ResearchPanel.Mode.BOARD && research.jobId == shown.id
                when (posted) {
                    is Research.Client.Posted.Ok -> {
                        Prefs.researchPending = ""
                        val job = (posted.job ?: shown.copy(id = posted.id)).let {
                            it.copy(topic = it.topic.ifBlank { topic }, startedAt = if (it.startedAt > 0) it.startedAt else n,
                                title = it.title.ifBlank { shown.title }, followUp = it.followUp.ifBlank { shown.followUp })
                        }
                        tracked.removeAll { it.id == job.id }
                        tracked.add(0, Research.Tracked(job.id, job.topic, n, updateOf = base.orEmpty()))
                        saveTracked()
                        jobs[job.id] = job
                        if (onBoard) research.showBoard(job, n) else postedAs[shown.id] = job
                        nextPoll = 0
                    }
                    else -> {
                        Prefs.researchPending = org.json.JSONObject().put("topic", topic)
                            .put("follow_up", followUp.orEmpty()).put("base", base.orEmpty()).toString()
                        val why = when (posted) {
                            Research.Client.Posted.NoService -> Research.NO_SERVICE
                            is Research.Client.Posted.Refused -> Research.refusedLine(posted.code, posted.why) +
                                if (posted.code == 403 || posted.code == 404) "" else " I've kept it; say “try again”."
                            else -> Research.UNREACHABLE
                        }
                        if (posted is Research.Client.Posted.Refused && posted.code == 404) Prefs.researchPending = ""
                        if (!onBoard) dropped += shown.id
                        val say = { showCard("Research", why); voice?.say(why); Unit }
                        if (onBoard) research.hide { if (panel.visibility != View.VISIBLE) face.presenting = false; main.postDelayed(say, 250) }
                        else say()
                    }
                }
            }
        }
    }

    private fun reportTitleFor(id: String): String =
        jobs[id]?.let { it.report?.title ?: it.title }.orEmpty().ifBlank { research.reportTitle.ifBlank { reportTopic } }

    /** "Stop the research": the running job it names, else the one on the board, else the newest running one. */
    private fun cancelResearch(about: String) {
        val running = tracked.filter { !it.told }.mapNotNull { t -> jobs[t.id] ?: Research.Job(t.id, t.topic, Research.State.WORKING, "", 0, 0, null, "") }
        val onBoard = running.firstOrNull { research.mode == ResearchPanel.Mode.BOARD && it.id == research.jobId }
        val j = if (about.isBlank()) onBoard ?: running.firstOrNull() else Research.pick(running, about)
        if (j == null || j.id.startsWith("posting-")) { done("", "Nothing's being researched right now.", 4); return }
        markTold(j.id)
        if (research.mode == ResearchPanel.Mode.BOARD && research.jobId == j.id) closeResearch()
        doneTalking()
        if (talkCard) dismissCard()
        researchIo.execute {
            val ok = Research.Client.cancel(j.id)
            main.post {
                val line = if (ok) "Stopped the research on ${Research.shortTopic(j.shown)}."
                    else "I couldn't reach Nexus to stop it, so it may still finish there."
                showStatus(line); main.postDelayed({ hideStatus() }, 3500)
            }
        }
    }

    /** "Is it done?" / "show me the report": from the job's own state, including jobs Life OS started. */
    private fun answerResearch(about: String, show: Boolean) {
        engine.busy = Mood.THINKING
        if (talkCard) panel.update(Card("Checking…", "Looking at the research on Nexus."))
        val mine = tracked.take(6).toList()
        val known = HashMap(jobs)
        researchIo.execute {
            val hub = Research.Client.recent()
            val local = mine.mapNotNull { t ->
                (known[t.id]?.takeIf { it.state != Research.State.WORKING } ?: Research.Client.get(t.id, t.topic).first ?: known[t.id])
                    ?.let { if (it.startedAt > 0) it else it.copy(startedAt = t.at) }
            }
            // The list leaves reports out; the one we pick gets read in full.
            val all = (local + hub).distinctBy { it.id }.sortedByDescending { it.startedAt }
            val picked = Research.pick(all, about)
            val j = if (picked != null && picked.report == null && picked.state == Research.State.DONE)
                Research.Client.get(picked.id, picked.topic).first ?: picked else picked
            main.post {
                if (j == null) { done("Research", "I don't have any research going. Say “research” and a topic.", 6); return@post }
                jobs[j.id] = j
                when {
                    j.state == Research.State.DONE && j.report != null -> {
                        watch(j, told = true)
                        openReport(j)
                        if (!show) voice?.say(Research.statusLine(j, now()))
                    }
                    j.state == Research.State.WORKING -> {
                        watch(j, told = false)
                        openBoard(j)
                        if (!show) voice?.say(Research.statusLine(j, now()))
                    }
                    j.state == Research.State.DONE -> done("Research", "The research on ${Research.shortTopic(j.shown)} finished, but I couldn't read its report from Nexus.", 6)
                    else -> done("Research", Research.failedLine(j), 6)
                }
            }
        }
    }

    /** Keep an eye on [j] so the desk tells Jon when it lands. */
    private fun watch(j: Research.Job, told: Boolean) {
        val i = tracked.indexOfFirst { it.id == j.id }
        if (i >= 0) { if (told && !tracked[i].told) tracked[i] = tracked[i].copy(told = true) }
        else tracked.add(0, Research.Tracked(j.id, j.topic, if (j.startedAt > 0) j.startedAt else now(), told))
        saveTracked()
    }

    private fun saveTracked() {
        // Forget finished ones after a day.
        val cutoff = now() - 24 * 60 * 60_000L
        tracked.removeAll { it.told && it.at < cutoff }
        Prefs.researchJobs = Research.saveTracked(tracked)
    }

    private fun markTold(id: String) {
        val i = tracked.indexOfFirst { it.id == id }
        if (i >= 0 && !tracked[i].told) { tracked[i] = tracked[i].copy(told = true); saveTracked() }
    }

    /** The listening card (if any) makes way, then the board comes in. */
    private fun openBoard(j: Research.Job) {
        talkCard = false
        main.removeCallbacks(dismissRunnable); queue.clear()
        hideStatus()
        doneTalking()
        endSaver()
        face.presenting = true
        engine.glance(if (mirroredX()) -0.9f else 0.9f, 0.2f, now(), 1800)
        panel.hide {
            // The board waits for the answer card to slide off; Nexus may have answered (or refused) in the meantime.
            if (dropped.remove(j.id)) { face.presenting = false; return@hide }
            research.showBoard(postedAs.remove(j.id) ?: j, now())
        }
        nextPoll = 0
    }

    /** A job Nexus named, or a post it refused, while the first board was still on its way up. */
    private val postedAs = HashMap<String, Research.Job>()
    private val dropped = HashSet<String>()

    private fun openReport(j: Research.Job) {
        val r = j.report ?: return
        talkCard = false
        main.removeCallbacks(dismissRunnable); queue.clear()
        hideStatus()
        doneTalking()
        endSaver()
        reportJob = j.id; reportTopic = j.topic.ifBlank { r.title }; reportSeenAt = now()
        face.presenting = true
        engine.glance(if (mirroredX()) -0.9f else 0.9f, 0f, now(), 1500)
        panel.hide { research.showReport(j.id, r) }
    }

    /** One snap (or a tap on the eyes): put the board away, or move to the next report card and close after the last. */
    private fun snapResearch() {
        lastInteraction = now()
        when (research.mode) {
            ResearchPanel.Mode.BOARD -> closeResearch()
            ResearchPanel.Mode.REPORT -> { reportSeenAt = now(); if (!research.next()) closeResearch() }
            ResearchPanel.Mode.NONE -> {}
        }
    }

    private fun closeResearch() {
        if (research.mode == ResearchPanel.Mode.REPORT) reportSeenAt = now()
        research.hide {
            if (panel.visibility != View.VISIBLE) { face.presenting = false; engine.glance(0f, 0f, now(), 1500) }
        }
    }

    private fun openLink(url: String) {
        lastInteraction = now(); reportSeenAt = now()
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { showCard("Sources", "I couldn't open that link on this phone.") }
    }

    /** Every second: the board's clock, polling the jobs it's watching, and letting an unread report rest after a while. */
    private fun tickResearch(n: Long) {
        research.tick(n)
        if (research.mode == ResearchPanel.Mode.REPORT && n - maxOf(reportSeenAt, lastInteraction) > 3 * 60_000) closeResearch()
        val open = tracked.filter { !it.told }
        if (open.isEmpty() || researchPolling || n < nextPoll) return
        researchPolling = true
        val batch = open.take(4)
        researchIo.execute {
            val results = batch.map { t -> t to Research.Client.get(t.id, t.topic) }
            main.post {
                researchPolling = false
                // Quick while Jon's watching the board, slow otherwise; just enough to know when it lands.
                nextPoll = now() + if (research.mode == ResearchPanel.Mode.BOARD) 2500 else 15_000
                results.forEach { (t, r) ->
                    val (job, gone) = r
                    when {
                        gone -> markTold(t.id)
                        job != null -> onJob(job.let { if (it.startedAt > 0) it else it.copy(startedAt = t.at) })
                    }
                }
            }
        }
    }

    private fun onJob(j: Research.Job) {
        val before = jobs[j.id]
        jobs[j.id] = j
        val watching = research.mode == ResearchPanel.Mode.BOARD && research.jobId == j.id
        if (watching) {
            research.updateBoard(j)
            // A presence, not a progress bar: the eyes keep checking on the work as it moves.
            val n = now()
            if (before != null && j.stage != before.stage) engine.notice(n)
            else if (before != null && (j.sources > before.sources || j.blocks > before.blocks))
                engine.glance(if (mirroredX()) -0.9f else 0.9f, (Math.random().toFloat() - 0.5f) * 0.6f, n, 1200)
        }
        when (j.state) {
            Research.State.WORKING -> {}
            Research.State.DONE -> landed(j, watching)
            Research.State.FAILED, Research.State.CANCELLED -> {
                if (tracked.firstOrNull { it.id == j.id }?.told == true) return
                markTold(j.id)
                Hub.logAsync("Atlas", Research.failedLine(j))
                if (watching) research.hideNow()
                showCard("Research", Research.failedLine(j))
                sayWhenFree(Research.failedLine(j))
            }
        }
    }

    /** The job finished: the board becomes the report (or the report comes up if the slot's free), and one line in his ear. */
    private fun landed(j: Research.Job, watching: Boolean) {
        if (tracked.firstOrNull { it.id == j.id }?.told == true) return
        markTold(j.id)
        val r = j.report
        if (r == null) {
            if (watching) research.hideNow()
            showCard("Research", "The research on ${Research.shortTopic(j.topic)} finished, but the report came back empty.")
            return
        }
        Hub.logAsync("Atlas", "Research report ready: ${r.title}" + if (r.summary.isBlank()) "" else ". ${Research.firstSentences(r.summary, 2)}")
        val n = now()
        val free = panel.visibility != View.VISIBLE && engine.busy == null && holo.visibility != View.VISIBLE &&
            hmodel.visibility != View.VISIBLE && !inFollowUp
        when {
            watching || (free && !research.showing) -> {
                reportJob = j.id; reportTopic = j.topic.ifBlank { r.title }; reportSeenAt = n
                endSaver()
                face.presenting = true
                research.showReport(j.id, r)
                engine.cheer(n)
            }
            else -> {
                reportJob = j.id; reportTopic = j.topic.ifBlank { r.title }; reportSeenAt = n
                present(Card("Report ready", "${r.title}\n\nSay “Atlas, show me the report” when you want it."))
            }
        }
        sayWhenFree(Research.doneLine(j))
    }

    /** One spoken line, but never over the top of something it's already saying. */
    private fun sayWhenFree(line: String, tries: Int = 6) {
        if (voice?.speaking == true || engine.busy == Mood.LISTENING) {
            if (tries > 0) main.postDelayed({ sayWhenFree(line, tries - 1) }, 5000)
            return
        }
        voice?.say(line)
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
