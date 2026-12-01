package com.jondude.deskghost

import java.net.HttpURLConnection
import java.net.URL

object Net {
    /** Downloads a picture (following redirects) and scales it to at most [max] px on its long side. */
    fun bitmap(url: String, max: Int = 1400): android.graphics.Bitmap? = try {
        var u = url; var bytes: ByteArray? = null
        for (i in 0 until 5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 5000; c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "DeskGhost")
            val code = c.responseCode
            if (code in 300..399) { u = c.getHeaderField("Location") ?: break; c.disconnect(); continue }
            if (code == 200) bytes = c.inputStream.use { it.readBytes() }
            c.disconnect(); break
        }
        bytes?.let { b ->
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= max) sample *= 2
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (_: Exception) { null }

    data class Res(val code: Int, val body: String)

    fun get(url: String, timeoutMs: Int = 8000, connectMs: Int = 3000, headers: Map<String, String> = emptyMap()): Res =
        call("GET", url, null, timeoutMs, connectMs, headers)

    fun postJson(url: String, json: String, timeoutMs: Int = 60_000, connectMs: Int = 3000, headers: Map<String, String> = emptyMap()): Res =
        call("POST", url, json, timeoutMs, connectMs, mapOf("Content-Type" to "application/json") + headers)

    private fun call(method: String, url: String, body: String?, timeoutMs: Int, connectMs: Int, headers: Map<String, String>): Res {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = method
            c.connectTimeout = connectMs
            c.readTimeout = timeoutMs
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..399) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            Res(code, text)
        } catch (e: Exception) {
            Res(-1, e.message ?: "network error")
        } finally {
            c.disconnect()
        }
    }
}
