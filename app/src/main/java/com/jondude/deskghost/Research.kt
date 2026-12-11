package com.jondude.deskghost

import org.json.JSONArray
import org.json.JSONObject

/**
 * Rose-style research at the desk (ATLAS issue 5): ask, watch the work, get a report built to be looked at.
 *
 * DeskGhost has no research engine of its own. It is a second client of the research service on Nexus that
 * Life OS uses (Life-OS issue 2, nexus/lifeos_server.py, port 8766), so a report started here is the same report
 * Life OS shows, and vice versa:
 *  - POST /research {"topic"} → the new job
 *  - POST /research {"follow_up", "base": job_id} → a new job that updates that report
 *  - GET  /research/{job_id} → state, stage, sources, blocks, title, summary, report spec, error
 *  - GET  /research?limit=n → {"jobs": [...]} (no reports), every surface's jobs
 *  - POST /research/{job_id}/cancel
 *
 * Everything in this file except [Client] is plain logic, so it's unit-tested.
 */
object Research {

    // ───────── What a job and its report look like ─────────

    enum class State { WORKING, DONE, FAILED, CANCELLED }

    data class Source(val title: String, val url: String)

    /** One card's worth of a report. [kind] is what DeskGhost draws; the hub's block vocabulary is folded into these. */
    data class Block(
        val kind: Kind,
        val title: String = "",
        val text: String = "",
        val items: List<String> = emptyList(),
        val bars: List<Pair<String, Double>> = emptyList(),
        val unit: String = "",
        val imageUrl: String? = null,
        val sources: List<Source> = emptyList(),
        val figures: List<Figure> = emptyList(),
        /** A chart the hub asked to be drawn as a line rather than bars. */
        val line: Boolean = false,
    ) {
        enum class Kind { TEXT, LIST, CHART, IMAGE, FIGURES, SOURCES }
    }

    /** One big number on a figures card: "Price" "$129" "the 75% board". */
    data class Figure(val label: String, val value: String, val note: String = "")

    data class Report(val title: String, val summary: String, val blocks: List<Block>) {
        val sources: List<Source> get() = blocks.filter { it.kind == Block.Kind.SOURCES }.flatMap { it.sources }
    }

    data class Job(
        val id: String,
        val topic: String,
        val state: State,
        val stage: String,
        val sources: Int,
        val blocks: Int,
        val report: Report?,
        val error: String,
        /** When the hub says it started (ms), or 0 if it didn't say. */
        val startedAt: Long = 0,
        /** The report's title once planning has named it. */
        val title: String = "",
        /** For a follow-up: what Jon asked, and the job whose report it updates. */
        val followUp: String = "",
        val base: String = "",
        val summary: String = "",
    ) {
        /** What the board calls it: the follow-up while one runs, else the title or topic. */
        val shown: String get() = followUp.ifBlank { title.ifBlank { topic } }
    }

    /** The stages the board shows, in order. Unknown stage names still show, just without a step lit. */
    val STAGES = listOf("Planning", "Searching", "Reading", "Building the report", "Done")

    /** Which of [STAGES] the hub's [stage] word means, or -1. */
    fun stageIndex(stage: String, state: State = State.WORKING): Int {
        if (state == State.DONE) return 4
        val s = stage.lowercase()
        return when {
            s.isBlank() -> 0
            "plan" in s || "queue" in s || "start" in s -> 0
            "search" in s || "look" in s -> 1
            "read" in s -> 2
            "build" in s || "writ" in s || "draft" in s || "report" in s -> 3
            "done" in s || "finish" in s || "complete" in s -> 4
            else -> -1
        }
    }

    fun parseState(s: String): State = when (s.trim().lowercase()) {
        "done", "complete", "completed", "finished", "ready", "success", "succeeded" -> State.DONE
        "failed", "failure", "error", "errored" -> State.FAILED
        "cancelled", "canceled", "stopped" -> State.CANCELLED
        else -> State.WORKING
    }

