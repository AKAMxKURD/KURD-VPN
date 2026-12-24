package com.kurd.vpn.core

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Last-crash recorder (v6.2.1). The user has only a phone, so when the
 * app dies the exact Java/Kotlin error must survive the process and be
 * shown (with a copy button) on the next launch instead of being lost.
 * Native (hev/core) crashes and OOM kills cannot be caught here; those
 * leave no record, which itself is a clue.
 *
 * Install once from Application.onCreate. The handler only writes a
 * small file synchronously, then always delegates to the previous
 * handler so Android's normal crash behaviour is unchanged. It must
 * never throw and never loop: every step is guarded, and a re-entry
 * flag stops recursive handling.
 */
object CrashStore {
    private const val FILE_NAME = "last_crash.txt"
    private const val MAX_CHARS = 12_000

    @Volatile private var installed = false
    @Volatile private var handling = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val appCtx = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (!handling) {
                handling = true
                try {
                    write(appCtx, thread, error)
                } catch (_: Throwable) {
                    // Recording must never mask the real crash.
                } finally {
                    handling = false
                }
            }
            // Always hand over so the process dies the normal way.
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                try {
                    android.os.Process.killProcess(android.os.Process.myPid())
                } catch (_: Throwable) {}
            }
        }
    }

    private fun write(ctx: Context, thread: Thread, error: Throwable) {
        val sw = StringWriter()
        PrintWriter(sw).use { error.printStackTrace(it) }
        val stamp = try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        } catch (_: Throwable) { "" }
        val text = buildString {
            appendLine("KURD VPN crash")
            appendLine("time: $stamp")
            appendLine("thread: ${thread.name}")
            appendLine("error: ${error.javaClass.name}: ${error.message}")
            appendLine("---")
            append(sw.toString())
        }.take(MAX_CHARS)
        File(ctx.filesDir, FILE_NAME).writeText(text)
    }

    /** Saved crash text, or "" when there is none / it cannot be read. */
    fun read(ctx: Context): String = try {
        val f = File(ctx.applicationContext.filesDir, FILE_NAME)
        if (f.isFile) f.readText().take(MAX_CHARS) else ""
    } catch (_: Throwable) { "" }

    fun clear(ctx: Context) {
        try {
            File(ctx.applicationContext.filesDir, FILE_NAME).delete()
        } catch (_: Throwable) {}
    }
}
