package com.kurd.vpn.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * App-level background scope (v6.13.58 fix, akma: Outline fetched
 * 23 keys, then navigating away cancelled the real test and no
 * config was ever delivered; log repeated «تست واقعی پینگ Xray:
 * The coroutine scope left the composition»).
 *
 * Long work (config fetch, real-delay ping, subscription/feed
 * update) must NOT run in rememberCoroutineScope(): that scope
 * dies with the composition, so leaving the section cancels the
 * job mid-test and its result is lost. Jobs launched here live
 * for the whole process, hold the silent foreground service via
 * [TaskFg] so Android/Samsung does not kill the process while
 * the user is in another section or another app, and deliver
 * their result to app-level state / Prefs, so coming back shows
 * the live or final state.
 *
 * [tryLaunch] adds a per-key single-run guard that also lives
 * outside any composition: leaving and returning cannot start a
 * second copy of a job that is still running.
 */
object AppScope {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _running = MutableStateFlow<Set<String>>(emptySet())
    /** Keys of guarded jobs currently running (for busy UI). */
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    fun isRunning(key: String): Boolean = key in _running.value

    /**
     * Launch [block] on the app scope, holding [TaskFg] with
     * [label] for its whole life. Uncaught failures are logged,
     * never crash the process; cancellation is rethrown as-is.
     */
    fun launch(
        label: String,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        val held = TaskFg.acquire(null, label)
        return scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                LogStore.error("APP", "کار پس‌زمینه خطا داد: " +
                    (t.message ?: t.javaClass.simpleName))
            } finally {
                if (held) TaskFg.release()
            }
        }
    }

    /**
     * Like [launch], but only one job per [key] at a time.
     * Returns false (and starts nothing) when that key is
     * already running — including when the first run was
     * started from a screen the user has since left.
     */
    fun tryLaunch(
        key: String,
        label: String,
        block: suspend CoroutineScope.() -> Unit,
    ): Boolean {
        var started = false
        _running.update { cur ->
            if (key in cur) cur else { started = true; cur + key }
        }
        if (!started) return false
        launch(label) {
            try {
                block()
            } finally {
                _running.update { it - key }
            }
        }
        return true
    }
}
