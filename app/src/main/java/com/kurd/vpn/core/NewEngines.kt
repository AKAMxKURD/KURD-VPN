package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * v6.7.0 engines: native SoftEther (govpn, MIT, pure-Go SSL-VPN/PACK +
 * gVisor, our small wrapper in app/softether -> libsoftether.so) and
 * TrustTunnel (sing-trusttunnel v0.3.3, GPL-3.0 CLI client ->
 * libtrusttunnel.so). Both expose a local SOCKS5 on the service port;
 * the shared hev TUN bridge + real traffic proof decide "connected",
 * never the process merely being alive. If a binary is absent from
 * the APK the error is honest (SoftEther then falls back to the
 * labelled SSTP path in the service; TrustTunnel does not connect).
 */

private fun pumpEngineLog(p: Process, label: String) {
    Thread {
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                val lvl = if (line.contains("error", true) ||
                    line.contains("fail", true) ||
                    line.contains("fatal", true)) "error" else "info"
                LogStore.add("NET", "$label: ${line.take(300)}", lvl)
            }
        } catch (_: Throwable) {}
    }.apply { isDaemon = true }.start()
}

/** key=value lines (server=, hub=, ...) shared by both engines. */
fun keyValueConfig(text: String): Map<String, String> =
    text.lines().map { it.trim() }
        .filter { it.contains('=') && !it.startsWith("#") &&
            !it.startsWith("[") }
        .associate {
            it.substringBefore('=').trim().lowercase() to
                it.substringAfter('=').trim().trim('"', '\'')
        }.filterValues { it.isNotBlank() }

object SoftEtherEngine : Engine {
    override val id = EngineId.SOFTETHER
    @Volatile private var process: Process? = null
    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    suspend fun start(
        ctx: Context, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "موتور بومی SoftEther داخل برنامه نیست " +
                    "(libsoftether.so در این نسخه نیست)."))
        }
        val f = keyValueConfig(Prefs.str("config_softether", ""))
        val server = f["server"] ?: f["host"] ?: ""
        if (server.isBlank()) {
            return@withContext Result.failure(IllegalStateException(
                "اول مشخصات SoftEther را خط‌به‌خط وارد کن: " +
                    "server= و hub= و username= و password="))
        }
        stop()
        val dir = File(ctx.filesDir, "softether").apply { mkdirs() }
        val args = mutableListOf(
            binary(ctx).absolutePath,
            "-server", server,
            "-port", (f["port"]?.toIntOrNull() ?: 443).toString(),
            "-hub", f["hub"] ?: "VPNGATE",
            "-username", f["username"] ?: f["user"] ?: "vpn",
            "-socks", "127.0.0.1:$port",
        )
        f["address"]?.let { args += listOf("-address", it) }
        f["gateway"]?.let { args += listOf("-gateway", it) }
        f["server_name"]?.let { args += listOf("-server-name", it) }
        if (f["insecure"] in listOf("1", "true")) args += "-insecure"
        if (f["openssl_compat"] in listOf("1", "true")) {
            args += "-openssl-compat"
        }
        LogStore.net("شروع موتور بومی SoftEther: $server " +
            "hub=${f["hub"] ?: "VPNGATE"} روی پورت $port")
        try {
            val pb = ProcessBuilder(args).directory(dir)
                .redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            // Password via env, never on the command line / in logs.
            pb.environment()["KURD_SE_PASSWORD"] =
                f["password"] ?: f["pass"] ?: "vpn"
            val p = pb.start()
            process = p
            pumpEngineLog(p, "SoftEther")
            val deadline = System.currentTimeMillis() +
                maxOf(deadlineMs, 45_000L)
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    if (process === p) process = null
                    return@withContext Result.failure(
                        IllegalStateException(
                            "موتور بومی SoftEther متوقف شد " +
                                "(کد ${p.exitValue()}). سرور/هاب/رمز " +
                                "را بررسی کن و لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port " +
                        "(SoftEther بومی)")
                    return@withContext Result.success(Unit)
                }
                delay(400L)
            }
            stop()
            Result.failure(IllegalStateException(
                "SoftEther بومی در زمان مقرر وصل نشد؛ سرور/هاب را " +
                    "بررسی کن یا در تنظیماتش راه SSTP را انتخاب کن."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "موتور SoftEther خطای داخلی داد " +
                    "(${t.javaClass.simpleName}: ${t.message})"))
        }
    }
}

object TrustTunnelEngine : Engine {
    override val id = EngineId.TRUSTTUNNEL
    @Volatile private var process: Process? = null
    fun binary(ctx: Context): File =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
    override fun isInstalled(ctx: Context): Boolean =
        binary(ctx).exists() && binary(ctx).length() > 1_000_000
    override fun isRunning(): Boolean = process?.isAlive == true
    override fun stop() {
        val p = process ?: return
        if (CoreProcesses.killTree(p) && process === p) process = null
    }