    /** A job from the hub's JSON. Lenient about field names and shapes; null only if there's no id at all. */
    fun parseJob(o: JSONObject, fallbackId: String = "", fallbackTopic: String = ""): Job? {
        val id = o.optString("job_id").ifBlank { o.optString("id") }.ifBlank { fallbackId }
        if (id.isBlank()) return null
        val state = parseState(o.optString("state").ifBlank { o.optString("status") })
        fun count(k: String): Int = when (val v = o.opt(k)) {
            is Number -> v.toInt()
            is JSONArray -> v.length()
            is String -> v.toIntOrNull() ?: 0
            else -> 0
        }
        val report = when (val r = o.opt("report")) {
            is JSONObject -> parseReport(r)
            is String -> if (r.isBlank()) null else parseReport(r)
            else -> null
        }
        val started = when (val v = o.opt("started").takeIf { it != null && it != JSONObject.NULL } ?: o.opt("created")) {
            is Number -> v.toDouble().let { if (it < 1e11) (it * 1000).toLong() else it.toLong() }
            else -> 0L
        }
        return Job(
            id = id,
            topic = o.optString("topic").ifBlank { fallbackTopic },
            state = if (state == State.WORKING && report != null && o.optString("state").ifBlank { o.optString("status") }.isBlank()) State.DONE else state,
            stage = o.optString("stage").ifBlank { if (state == State.DONE) "Done" else "" },
            sources = count("sources"),
            blocks = count("blocks"),
            report = report,
            error = str(o, "error"),
            startedAt = started,
            title = plain(str(o, "title")),
            followUp = str(o, "follow_up"),
            base = str(o, "base"),
            summary = plain(str(o, "summary")),
        )
    }

    /** A string field, with JSON null and "null" read as empty. */
    private fun str(o: JSONObject, k: String): String = if (o.isNull(k)) "" else o.optString(k).takeIf { it != "null" }.orEmpty().trim()

