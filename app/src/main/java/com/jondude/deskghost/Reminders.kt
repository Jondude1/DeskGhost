package com.jondude.deskghost

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** "Atlas, remind me at 2 to call Andrew." A reminder nags (looks at you) until you say "done". */
data class Reminder(val at: Long, val what: String, val fired: Boolean = false, val firedAt: Long = 0L)

object Reminders {
    private val NUMS = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty five" to 45, "half an" to 30)

    /** What a "remind me…" sentence asks for, or null if it isn't one. A reminder with at=0 means "when?" */
    fun parse(raw: String, now: LocalDateTime): Reminder? {
        var t = raw
            .replace(Regex("\\b([apAP])\\.\\s?[mM]\\.?"), "$1m")
            .replace(Regex("[^A-Za-z0-9: ]"), " ").replace(Regex("\\s+"), " ").trim()
        val lead = Regex("^(please )?(remind me|set a reminder|reminder)( for| to| that| about)?\\b", RegexOption.IGNORE_CASE).find(t) ?: return null
        t = t.substring(lead.range.last + 1).trim()

        var whenAt: LocalDateTime? = null
        val rel = Regex("\\bin (half an|forty five|\\d+|a|an|one|two|three|four|five|ten|fifteen|twenty|thirty) (minutes?|mins?|hours?|hrs?)\\b", RegexOption.IGNORE_CASE).find(t)
        val abs = Regex("\\bat (noon|\\d{1,2})(?::(\\d{2})| (\\d{2})\\b)?(?: ?(am|pm))?\\b", RegexOption.IGNORE_CASE).find(t)
        val m = rel ?: abs
        if (rel != null) {
            val num = rel.groupValues[1].lowercase()
            val n = NUMS[num] ?: num.toInt()
            val unit = rel.groupValues[2].lowercase()
            whenAt = if (num == "half an") now.plusMinutes(30)
                else if (unit.startsWith("h")) now.plusHours(n.toLong()) else now.plusMinutes(n.toLong())
        } else if (abs != null) {
            var h: Int; val min: Int
            if (abs.groupValues[1].lowercase() == "noon") { h = 12; min = 0 } else {
                h = abs.groupValues[1].toInt()
                min = (abs.groupValues[2].ifBlank { abs.groupValues[3] }).ifBlank { "0" }.toInt()
            }
            when (abs.groupValues[4].lowercase()) {
                "pm" -> if (h < 12) h += 12
                "am" -> if (h == 12) h = 0
                // No am/pm: it's a work clock, so 1–7 means afternoon.
                else -> if (h in 1..7) h += 12
            }
            if (h in 0..23 && min in 0..59) {
                var at = now.withHour(h).withMinute(min).withSecond(0).withNano(0)
                if (!at.isAfter(now)) at = at.plusDays(1)
                whenAt = at
            }
        }
        val what = (if (m != null) t.removeRange(m.range) else t)
            .replace(Regex("\\s+"), " ").trim()
            .replace(Regex("^(to|that|about|for) ", RegexOption.IGNORE_CASE), "").trim()
            .ifBlank { "this" }
            .replaceFirstChar { it.uppercase() }
        val at = whenAt?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: 0L
        return Reminder(at, what)
    }

    fun clock(at: Long): String = java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("h:mm a"))

    fun load(json: String): MutableList<Reminder> = try {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { Reminder(it.getLong("at"), it.getString("what"), it.optBoolean("fired"), it.optLong("firedAt")) }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    fun save(list: List<Reminder>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("at", it.at).put("what", it.what).put("fired", it.fired).put("firedAt", it.firedAt)) }
    }.toString()
}