    /** Build the sing-trusttunnel client JSON from tt:// / JSON / fields. */
    private fun buildConfigJson(
        ctx: Context, text: String, port: Int,
    ): JSONObject? {
        val t = text.trim()
        val obj: JSONObject = when {
            t.startsWith("tt://") -> {
                // Official converter of the same binary; never parse
                // the TLV link by hand here.
                val out = try {
                    val p = ProcessBuilder(binary(ctx).absolutePath,
                        "url-to-config", "client", t)
                        .redirectErrorStream(true).start()
                    val s = p.inputStream.bufferedReader().readText()
                    if (p.waitFor() != 0) return null
                    s
                } catch (_: Throwable) { return null }
                try { JSONObject(out) } catch (_: Throwable) {
                    return null
                }
            }
            t.startsWith("{") -> try { JSONObject(t) }
                catch (_: Throwable) { return null }
            else -> {
                val f = keyValueConfig(t)
                val server = f["server"] ?: f["host"] ?: ""
                if (server.isBlank()) return null
                JSONObject()
                    .put("Server", server)
                    .put("ServerPort",
                        f["port"]?.toIntOrNull() ?: 443)
                    .put("Username", f["username"] ?: f["user"] ?: "")
                    .put("Password", f["password"] ?: f["pass"] ?: "")
                    .put("ServerName",
                        f["server_name"] ?: f["sni"] ?: server)
                    .put("AllowInsecure",
                        f["insecure"] in listOf("1", "true") ||
                            Prefs.bool("tt_insecure", false))
                    .put("QUIC", f["quic"] in listOf("1", "true") ||
                        Prefs.bool("tt_quic", false))
                    .put("HealthCheck", true)
            }
        }
        // Normalize key casing from url-to-config / user JSON.
        fun pick(vararg names: String): Any? {
            for (n in names) if (obj.has(n)) return obj.opt(n)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (names.any { it.equals(k, true) }) return obj.opt(k)
            }
            return null
        }
        val server = pick("Server")?.toString().orEmpty()
        if (server.isBlank()) return null
        val serverPort = (pick("ServerPort") as? Number)?.toInt()
            ?: pick("ServerPort")?.toString()?.toIntOrNull() ?: 443
        return JSONObject()
            .put("Server", server)
            .put("ServerPort", if (serverPort in 1..65535) serverPort
                else 443)
            .put("Username", pick("Username")?.toString().orEmpty())
            .put("Password", pick("Password")?.toString().orEmpty())
            .put("ServerName",
                pick("ServerName")?.toString()?.ifBlank { server }
                    ?: server)
            .put("AllowInsecure",
                pick("AllowInsecure")?.toString() == "true")
            .put("HealthCheck", true)
            .put("QUIC", pick("QUIC")?.toString() == "true")
            .put("Listen", "127.0.0.1")
            .put("ListenPort", port)
    }

    suspend fun start(
        ctx: Context, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 30_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException(
                "موتور TrustTunnel داخل برنامه نیست " +
                    "(libtrusttunnel.so در این نسخه نیست)؛ اتصال " +
                    "جعلی ساخته نمی‌شود."))
        }
        val text = Prefs.str("config_trusttunnel", "")
        if (text.isBlank()) {
            return@withContext Result.failure(IllegalStateException(
                "اول لینک tt:// یا مشخصات سرور شخصی TrustTunnel " +
                    "خودت را در همین صفحه وارد کن. سرور رایگان " +
                    "آماده ندارد."))
        }
        val json = buildConfigJson(ctx, text, port)
            ?: return@withContext Result.failure(IllegalStateException(
                "کانفیگ TrustTunnel خوانده نشد؛ لینک tt:// کامل یا " +
                    "خط‌های server= و username= و password= را " +
                    "درست وارد کن."))
        stop()
        val dir = File(ctx.filesDir, "trusttunnel").apply { mkdirs() }
        val cfg = File(dir, "client.json")
        cfg.writeText(json.toString())
        try {
            cfg.setReadable(false, false); cfg.setReadable(true, true)
        } catch (_: Exception) {}
        LogStore.net("شروع موتور TrustTunnel: " +
            "${json.optString("Server")}:${json.optInt("ServerPort")} " +
            "روی پورت $port")
        try {
            val pb = ProcessBuilder(binary(ctx).absolutePath,
                "-c", cfg.absolutePath, "client")
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            pb.environment()["SSL_CERT_DIR"] =
                "/system/etc/security/cacerts"
            val p = pb.start()
            process = p
            pumpEngineLog(p, "TrustTunnel")
            // SOCKS listen alone is NOT proof: the service still
            // requires real CONNECT/exit-IP traffic through it before
            // CONNECTED (a dead server/auth failure fails there).
            val deadline = System.currentTimeMillis() +
                maxOf(deadlineMs, 30_000L)
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) {
                    if (process === p) process = null
                    return@withContext Result.failure(
                        IllegalStateException(
                            "موتور TrustTunnel متوقف شد " +
                                "(کد ${p.exitValue()}). کانفیگ/سرور " +
                                "را بررسی کن و لاگ را ببین."))
                }
                val remainMs = deadline - System.currentTimeMillis()
                if (Aether.socksReady(port,
                        remainMs.coerceIn(50, 800).toInt())) {
                    LogStore.net("SOCKS آماده شد روی پورت $port " +
                        "(TrustTunnel)؛ اثبات ترافیک در مرحلهٔ بعد")
                    return@withContext Result.success(Unit)
                }
                delay(400L)
            }
            stop()
            Result.failure(IllegalStateException(
                "TrustTunnel در زمان مقرر آماده نشد؛ سرور شخصی‌ات " +
                    "و کانفیگ را بررسی کن و لاگ را ببین."))
        } catch (e: CancellationException) {
            stop(); throw e
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "موتور TrustTunnel خطای داخلی داد " +
                    "(${t.javaClass.simpleName}: ${t.message})"))
        }
    }
}
