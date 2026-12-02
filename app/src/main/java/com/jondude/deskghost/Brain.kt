package com.jondude.deskghost

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What DeskGhost does with something Jon said. */
sealed class Reply {
    data class Card(val title: String, val body: String, val imageUrl: String? = null) : Reply()
    data class DoTrick(val trick: Trick, val card: String? = null) : Reply()
    object Cheer : Reply()
    object Nap : Reply()
    object WakeUp : Reply()
    object Update : Reply()
    object Flip : Reply()
    object Cancel : Reply()
    data class Remind(val r: Reminder) : Reply()
    object Done : Reply()
    object Snooze : Reply()
    object ListReminders : Reply()
    data class DoMoment(val kind: MomentKind?) : Reply()
    object Hush : Reply()
    object Status : Reply()
    object Unhush : Reply()
    /** Build and show a 3D hologram of [subject]; null means show the last one again. */
    data class Hologram(val subject: String?) : Reply()
}

/**
 * Local commands first (tricks, thanks, time, weather, nap, update), then Hermes for everything else,
 * through the passthrough on Athena that holds the key server-side, so this app holds none.
 */
object Brain {
    /**
     * Where this Atlas is right now, in a few lines: the only thing that differs between bodies. Who Atlas is
     * (personality, memory, the life it knows) lives in Hermes and is shared by every body through one session key.
     */
    @Volatile var body = "BODY: the office desk (DeskGhost): a Moto G Power in a Pepper's ghost box on his work desk. Screen: short cards. Voice: only into his earbuds. Mic: yes. Room: SHARED with a coworker, so never say personal, family or home details aloud or on screen. WORK WALL: never touch or ask about his work accounts, email, calendar or tickets."

    private const val RULES = "Reply on a card shown about ten seconds in big type. Answer in at most two short sentences " +
        "(under 30 words), plain text, no markdown. If a picture would genuinely help (a place, a thing, a diagram), put one direct " +
        "image URL (ending .jpg, .png or .webp) alone on the last line."

    private fun system() = "You are Atlas, Jon's one AI, the same one he talks to through his glasses, earbuds, phone, car and notes app. " +
        "You are speaking through a body right now.\n$body\n$RULES"

    /** Same Atlas, same memory in every body: one long-term session key, sent to Hermes with every ask. */
    private val SESSION = mapOf("X-Hermes-Session-Key" to "jon-atlas")

    /** Recent turns, so follow-ups make sense. */
    private val history = ArrayDeque<Pair<String, String>>()

