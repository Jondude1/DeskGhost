package com.jondude.deskghost

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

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
}

/**
 * Local commands first (tricks, thanks, time, weather, nap, update), then the office fast node on Athena
 * for everything else. Memory and actions ("remember…", "tell Hermes…") go through the office node's Hermes
 * passthrough. The nodes hold the keys server-side, so this app holds none.
 */
object Brain {
    private const val SYSTEM = "You are Atlas, speaking through DeskGhost, a pair of animated eyes on Jon's office desk. " +
        "Your reply is shown on a card for about ten seconds in big type, never spoken. Answer in at most two short sentences " +
        "(under 30 words), plain text, no markdown. If a picture would genuinely help (a place, a thing, a diagram), put one direct " +
        "image URL (ending .jpg, .png or .webp) alone on the last line."

    /** Recent turns, so follow-ups make sense. */
    private val history = ArrayDeque<Pair<String, String>>()

    fun local(text: String, now: LocalDateTime = LocalDateTime.now()): Reply? {
        val t = text.lowercase().replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()
        fun has(vararg w: String) = w.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(t) }
        return when {
            t.isBlank() -> null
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

    /** Off the main thread. Returns the reply text, or a short honest failure. */
    fun ask(text: String): Reply.Card {
        val node = OfficeNode.base() ?: return Reply.Card("Can't reach Athena", "I couldn't find the office node. Is Athena on?")
        val hermes = wantsHermes(text)
        val url = if (hermes) "$node/hermes/v1/chat/completions" else "$node/chat"
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
        history.forEach { (u, a) ->
            msgs.put(JSONObject().put("role", "user").put("content", u))
            msgs.put(JSONObject().put("role", "assistant").put("content", a))
        }
        msgs.put(JSONObject().put("role", "user").put("content", text))
        val body = JSONObject().put("model", if (hermes) "hermes" else "office").put("messages", msgs).toString()
        val res = Net.postJson(url, body, timeoutMs = if (hermes) 90_000 else 45_000)
        if (res.code !in 200..299) {
            if (res.code < 0) OfficeNode.forget()
            return Reply.Card("Hmm", if (res.code < 0) "Athena didn't answer." else "The office node said ${res.code}.")
        }
        val raw = parse(res.body) ?: return Reply.Card("Hmm", "I got an answer I couldn't read.")
        val img = imageIn(res.body, raw)
        val answer = tidy(raw)
        history.addLast(text to answer)
        while (history.size > 4) history.removeFirst()
        return Reply.Card(if (hermes) "Hermes" else "", answer, img)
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

/**
 * Finds the office fast node on Athena. There are two nodes, one for the car (8643) and one for the office;
 * the office one is on a port nearby. Each candidate's /health is checked at once: one that names itself
 * "office" wins; otherwise the first non-car node that answers. The pick is remembered until a call fails.
 */
object OfficeNode {
    private val pool = Executors.newFixedThreadPool(6)

    fun base(): String? {
        Prefs.officeNode.takeIf { it.isNotBlank() }?.let { return it }
        return discover()?.also { Prefs.officeNode = it }
    }

    fun forget() { Prefs.officeNode = "" }

    fun discover(): String? {
        val jobs: List<Pair<Int, Future<Net.Res>>> = OFFICE_PORT_CANDIDATES.map { port ->
            port to pool.submit<Net.Res> { Net.get("http://$ATHENA:$port/health", timeoutMs = 2500, connectMs = 1500) }
        }
        val answers = jobs.mapNotNull { (port, f) ->
            val r = try { f.get(4, TimeUnit.SECONDS) } catch (_: Exception) { null }
            if (r != null && r.code in 200..299) port to r.body else null
        }
        return pick(answers)?.let { "http://$ATHENA:$it" }
    }

    /** Pure choice, for tests: prefer a node calling itself office, never one calling itself car. */
    fun pick(answers: List<Pair<Int, String>>): Int? {
        answers.firstOrNull { Regex("office|desk", RegexOption.IGNORE_CASE).containsMatchIn(it.second) }?.let { return it.first }
        return answers.firstOrNull { it.first != CAR_NODE_PORT && !Regex("\\bcar\\b", RegexOption.IGNORE_CASE).containsMatchIn(it.second) }?.first
    }
}
