package com.jondude.deskghost

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.IsoFields

/** What happened at the desk today, for the 4:58 diary and the handoff note to the rest of Atlas. */
data class DayLog(
    val date: String = "",
    val drawings: List<String> = emptyList(),
    val jokes: Int = 0,
    val laughs: Int = 0,
    val laughedAt: String = "",
    val answer: String = "",
    val hereMs: Long = 0,
    val longestSitMs: Long = 0,
) {
    fun json(): String = JSONObject().put("date", date).put("drawings", JSONArray(drawings)).put("jokes", jokes)
        .put("laughs", laughs).put("laughedAt", laughedAt).put("answer", answer).put("hereMs", hereMs).put("longestSitMs", longestSitMs).toString()

    companion object {
        fun parse(s: String): DayLog = try {
            val o = JSONObject(s)
            val d = o.optJSONArray("drawings") ?: JSONArray()
            DayLog(o.optString("date"), List(d.length()) { d.getString(it) }, o.optInt("jokes"), o.optInt("laughs"),
                o.optString("laughedAt"), o.optString("answer"), o.optLong("hereMs"), o.optLong("longestSitMs"))
        } catch (_: Exception) { DayLog() }
    }
}

object Diary {
    private fun hours(ms: Long): String {
        val h = ms / 3_600_000.0
        return when {
            h < 0.75 -> "${(ms / 60_000).coerceAtLeast(1)} minutes"
            h < 1.25 -> "an hour"
            else -> "${Math.round(h)} hours"
        }
    }

    private fun list(items: List<String>): String = when (items.size) {
        0 -> ""; 1 -> items[0]; 2 -> "${items[0]} and ${items[1]}"
        else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
    }

    /** "Today I drew a fox, told you 2 jokes (you laughed at one), and you sat 3 hours straight." */
    fun text(d: DayLog, dow: DayOfWeek): String {
        val bits = mutableListOf<String>()
        if (d.drawings.isNotEmpty()) bits += "drew ${list(d.drawings.take(3))}"
        if (d.jokes > 0) bits += "told you ${if (d.jokes == 1) "a joke" else "${d.jokes} jokes"}" +
            when { d.laughs == 0 -> ""; d.laughs >= d.jokes && d.jokes > 1 -> " (you laughed at all of them)"; d.laughs == 1 -> " (you laughed at one)"; else -> " (you laughed at ${d.laughs})" }
        if (d.longestSitMs >= 45 * 60_000) bits += "watched you sit ${hours(d.longestSitMs)} straight"
        val day = if (bits.isEmpty()) "Quiet one today." else "Today I ${list(bits)}."
        val bye = if (dow == DayOfWeek.FRIDAY) "Have a good weekend." else "Same time tomorrow."
        return "$day $bye"
    }

    /** A note for ATLAS to pick up on the way home. Only what happened at the desk; nothing from work systems. */
    fun handoff(d: DayLog): String {
        val parts = mutableListOf<String>()
        if (d.hereMs > 0) parts += "Jon was at his desk about ${hours(d.hereMs)} today" +
            (if (d.longestSitMs >= 60 * 60_000) ", longest stretch ${hours(d.longestSitMs)} without a break" else "") + "."
        if (d.laughedAt.isNotBlank()) parts += "He laughed at this one: \"${d.laughedAt}\""
        if (d.answer.isNotBlank()) parts += "When the desk checked in: ${d.answer}"
        if (d.drawings.isNotEmpty()) parts += "The desk drew him ${list(d.drawings)}."
        return parts.joinToString(" ")
    }
}

/** The topic it's curious about this week, and what it's shared so far. */
data class Curiosity(val week: String = "", val topic: String = "", val day: Int = 0, val lastDate: String = "", val shared: List<String> = emptyList()) {
    fun json(): String = JSONObject().put("week", week).put("topic", topic).put("day", day).put("lastDate", lastDate).put("shared", JSONArray(shared)).toString()

    /** The day number for a share on [date]: a new date moves it on; a new week starts over. */
    fun dayFor(date: LocalDate): Int = when {
        week != weekOf(date) -> 1
        lastDate == date.toString() -> day.coerceAtLeast(1)
        else -> day + 1
    }

