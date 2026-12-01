package com.jondude.deskghost

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One system on the status hologram. */
data class Sys(val name: String, val detail: String, val state: State) {
    enum class State { OK, WARN, DOWN }
}

/** "Atlas, status": checks Jon's own systems (never work), all at once, in a few seconds. */
object Status {
    private const val HA = "http://100.68.172.113:8123/"

    /** Blocking, ~6 s at most. */
    fun gather(ctx: Context, presence: String): List<Sys> {
        val pool = Executors.newFixedThreadPool(6)
        val hermes = pool.submit<Net.Res> { Net.get("$HERMES".removeSuffix("/hermes/v1") + "/health", 5000, 3000) }
        val hub = pool.submit<Net.Res> { Net.get("$OBELISK_HUB/atlas/status", 5000, 3000) }
        val athena = pool.submit<Net.Res> { Net.get("$OBELISK_HUB/atlas/athena/status", 6000, 3000) }
        val voice = pool.submit<Net.Res> { Net.get(KOKORO.removeSuffix("/v1") + "/health", 5000, 3000) }
        val home = pool.submit<Net.Res> { Net.get(HA, 5000, 3000) }
        val wx = pool.submit<WeatherNow?> { Weather.refresh() }
        fun <T> java.util.concurrent.Future<T>.or(d: T): T = try { get(7, TimeUnit.SECONDS) } catch (_: Exception) { d }
        val dead = Net.Res(-1, "")
        val h = hermes.or(dead); val o = hub.or(dead); val a = athena.or(dead); val v = voice.or(dead); val ha = home.or(dead)
        val w = wx.or(null)
        pool.shutdownNow()

        val out = mutableListOf<Sys>()
        out += athenaSys(a, hermesUp = h.code in 200..299)
        out += Sys("Hermes", if (h.code in 200..299) "online" else "not answering", if (h.code in 200..299) Sys.State.OK else Sys.State.DOWN)
        out += Sys("Obelisk", if (o.code in 200..299) "hub online" else "not answering", if (o.code in 200..299) Sys.State.OK else Sys.State.DOWN)
        out += Sys("Voice", if (v.code > 0) "Kokoro ready" else "offline", if (v.code > 0) Sys.State.OK else Sys.State.WARN)
        out += Sys("Home", if (ha.code > 0) "Home Assistant up" else "can't reach", if (ha.code > 0) Sys.State.OK else Sys.State.DOWN)
        out += Sys("Outside", w?.let { "${it.tempF}° ${it.words.lowercase()}" } ?: "no weather", if (w != null) Sys.State.OK else Sys.State.WARN)
        out += Sys("Desk", "${battery(ctx)}% · v${BuildConfig.VERSION_NAME}", if (battery(ctx) in 0..15) Sys.State.WARN else Sys.State.OK)
        out += Sys("You", presence, Sys.State.OK)
        return out
    }

    fun athenaSys(r: Net.Res, hermesUp: Boolean): Sys {
        if (r.code in 200..299) try {
            val arr = JSONObject(r.body).optJSONArray("containers")
            if (arr != null && arr.length() > 0) {
                val names = (0 until arr.length()).map { arr.getJSONObject(it) }
                val down = names.filter { val st = it.optString("status", it.optString("Status")); !st.startsWith("Up") || st.contains("unhealthy", true) }
                    .map { it.optString("name", it.optString("Names")) }
                val up = names.size - down.size
                return if (down.isEmpty()) Sys("Athena", "$up containers up", Sys.State.OK)
                else Sys("Athena", "$up up · ${down.size} down (${down.take(2).joinToString()})", Sys.State.WARN)
            }
        } catch (_: Exception) {}
        // No container list (hub busy, or it wants a token): Hermes answering means Athena itself is up.
        return if (hermesUp) Sys("Athena", "online", Sys.State.OK) else Sys("Athena", "not answering", Sys.State.DOWN)
    }

    fun battery(ctx: Context): Int {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (l < 0) -1 else l * 100 / s
    }

    fun headline(list: List<Sys>): String {
        val bad = list.count { it.state != Sys.State.OK }
        return if (bad == 0) "ALL SYSTEMS NOMINAL" else "$bad NEED${if (bad == 1) "S" else ""} ATTENTION"
    }

    /** What it says in your ears. */
    fun spoken(list: List<Sys>): String {
        val bad = list.filter { it.state != Sys.State.OK }
        val wx = list.firstOrNull { it.name == "Outside" }?.detail
        return if (bad.isEmpty()) "All systems nominal.${wx?.let { " It's $it outside." } ?: ""}"
        else bad.joinToString(" ") { "${it.name}: ${it.detail}." } + " Everything else is running."
    }
}
