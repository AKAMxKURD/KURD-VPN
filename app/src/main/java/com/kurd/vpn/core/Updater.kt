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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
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
        // v6.13.5 (akma): update notifications make NO sound at
        // all — delete the old sounding channel too.
        nm.deleteNotificationChannel("updates")
        nm.createNotificationChannel(NotificationChannel(
            "updates_silent", "به‌روزرسانی",
            NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false) })
        val open = PendingIntent.getActivity(ctx, 7007,
            Intent(ctx, MainActivity::class.java)
                .setData(android.net.Uri.parse("kurdvpn://open/update"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(ctx, "updates_silent")
            .setContentTitle("نسخهٔ جدید KURD VPN: ${info.versionName}")
            .setContentText("برای دانلود و نصب بزن")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(open).setAutoCancel(true)
            .setSound(null).setOnlyAlertOnce(true).build()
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

    // ---- v6.13.5 (akma): resumable parallel download ----
    // His update died with "Software caused connection abort" on
    // LTE and was very slow. Now: 4 parallel Range chunks when the
    // server supports it (GitHub's CDN does), each chunk resumes
    // from its partial file, every retry re-resolves the release
    // asset URL (the signed redirect expires), backoff between
    // retries, and the assembled file still must pass SHA-256 +
    // signing-cert checks before install. No Range support ->
    // single resumable stream fallback.

    private class DlProgress(
        val total: Long, val done: AtomicLong,
        val onProgress: (Int, Long) -> Unit,
    ) {
        @Volatile private var lastAt = 0L
        @Volatile private var lastDone = 0L
        @Volatile private var speed = 0L
        @Synchronized fun report(force: Boolean = false) {
            val now = System.currentTimeMillis()
            val d = done.get()
            if (!force && now - lastAt < 400) return
            if (lastAt > 0 && now > lastAt) {
                val inst = (d - lastDone) * 1000 / (now - lastAt)
                speed = if (speed == 0L) inst
                    else (speed * 2 + inst) / 3
            }
            lastAt = now; lastDone = d
            val pct = if (total > 0)
                (d * 100 / total).toInt().coerceIn(0, 100) else 0
            onProgress(pct, speed)
        }
    }

    /** Live download connections, so «توقف» can close the sockets
     *  at once. Cancelling the coroutine alone did NOT stop the
     *  download: a blocking read (60s timeout) kept writing the
     *  part file and its progress callbacks kept overwriting the
     *  paused notification, so pause looked broken. */
    private val activeConns =
        java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<HttpsURLConnection, Boolean>())

    fun cancelActiveDownloads() {
        val conns = activeConns.toList()
        activeConns.clear()
        conns.forEach { try { it.disconnect() } catch (_: Throwable) {} }
    }

    private fun closeConn(conn: HttpsURLConnection?) {
        if (conn == null) return
        activeConns.remove(conn)
        try { conn.disconnect() } catch (_: Throwable) {}
    }

    private fun openConn(url: String, range: String?): HttpsURLConnection {
        val conn = URL(url).openConnection() as HttpsURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 20000; conn.readTimeout = 60000
        conn.setRequestProperty("User-Agent", "KURD-VPN")
        conn.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) conn.setRequestProperty("Range", range)
        activeConns.add(conn)
        return conn
    }

    /** Fresh asset URL for a retry (signed redirects expire). */
    private suspend fun freshUrl(info: Info): String =
        check().getOrNull()
            ?.takeIf { it.versionName == info.versionName }
            ?.apkUrl?.takeIf { isTrustedDownloadUrl(it) }
            ?: info.apkUrl

    private suspend fun downloadRange(
        info: Info, file: File, start: Long, end: Long,
        prog: DlProgress,
    ) {
        val want = end - start + 1
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val have = if (file.exists()) file.length() else 0L
            if (have >= want) return
            var conn: HttpsURLConnection? = null
            try {
                val url = if (attempt == 0) info.apkUrl
                    else freshUrl(info)
                conn = openConn(url,
                    "bytes=${start + have}-$end")
                val code = conn.responseCode
                if (code == 416 && have >= want) return
                if (code != 206) throw IOException("HTTP $code")
                val cr = conn.getHeaderField("Content-Range") ?: ""
                if (!cr.startsWith("bytes ${start + have}-"))
                    throw IOException("بازهٔ دانلود نمی‌خواند")
                conn.inputStream.use { input ->
                    BufferedOutputStream(
                        FileOutputStream(file, true),
                        256 * 1024).use { output ->
                        val buf = ByteArray(256 * 1024)
                        var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            currentCoroutineContext().ensureActive()
                            output.write(buf, 0, n)
                            prog.done.addAndGet(n.toLong())
                            prog.report()
                        }
                    }
                }
                if (file.length() >= want) { prog.report(true); return }
                throw IOException("اتصال وسط دانلود قطع شد")
            } catch (e: CancellationException) { throw e
            } catch (t: Throwable) {
                attempt++
                if (attempt >= 10) throw t
                delay(minOf(30_000L, 1000L shl minOf(attempt, 5)))
            } finally { closeConn(conn) }
        }
    }

    private suspend fun downloadSingle(
        info: Info, file: File, total: Long, prog: DlProgress,
    ) {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val have = if (file.exists()) file.length() else 0L
            if (total > 0 && have >= total) return
            var conn: HttpsURLConnection? = null
            try {
                val url = if (attempt == 0) info.apkUrl
                    else freshUrl(info)
                conn = openConn(url,
                    if (have > 0) "bytes=$have-" else null)
                val code = conn.responseCode
                val append = code == 206 && have > 0
                if (code != 200 && code != 206)
                    throw IOException("HTTP $code")
                if (!append) prog.done.set(0)
                conn.inputStream.use { input ->
                    BufferedOutputStream(
                        FileOutputStream(file, append),
                        256 * 1024).use { output ->
                        val buf = ByteArray(256 * 1024)
                        var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            currentCoroutineContext().ensureActive()
                            output.write(buf, 0, n)
                            prog.done.addAndGet(n.toLong())
                            prog.report()
                        }
                    }
                }
                if (total <= 0 || file.length() >= total) {
                    prog.report(true); return
                }
                throw IOException("اتصال وسط دانلود قطع شد")
            } catch (e: CancellationException) { throw e
            } catch (t: Throwable) {
                attempt++
                if (attempt >= 10) throw t
                delay(minOf(30_000L, 1000L shl minOf(attempt, 5)))
            } finally { closeConn(conn) }
        }
    }

    /**
     * Download the APK (user-initiated) and hand it to the system
     * installer — only after the install permission, the trusted-URL,
     * SHA-256 and signing-certificate checks all pass.
     * onProgress(percent, bytesPerSecond).
     */
    suspend fun downloadOnly(
        ctx: Context, info: Info, onProgress: (Int, Long) -> Unit,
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
            val out = File(dir, "kurd-vpn-update.apk")
            // Probe Range support + total size (1 byte).
            var total = -1L; var rangeOk = false
            var probeAttempt = 0
            while (true) {
                var conn: HttpsURLConnection? = null
                try {
                    val url = if (probeAttempt == 0) info.apkUrl
                        else freshUrl(info)
                    conn = openConn(url, "bytes=0-0")
                    val code = conn.responseCode
                    if (code == 206) {
                        rangeOk = true
                        total = (conn.getHeaderField("Content-Range")
                            ?: "").substringAfterLast("/")
                            .toLongOrNull() ?: -1L
                    } else if (code == 200) {
                        total = conn.contentLengthLong
                    } else throw IOException("HTTP $code")
                    break
                } catch (e: CancellationException) { throw e
                } catch (t: Throwable) {
                    probeAttempt++
                    if (probeAttempt >= 6) throw t
                    delay(minOf(20_000L,
                        1000L shl minOf(probeAttempt, 4)))
                } finally { closeConn(conn) }
            }
            val partsDir = File(dir,
                "parts-${info.versionName}-${expectedSha.take(8)}")
                .apply { mkdirs() }
            try {
                if (rangeOk && total > 8L * 1024 * 1024) {
                    val chunks = 4
                    val size = (total + chunks - 1) / chunks
                    val files = (0 until chunks).map { i ->
                        File(partsDir, "part$i") }
                    val already = files.sumOf {
                        if (it.exists()) it.length() else 0L }
                    val prog = DlProgress(total,
                        AtomicLong(already), onProgress)
                    prog.report(true)
                    coroutineScope {
                        files.mapIndexed { i, f ->
                            async(Dispatchers.IO) {
                                val s = i * size
                                val e = minOf(total - 1,
                                    s + size - 1)
                                downloadRange(info, f, s, e, prog)
                            }
                        }.awaitAll()
                    }
                    // Assemble in order.
                    BufferedOutputStream(FileOutputStream(tmp),
                        256 * 1024).use { output ->
                        for (f in files) f.inputStream().use { input ->
                            input.copyTo(output, 256 * 1024) }
                    }
                } else {
                    val part = File(partsDir, "part0")
                    val already = if (part.exists())
                        part.length() else 0L
                    val prog = DlProgress(total,
                        AtomicLong(already), onProgress)
                    prog.report(true)
                    downloadSingle(info, part, total, prog)
                    if (tmp.exists()) tmp.delete()
                    if (!part.renameTo(tmp)) {
                        part.copyTo(tmp, overwrite = true)
                        part.delete()
                    }
                }
            } catch (e: CancellationException) { throw e
            } catch (t: Throwable) {
                // Partials stay on disk: next tap resumes.
                return@withContext Result.failure(IllegalStateException(
                    "دانلود بعد از چند بار تلاش نشد؛ اینترنتت قطع و وصل می‌شود. " +
                    "دوباره «بروزرسانی برنامه» را بزن، از همان‌جا ادامه می‌دهد."))
            }
            if (total > 0 && tmp.length() != total) {
                return@withContext Result.failure(IllegalStateException(
                    "دانلود کامل نشد؛ دوباره بزن، از همان‌جا ادامه می‌دهد."))
            }
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { input ->
                val buf = ByteArray(256 * 1024); var n: Int
                while (input.read(buf).also { n = it } > 0)
                    digest.update(buf, 0, n)
            }
            val actualSha = digest.digest()
                .joinToString("") { "%02x".format(it) }
            if (actualSha != expectedSha) {
                tmp.delete(); partsDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException(
                    "فایل دانلودشده خراب یا دستکاری شده است (کد صحتش نمی‌خواند)؛ نصب نشد. دوباره امتحان کن."))
            }
            val currentSigs = signingCertSha256(ctx, null)
            val newSigs = signingCertSha256(ctx, tmp.absolutePath)
            if (currentSigs.isEmpty() || newSigs.isEmpty() ||
                currentSigs != newSigs) {
                tmp.delete(); partsDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException(
                    "امضای فایل دانلودشده با امضای KURD VPN یکی نیست؛ برای امنیت نصب نشد."))
            }
            // Package + version of the downloaded file itself:
            // a tampered or wrong APK never reaches the
            // installer, even with a matching hash.
            val archive = ctx.packageManager
                .getPackageArchiveInfo(tmp.absolutePath, 0)
            val installed = ctx.packageManager
                .getPackageInfo(ctx.packageName, 0)
            val newCode = archive?.longVersionCode ?: -1L
            if (archive == null ||
                archive.packageName != ctx.packageName ||
                newCode <= installed.longVersionCode) {
                tmp.delete(); partsDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException(
                    "فایل دانلودشده نسخهٔ تازهٔ KURD VPN نیست " +
                        "(بسته یا نسخه‌اش نمی‌خواند)؛ برای امنیت " +
                        "نصب نشد."))
            }
            partsDir.deleteRecursively()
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
        ctx: Context, info: Info, onProgress: (Int, Long) -> Unit,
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
        val speedBps: Long = 0,
        val status: String = "",
        val readyPath: String = "",
        val paused: Boolean = false,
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
        if (_state.value.downloading >= 0 && !_state.value.paused) return
        _state.value = _state.value.copy(paused = false)
        try { Prefs.init(ctx)
            Prefs.setStr("upd_version", info.versionName)
            Prefs.setStr("upd_url", info.apkUrl)
            Prefs.setStr("upd_sha", info.sha256)
            Prefs.setStr("upd_code", info.versionCode.toString())
            Prefs.setStr("upd_notes", info.notes)
            Prefs.setBool("upd_paused", false)
        } catch (_: Throwable) {}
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

    fun pauseDownload(ctx: Context) {
        // Foreground-service start, not plain startService: from
        // the background plain startService is silently dropped
        // (and the old code still claimed «paused» in the UI while
        // the download kept running). The service's pause branch
        // calls startForeground, satisfying the FGS obligation.
        try {
            ctx.startForegroundService(Intent(ctx,
                UpdateDownloadService::class.java)
                .setAction(UpdateDownloadService.ACTION_PAUSE))
            _state.value = _state.value.copy(paused = true,
                status = "دانلود متوقف شد؛ «ادامه» از همان‌جا ادامه می‌دهد")
        } catch (t: Throwable) {
            _state.value = _state.value.copy(
                status = "توقف دانلود نشد: ${t.message}")
        }
    }
    internal fun onPaused() {
        _state.value = _state.value.copy(paused = true,
            status = "دانلود متوقف شد؛ «ادامه» از همان‌جا ادامه می‌دهد")
    }
    internal fun onResumed() {
        _state.value = _state.value.copy(paused = false,
            status = "در حال دانلود…")
    }
    internal fun onProgress(pct: Int, speedBps: Long) {
        _state.value = _state.value.copy(
            downloading = pct, speedBps = speedBps)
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
 *  app (akma). Progress + tap-to-install via notification.
 *
 *  Pause really stops: the job is cancelled AND its sockets are
 *  disconnected (a blocking read otherwise kept downloading and
 *  its progress overwrote the paused notification). A generation
 *  guard keeps a stale job from touching the notification, the
 *  UI state or stopSelf after a pause/resume. Pause is persisted
 *  (upd_paused) so a system restart of this sticky service does
 *  not silently resume a download the user stopped. */
class UpdateDownloadService : Service() {
    private var job: kotlinx.coroutines.Job? = null
    @Volatile private var pausedFlag = false
    @Volatile private var downloadGen = 0
    companion object {
        const val ACTION_PAUSE = "com.kurd.vpn.UPDATE_PAUSE"
        const val ACTION_RESUME = "com.kurd.vpn.UPDATE_RESUME"
    }
    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        // v6.13.5 (akma): update notification sound OFF
        // completely — first, progress, completion, new version.
        nm.deleteNotificationChannel("updates")
        nm.createNotificationChannel(NotificationChannel(
            "updates_silent", "به‌روزرسانی (بی‌صدا)",
            NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false) })
    }

    private fun goForeground(notif: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(
            7002, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(7002, notif)
    }

    private fun pausedNotification(version: String): Notification {
        // Unique code 7010 + unique data URI (see KurdVpnService
        // 1100-1107, pause here is 7011, install 7003).
        val resume = PendingIntent.getService(this, 7010,
            Intent(this, UpdateDownloadService::class.java)
                .setAction(ACTION_RESUME)
                .setData(android.net.Uri.parse(
                    "kurdvpn://action/$ACTION_RESUME")),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "updates_silent")
            .setSound(null).setOnlyAlertOnce(true)
            .setContentTitle(
                "بروزرسانی KURD VPN" +
                    if (version.isBlank()) "" else " $version")
            .setContentText("دانلود متوقف شد؛ ادامه از همان‌جا")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_play, "ادامه", resume)
            .build()
    }

    override fun onStartCommand(
        intent: Intent?, flags: Int, startId: Int,
    ): Int {
        try { Prefs.init(this) } catch (_: Throwable) {}
        ensureChannel()
        if (intent?.action == ACTION_PAUSE) {
            downloadGen++
            pausedFlag = true
            try { Prefs.setBool("upd_paused", true) }
            catch (_: Throwable) {}
            job?.cancel(); job = null
            Updater.cancelActiveDownloads()
            UpdateManager.onPaused()
            // startForeground (not just notify): pause may arrive
            // via startForegroundService, and the paused state must
            // stay foreground so «ادامه» is always deliverable.
            goForeground(pausedNotification(
                try { Prefs.str("upd_version", "") }
                catch (_: Throwable) { "" }))
            return START_STICKY
        }
        // System restart (null intent) of a paused download stays
        // paused; a restart mid-download resumes from the parts.
        if (intent == null &&
            try { Prefs.bool("upd_paused", false) }
            catch (_: Throwable) { false }) {
            pausedFlag = true
            goForeground(pausedNotification(
                try { Prefs.str("upd_version", "") }
                catch (_: Throwable) { "" }))
            return START_STICKY
        }
        pausedFlag = false
        try { Prefs.setBool("upd_paused", false) }
        catch (_: Throwable) {}
        val info = Updater.Info(
            intent?.getIntExtra("versionCode", 0)?.takeIf { it > 0 }
                ?: Prefs.str("upd_code", "0").toIntOrNull() ?: 0,
            intent?.getStringExtra("versionName")?.ifBlank { null }
                ?: Prefs.str("upd_version", ""),
            intent?.getStringExtra("apkUrl")?.ifBlank { null }
                ?: Prefs.str("upd_url", ""),
            intent?.getStringExtra("notes") ?: Prefs.str("upd_notes", ""),
            intent?.getStringExtra("sha256")?.ifBlank { null }
                ?: Prefs.str("upd_sha", ""))
        val nm = getSystemService(NotificationManager::class.java)
        fun note(text: String, pct: Int, tap: PendingIntent? = null) =
            Notification.Builder(this, "updates_silent")
                .setSound(null)
                .setOnlyAlertOnce(true)
                .setContentTitle("بروزرسانی KURD VPN ${info.versionName}")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(pct in 0..99)
                .apply {
                    if (pct in 0..100) setProgress(100, pct, false)
                    if (tap != null) setContentIntent(tap)
                    if (pct in 0..99) addAction(
                        android.R.drawable.ic_media_pause, "توقف",
                        PendingIntent.getService(
                            this@UpdateDownloadService, 7011,
                            Intent(this@UpdateDownloadService,
                                UpdateDownloadService::class.java)
                                .setAction(ACTION_PAUSE)
                                .setData(android.net.Uri.parse(
                                    "kurdvpn://action/$ACTION_PAUSE")),
                            PendingIntent.FLAG_UPDATE_CURRENT or
                                PendingIntent.FLAG_IMMUTABLE))
                }.build()
        goForeground(note("در حال دانلود…", 0))
        UpdateManager.onResumed()
        val gen = ++downloadGen
        val prev = job
        prev?.cancel()
        // Close the old job's sockets so its join below is fast
        // and it cannot keep writing the same part files while
        // the new download appends to them.
        Updater.cancelActiveDownloads()
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { prev?.join() }
            catch (e: CancellationException) { throw e }
            catch (_: Throwable) {}
            if (gen != downloadGen || pausedFlag) return@launch
            var lastPct = -1
            val result = Updater.downloadOnly(
                this@UpdateDownloadService, info) { pct, bps ->
                if (gen != downloadGen || pausedFlag)
                    return@downloadOnly
                UpdateManager.onProgress(pct, bps)
                if (pct != lastPct) {
                    lastPct = pct
                    val spd = if (bps > 0) " · " +
                        String.format("%.1f مگابایت/ثانیه",
                            bps / 1048576.0) else ""
                    nm.notify(7002,
                        note("در حال دانلود… ٪$pct$spd", pct))
                }
            }
            if (gen != downloadGen || pausedFlag) return@launch
            try { Prefs.setBool("upd_paused", false) }
            catch (_: Throwable) {}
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
            if (gen == downloadGen) {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
        return START_STICKY
    }
}
