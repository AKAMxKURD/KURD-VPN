package com.kurd.vpn.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogLine(val time: String, val tag: String, val level: String, val text: String)

object LogStore {
    private const val MAX = 2000
    private val lines = ArrayDeque<LogLine>()
    private val _flow = MutableStateFlow<List<LogLine>>(emptyList())
    val flow: StateFlow<List<LogLine>> = _flow.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(tag: String, text: String, level: String = "info") {
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            if (lines.size >= MAX) lines.removeFirst()
            lines.addLast(LogLine(fmt.format(Date()), tag, level, line.take(600)))
        }
        _flow.value = lines.toList()
    }
    fun app(text: String) = add("APP", text)
    fun vpn(text: String) = add("VPN", text)
    fun net(text: String) = add("NET", text)
    fun error(tag: String, text: String) = add(tag, text, "error")

    @Synchronized
    fun clear() { lines.clear(); _flow.value = emptyList() }

    @Synchronized
    fun dump(filter: String = "ALL"): String =
        lines.filter { filter == "ALL" || it.tag == filter || (filter == "ERROR" && it.level == "error") }
            .joinToString("\n") { "${it.time} [${it.tag}] ${it.text}" }
}
