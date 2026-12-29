package com.kurd.vpn.core

import android.app.NotificationChannel
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.kurd.vpn.BuildConfig
import com.kurd.vpn.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Update check against the project's GitHub Releases (v6.11.12 security):
 * the APK asset's SHA-256 comes from the release API `digest` field
 * ("sha256:…", published by GitHub for every asset — no workflow change
 * needed), the downloaded file must match it, and its signing
 * certificate must match the installed app's before the installer is
 * opened. Download URLs are restricted to this repo's release assets
 * (github.com/AKAMxKURD/KURD-VPN/releases/download/… or the
 * *.githubusercontent.com CDN GitHub redirects to). Any check failing
 * stops the install with an honest Persian message — never a silent
 * or fake update.
 */
object Updater {
    data class Info(
        val versionCode: Int, val versionName: String, val apkUrl: String,
        val notes: String, val sha256: String = "",
    )

    private const val RELEASES_API =
        "https://api.github.com/repos/AKAMxKURD/KURD-VPN/releases/latest"

    fun updateUrl(): String = Prefs.str("update_url", RELEASES_API)

    private fun isTrustedDownloadUrl(url: String): Boolean = try {
        val u = URL(url)
        u.protocol.equals("https", ignoreCase = true) && (
            (u.host.equals("github.com", true) &&
                u.path.startsWith("/AKAMxKURD/KURD-VPN/releases/download/")) ||
                u.host.endsWith(".githubusercontent.com", true))
    } catch (_: Throwable) { false }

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
                val code = conn.responseCode; conn.disconnect()
                return@withContext Result.failure(
                    IllegalStateException("HTTP $code"))
            }
            val body = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            val json = JSONObject(body)
            val info = if (json.has("versionCode")) {
                Info(json.optInt("versionCode"), json.optString("versionName"),
                    json.optString("apkUrl"), json.optString("notes"),
                    json.optString("sha256").lowercase()
                        .removePrefix("sha256:"))
            } else {
                // GitHub release shape: tag_name + assets[] with
                // browser_download_url and digest ("sha256:…").
                val tag = json.optString("tag_name").removePrefix("v")
                var apk = ""; var sha = ""
                val assets = json.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) {
                        apk = a.optString("browser_download_url")
                        sha = a.optString("digest").lowercase()
                            .removePrefix("sha256:")
                        break
                    }
                }
                val code = tag.split(".").fold(0) { acc, part ->
                    acc * 100 + (part.toIntOrNull() ?: 0) }
                Info(code, tag, apk, json.optString("body"), sha)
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
        fun parts(v: String) = v.removePrefix("v").split(".")
            .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun notifyUpdate(ctx: Context, info: Info) {
        // v6.13.0 (akma): silent, and only once per version.
        if (Prefs.str("update_notified_version", "") ==
            info.versionName) return
        Prefs.setStr("update_notified_version", info.versionName)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(
            "updates_silent", "به‌روزرسانی",
            NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(ctx, 7,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(ctx, "updates_silent")
            .setContentTitle("نسخهٔ جدید KURD VPN: ${info.versionName}")
            .setContentText("برای دانلود و نصب بزن")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(open).setAutoCancel(true)
            .setOnlyAlertOnce(true).build()
        nm.notify(7001, n)
    }

    /** SHA-256 hex of each signing certificate of the installed app
     *  (apkPath = null) or of a downloaded APK file. */
    @Suppress("DEPRECATION")
    private fun signingCertSha256(ctx: Context, apkPath: String?): Set<String> {
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28)
            PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
        val info = if (apkPath == null) pm.getPackageInfo(ctx.packageName, flags)
            else pm.getPackageArchiveInfo(apkPath, flags) ?: return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners
            else si.signingCertificateHistory
        } else info.signatures
        if (sigs == null) return emptySet()
        return sigs.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    /**
     * Download the APK (user-initiated) and hand it to the system
     * installer — only after the install permission, the trusted-URL,
     * SHA-256 and signing-certificate checks all pass.
     */
    suspend fun downloadOnly(
        ctx: Context, info: Info, onProgress: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            if (!isTrustedDownloadUrl(info.apkUrl)) {
                return@withContext Result.failure(IllegalStateException(
                    "لینک دانلود از منبع رسمی برنامه نیست؛ برای امنیت دانلود متوقف شد."))
            }
            val expectedSha = info.sha256.trim().lowercase()
            if (!expectedSha.matches(Regex("^[0-9a-f]{64}$"))) {
                return@withContext Result.failure(IllegalStateException(
                    "کد صحت فایل (SHA-256) در نسخهٔ منتشرشده پیدا نشد؛ برای امنیت نصب متوقف شد."))
            }
            // Install permission BEFORE downloading ~120 MB.
            if (!ctx.packageManager.canRequestPackageInstalls()) {
                val settings = Intent(
                    android.provider.Settings
                        .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:" + ctx.packageName),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(settings)
                return@withContext Result.failure(IllegalStateException(
                    "اول اجازهٔ نصب برنامه را بده، بعد دوباره «بروزرسانی برنامه» را بزن."))
            }
            val dir = File(ctx.getExternalFilesDir(null), "updates")
                .apply { mkdirs() }
            val tmp = File(dir, "kurd-vpn-update.apk.tmp")
                .apply { delete() }
            val out = File(dir, "kurd-vpn-update.apk")
            val conn = URL(info.apkUrl).openConnection() as HttpsURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 20000; conn.readTimeout = 60000
            conn.setRequestProperty("User-Agent", "KURD-VPN")
            if (conn.responseCode != 200) {
                val code = conn.responseCode; conn.disconnect()
                return@withContext Result.failure(
                    IllegalStateException("HTTP $code"))
            }
            val total = conn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L; var n: Int
                    while (input.read(buf).also { n = it } > 0) {
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(
                            (done * 100 / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            conn.disconnect()
            val actualSha = digest.digest()
                .joinToString("") { "%02x".format(it) }
            if (actualSha != expectedSha) {
                tmp.delete()
                return@withContext Result.failure(IllegalStateException(
                    "فایل دانلودشده خراب یا دستکاری شده است (کد صحتش نمی‌خواند)؛ نصب نشد. دوباره امتحان کن."))
            }
            val currentSigs = signingCertSha256(ctx, null)
            val newSigs = signingCertSha256(ctx, tmp.absolutePath)
            if (currentSigs.isEmpty() || newSigs.isEmpty() ||
                currentSigs != newSigs) {
                tmp.delete()
                return@withContext Result.failure(IllegalStateException(
                    "امضای فایل دانلودشده با امضای KURD VPN یکی نیست؛ برای امنیت نصب نشد."))
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true); tmp.delete()
            }
            Result.success(out)
        } catch (e: CancellationException) { throw e
        } catch (t: Throwable) { Result.failure(
            IllegalStateException("دانلود به‌روزرسانی خطا داد: ${t.message}")) }
    }

    /** Open the system installer for an already-verified APK file. */
    fun installIntent(ctx: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(
            ctx, ctx.packageName + ".files", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri,
                "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    suspend fun downloadAndInstall(
        ctx: Context, info: Info, onProgress: (Int) -> Unit,
    ): Result<Unit> = downloadOnly(ctx, info, onProgress).map { file ->
        ctx.startActivity(installIntent(ctx, file))
    }
}

/**
 * v6.11.19 (akma): update state lives at app level, never in a
 * composition. The Settings card shows ONLY when a newer release
 * really exists (or a download is running/finished); navigating
 * Home/Protocols or leaving the app never cancels the download —
 * it runs in [UpdateDownloadService], a foreground service with a
 * progress notification, and finishing posts a tap-to-install
 * notification. SHA-256 + signing-cert + trusted-URL checks in
 * [Updater.downloadOnly] are unchanged.
 */
object UpdateManager {
    data class UiState(
        val checking: Boolean = false,
        val info: Updater.Info? = null,
        val downloading: Int = -1,
        val status: String = "",
        val readyPath: String = "",
    )
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastCheckAt = 0L

    /** Quiet check on app/Settings open. No update = card stays hidden. */
    fun checkQuiet(ctx: Context, force: Boolean = false) {
        val st = _state.value
        if (st.checking || st.downloading >= 0 || st.readyPath.isNotBlank())
            return
        val now = System.currentTimeMillis()
        if (!force && now - lastCheckAt < 10 * 60_000L) return
        lastCheckAt = now
        _state.value = st.copy(checking = true)
        scope.launch {
            val info = Updater.check().getOrNull()
            _state.value = _state.value.copy(
                checking = false, info = info,
                status = if (info != null)
                    "نسخهٔ جدید ${info.versionName} آماده است" else "")
            if (info != null) Updater.notifyUpdate(ctx, info)
        }
    }

    fun startDownload(ctx: Context) {
        val info = _state.value.info ?: return
        if (_state.value.downloading >= 0) return
        _state.value = _state.value.copy(downloading = 0,
            status = "در حال دانلود نسخهٔ ${info.versionName}…")
        val intent = Intent(ctx, UpdateDownloadService::class.java)
            .putExtra("versionName", info.versionName)
            .putExtra("apkUrl", info.apkUrl)
            .putExtra("sha256", info.sha256)
            .putExtra("versionCode", info.versionCode)
            .putExtra("notes", info.notes)
        try {
            ctx.startForegroundService(intent)
        } catch (t: Throwable) {
            _state.value = _state.value.copy(downloading = -1,
                status = "شروع دانلود نشد: ${t.message}")
        }
    }

    internal fun onProgress(pct: Int) {
        _state.value = _state.value.copy(downloading = pct)
    }

    internal fun onDone(file: File) {
        _state.value = _state.value.copy(downloading = -1,
            readyPath = file.absolutePath,
            status = "دانلود شد ✅ برای نصب بزن")
    }

    internal fun onError(message: String) {
        _state.value = _state.value.copy(downloading = -1,
            status = message)
    }
}

/** Foreground service so the update download survives leaving the
 *  app (akma). Progress + tap-to-install via notification. */
class UpdateDownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?, flags: Int, startId: Int,
    ): Int {
        val info = Updater.Info(
            intent?.getIntExtra("versionCode", 0) ?: 0,
            intent?.getStringExtra("versionName") ?: "",
            intent?.getStringExtra("apkUrl") ?: "",
            intent?.getStringExtra("notes") ?: "",
            intent?.getStringExtra("sha256") ?: "")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(
            "updates", "به‌روزرسانی",
            NotificationManager.IMPORTANCE_DEFAULT))
        // v6.13.0 (akma): sound only the first time; progress
        // updates are silent (low channel + onlyAlertOnce).
        nm.createNotificationChannel(NotificationChannel(
            "updates_silent", "به‌روزرسانی (بی‌صدا)",
            NotificationManager.IMPORTANCE_LOW))
        fun note(text: String, pct: Int, tap: PendingIntent? = null,
                 first: Boolean = false) =
            Notification.Builder(this,
                if (first) "updates" else "updates_silent")
                .setOnlyAlertOnce(true)
                .setContentTitle("بروزرسانی KURD VPN ${info.versionName}")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(pct in 0..99)
                .apply {
                    if (pct in 0..100) setProgress(100, pct, false)
                    if (tap != null) setContentIntent(tap)
                }.build()
        val fg = note("در حال دانلود…", 0, first = true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(
            7002, fg, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(7002, fg)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var lastPct = -1
            val result = Updater.downloadOnly(
                this@UpdateDownloadService, info) { pct ->
                UpdateManager.onProgress(pct)
                if (pct != lastPct) {
                    lastPct = pct
                    nm.notify(7002, note("در حال دانلود… ٪$pct", pct))
                }
            }
            result.fold(
                onSuccess = { file ->
                    UpdateManager.onDone(file)
                    val tap = PendingIntent.getActivity(
                        this@UpdateDownloadService, 7003,
                        Updater.installIntent(
                            this@UpdateDownloadService, file),
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE)
                    nm.notify(7002, note(
                        "دانلود شد ✅ برای نصب بزن", 100, tap))
                },
                onFailure = { e ->
                    val msg = e.message ?: "دانلود خطا داد"
                    UpdateManager.onError(msg)
                    nm.notify(7002, note(msg, -1))
                })
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
