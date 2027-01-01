package com.kurd.vpn.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class LogLine(val id: Long, val time: String, val tag: String, val level: String, val text: String, val method: String = "")

/**
 * In-memory log, separated per method.
 *
 * Each protocol (and the app itself, method="") owns its OWN bounded
 * buffer, so a chatty protocol can never wipe another protocol's log
 * or the Settings summary log — the old single 500-line deque did
 * exactly that. [flow] publishes the merged view (sorted by id) for
 * the existing UI; [dump] reads the owning buffer directly.
 * Publishing is throttled to at most every 250 ms.
 *
 * API is unchanged for existing callers. New: [linesFor], [methods].
 */
object LogStore {
    /** Lines kept per protocol buffer. */
    private const val MAX_PER_METHOD = 400
    /** Lines kept in the app (Settings summary) buffer. */
    private const val MAX_APP = 300
    /** Oldest protocol buffers are dropped beyond this many methods,
     *  so memory stays bounded however many protocols were tried. */
    private const val MAX_METHOD_BUFFERS = 64

    // Insertion-ordered: key = method id, "" = app lines.
    private val buffers = LinkedHashMap<String, ArrayDeque<LogLine>>()
    private val _flow = MutableStateFlow<List<LogLine>>(emptyList())
    val flow: StateFlow<List<LogLine>> = _flow.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val seq = AtomicLong(0)
    @Volatile private var lastPublish = 0L
    @Volatile private var dirty = false
    /** Protocol whose log new lines belong to (set by the
     *  service/UI when a protocol starts/tests). Per-protocol logs
     *  never mix; app lines keep method="". */
    @Volatile var currentMethod: String = ""

    private fun bufferFor(method: String): ArrayDeque<LogLine> {
        buffers[method]?.let { return it }
        if (method.isNotBlank()) {
            // Bound total buffers: drop the oldest protocol buffer
            // that is not the one currently being written to.
            while (buffers.keys.count { it.isNotBlank() } >=
                MAX_METHOD_BUFFERS) {
                val victim = buffers.keys.firstOrNull {
                    it.isNotBlank() && it != currentMethod
                } ?: break
                buffers.remove(victim)
            }
        }
        return ArrayDeque<LogLine>().also { buffers[method] = it }
    }

    private fun capFor(method: String): Int =
        if (method.isBlank()) MAX_APP else MAX_PER_METHOD

    private fun appendLocked(line: LogLine) {
        val buf = bufferFor(line.method)
        while (buf.size >= capFor(line.method)) buf.removeFirst()
        buf.addLast(line)
    }

    @Synchronized
    fun add(tag: String, text: String, level: String = "info") {
        val now = fmt.format(Date())
        val method = currentMethod
        text.lineSequence().filter { it.isNotBlank() }.forEach { raw ->
            // Strip ANSI colours; drop known core spam (Lantern
            // build-dep/DNS-race debug, sing-box endpoint-not-ready
            // repeats) — our own summary lines say the outcome.
            var line = raw.replace(Regex("\u001B\\[[0-9;]*m"), "")
            // v6.13.56: never log secrets/config private keys.
            line = line.replace(Regex(
                "(?i)(private[_ ]?key|password|token|secret|uuid|device_?password|sessionToken|apiKey|access_token|refresh_token)" +
                    "\\s*[:=]\\s*\\S+"), "$1=***")
            line = line.replace(Regex(
                "\\b(vless|vmess|trojan|ss|hysteria2|hy2|tuic|socks5?|https?|wireguard|brook|naive|shadowtls|anytls|tt|chisel)://\\S+"), "$1://***")
            line = line.replace(Regex(
                "(?i)(bearer|proxy_pass|presharedkey|authorization)" +
                    "\\s*[:= ]\\s*\\S+"), "$1 ***")
            line = line.replace(Regex(
                "(?i)\"(password|token|secret|private_key|uuid|proxy_pass)\"\\s*:\\s*\"[^\"]*\""),
                "\"$1\":\"***\"")
            // Conjure prints its Shared Secret / Representative
            // in plain text (akma log 2027-01-01) — redact the
            // value whatever separator it uses, in ALL logs.
            line = line.replace(Regex(
                "(?i)(shared secret|representative|covert\\w*|" +
                    "phantom|secret)\\b[^A-Za-z0-9+/=]{0,4}" +
                    "[A-Za-z0-9+/=_-]{8,}"), "$1 ***")
            line = line.replace(Regex(
                "(?i)(shared secret|representative)\\s*[:=].*"),
                "$1 ***")
            // i2pd SSU2 prints the user's external IP + tokens;
            // never show them in the user log (akma log).
            if (line.contains("SSU2", true) ||
                line.contains("external address", true) ||
                line.contains("i2p:", true))
                line = line.replace(Regex(
                    "\\b(?!127\\.)(?!192\\.0\\.2\\.)" +
                        "(\\d{1,3}\\.){3}\\d{1,3}(:\\d+)?"),
                    "***")
            line = line.replace(Regex(
                "(?i)(token|session key|introducer)\\b" +
                    "[^A-Za-z0-9+/=]{0,4}[A-Za-z0-9+/=_-]{8,}"),
                "$1 ***")
            val spam = line.contains("endpoint is not ready yet") ||
                line.contains("build dep") ||
                line.contains("run DNS:") ||
                line.contains("got DNS:") ||
                line.contains("selected DNS resolver") ||
                line.contains("running test:") ||
                line.contains("outbound connection to") ||
                line.contains("inbound connection") ||
                line.contains("samizdat transport") ||
                line.contains("race_transport")
            if (!spam) appendLocked(LogLine(seq.incrementAndGet(),
                now, tag, level, line.take(400), method))
        }
        dirty = true
        val t = System.currentTimeMillis()
        if (t - lastPublish >= 250) publishLocked(t)
    }