    /** A list of jobs: a bare array, or {"jobs": [...]} / {"items": [...]}. */
    fun parseJobs(body: String): List<Job> = try {
        val arr = body.trim().let { if (it.startsWith("[")) JSONArray(it) else JSONObject(it).let { o -> o.optJSONArray("jobs") ?: o.optJSONArray("items") ?: JSONArray() } }
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> parseJob(o) } }
    } catch (_: Exception) { emptyList() }

    /**
     * The report from a FaceSpec-shaped spec (title, summary, blocks of type/title/args). A spec that can't be read
     * degrades to one text card holding whatever words there are, never to nothing.
     */
    fun parseReport(r: Any): Report {
        val o: JSONObject = when (r) {
            is JSONObject -> r
            is String -> try { JSONObject(r) } catch (_: Exception) {
                return Report("Report", plain(r).take(600), listOf(Block(Block.Kind.TEXT, text = plain(r))))
            }
            else -> return Report("Report", "", emptyList())
        }
        val title = plain(o.optString("title").ifBlank { o.optString("need") }.ifBlank { o.optString("topic") }).ifBlank { "Report" }
        var summary = plain(o.optString("summary"))
        val blocks = ArrayList<Block>()
        val sources = ArrayList<Source>()
        val arr = o.optJSONArray("blocks")
        if (arr != null) for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val block = parseBlock(b) ?: continue
            if (block.kind == Block.Kind.SOURCES) sources += block.sources else blocks += block
        }
        // Sources may also sit at the top of the spec.
        o.optJSONArray("sources")?.let { sources += parseSources(it) }
        if (summary.isBlank()) {
            // No summary: lead with the first text block's opening instead.
            blocks.firstOrNull { it.kind == Block.Kind.TEXT }?.let { summary = firstSentences(it.text, 2) }
        }
        if (blocks.isEmpty() && summary.isBlank()) {
            val words = plain(o.optString("text").ifBlank { o.optString("body") }.ifBlank { o.optString("content") })
            if (words.isNotBlank()) { summary = firstSentences(words, 2); blocks += Block(Block.Kind.TEXT, text = words) }
        }
        val unique = sources.distinctBy { it.url }
        if (unique.isNotEmpty()) blocks += Block(Block.Kind.SOURCES, "Sources", sources = unique)
        return Report(title, summary, blocks)
    }

    /** One hub block folded into what the desk can draw, or null to skip it. */
    fun parseBlock(raw: JSONObject): Block? {
        // Fields may sit in "args" (FaceBlock) or on the block itself; args win.
        val b = JSONObject(raw.toString())
        raw.optJSONObject("args")?.let { a -> a.keys().forEach { k -> b.put(k, a.get(k)) } }
        val type = b.optString("type").ifBlank { b.optString("kind") }.lowercase()
        val title = plain(raw.optString("title").ifBlank { b.optString("title") })
        val text = plain(b.optString("text").ifBlank { b.optString("markdown") }.ifBlank { b.optString("body") }.ifBlank { b.optString("content") })
        return when (type) {
            "sources", "source", "links", "citations", "references" ->
                parseSources(b.optJSONArray("items") ?: b.optJSONArray("sources") ?: b.optJSONArray("links") ?: JSONArray())
                    .takeIf { it.isNotEmpty() }?.let { Block(Block.Kind.SOURCES, title.ifBlank { "Sources" }, sources = it) }
            "chart", "bar", "bars", "bar_chart", "barchart", "line" -> {
                val bars = bars(b)
                if (bars.isEmpty()) (if (text.isBlank()) null else Block(Block.Kind.TEXT, title, text))
                else Block(Block.Kind.CHART, title, text, bars = bars, unit = b.optString("unit").trim(),
                    line = b.optString("kind").equals("line", true) || type == "line")
            }
            "image", "images", "picture", "photo" -> {
                val url = imageUrl(b)
                if (url == null) (if (text.isBlank()) null else Block(Block.Kind.TEXT, title, text))
                else Block(Block.Kind.IMAGE, title, plain(b.optString("caption")).ifBlank { text }, imageUrl = url)
            }
            "numbers", "figures", "stats" -> {
                val figs = figures(b.optJSONArray("items"))
                if (figs.isEmpty()) null else Block(Block.Kind.FIGURES, title.ifBlank { "By the numbers" }, figures = figs)
            }
            "list", "key_points", "keypoints", "points", "bullets", "checklist", "highlights", "pros_cons" -> {
                val items = listLines(b.optJSONArray("items") ?: b.optJSONArray("points") ?: b.optJSONArray("bullets"))
                if (items.isNotEmpty()) Block(Block.Kind.LIST, title.ifBlank { "Key points" }, items = items)
                else if (text.isNotBlank()) bulletsOrText(title.ifBlank { "Key points" }, text) else null
            }
            else -> if (text.isNotBlank()) bulletsOrText(title, text)
                else listLines(b.optJSONArray("items")).takeIf { it.isNotEmpty() }?.let { Block(Block.Kind.LIST, title, items = it) }
        }
    }

    private fun parseSources(arr: JSONArray): List<Source> = (0 until arr.length()).mapNotNull { i ->
        when (val v = arr.opt(i)) {
            is JSONObject -> {
                val url = v.optString("url").ifBlank { v.optString("link") }.ifBlank { v.optString("href") }.trim()
                if (!url.startsWith("http")) null
                else Source(plain(v.optString("title").ifBlank { v.optString("name") }.ifBlank { v.optString("label") }).ifBlank { hostOf(url) }, url)
            }
            is String -> v.trim().takeIf { it.startsWith("http") }?.let { Source(hostOf(it), it) }
            else -> null
        }
    }

    private fun bars(b: JSONObject): List<Pair<String, Double>> {
        val out = ArrayList<Pair<String, Double>>()
        val arr = b.optJSONArray("data") ?: b.optJSONArray("items") ?: b.optJSONArray("points") ?: b.optJSONArray("bars")
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = plain(o.optString("label").ifBlank { o.optString("name") }.ifBlank { o.optString("x") })
            val v = number(o.opt("value") ?: o.opt("y") ?: o.opt("v")) ?: continue
            if (label.isNotBlank()) out += label to v
        }
        if (out.isEmpty()) {
            val labels = b.optJSONArray("labels"); val values = b.optJSONArray("values")
            if (labels != null && values != null) for (i in 0 until minOf(labels.length(), values.length())) {
                val v = number(values.opt(i)) ?: continue
                out += plain(labels.optString(i)) to v
            }
        }
        return out.take(12)
    }

    private fun number(v: Any?): Double? = when (v) {
        is Number -> v.toDouble()
        is String -> v.replace(Regex("[^0-9.\\-]"), "").toDoubleOrNull()
        else -> null
    }?.takeIf { !it.isNaN() && !it.isInfinite() }

    private fun imageUrl(b: JSONObject): String? {
        listOf("url", "src", "image", "image_url").forEach { k -> b.optString(k).trim().takeIf { it.startsWith("http") }?.let { return it } }
        val arr = b.optJSONArray("images") ?: b.optJSONArray("urls") ?: return null
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            val u = (if (v is JSONObject) imageUrl(v) else v?.toString())?.trim()
            if (u != null && u.startsWith("http")) return u
        }
        return null
    }

    private fun listLines(arr: JSONArray?): List<String> = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
        when (val v = arr.opt(i)) {
            is JSONObject -> plain(v.optString("text").ifBlank { v.optString("title") }.ifBlank { v.optString("label") }.ifBlank { v.optString("point") })
            is String -> plain(v)
            null -> null
            else -> v.toString()
        }?.takeIf { it.isNotBlank() }
    }.take(10)

    private fun figures(arr: JSONArray?): List<Figure> = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val label = plain(o.optString("label"))
        val unit = plain(o.optString("unit"))
        val raw = plain(o.optString("value"))
        // "$" and "%" read better stuck to the number; words go after it.
        val value = when {
            unit.isBlank() -> raw
            raw.isBlank() -> ""
            unit == "$" || unit == "£" || unit == "€" -> unit + raw
            unit == "%" -> raw + unit
            else -> "$raw $unit"
        }
        if (label.isBlank() && value.isBlank()) null else Figure(label, value.ifBlank { "—" }, plain(o.optString("note")))
    }.take(12)

    /** The service writes key points as a text block of "- " lines; those read best as a list. */
    private fun bulletsOrText(title: String, text: String): Block {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return if (lines.size >= 2 && lines.all { it.startsWith("• ") })
            Block(Block.Kind.LIST, title.ifBlank { "Key points" }, items = lines.map { it.removePrefix("• ").trim() }.take(12))
        else Block(Block.Kind.TEXT, title, text)
    }

    private val CITE = Regex("""\s*\[(\d{1,3}(?:\s*[,–-]\s*\d{1,3})*)]""")

    /** Citation marks ("… [3]", "[1, 4]") out, for speech and the one-line gist. */
    fun stripCites(s: String): String = s.replace(CITE, "").replace(Regex(" +([.,;:!?])"), "$1").trim()

    /** Where each citation sits in [s]: its range and the numbers it cites, for drawing them small and lit. */
    fun cites(s: String): List<Pair<IntRange, String>> = CITE.findAll(s).map { m ->
        m.range to m.groupValues[1].replace(Regex("\\s+"), "")
    }.toList()

    fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/').removePrefix("www.").ifBlank { url }

    /** Markdown and stray symbols out, links reduced to their words; line breaks kept so lists still read. */
    fun plain(s: String): String = s
        .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "")
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
        .replace(Regex("""(?m)^\s*[-*+]\s+"""), "• ")
        .replace(Regex("""(?m)^#{1,6}\s*"""), "")
        .replace(Regex("""[*_`>]+"""), "")
        .replace(Regex("""[ \t]+"""), " ")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

    fun firstSentences(text: String, n: Int): String {
        val flat = text.replace(Regex("\\s*\\n+\\s*"), " ").trim()
        val parts = ArrayList<String>()
        var start = 0
        for (i in flat.indices) {
            val c = flat[i]
            if ((c == '.' || c == '!' || c == '?') && (i + 1 == flat.length || flat[i + 1].isWhitespace())) {
                parts += flat.substring(start, i + 1).trim(); start = i + 1
            }
        }
        if (start < flat.length) parts += flat.substring(start).trim()
        return parts.filter { it.isNotEmpty() }.take(n).joinToString(" ").ifBlank { flat }.take(400)
    }

    // ───────── What Jon said ─────────

    sealed class Ask {
        /** Start a job on [topic]. */
        data class Start(val topic: String) : Ask()
        /** "Is it done?" — answer from the job's state. [about] are words that may pick which job. */
        data class Status(val about: String) : Ask()
        /** "Show me the report." */
        data class Show(val about: String) : Ask()
        /** A follow-up that updates the report Jon was just looking at. */
        data class FollowUp(val text: String) : Ask()
        /** "Try again" after Nexus couldn't be reached. */
        object Retry : Ask()
        /** "Stop the research." [about] may pick which job. */
        data class Cancel(val about: String) : Ask()
    }

    private const val LEAD = """^(?:hey )?(?:atlas[, ]+)?(?:okay[, ]+|ok[, ]+)?(?:please )?(?:can you |could you |would you |will you |i need you to |i want you to |go )?(?:please )?"""
    private val START = Regex(LEAD +
        """(?:do (?:some |a little |a bit of |a )?(?:research|deep dive|digging) (?:on|into|about|for)|research|look into|dig into|find out about|compare|read up on)\s+(.+)$""",
        RegexOption.IGNORE_CASE)
    private val STATUS = Regex(
        """\b(?:is (?:it|that|(?:the|my) (?:[\w'-]+ ){0,5}?(?:research|report))(?: on .+?| about .+?)? (?:done|ready|finished|back)|how(?:'s| is) (?:the |my )?(?:research|report)(?: going| coming)?|research status|status of (?:the |my )?(?:research|report)|are you (?:done|finished) (?:with )?(?:the |my )?(?:research|report)|(?:any )?(?:news|word) on (?:the |my )?(?:research|report))\b""",
        RegexOption.IGNORE_CASE)
    private val SHOW = Regex(
        """\b(?:show|open|bring up|pull up|put up|give)(?: me)? (?:the |my |that )?(?:research|report|findings)\b|\bwhat did (?:you|the research) find\b""",
        RegexOption.IGNORE_CASE)
    private val UPDATE = Regex(
        """^(?:atlas[, ]+)?(?:please )?(?:update the report(?: with| on| to include| about)?|add (?:.+) to the report|follow up on the (?:research|report)(?: with)?|dig deeper(?: into| on)?|and also)\s*(.*)$""",
        RegexOption.IGNORE_CASE)
    private val CANCEL = Regex("""^(?:atlas[, ]+)?(?:please )?(?:stop|cancel|kill|abort|drop|forget)(?: the| my| that| this)?(?: [\w'-]+){0,4}? (?:research|report|job|digging)\b.*$""", RegexOption.IGNORE_CASE)
    private val RETRY = Regex("""^(?:atlas[, ]+)?(?:try (?:it |that )?again|retry|try again now|go ahead and try again)[.!]?$""", RegexOption.IGNORE_CASE)

    /** Words that make a follow-up sound like a follow-up (rather than a whole new question). */
    private val FOLLOWISH = Regex("""^(?:and |so |ok |okay |but )?(?:what about|how about|which (?:one|is)|what if|and the|is there|are there|any|tell me more|more about|compare|why|which|what's the|whats the|how much|how many|does|do they|can it|is it)\b""",
        RegexOption.IGNORE_CASE)

    /**
     * Is [text] about research? [reportOpen] is true while Jon is looking at (or just put away) a report, so a
     * question then updates that report. [canRetry] is true when a topic is waiting because Nexus was down.
     */
    fun classify(text: String, reportOpen: Boolean, canRetry: Boolean): Ask? {
        val t = text.trim().trimEnd('.', '!', '?').replace(Regex("\\s+"), " ")
        if (t.isBlank()) return null
        if (canRetry && RETRY.matches(t)) return Ask.Retry
        if (CANCEL.matches(t)) return Ask.Cancel(aboutWords(t))
        STATUS.find(t)?.let { return Ask.Status(aboutWords(t)) }
        SHOW.find(t)?.let { return Ask.Show(aboutWords(t)) }
        UPDATE.find(t)?.let { m ->
            if (reportOpen) return Ask.FollowUp(t)
            // Outside a report, "dig deeper into X" is just research on X.
            val rest = m.groupValues[1].trim()
            if (rest.length >= 3 && t.lowercase().startsWith("dig deeper")) return Ask.Start(cleanTopic(rest))
        }
        START.find(t)?.let { m ->
            val topic = cleanTopic(m.groupValues[1])
            if (topic.length >= 3 && topic.lowercase() !in VAGUE) return Ask.Start(topic)
        }
        if (reportOpen && FOLLOWISH.containsMatchIn(t) && !LOCALISH.containsMatchIn(t)) return Ask.FollowUp(t)
        return null
    }

    /** Things the desk answers itself even while a report is open. */
    private val LOCALISH = Regex("""\b(?:weather|temperature|cold out|hot out|what time|the time|remind|reminders?|hologram|joke|trick|nap|wink|dance|status)\b""", RegexOption.IGNORE_CASE)

    private val VAGUE = setOf("it", "that", "this", "them", "something", "stuff", "things", "for me", "this for me", "that for me")

    private fun cleanTopic(s: String) = s.trim().trimEnd('.', '!', '?', ',')
        .replace(Regex("""\s+(?:for me|please|for me please)$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private val STOP = setOf("the", "a", "an", "is", "it", "my", "on", "about", "research", "report", "done", "ready", "show", "me",
        "open", "that", "how", "what", "did", "you", "find", "going", "status", "of", "are", "with", "finished", "back", "atlas", "any",
        "news", "word", "bring", "up", "pull", "put", "give", "findings", "s", "coming", "stop", "cancel", "kill", "abort",
        "drop", "forget", "job", "this", "please", "digging")

    /** The words in a status/show ask that might name a topic ("is the keyboard research done" → "keyboard"). */
    fun aboutWords(t: String): String =
        t.lowercase().replace(Regex("[^a-z0-9 ]"), " ").split(" ").filter { it.length > 1 && it !in STOP }.joinToString(" ")

    /** The job [about] names best, else the newest one. [jobs] newest first. */
    fun pick(jobs: List<Job>, about: String): Job? {
        if (jobs.isEmpty()) return null
        val words = about.split(" ").filter { it.length > 2 }
        if (words.isEmpty()) return jobs.first()
        val scored = jobs.map { j -> j to words.count { w -> j.topic.lowercase().contains(w) || (j.report?.title?.lowercase()?.contains(w) == true) } }
        val best = scored.maxByOrNull { it.second } ?: return jobs.first()
        return if (best.second > 0) best.first else jobs.first()
    }

    // ───────── What Atlas says ─────────

    /** The one spoken line when a job lands. */
    fun doneLine(j: Job): String {
        val r = j.report
        val about = shortTopic(j.topic.ifBlank { r?.title?.ifBlank { null } ?: j.title.ifBlank { "that" } })
        val gist = r?.summary?.let { firstSentences(stripCites(it), 1) }.orEmpty()
        return if (gist.isBlank()) "Your report on $about is ready." else "Your report on $about is ready. The short version: $gist"
    }

    fun failedLine(j: Job): String {
        val why = j.error.trim().trimEnd('.').takeIf { it.isNotBlank() && it.length < 120 }
        val about = shortTopic(j.topic.ifBlank { "that" })
        return if (j.state == State.CANCELLED) "The research on $about was stopped."
        else if (why != null) "The research on $about didn't finish: $why." else "The research on $about didn't finish."
    }

    const val UNREACHABLE = "I can't reach Nexus right now, so I've kept the topic. Say “try again” when it's back."
    const val NO_SERVICE = "Nexus doesn't have the research service yet, so I've kept the topic. Say “try again” once it's set up."

    /** Plain words for where a job stands, for "is it done?". */
    fun statusLine(j: Job, now: Long): String {
        val about = shortTopic(j.topic.ifBlank { j.report?.title ?: "your topic" })
        return when (j.state) {
            State.DONE -> "Yes, the report on $about is ready."
            State.FAILED, State.CANCELLED -> failedLine(j)
            State.WORKING -> {
                val stage = j.stage.ifBlank { "working" }.lowercase()
                val counts = listOfNotNull(
                    if (j.sources > 0) "${j.sources} source${if (j.sources == 1) "" else "s"} read" else null,
                    if (j.blocks > 0) "${j.blocks} block${if (j.blocks == 1) "" else "s"} built" else null,
                ).joinToString(", ")
                val mins = if (j.startedAt > 0) ((now - j.startedAt) / 60_000).toInt() else -1
                "Not yet. On $about it's $stage" + (if (counts.isBlank()) "" else ", $counts") +
                    (if (mins >= 1) ", $mins minute${if (mins == 1) "" else "s"} in." else ".")
            }
        }
    }

    fun shortTopic(t: String): String {
        val s = t.trim().trimEnd('.', '!', '?')
        if (s.length <= 60) return s
        val cut = s.take(60)
        return cut.substring(0, cut.lastIndexOf(' ').takeIf { it > 20 } ?: 60) + "…"
    }

    fun elapsed(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    // ───────── Jobs DeskGhost is keeping an eye on (kept across restarts) ─────────

    /** A job this desk started or looked at, newest first. [told] once its finish has been announced. */
    data class Tracked(val id: String, val topic: String, val at: Long, val told: Boolean = false, val updateOf: String = "")

    fun loadTracked(json: String): MutableList<Tracked> = try {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o ->
                val id = o.optString("id"); if (id.isBlank()) null
                else Tracked(id, o.optString("topic"), o.optLong("at"), o.optBoolean("told"), o.optString("update_of"))
            }
        }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    fun saveTracked(list: List<Tracked>): String = JSONArray().apply {
        list.take(12).forEach { put(JSONObject().put("id", it.id).put("topic", it.topic).put("at", it.at).put("told", it.told).put("update_of", it.updateOf)) }
    }.toString()

    // ───────── The line to Nexus ─────────

    /** What a refusal from the service means, in plain words. */
    fun refusedLine(code: Int, why: String): String = when {
        code == 403 -> "Nexus didn't recognise this phone as one of your devices, so it won't take research from it."
        code == 409 -> "That report is still being written. Ask again once it's done."
        code == 404 -> "That report isn't on Nexus any more, so I can't update it. Say “research” and the topic to start fresh."
        why.isNotBlank() && why.length < 120 -> "Nexus turned that down: " + why.trim().let { if (it.endsWith("?") || it.endsWith("!")) it else it.trimEnd('.') + "." }
        else -> "Nexus turned the research down ($code)."
    }

    /** Blocking calls to the research service on Nexus. All of them fail soft. */
    object Client {
        sealed class Posted {
            data class Ok(val id: String, val job: Job?) : Posted()
            /** Nexus or the tailnet can't be reached. */
            object Unreachable : Posted()
            /** Nexus answered, but the research service isn't there. */
            object NoService : Posted()
            data class Refused(val code: Int, val why: String) : Posted()
        }

        /** A new job on [topic], or, with [base], a follow-up that updates that job's report. */
        fun start(topic: String, followUp: String? = null, base: String? = null): Posted {
            val body = JSONObject()
            if (!base.isNullOrBlank() && !followUp.isNullOrBlank()) body.put("follow_up", followUp).put("base", base)
            if (topic.isNotBlank()) body.put("topic", topic)
            val r = Net.postJson("$LIFEOS_SERVICE/research", body.toString(), timeoutMs = 15_000, connectMs = 4000)
            val why = detail(r.body)
            return when {
                r.code < 0 -> Posted.Unreachable
                // A missing route answers FastAPI's own "Not Found"; a missing report says so in words.
                (r.code == 404 && (why.isBlank() || why == "Not Found")) || r.code == 405 -> Posted.NoService
                r.code !in 200..299 -> Posted.Refused(r.code, why)
                else -> try {
                    val o = JSONObject(r.body)
                    val job = parseJob(o, fallbackTopic = topic)
                    if (job == null) Posted.Refused(r.code, "no job id") else Posted.Ok(job.id, job)
                } catch (_: Exception) { Posted.Refused(r.code, "an answer I couldn't read") }
            }
        }

        /** The job's current state; null if it couldn't be read. [gone] is set when Nexus says there is no such job. */
        fun get(id: String, topic: String = ""): Pair<Job?, Boolean> {
            val r = Net.get("$LIFEOS_SERVICE/research/$id", timeoutMs = 10_000, connectMs = 4000)
            if (r.code == 404 && detail(r.body) != "Not Found") return null to true
            if (r.code !in 200..299) return null to false
            return try { parseJob(JSONObject(r.body), id, topic) to false } catch (_: Exception) { null to false }
        }

        /** Recent jobs from every surface (Life OS too), newest first, without their reports. */
        fun recent(): List<Job> {
            val r = Net.get("$LIFEOS_SERVICE/research?limit=12", timeoutMs = 8000, connectMs = 3000)
            return if (r.code in 200..299) parseJobs(r.body) else emptyList()
        }

        /** Stops a running job. True if Nexus took it. */
        fun cancel(id: String): Boolean =
            Net.postJson("$LIFEOS_SERVICE/research/$id/cancel", "{}", timeoutMs = 8000, connectMs = 3000).code in 200..299

        private fun detail(body: String): String = try {
            JSONObject(body).let { o -> if (o.isNull("detail")) o.optString("error") else o.optString("detail") }
        } catch (_: Exception) { "" }.take(160)
    }
}