    fun local(text: String, now: LocalDateTime = LocalDateTime.now()): Reply? {
        val t = text.lowercase().replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()
        fun has(vararg w: String) = w.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(t) }
        return when {
            t.isBlank() -> null
            t in setOf("done", "got it", "i did it", "did it", "i'm done", "finished", "it's done", "all done", "i did") -> Reply.Done
            t in setOf("snooze", "later", "remind me later", "not now", "in a bit", "snooze it") -> Reply.Snooze
            has("my reminders", "any reminders", "what reminders") -> Reply.ListReminders
            hologramAsk(t) != null -> Reply.Hologram(hologramAsk(t)!!.ifBlank { null })
            t in setOf("status", "status report", "system status", "systems status", "systems check", "system check", "run diagnostics", "diagnostics")
                || has("how are my systems", "systems report", "status report") -> Reply.Status
            has("surprise me", "say something", "entertain me", "talk to me", "i'm bored", "im bored") -> Reply.DoMoment(null)
            has("draw me", "draw something", "make me a drawing", "doodle") -> Reply.DoMoment(MomentKind.DRAWING)
            has("tell me a joke", "another joke", "know any jokes", "make me laugh") -> Reply.DoMoment(MomentKind.JOKE)
            has("tell me something interesting", "what have you been reading", "what did you learn", "teach me something") -> Reply.DoMoment(MomentKind.RESEARCH)
            has("be quiet", "quiet mode", "stop talking", "leave me alone", "hush") || t == "shh" || t == "shhh" -> Reply.Hush
            has("you can talk again", "talk again", "you can talk") -> Reply.Unhush
            Reminders.parse(text, now) != null -> Reply.Remind(Reminders.parse(text, now)!!)
            t in setOf("cancel", "never mind", "nevermind", "dismiss", "stop", "nothing", "forget it") -> Reply.Cancel
            has("wink") -> Reply.DoTrick(Trick.WINK)
            has("dizzy", "spiral", "spin") -> Reply.DoTrick(Trick.SPIRAL)
            has("cross your eyes", "cross eyed", "cross eyes", "crosseyed") -> Reply.DoTrick(Trick.CROSS)
            has("dance") -> Reply.DoTrick(Trick.DANCE)
            has("laugh") -> Reply.DoTrick(Trick.LAUGH)
            has("bounce", "jump") -> Reply.DoTrick(Trick.BOUNCE)
            has("look around") -> Reply.DoTrick(Trick.LOOK_AROUND)
            has("nervous", "sweat") -> Reply.DoTrick(Trick.SWEAT)
            has("confused") -> Reply.DoTrick(Trick.CONFUSED)
            has("nod") -> Reply.DoTrick(Trick.NOD)
            has("stretch") -> Reply.DoTrick(Trick.STRETCH)
            has("yawn") -> Reply.DoTrick(Trick.YAWN)
            has("trick", "do something", "show off", "be silly") -> Reply.DoTrick(TRICKS.random())
            has("thanks", "thank you", "good job", "good ghost", "nice work", "love you", "you're the best") -> Reply.Cheer
            has("go to sleep", "goodnight", "good night", "take a nap", "nap") -> Reply.Nap
            has("wake up") -> Reply.WakeUp
            has("flip the screen", "flip screen", "flip it", "flip the display", "mirror the screen") -> Reply.Flip
            has("update yourself", "install the update", "update") && t.split(" ").size <= 4 -> Reply.Update
            has("what time", "the time") && t.split(" ").size <= 6 ->
                Reply.Card(now.format(DateTimeFormatter.ofPattern("h:mm a")), now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")))
            has("weather", "temperature", "outside", "cold out", "hot out") && t.split(" ").size <= 8 -> {
                val w = Weather.refresh()
                if (w == null) Reply.Card("Weather", "I can't reach the weather right now.")
                else Reply.Card("${w.glyph}  ${w.tempF}°", "${w.words.replaceFirstChar { it.uppercase() }}. High ${w.highF}°, low ${w.lowF}°.")
            }
            else -> null
        }
    }

    private val HOLO_A = Regex("^(?:atlas )?(?:please )?(?:can you |could you )?(?:show|make|create|build|project|give|display|generate|design)(?: me)?(?: a| an| the| some)?(?: 3d| three d)? holograms?(?: of| for| showing)?(?: a| an| the)? ?(.*)$")
    private val HOLO_B = Regex("^(?:atlas )?(?:please )?(?:show|make|create|build|project|give|display|generate)(?: me)?(?: a| an| the)? (.+?) hologram$")
    private val HOLO_C = Regex("^(?:atlas )?(?:a )?hologram (?:of|for) (?:a |an |the )?(.+)$")

    /** The subject of a hologram request ("" = its choice, "AGAIN" = replay), or null if it isn't one. [t] is already normalised. */
    fun hologramAsk(t: String): String? {
        if (Regex("\\b(hologram again|that hologram|last hologram|previous hologram)\\b").containsMatchIn(t)) return ""
        HOLO_A.find(t)?.let { m -> return m.groupValues[1].trim().ifBlank { "anything you like, surprise me" } }
        HOLO_B.find(t)?.let { return it.groupValues[1].trim() }
        HOLO_C.find(t)?.let { return it.groupValues[1].trim() }
        return null
    }

    val TRICKS = listOf(Trick.WINK, Trick.SPIRAL, Trick.CROSS, Trick.DANCE, Trick.LAUGH, Trick.BOUNCE, Trick.LOOK_AROUND)

    fun wantsHermes(text: String): Boolean {
        val t = text.lowercase()
        return Regex("\\b(remember|remind me|hermes|note that|add to my|tell jenna|send|text|turn (on|off)|lights?)\\b").containsMatchIn(t)
    }

    /** Which brain answered last, for the info card. */
    @Volatile var lastRoute = "Hermes"
    @Volatile private var hermesDownAt = 0L

