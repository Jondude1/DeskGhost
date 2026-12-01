package com.jondude.deskghost.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.jondude.deskghost.BuildConfig
import com.jondude.deskghost.REPO
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks this repo's latest GitHub release and installs it. The tag's trailing number is the CI run number,
 * which is also the build's versionCode, so a bigger number means newer.
 */
object Updater {
    data class Release(val tag: String, val code: Int, val apkUrl: String, val name: String)

    /** Off the main thread. Null when up to date or unreachable. */
    fun check(): Release? = try {
        val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 8000; c.readTimeout = 10000
        val body = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        parse(body)?.takeIf { it.code > BuildConfig.VERSION_CODE }
    } catch (_: Exception) { null }

    fun parse(body: String): Release? {
        val o = JSONObject(body)
        val tag = o.optString("tag_name")
        val code = Regex("(\\d+)$").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) return Release(tag, code, a.getString("browser_download_url"), a.optString("name"))
        }
        return null
    }

    /** Off the main thread. Downloads the APK, following GitHub's redirect to its CDN by hand. */
    fun download(ctx: Context, r: Release, progress: (Int) -> Unit): File? {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, r.name)
        var url = r.apkUrl
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000; c.readTimeout = 30000
            val code = c.responseCode
            if (code in 300..399) { url = c.getHeaderField("Location") ?: return null; c.disconnect(); return@repeat }
            if (code != 200) { c.disconnect(); return null }
            val total = c.contentLengthLong
            c.inputStream.use { inp ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                    while (inp.read(buf).also { n = it } > 0) {
                        o.write(buf, 0, n); done += n
                        if (total > 0) progress((done * 100 / total).toInt())
                    }
                }
            }
            c.disconnect()
            return out
        }
        return null
    }

    /** True when Android will let this app install; otherwise opens the setting and returns false. */
    fun canInstall(ctx: Context): Boolean {
        if (ctx.packageManager.canRequestPackageInstalls()) return true
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return false
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
