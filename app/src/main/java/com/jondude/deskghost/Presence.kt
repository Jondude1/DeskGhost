package com.jondude.deskghost

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.util.UUID

/**
 * Is Jon at his desk? Decided from his Pixel's "desk beacon" (sent by the ATLAS app).
 * Pure logic, so it can be tested: feed it sightings and ticks, read [state].
 */
class PresenceTracker {
    enum class State { UNKNOWN, HERE, AWAY }
    enum class Change { NONE, ARRIVED, LEFT }

    var state = State.UNKNOWN; private set
    /** Smoothed signal strength in dBm, or null before the first sighting. */
    var rssi: Float? = null; private set
    var lastSeen = 0L; private set
    var leftAt = 0L; private set
    /** When he sat down, if he's here. */
    var since = 0L; private set
    private var strongRun = 0

    /** A beacon sighting. Returns ARRIVED when Jon has just sat down. */
    fun seen(rawRssi: Int, now: Long): Change {
        val s = rssi?.let { it + (rawRssi - it) * 0.3f } ?: rawRssi.toFloat()
        rssi = s
        lastSeen = now
        strongRun = if (s >= ARRIVE_DBM) strongRun + 1 else 0
        if (state != State.HERE && strongRun >= 2) {
            state = State.HERE; since = now
            return Change.ARRIVED
        }
        if (state == State.UNKNOWN && s < ARRIVE_DBM) state = State.AWAY
        if (state == State.HERE && s < LEAVE_DBM) return leave(now)
        return Change.NONE
    }

    /** Call regularly. Returns LEFT once the beacon has gone quiet long enough. */
    fun tick(now: Long): Change {
        if (state == State.HERE && now - lastSeen > GONE_MS) return leave(now)
        return Change.NONE
    }

    /** How long Jon has been away, or 0 if here or unknown. */
    fun awayFor(now: Long) = if (state == State.AWAY && leftAt > 0) now - leftAt else 0L

    private fun leave(now: Long): Change {
        state = State.AWAY; leftAt = now; strongRun = 0; rssi = null
        return Change.LEFT
    }

    companion object {
        /** Phone on the desk next to the Moto is usually -50…-75 dBm; across the room is weaker. */
        const val ARRIVE_DBM = -82f
        const val LEAVE_DBM = -94f
        const val GONE_MS = 90_000L
    }
}

/** Listens for the desk beacon over Bluetooth LE. */
class BeaconScanner(private val ctx: Context, private val onSighting: (Int) -> Unit) {
    private var cb: ScanCallback? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (cb != null) return true
        val scanner = ctx.getSystemService(BluetoothManager::class.java)?.adapter
            ?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return false
        val c = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) = onSighting(r.rssi)
            override fun onBatchScanResults(rs: MutableList<ScanResult>) = rs.forEach { onSighting(it.rssi) }
            override fun onScanFailed(errorCode: Int) { cb = null }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(DESK_BEACON)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        return try { scanner.startScan(listOf(filter), settings, c); cb = c; true } catch (_: Exception) { false }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        val c = cb ?: return
        cb = null
        try { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(c) } catch (_: Exception) {}
    }

    companion object {
        /** Same UUID as com.jondude.anzu.DeskBeacon in ATLAS. */
        val DESK_BEACON: UUID = UUID.fromString("d35c9405-7a1e-4b0b-a7f1-0a71a5de5c01")
    }
}
