package com.kurd.vpn.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class LogLine(val id: Long, val time: String, val tag: String, val level: String, val text: String)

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

    @Synchronized
    fun add(tag: String, text: String, level: String = "info") {
        val now = fmt.format(Date())
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            if (lines.size >= MAX) lines.removeFirst()
            lines.addLast(LogLine(seq.incrementAndGet(), now, tag, level, line.take(400)))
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
    fun vpn(text: String) = add("VPN", text)
    fun net(text: String) = add("NET", text)
    fun error(tag: String, text: String) = add(tag, text, "error")

    @Synchronized
    fun clear() { lines.clear(); dirty = false; _flow.value = emptyList() }

    @Synchronized
    fun dump(filter: String = "ALL"): String =
        lines.filter { filter == "ALL" || it.tag == filter || (filter == "ERROR" && it.level == "error") }
            .joinToString("\n") { "${it.time} [${it.tag}] ${it.text}" }

    @Synchronized
    fun count(): Int = lines.size
}
