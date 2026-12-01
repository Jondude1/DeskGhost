package com.jondude.deskghost

import android.content.Context
import android.content.SharedPreferences

// Jon's machines on his tailnet, built in so nothing has to be typed.
/** Athena, the Windows desktop that runs the fast Claude nodes and Hermes. */
const val ATHENA = "100.67.98.121"
/** Hermes, through the passthrough on Athena that adds the key server-side (the same route ClearDash uses). */
const val HERMES = "http://100.67.98.121:8643/hermes/v1"

/** Where DeskGhost sits (Edinboro, PA), for the weather. */
const val HOME_LAT = 41.874
const val HOME_LON = -80.131

const val REPO = "Jondude1/DeskGhost"

object Prefs {
    lateinit var sp: SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("deskghost", Context.MODE_PRIVATE) }

    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(v) { sp.edit().putLong("last_update_check", v).apply() }

    /** How the screen is mirrored for the Pepper's ghost box: 0 top-bottom (default), 1 left-right, 2 both, 3 none. */
    var mirror: Int
        get() = sp.getInt("mirror", 0)
        set(v) { sp.edit().putInt("mirror", v).apply() }

    var lastMorningCard: String
        get() = sp.getString("last_morning", "") ?: ""
        set(v) { sp.edit().putString("last_morning", v).apply() }
}