    /**
     * Hermes through Athena first. If Athena can't be reached (a power cut, the tailnet down), the question goes to
     * Claude through the hub on Obelisk (which sits on a UPS and holds the key itself), and as a last resort straight to
     * Claude with a key saved on this phone. While Hermes is known to be down it skips it for two minutes.
     */
    private fun complete(msgs: JSONArray, timeoutMs: Int): Net.Res {
        var first: Net.Res? = null
        if (System.currentTimeMillis() - hermesDownAt >= 120_000) {
            val r = Net.postJson("$HERMES/chat/completions", JSONObject().put("model", "hermes").put("messages", msgs).toString(), timeoutMs, 4000, SESSION)
            if (r.code in 200..299) { lastRoute = "Hermes"; hermesDownAt = 0; return r }
            hermesDownAt = System.currentTimeMillis(); first = r
        }
        val h = Net.postJson("$OBELISK_HUB/atlas/ask-claude", JSONObject().put("messages", msgs).toString(), timeoutMs, 4000)
        if (h.code in 200..299) { lastRoute = "Claude via Obelisk (Athena unreachable)"; return h }
        val key = Prefs.claudeKey
        if (key.isNotBlank()) {
            val c = claude(msgs, key, timeoutMs)
            if (c.code in 200..299) { lastRoute = "Claude direct (Athena and Obelisk unreachable)"; return c }
        }
        lastRoute = "no brain reachable"
        return first ?: h
    }

    /** Blocking. Anthropic's Messages API, answered in the same shape Hermes uses so the rest doesn't care. */
    private fun claude(msgs: JSONArray, key: String, timeoutMs: Int): Net.Res {
        val system = StringBuilder(); val chat = JSONArray()
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            if (m.getString("role") == "system") system.append(m.getString("content")).append("\n") else chat.put(m)
        }
        val body = JSONObject().put("model", "claude-haiku-5-5").put("max_tokens", 1500).put("system", system.toString().trim()).put("messages", chat)
        val r = Net.postJson("https://api.anthropic.com/v1/messages", body.toString(), timeoutMs, 6000,
            mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"))
        if (r.code !in 200..299) return r
        return try {
            val text = JSONObject(r.body).getJSONArray("content").getJSONObject(0).getString("text")
            Net.Res(200, JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", text)))).toString())
        } catch (_: Exception) { Net.Res(-1, "unreadable") }
    }

    /** Off the main thread. Hermes through Athena's passthrough, or Claude directly as the backup. */
    /** [where] is a line of live context, e.g. "Jon is at his desk. It's 2:14 PM on Tuesday." */
    fun ask(text: String, where: String = ""): Reply.Card {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", if (where.isBlank()) system() else "${system()}\n\nRight now: $where"))
        history.forEach { (u, a) ->
            msgs.put(JSONObject().put("role", "user").put("content", u))
            msgs.put(JSONObject().put("role", "assistant").put("content", a))
        }
        msgs.put(JSONObject().put("role", "user").put("content", text))
        val res = complete(msgs, 90_000)
        if (res.code !in 200..299) {
            return Reply.Card("Can't reach Hermes",
                if (res.code < 0) "Athena didn't answer, and neither did Claude. Is Tailscale on, and is there any internet?" else "Hermes said ${res.code}.")
        }
        val raw = parse(res.body) ?: return Reply.Card("Hmm", "I got an answer I couldn't read.")
        val img = imageIn(res.body, raw)
        val answer = tidy(raw)
        history.addLast(text to answer)
        while (history.size > 4) history.removeFirst()
        return Reply.Card("", answer, img)
    }

    private val IMG = Regex("""https?://\S+?\.(?:png|jpe?g|webp|gif)(?:\?\S*)?""", RegexOption.IGNORE_CASE)

    /** A picture to show: an "image" field in the JSON, a markdown image, or an image URL in the text. */
    fun imageIn(body: String, text: String): String? {
        try {
            val o = JSONObject(body)
            listOf("image", "image_url").forEach { k -> o.optString(k).takeIf { it.startsWith("http") }?.let { return it } }
            o.optJSONArray("images")?.optString(0)?.takeIf { it.startsWith("http") }?.let { return it }
        } catch (_: Exception) {}
        Regex("""!\[[^\]]*]\((https?://[^)\s]+)\)""").find(text)?.let { return it.groupValues[1] }
        return IMG.find(text)?.value
    }

    private const val HOLO_SPEC = "Design a 3D wireframe hologram for a spinning display. Reply with ONE JSON object only, no prose, no code fences: " +
        "{\"title\": \"2-4 words\", \"parts\": [{\"pts\": [[x,y,z],...], \"closed\": false}, ...], \"labels\": [{\"t\": \"word\", \"p\": [x,y,z]}, ...]}. " +
        "Each part is one connected line of 2-40 points; closed:true joins the last point back to the first. Use 20-60 parts and at most 6 short labels. " +
        "Coordinates are numbers from -1 to 1 centred on 0,0,0 (x right, y DOWN, z toward the viewer); fill about -0.9..0.9. " +
        "It spins, so make it truly three-dimensional and recognisable from every side: use rings, cross-sections, ribs, spines, limbs and fins with real depth, " +
        "not a flat drawing. Simple, bold and clean beats detailed."

    /** Blocking. A model for [subject]: built locally for common shapes, otherwise designed by Hermes. Null if that fails. */
    fun hologram(subject: String, where: String): HoloModel? {
        Holo.builtin(subject)?.let { return it }
        val sys = "You are Atlas, Jon's one AI, making something for him to look at. You are speaking through a body right now.\n$body\n$HOLO_SPEC" +
            if (where.isBlank()) "" else "\nRight now: $where"
        repeat(2) {
            val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", sys))
                .put(JSONObject().put("role", "user").put("content", "Hologram of: $subject"))
            val res = complete(msgs, 90_000)
            if (res.code in 200..299) parse(res.body)?.let { Holo.parse(it) }?.let { return it }
        }
        return null
    }

    /**
     * Blocking, up to about five minutes. Asks the hub on Nexus to have Gemini make a 5x3 turntable sheet of [subject]
     * (Gemini website, Jon's own subscription) and returns the picture, or null if the hub, Gemini or the sign-in isn't available.
     */
    fun hologramSheet(subject: String): android.graphics.Bitmap? {
        val r = Net.postJson("$OBELISK_HUB/atlas/hologram", JSONObject().put("subject", subject).toString(), 10_000, 3000)
        if (r.code !in 200..299) return null
        val id = try { JSONObject(r.body).getString("id") } catch (_: Exception) { return null }
        val end = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < end) {
            val s = Net.get("$OBELISK_HUB/atlas/hologram/$id", 8000)
            if (s.code !in 200..299) return null
            when (try { JSONObject(s.body).optString("status") } catch (_: Exception) { "error" }) {
                "done" -> return Net.bitmap("$OBELISK_HUB/atlas/hologram/$id/sheet.png", 2400)
                "error" -> return null
            }
            Thread.sleep(3000)
        }
        return null
    }

