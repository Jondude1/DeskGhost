package com.jondude.deskghost

import org.json.JSONObject

/**
 * DeskGhost's line into the hub on Obelisk, the same one ATLAS uses, so it's all one agent:
 *  - every desk exchange lands in the shared daily log (ATLAS can recall it later)
 *  - "Jon's at the desk" goes into presence and the hub's reports
 *  - a reminder that comes due while Jon's away is handed to ATLAS as urgent, so it reaches him wherever he is
 * Nothing from work is ever sent; everything fails quietly if Obelisk or Tailscale is down.
 */
object Hub {
    /** Last result, for the info card: "ok", "unreachable", or "needs token". */
    @Volatile var status = "not tried"; private set

    fun log(speaker: String, text: String) {
        if (text.isBlank()) return
        post("/atlas/log", JSONObject().put("speaker", speaker).put("text", text).put("device", "desk"))
    }

    fun atDesk() = post("/atlas/presence", JSONObject().put("device", "desk"))

    /** A hub report. [key] replaces DeskGhost's earlier report with the same key. True if the hub took it. */
    fun report(title: String, body: String, urgent: Boolean = false, key: String? = null): Boolean =
        post("/atlas/report", JSONObject().put("app", "DeskGhost").put("title", title).put("body", body)
            .put("priority", if (urgent) "urgent" else "normal").apply { if (key != null) put("key", key) })

    /** Blocking. */
    private fun post(path: String, o: JSONObject): Boolean {
        val r = Net.postJson(OBELISK_HUB + path, o.toString(), timeoutMs = 8000, connectMs = 3000)
        status = when {
            r.code in 200..299 -> "ok"
            r.code == 401 || r.code == 403 -> "needs token"
            r.code < 0 -> "unreachable"
            else -> "error ${r.code}"
        }
        return r.code in 200..299
    }
}
