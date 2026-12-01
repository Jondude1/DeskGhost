package com.jondude.deskghost

import java.net.HttpURLConnection
import java.net.URL

object Net {
    data class Res(val code: Int, val body: String)

    fun get(url: String, timeoutMs: Int = 8000, connectMs: Int = 3000, headers: Map<String, String> = emptyMap()): Res =
        call("GET", url, null, timeoutMs, connectMs, headers)

    fun postJson(url: String, json: String, timeoutMs: Int = 60_000, connectMs: Int = 3000): Res =
        call("POST", url, json, timeoutMs, connectMs, mapOf("Content-Type" to "application/json"))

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
