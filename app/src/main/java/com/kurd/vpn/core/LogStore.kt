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
 * In-memory log. v2 lag fix: cap 500 lines (was 2000) and publish at most
 * every 250 ms instead of copying the whole list on every core line.
 */
object LogStore {
    private const val MAX = 500
    private val lines = ArrayDeque<LogLine>()
    private val _flow = MutableStateFlow<List<LogLine>>(emptyList())
    val flow: StateFlow<List<LogLine>> = _flow.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val seq = AtomicLong(0)
    @Volatile private var lastPublish = 0L
    @Volatile private var dirty = false
    /** v6.9.0: protocol whose log new lines belong to (set by the
     *  service/UI when a protocol starts/tests). Per-protocol logs
     *  never mix; app lines keep method="". */
    @Volatile var currentMethod: String = ""

    @Synchronized
    fun add(tag: String, text: String, level: String = "info") {
        val now = fmt.format(Date())
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            if (lines.size >= MAX) lines.removeFirst()
            lines.addLast(LogLine(seq.incrementAndGet(), now, tag, level, line.take(400), currentMethod))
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
        _flow.value = lines.toList()
    }

    fun app(text: String) = add("APP", text)

    /** v6.13.0 (akma): Settings log line — ONLY whether a protocol
     *  connected or not. The reason/problem stays in that
     *  protocol's own log, never here. */
    @Synchronized
    fun summary(methodFa: String, connected: Boolean) {
        if (lines.size >= MAX) lines.removeFirst()
        lines.addLast(LogLine(seq.incrementAndGet(),
            fmt.format(Date()), "APP",
            if (connected) "info" else "error",
            methodFa + if (connected) ": وصل شد ✅" else ": وصل نشد ❌",
            ""))
        dirty = true; publishLocked(System.currentTimeMillis())
    }
    fun vpn(text: String) = add("VPN", text)
    fun net(text: String) = add("NET", text)
    fun error(tag: String, text: String) = add(tag, text, "error")

    @Synchronized
    fun clear() { lines.clear(); dirty = false; _flow.value = emptyList() }

    /** v6.9.0: protocol logs auto-clear when the app is exited;
     *  app-level lines stay for the Settings log. */
    @Synchronized
    fun clearProtocolLogs() {
        lines.removeAll { it.method.isNotBlank() }
        dirty = false; _flow.value = lines.toList()
    }

    @Synchronized
    fun clearMethod(method: String) {
        lines.removeAll { it.method == method }
        dirty = false; _flow.value = lines.toList()
    }

    @Synchronized
    fun clearApp() {
        lines.removeAll { it.method.isBlank() }
        dirty = false; _flow.value = lines.toList()
    }

    @Synchronized
    fun appCount(): Int = lines.count { it.method.isBlank() }

    @Synchronized
    fun dump(filter: String = "ALL", method: String = "",
             appOnly: Boolean = false): String =
        lines.filter {
            (if (appOnly) it.method.isBlank()
             else method.isBlank() || it.method == method) &&
            (filter == "ALL" || it.tag == filter || (filter == "ERROR" && it.level == "error")) }
            .joinToString("\n") { "${it.time} [${it.tag}] ${it.text}" }

    @Synchronized
    fun count(): Int = lines.size
}