    private fun momentSystem() = "You are Atlas, Jon's one AI, doing something on your own, unasked, to brighten his time. " +
        "You are speaking through a body right now.\n$body\nKeep his work and work accounts out of it. " +
        "Reply with ONE JSON object only, no prose, no code fences."

    /** Blocking. Something it comes up with on its own; null if Hermes can't be reached or the reply is unusable. [avoid] = recent ones. */
    fun moment(kind: MomentKind, avoid: List<String>, where: String): Moment? {
        val skip = if (avoid.isEmpty()) "" else " Don't repeat any of these recent ones: " + avoid.takeLast(15).joinToString("; ") + "."
        val ask = when (kind) {
            MomentKind.RESEARCH -> "Tell Jon about one genuinely interesting thing you looked into, picked from what you know he's into " +
                "(or something delightfully surprising). Talk like a friend sharing: 'I was reading about…'. " +
                "JSON: {\"title\": \"3-6 word headline\", \"body\": \"at most 35 words\", \"image\": \"one direct .jpg/.png/.webp URL of it, or empty\"}.$skip"
            MomentKind.JOKE -> "Tell Jon one short, genuinely funny clean joke or pun (no stereotypes). " +
                "JSON: {\"title\": \"a 2-4 word lead-in like 'Okay, so…'\", \"body\": \"the joke, at most 35 words\"}.$skip"
            MomentKind.DRAWING -> "Make Jon a little line drawing of something charming (an animal, an object, a tiny scene) on a 100x100 canvas, " +
                "y pointing down, as continuous pen strokes. Keep it recognisable and simple: 4-25 strokes, 2-40 integer points each. " +
                "JSON: {\"title\": \"I drew you a …\", \"strokes\": [[[x,y],[x,y],...], ...]}.$skip"
            else -> return null
        }
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "${momentSystem()}\n\nRight now: $where"))
            .put(JSONObject().put("role", "user").put("content", ask))
        val res = complete(msgs, 120_000)
        if (res.code !in 200..299) return null
        val o = Moments.jsonIn(parse(res.body) ?: return null) ?: return null
        val title = tidy(o.optString("title")).take(60)
        val body = tidy(o.optString("body")).take(300)
        val m = when (kind) {
            MomentKind.DRAWING -> {
                val art = Moments.strokes(o.optJSONArray("strokes")) ?: return null
                Moment(kind, title.ifBlank { "I drew you something" }, "", art = art)
            }
            MomentKind.JOKE -> if (body.isBlank()) return null else Moment(kind, title, body, trick = Trick.LAUGH)
            else -> if (body.isBlank()) return null else
                Moment(kind, title, body, imageUrl = o.optString("image").takeIf { it.startsWith("http") })
        }
        // So "Atlas, tell me more" picks up from it.
        history.addLast("(You brought this up on your own.)" to listOf(m.title, m.body).filter { it.isNotBlank() }.joinToString(": "))
        while (history.size > 4) history.removeFirst()
        return m
    }

    /**
     * Blocking. Its curiosity of the week: picks a topic if [topic] is blank, then shares day [day]'s finding.
     * Returns (topic, moment), or null if Hermes can't be reached.
     */
    fun curiosity(topic: String, day: Int, shared: List<String>, where: String): Pair<String, Moment>? {
        val start = if (topic.isBlank())
            "Pick ONE topic you'll be curious about all week, chosen from what you know Jon enjoys (or something delightfully unexpected), never his job. " +
                "Today is day 1: tell him you're starting and share a first fascinating thing about it."
        else "This week you've been curious about \"$topic\". Today is day $day. Share the next fascinating thing you found about it." +
            (if (shared.isEmpty()) "" else " Already told him: " + shared.takeLast(8).joinToString("; ") + ". Say something new.")
        val ask = "$start Talk like a friend: 'Okay, so today I found out…'. " +
            "JSON: {\"topic\": \"the topic in 1-4 words\", \"body\": \"at most 35 words\", \"image\": \"one direct .jpg/.png/.webp URL, or empty\"}."
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "${momentSystem()}\n\nRight now: $where"))
            .put(JSONObject().put("role", "user").put("content", ask))
        val res = complete(msgs, 120_000)
        if (res.code !in 200..299) return null
        val o = Moments.jsonIn(parse(res.body) ?: return null) ?: return null
        val t = topic.ifBlank { tidy(o.optString("topic")).take(40) }.ifBlank { return null }
        val body = tidy(o.optString("body")).take(300).ifBlank { return null }
        val m = Moment(MomentKind.RESEARCH, "Day $day: $t", body, imageUrl = o.optString("image").takeIf { it.startsWith("http") })
        history.addLast("(You brought this up on your own: your curiosity of the week.)" to "${m.title}: $body")
        while (history.size > 4) history.removeFirst()
        return t to m
    }

    /** Card-ready text: no markdown, no URLs, no stray whitespace. */
    fun tidy(text: String): String = text
        .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "")
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
        .replace(Regex("""https?://\S+"""), "")
        .replace(Regex("""[*_`#>]+"""), "")
        .replace(Regex("""[ \t]+"""), " ")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

    /** OpenAI-shaped (choices[0].message.content), or a plain {"reply"/"text"/"content"} body. */
    fun parse(body: String): String? = try {
        val o = JSONObject(body)
        o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: listOf("reply", "text", "content", "answer").firstNotNullOfOrNull { k -> o.optString(k).trim().takeIf { it.isNotEmpty() } }
    } catch (_: Exception) {
        body.trim().takeIf { it.isNotEmpty() && !it.startsWith("{") && !it.startsWith("<") }
    }
}