    @Synchronized
    fun flush() { if (dirty) publishLocked(System.currentTimeMillis()) }

    private fun publishLocked(t: Long) {
        lastPublish = t
        dirty = false
        _flow.value = buffers.values.flatten().sortedBy { it.id }
    }

    fun app(text: String) = add("APP", text)

    /** Settings log line — ONLY whether a protocol connected or
     *  not. The reason/problem stays in that protocol's own log,
     *  never here. Always lands in the app buffer. */
    @Synchronized
    fun summary(methodFa: String, connected: Boolean) {
        appendLocked(LogLine(seq.incrementAndGet(),
            fmt.format(Date()), "APP",
            if (connected) "info" else "error",
            methodFa + if (connected) " وصل شد ✅" else " وصل نشد ❌",
            ""))
        dirty = true; publishLocked(System.currentTimeMillis())
    }
    fun vpn(text: String) = add("VPN", text)
    fun net(text: String) = add("NET", text)
    fun error(tag: String, text: String) = add(tag, text, "error")

    @Synchronized
    fun clear() {
        buffers.clear(); dirty = false; _flow.value = emptyList()
    }

    /** Protocol logs auto-clear when the app is exited;
     *  app-level lines stay for the Settings log. */
    @Synchronized
    fun clearProtocolLogs() {
        buffers.keys.removeAll { it.isNotBlank() }
        dirty = false; publishLocked(System.currentTimeMillis())
    }

    @Synchronized
    fun clearMethod(method: String) {
        buffers.remove(method)
        dirty = false; publishLocked(System.currentTimeMillis())
    }

    @Synchronized
    fun clearApp() {
        buffers.remove("")
        dirty = false; publishLocked(System.currentTimeMillis())
    }

    @Synchronized
    fun appCount(): Int = buffers[""]?.size ?: 0

    /** Lines of one method's own buffer ("" = app), oldest first. */
    @Synchronized
    fun linesFor(method: String): List<LogLine> =
        buffers[method]?.toList() ?: emptyList()

    /** Method ids that currently hold a log buffer. */
    @Synchronized
    fun methods(): Set<String> =
        buffers.keys.filter { it.isNotBlank() }.toSet()

    @Synchronized
    fun dump(filter: String = "ALL", method: String = "",
             appOnly: Boolean = false): String {
        val source: List<LogLine> = when {
            appOnly -> buffers[""]?.toList() ?: emptyList()
            method.isNotBlank() -> buffers[method]?.toList()
                ?: emptyList()
            else -> buffers.values.flatten().sortedBy { it.id }
        }
        return source.filter {
            filter == "ALL" || it.tag == filter ||
                (filter == "ERROR" && it.level == "error") }
            .joinToString("\n") { "${it.time} [${it.tag}] ${it.text}" }
    }

    /** Total lines across all buffers. */
    @Synchronized
    fun count(): Int = buffers.values.sumOf { it.size }
}
