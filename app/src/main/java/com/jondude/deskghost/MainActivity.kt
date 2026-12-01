package com.jondude.deskghost

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jondude.deskghost.update.Updater
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val engine = FaceEngine()
    private val sound = SoundSense()
    private lateinit var face: FaceView
    private lateinit var card: LinearLayout
    private lateinit var cardTitle: TextView
    private lateinit var cardBody: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private var ears: Ears? = null
    private var recognizer: SpeechRecognizer? = null

    private var lastPhase: DayPhase? = null
    private var wasDozing = false
    private var earlyWokeOn: LocalDate? = null
    private var napUntil = 0L
    private var awakeUntil = 0L
    private var nextYawn = 0L
    private var pendingUpdate: Updater.Release? = null
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        immersive()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        main.post(dayLoop)
        work.execute { OfficeNode.base() } // find the office node early
    }

    // ───────── UI ─────────

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        face = FaceView(this, engine)
        root.addView(face, FrameLayout.LayoutParams(-1, -1))
        face.setOnLongClickListener { showInfo(); true }
        face.setOnClickListener { if (card.visibility == View.VISIBLE) hideCard() else engine.perform(Trick.BOUNCE, now()) }

        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.argb(225, 16, 24, 30)); setStroke(dp(1), Color.argb(90, 120, 230, 255)) }
            visibility = View.GONE
        }
        cardTitle = TextView(this).apply { setTextColor(Color.rgb(120, 230, 255)); textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        cardBody = TextView(this).apply { setTextColor(Color.rgb(225, 235, 240)); textSize = 17f; setLineSpacing(0f, 1.15f) }
        card.addView(cardTitle); card.addView(cardBody)
        root.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(18)) })

        banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.argb(235, 20, 40, 50)) }
            visibility = View.GONE
        }
        bannerText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        banner.addView(bannerText, LinearLayout.LayoutParams(0, -2, 1f))
        banner.addView(Button(this).apply { text = "Update"; setOnClickListener { startUpdate() } })
        banner.addView(Button(this).apply { text = "Later"; setOnClickListener { banner.visibility = View.GONE } })
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(12), dp(10), dp(12), 0) })
        setContentView(root)
    }

    private val hideCardRunnable = Runnable { hideCard() }

    private fun showCard(title: String, body: String, seconds: Long = 20) {
        cardTitle.text = title
        cardTitle.visibility = if (title.isBlank()) View.GONE else View.VISIBLE
        cardBody.text = body
        if (card.visibility != View.VISIBLE) { card.alpha = 0f; card.visibility = View.VISIBLE; card.animate().alpha(1f).setDuration(250).start() }
        main.removeCallbacks(hideCardRunnable)
        if (seconds > 0) main.postDelayed(hideCardRunnable, seconds * 1000)
    }

    private fun hideCard() {
        main.removeCallbacks(hideCardRunnable)
        card.animate().alpha(0f).setDuration(300).withEndAction { card.visibility = View.GONE }.start()
    }

    private fun showInfo() {
        val node = Prefs.officeNode.ifBlank { "not found yet" }
        showCard("DeskGhost ${BuildConfig.VERSION_NAME}", "Office node: $node\nEars: ${ears?.status ?: "off"}\nTap here to check for updates.", 15)
        card.setOnClickListener { card.setOnClickListener(null); checkUpdate(force = true, announce = true) }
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
        checkUpdate(force = false, announce = false)
    }

    override fun onPause() {
        ears?.stop(); ears = null
        recognizer?.destroy(); recognizer = null
        engine.busy = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startEars()
        else showCard("I can't hear", "Allow the microphone so I can hear \"Atlas\" and the room.", 0)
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
        val p = DayArc.phase(t)
        if (p == DayPhase.ASLEEP && earlyWokeOn == t.toLocalDate() && DayArc.earlyWakeWindow(t)) return DayPhase.AWAKE
        return p
    }

    private fun tickDay() {
        val t = LocalDateTime.now()
        val n = now()
        val p = effectivePhase(t)
        engine.phase = p
        engine.energy = if (n < awakeUntil && DayArc.phase(t) == DayPhase.ASLEEP) 0.6f else DayArc.energy(t)
        engine.stirring = DayArc.stirring(t)

        // Empty office: doze, whatever the time. Perk up when someone's back.
        val dozing = (p == DayPhase.AWAKE) && sound.roomEmpty && n >= awakeUntil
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
        engine.notice(n)
        engine.busy = Mood.LISTENING
        showCard("", "Listening…", 0)
        main.postDelayed({ listen() }, 400)
    }

    private fun listen() {
        recognizer?.destroy()
        val r = if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(b: Bundle?) {
                b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { showCard("", "“$it”", 0) }
            }
            override fun onResults(b: Bundle?) {
                val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (text.isBlank()) done("", "I didn't catch that.", 4) else handle(text)
            }
            override fun onError(error: Int) {
                done("", if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "I didn't catch that." else "My ears hiccuped ($error).", 4)
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { engine.busy = Mood.THINKING }
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US"))
    }

    private fun handle(text: String) {
        engine.busy = Mood.THINKING
        showCard("", "“$text”", 0)
        work.execute {
            val reply = Brain.local(text) ?: Brain.ask(text)
            main.post { apply(reply) }
        }
    }

    private fun apply(reply: Reply) {
        val n = now()
        when (reply) {
            is Reply.Card -> done(reply.title, reply.body, 30)
            is Reply.DoTrick -> { doneTalking(); hideCard(); engine.perform(reply.trick, n) }
            Reply.Cheer -> { doneTalking(); hideCard(); engine.cheer(n) }
            Reply.Nap -> { doneTalking(); napUntil = n + 30 * 60_000; awakeUntil = 0; done("", "Napping for half an hour. Say “Atlas” if you need me.", 6) }
            Reply.WakeUp -> { doneTalking(); napUntil = 0; awakeUntil = n + 30 * 60_000; engine.perform(Trick.STRETCH, n); hideCard() }
            Reply.Update -> { doneTalking(); if (pendingUpdate != null) startUpdate() else checkUpdate(force = true, announce = true) }
        }
    }

    private fun doneTalking() { engine.busy = null; ears?.resume() }

    private fun done(title: String, body: String, seconds: Long) {
        doneTalking()
        showCard(title, body, seconds)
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
                    bannerText.text = "Update available — ${r.tag}"
                    banner.visibility = View.VISIBLE
                    if (announce) showCard("Update available", "${r.tag} is ready. Say “Atlas, update” or tap Update.", 20)
                } else if (announce) showCard("Up to date", "DeskGhost ${BuildConfig.VERSION_NAME} is the latest.", 8)
            }
        }
    }

    private fun startUpdate() {
        val r = pendingUpdate ?: return
        if (updating) return
        if (!Updater.canInstall(this)) { showCard("One-time step", "Allow DeskGhost to install updates, then say “Atlas, update” again.", 30); return }
        updating = true
        banner.visibility = View.GONE
        showCard("Updating", "Downloading ${r.tag}…", 0)
        work.execute {
            val f = Updater.download(this, r) { pct -> main.post { cardBody.text = "Downloading ${r.tag}… $pct%" } }
            main.post {
                updating = false
                if (f == null) showCard("Update", "The download didn't finish. I'll try again later.", 10)
                else { hideCard(); Updater.install(this, f) }
            }
        }
    }

    private fun now() = System.currentTimeMillis()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