    companion object {
        fun weekOf(d: LocalDate) = "${d.get(IsoFields.WEEK_BASED_YEAR)}-W${d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}"
        fun parse(s: String): Curiosity = try {
            val o = JSONObject(s); val a = o.optJSONArray("shared") ?: JSONArray()
            Curiosity(o.optString("week"), o.optString("topic"), o.optInt("day"), o.optString("lastDate"), List(a.length()) { a.getString(it) })
        } catch (_: Exception) { Curiosity() }
    }
}

/** How it dresses for the day. */
data class Look(val eyeColor: Int? = null, val hat: Boolean = false, val snow: Boolean = false, val name: String = "")

object Seasons {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    fun look(d: LocalDate, snowingOutside: Boolean): Look {
        val m = d.monthValue; val day = d.dayOfMonth
        val base = when {
            m == 12 && day in 24..25 -> Look(hat = true, snow = true, name = "Christmas")
            m == 1 && day == 1 -> Look(rgb(255, 214, 110), name = "New Year's")
            m == 2 && day == 14 -> Look(rgb(255, 130, 190), name = "Valentine's")
            m == 3 && day == 17 -> Look(rgb(110, 240, 140), name = "St. Patrick's")
            m == 10 && day in 29..31 -> Look(rgb(255, 150, 40), name = "Halloween")
            m == 7 && day == 4 -> Look(rgb(255, 110, 110), name = "Fourth of July")
            m == 12 -> Look(snow = true, name = "December")
            else -> Look()
        }
        return if (snowingOutside && !base.snow) base.copy(snow = true) else base
    }
}

/** Little doodles for dreams when it hasn't drawn anything of its own yet (0–100 canvas). */
object Doodles {
    private fun s(vararg p: Int) = FloatArray(p.size) { p[it].toFloat() }
    val BUILT_IN: List<Pair<String, List<FloatArray>>> = listOf(
        "a star" to listOf(s(50, 10, 61, 38, 92, 38, 67, 57, 77, 88, 50, 69, 23, 88, 33, 57, 8, 38, 39, 38, 50, 10)),
        "a fish" to listOf(s(20, 50, 40, 32, 65, 35, 80, 50, 65, 65, 40, 68, 20, 50), s(80, 50, 95, 35, 95, 65, 80, 50), s(32, 46, 34, 48)),
        "the moon" to listOf(s(60, 15, 40, 20, 28, 40, 30, 62, 45, 80, 68, 85, 52, 72, 45, 52, 48, 32, 60, 15)),
        "a cloud" to listOf(s(20, 65, 15, 52, 25, 42, 38, 42, 45, 30, 60, 28, 70, 40, 82, 42, 88, 55, 80, 65, 20, 65)),
        "a sailboat" to listOf(s(20, 70, 80, 70, 70, 82, 30, 82, 20, 70), s(50, 70, 50, 15), s(50, 20, 75, 62, 50, 62), s(50, 25, 30, 62, 50, 62)),
    )
}

object Sketches {
    fun load(json: String): MutableList<Pair<String, List<FloatArray>>> = try {
        val a = JSONArray(json)
        MutableList(a.length()) { i ->
            val o = a.getJSONObject(i)
            o.getString("title") to (Moments.strokes(o.getJSONArray("strokes")) ?: emptyList())
        }.filter { it.second.isNotEmpty() }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    fun save(list: List<Pair<String, List<FloatArray>>>): String = JSONArray().apply {
        list.takeLast(10).forEach { (t, st) ->
            put(JSONObject().put("title", t).put("strokes", JSONArray().apply {
                st.forEach { f -> put(JSONArray().apply { for (i in 0 until f.size / 2) put(JSONArray().put(f[2 * i].toDouble()).put(f[2 * i + 1].toDouble())) }) }
            }))
        }
    }.toString()

    /** "I drew you a fox" → "a fox". */
    fun subject(title: String) = title.replace(Regex("^(i )?(drew|made|sketched)( you)?\\s*", RegexOption.IGNORE_CASE), "").trim().trimEnd('.', '!').ifBlank { "something" }
}
