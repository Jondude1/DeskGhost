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
}

/**
 * Local commands first (tricks, thanks, time, weather, nap, update), then Hermes for everything else,
 * through the passthrough on Athena that holds the key server-side, so this app holds none.
 */
object Brain {
    private const val SYSTEM = "You are Atlas, speaking through DeskGhost, a pair of animated eyes on Jon's office desk. " +
        "You are the same Atlas Jon talks to through his glasses, earbuds and phone; this is just your desk body. " +
        "Keep his work accounts and systems out of it. " +
        "Your reply is shown on a card for about ten seconds in big type, and read aloud when his earbuds are in. Answer in at most two short sentences " +
        "(under 30 words), plain text, no markdown. If a picture would genuinely help (a place, a thing, a diagram), put one direct " +
        "image URL (ending .jpg, .png or .webp) alone on the last line."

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

    val TRICKS = listOf(Trick.WINK, Trick.SPIRAL, Trick.CROSS, Trick.DANCE, Trick.LAUGH, Trick.BOUNCE, Trick.LOOK_AROUND)

    fun wantsHermes(text: String): Boolean {
        val t = text.lowercase()
        return Regex("\\b(remember|remind me|hermes|note that|add to my|tell jenna|send|text|turn (on|off)|lights?)\\b").containsMatchIn(t)
    }

    /** Off the main thread. Everything goes to Hermes through Athena's passthrough. */
    /** [where] is a line of live context, e.g. "Jon is at his desk. It's 2:14 PM on Tuesday." */
    fun ask(text: String, where: String = ""): Reply.Card {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", if (where.isBlank()) SYSTEM else "$SYSTEM\n\nRight now: $where"))
        history.forEach { (u, a) ->
            msgs.put(JSONObject().put("role", "user").put("content", u))
            msgs.put(JSONObject().put("role", "assistant").put("content", a))
        }
        msgs.put(JSONObject().put("role", "user").put("content", text))
        val body = JSONObject().put("model", "hermes").put("messages", msgs).toString()
        val res = Net.postJson("$HERMES/chat/completions", body, timeoutMs = 90_000, connectMs = 5000)
        if (res.code !in 200..299) {
            return Reply.Card("Can't reach Hermes",
                if (res.code < 0) "Athena didn't answer. Is Tailscale on for this phone?" else "Hermes said ${res.code}.")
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
