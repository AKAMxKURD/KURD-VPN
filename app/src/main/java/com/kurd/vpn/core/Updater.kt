package com.kurd.vpn.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.kurd.vpn.BuildConfig
import com.kurd.vpn.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Update check against a configurable JSON URL:
 *   {"versionCode": 3, "versionName": "1.1.0", "apkUrl": "https://…/app.apk", "notes": "…"}
 * Default points at the latest GitHub release of the project repo (asset app-debug.apk
 * is not published there by default, so the check simply reports "no update" until
 * akma publishes a release or sets his own URL in settings).
 */
object Updater {
    data class Info(val versionCode: Int, val versionName: String, val apkUrl: String, val notes: String)

    fun updateUrl(): String = Prefs.str("update_url",
        "https://api.github.com/repos/AKAMxKURD/KURD-VPN/releases/latest")

    suspend fun check(): Result<Info?> = withContext(Dispatchers.IO) {
        try {
            val conn = URL(updateUrl()).openConnection() as HttpsURLConnection
            conn.connectTimeout = 12000; conn.readTimeout = 12000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "KURD-VPN")
            if (conn.responseCode == 404) {
                // No GitHub release published yet: honest "none",
                // never a fake update.
                conn.disconnect()
                return@withContext Result.failure(IllegalStateException(
                    "هنوز نسخه‌ای برای بروزرسانی منتشر نشده است."))
            }
            if (conn.responseCode != 200) {
                return@withContext Result.failure(IllegalStateException("HTTP ${conn.responseCode}"))
            }
            val body = conn.inputStream.bufferedReader().readText(); conn.disconnect()
            val json = JSONObject(body)
            val info = if (json.has("versionCode")) {
                Info(json.optInt("versionCode"), json.optString("versionName"),
                    json.optString("apkUrl"), json.optString("notes"))
            } else {
                // GitHub release shape: tag_name like v1.1.0 or 1.1.0, assets[].browser_download_url
                val tag = json.optString("tag_name").removePrefix("v")
                var apk = ""
                val assets = json.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) { apk = a.optString("browser_download_url"); break }
                }
                val code = tag.split(".").fold(0) { acc, part -> acc * 100 + (part.toIntOrNull() ?: 0) }
                Info(code, tag, apk, json.optString("body"))
            }
            if (info.apkUrl.isNotBlank() && info.versionName.isNotBlank() &&
                isNewer(info.versionName, BuildConfig.VERSION_NAME)) {
                Prefs.setStr("update_available", info.versionName)
                Prefs.setStr("update_apk_url", info.apkUrl)
                Result.success(info)
            } else {
                Prefs.setStr("update_available", "")
                Result.success(null)
            }
        } catch (e: CancellationException) { throw e
        } catch (t: Throwable) { Result.failure(
            IllegalStateException("بررسی به‌روزرسانی خطا داد: ${t.message}")) }
    }

    private fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.removePrefix("v").split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun notifyUpdate(ctx: Context, info: Info) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("updates", "به‌روزرسانی", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 7, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(ctx, "updates")
            .setContentTitle("نسخهٔ جدید KURD VPN: ${info.versionName}")
            .setContentText("برای دانلود و نصب بزن")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(open).setAutoCancel(true).build()
        nm.notify(7001, n)
    }

    /** Download the APK (user-initiated) and hand it to the system installer. */
    suspend fun downloadAndInstall(ctx: Context, apkUrl: String, onProgress: (Int) -> Unit): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val dir = File(ctx.getExternalFilesDir(null), "updates").apply { mkdirs() }
                val out = File(dir, "kurd-vpn-update.apk")
                val conn = URL(apkUrl).openConnection() as HttpsURLConnection
                conn.connectTimeout = 20000; conn.readTimeout = 60000
                conn.setRequestProperty("User-Agent", "KURD-VPN")
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    return@withContext Result.failure(IllegalStateException("HTTP ${conn.responseCode}"))
                }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            output.write(buf, 0, n); done += n
                            if (total > 0) onProgress((done * 100 / total).toInt())
                        }
                    }
                }
                conn.disconnect()
                if (!ctx.packageManager.canRequestPackageInstalls()) {
                    // No install permission yet: open the system page
                    // for this app instead of crashing / silently
                    // failing; user grants once and taps update again.
                    val settings = Intent(
                        android.provider.Settings
                            .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:" + ctx.packageName),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(settings)
                    return@withContext Result.failure(IllegalStateException(
                        "اجازهٔ نصب برنامه را بده، بعد دوباره «بروزرسانی برنامه» را بزن."))
                }
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
                Result.success(Unit)
            } catch (e: CancellationException) { throw e
            } catch (t: Throwable) { Result.failure(
                IllegalStateException("دانلود به‌روزرسانی خطا داد: ${t.message}")) }
        }
}
