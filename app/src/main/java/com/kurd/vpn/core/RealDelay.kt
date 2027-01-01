package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * v6.4.0 — REAL delay test for config lists (akma: «پینگ دروغ می‌گه؛
 * بعضی‌ها پینگ می‌دن ولی وصل نمی‌شن»).
 *
 * The old list ping was a bare TCP connect to the config server: the
 * port answering says nothing about the config working. Here one
 * throwaway core instance is started with many outbounds, each behind
 * its own local SOCKS inbound, and an HTTPS request is made THROUGH
 * each config. Only a config that really carries traffic gets a
 * number; anything else is 0 (red). Xray configs batch on Xray,
 * sing-box-only configs batch on sing-box, in chunks so a weak phone
 * is not flooded. The test instance never touches the live tunnel:
 * separate ports (21xxx), separate config files, killed afterwards.
 */
object RealDelay {
    private const val BASE_PORT = 21_000
    private const val CHUNK = 8

    // One batch at a time, app-wide: every batch binds the same
    // local ports (21xxx) and writes the same delaytest.json, so
    // two overlapping batches (e.g. Outline test + v2kurd ping,
    // or a ping started, left, and started again) collide and
    // zero each other. Callers queue on this mutex instead.
    private val batchMutex = Mutex()

    /**
     * Returns map text -> real delay ms (0 = failed).
     * [scope] is "free" or "v2kurd": it picks that section's
     * engine preference (engine_<scope>) per config. Default
     * "v2kurd" keeps old callers compiling/behaving as before.
     * One bad config never zeroes its chunk: a chunk whose core
     * fails to start is bisected until the bad config is alone.
     */
    suspend fun testAll(
        ctx: Context, texts: List<String>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        scope: String = "v2kurd",
        fast: Boolean = false,
    ): Map<String, Long> = batchMutex.withLock {
        testAllLocked(ctx, texts, onProgress, scope, fast)
    }

    private suspend fun testAllLocked(
        ctx: Context, texts: List<String>,
        onProgress: (done: Int, total: Int) -> Unit,
        scope: String,
        fast: Boolean = false,
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        val out = mutableMapOf<String, Long>()
        val unique = texts.distinct()
        unique.forEach { out[it] = 0L }
        val xrayItems = mutableListOf<Pair<String, Xray.Parsed>>()
        val singItems = mutableListOf<Pair<String, SingBox.Parsed>>()
        for (t in unique) {
            ConfigValidator.validate(t)?.let { reason ->
                LogStore.error("NET",
                    "کانفیگ پیش از تست رد شد: $reason")
            }
            val engine = Engines.forConfig(
                scope.ifBlank { "v2kurd" }, t)
            val sp = if (engine == EngineId.SINGBOX) SingBox.parseAny(t) else null
            val xp = if (sp == null) Xray.parseAny(t) else null
            when {
                sp != null -> singItems += t to sp
                xp != null -> xrayItems += t to xp
                else -> SingBox.parseAny(t)?.let { singItems += t to it }
            }
        }
        val sideItems = singItems.filter {
            it.second.protocol in listOf("mieru", "sudoku", "trusttunnel") }
        singItems.removeAll(sideItems)
        var done = unique.size - xrayItems.size - singItems.size -
            sideItems.size
        onProgress(done, unique.size)
        // Fast profile (Outline ss keys): chunk 24, probe
        // semaphore 5, single 4s probe, no retry, progress
        // per finished probe instead of per chunk.
        val chunkSize = if (fast) 24 else CHUNK
        val probed = java.util.concurrent.atomic.AtomicInteger(done)
        val onProbe: () -> Unit = {
            onProgress(minOf(probed.incrementAndGet(),
                unique.size), unique.size)
        }
        for (chunk in xrayItems.chunked(chunkSize)) {
            val res = isolate(chunk) {
                xrayBatch(ctx, it, fast, onProbe) }
            out.putAll(res); done += chunk.size
            onProgress(maxOf(done, probed.get()
                .coerceAtMost(unique.size)), unique.size)
        }
        for ((text, parsed) in sideItems) {
            val port = BASE_PORT + 500
            val r = try {
                val started = SingBox.start(ctx, parsed, port,
                    deadlineMs = 30_000)
                if (started.isSuccess) httpThroughSocks(port, 8_000)
                else 0L
            } catch (e: CancellationException) { throw e }
            catch (_: Throwable) { 0L }
            finally { try { SingBox.stop() } catch (_: Throwable) {} }
            out[text] = r; done++; onProgress(done, unique.size)
        }
        for (chunk in singItems.chunked(chunkSize)) {
            val res = isolate(chunk) {
                singBatch(ctx, it, fast, onProbe) }
            out.putAll(res); done += chunk.size
            onProgress(maxOf(done, probed.get()
                .coerceAtMost(unique.size)), unique.size)
        }
        out
    }

    suspend fun testOne(
        ctx: Context, text: String, scope: String = "v2kurd",
    ): Long = testAll(ctx, listOf(text), scope = scope)[text] ?: 0L

    /**
     * Bisect isolation: [attempt] returns null when the core
     * failed to start at all (one bad outbound can kill the whole
     * batch process). Split the chunk in half and retry each
     * half; a single config that still fails is honestly 0, its
     * chunk-mates keep their real measured delays.
     */
    private suspend fun <T> isolate(
        items: List<Pair<String, T>>,
        attempt: suspend (List<Pair<String, T>>) -> Map<String, Long>?,
    ): Map<String, Long> {
        val res = attempt(items)
        if (res != null) return res
        if (items.size <= 1)
            return items.associate { it.first to 0L }
        val mid = items.size / 2
        val out = mutableMapOf<String, Long>()
        out.putAll(isolate(items.subList(0, mid), attempt))
        out.putAll(isolate(items.subList(mid, items.size), attempt))
        return out
    }

    private suspend fun httpThroughSocks(port: Int, timeoutMs: Int): Long =
        withContext(Dispatchers.IO) {
            try {
                val ms = NetTools.pingThroughSocks(port, timeoutMs = timeoutMs)
                if (ms >= 0) ms else 0L
            } catch (e: CancellationException) { throw e }
            catch (_: Throwable) { 0L }
        }

    private suspend fun probeAll(
        ports: List<Int>, fast: Boolean = false,
        onProbe: () -> Unit = {},
    ): List<Long> =
        coroutineScope {
            // Parallel real in-tunnel probes (2027-01-02):
            // fast 8 at once, normal 6; each number is a real
            // HTTPS delay THROUGH that config, never TCP ping.
            val sem = Semaphore(if (fast) 8 else 6)
            ports.map { port ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val ms = if (fast) {
                            try {
                                val m = NetTools.probeOnce(port, 4_000)
                                if (m >= 0) m else 0L
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) { 0L }
                        } else {
                            var m = httpThroughSocks(port, 6_000)
                            if (m <= 0) m = httpThroughSocks(port, 6_000)
                            m
                        }
                        onProbe()
                        ms
                    }
                }
            }.awaitAll()
        }

    private suspend fun waitSocks(
        port: Int, timeoutMs: Long, proc: Process? = null,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            // Core already dead (bad config): fail fast so bisect
            // isolation does not burn the full timeout per split.
            if (proc != null && !proc.isAlive) return false
            if (Aether.socksReady(port, 300)) return true
            delay(120)
        }
        return false
    }

    /** Null = core failed to start (caller bisects); a started
     *  core returns real per-config results, zeros included. */
    private suspend fun xrayBatch(
        ctx: Context, items: List<Pair<String, Xray.Parsed>>,
        fast: Boolean = false, onProbe: () -> Unit = {},
    ): Map<String, Long>? {
        val out = items.associate { it.first to 0L }.toMutableMap()
        if (!Xray.isInstalled(ctx) || items.isEmpty()) return out
        var proc: Process? = null
        try {
            val inbounds = JSONArray(); val outbounds = JSONArray()
            val rules = JSONArray()
            items.forEachIndexed { i, (_, parsed) ->
                val ob = JSONObject(parsed.outbound.toString())
                ob.put("tag", "out-$i")
                outbounds.put(ob)
                inbounds.put(JSONObject().put("tag", "in-$i")
                    .put("listen", "127.0.0.1").put("port", BASE_PORT + i)
                    .put("protocol", "socks")
                    .put("settings", JSONObject().put("udp", true)))
                rules.put(JSONObject().put("type", "field")
                    .put("inboundTag", JSONArray().put("in-$i"))
                    .put("outboundTag", "out-$i"))
            }
            if (items.any { Xray.needsFragment(it.second.outbound) }) {
                val frags = Xray.fragmentOutbounds()
                for (i in 0 until frags.length())
                    outbounds.put(frags.getJSONObject(i))
            }
            outbounds.put(JSONObject().put("tag", "direct")
                .put("protocol", "freedom"))
            val cfg = JSONObject()
                .put("log", JSONObject().put("loglevel", "warning"))
                .put("inbounds", inbounds).put("outbounds", outbounds)
                .put("routing", JSONObject()
                    .put("domainStrategy", "AsIs").put("rules", rules))
                // DoH by IP, not plain UDP 1.1.1.1 (poisonable).
                .put("dns", JSONObject().put("servers",
                    JSONArray().put("https://1.1.1.1/dns-query")))
            val dir = File(ctx.filesDir, "xray").apply { mkdirs() }
            Xray.ensureGeoAssets(ctx, dir)
            val file = File(dir, "delaytest.json")
            file.writeText(cfg.toString())
            val pb = ProcessBuilder(Xray.binary(ctx).absolutePath,
                "run", "-c", file.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
                .redirectOutput(File(dir, "delaytest.log"))
            pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
            proc = pb.start()
            CoreProcesses.protect(proc)
            if (!waitSocks(BASE_PORT, 6_000, proc)) return null
            delay(250)
            val results = probeAll(
                items.indices.map { BASE_PORT + it }, fast, onProbe)
            items.forEachIndexed { i, (text, _) -> out[text] = results[i] }
        } catch (e: CancellationException) {
            // Not a ping failure: the caller was cancelled.
            // (v6.13.58 log spam: «The coroutine scope left the
            // composition» repeated per chunk.)
            throw e
        } catch (t: Throwable) {
            LogStore.error("NET", "تست واقعی پینگ Xray: ${t.message}")
            return null
        } finally {
            proc?.let { CoreProcesses.unprotect(it); CoreProcesses.killTree(it) }
        }
        return out
    }

    /** Null = core failed to start (caller bisects). */
    private suspend fun singBatch(
        ctx: Context, items: List<Pair<String, SingBox.Parsed>>,
        fast: Boolean = false, onProbe: () -> Unit = {},
    ): Map<String, Long>? {
        val out = items.associate { it.first to 0L }.toMutableMap()
        if (!SingBox.isInstalled(ctx) || items.isEmpty()) return out
        var proc: Process? = null
        try {
            val inbounds = JSONArray(); val outbounds = JSONArray()
            val endpoints = JSONArray(); val rules = JSONArray()
            outbounds.put(JSONObject().put("type", "direct")
                .put("tag", "direct"))
            outbounds.put(JSONObject().put("type", "block")
                .put("tag", "block"))
            items.forEachIndexed { i, (_, parsed) ->
                var tag = "out-$i"
                if (parsed.outbound != null) {
                    val ob = JSONObject(parsed.outbound.toString())
                    // Extra outbounds (ShadowTLS carrier, JSON
                    // config extras) get unique tags per item so
                    // two configs cannot collide; detour pointers
                    // (main and extra-to-extra) are remapped.
                    val detour = ob.optString("detour")
                    ob.put("tag", tag)
                    outbounds.put(ob)
                    parsed.extra?.let { extra ->
                        val rename = mutableMapOf<String, String>()
                        for (j in 0 until extra.length()) {
                            val old = extra.getJSONObject(j)
                                .optString("tag")
                            if (old.isNotBlank())
                                rename[old] = "extra-$i-$j"
                        }
                        for (j in 0 until extra.length()) {
                            val e = JSONObject(extra.getJSONObject(j).toString())
                            rename[e.optString("tag")]
                                ?.let { e.put("tag", it) }
                            rename[e.optString("detour")]
                                ?.let { e.put("detour", it) }
                            outbounds.put(e)
                        }
                        rename[detour]?.let { ob.put("detour", it) }
                    }
                } else if (parsed.endpoint != null) {
                    val ep = JSONObject(parsed.endpoint.toString())
                    ep.put("tag", tag)
                    endpoints.put(ep)
                } else {
                    tag = "block"
                }
                inbounds.put(JSONObject().put("type", "mixed")
                    .put("tag", "in-$i").put("listen", "127.0.0.1")
                    .put("listen_port", BASE_PORT + 100 + i))
                rules.put(JSONObject().put("inbound", "in-$i")
                    .put("outbound", tag))
            }
            val cfg = JSONObject()
                .put("log", JSONObject().put("level", "warning"))
                // DoH by IP, not plain UDP 1.1.1.1 (poisonable).
                .put("dns", JSONObject().put("servers", JSONArray()
                    .put(JSONObject().put("type", "https")
                        .put("tag", "dns").put("server", "1.1.1.1")
                        .put("server_port", 443)
                        .put("path", "/dns-query")))
                    .put("final", "dns"))
                .put("inbounds", inbounds).put("outbounds", outbounds)
                .put("route", JSONObject().put("rules", rules)
                    .put("final", "direct")
                    // v6.8.4: true = netlink monitor = banned on
                    // Android, delay-test core died instantly.
                    .put("auto_detect_interface", false)
                    .put("default_domain_resolver", "dns"))
            if (endpoints.length() > 0) cfg.put("endpoints", endpoints)
            val dir = File(ctx.filesDir, "singbox").apply { mkdirs() }
            val file = File(dir, "delaytest.json")
            file.writeText(cfg.toString())
            proc = ProcessBuilder(SingBox.binary(ctx).absolutePath,
                "run", "-c", file.absolutePath)
                .directory(dir).redirectErrorStream(true)
                .redirectInput(File("/dev/null"))
                .redirectOutput(File(dir, "delaytest.log")).start()
            CoreProcesses.protect(proc)
            if (!waitSocks(BASE_PORT + 100, 6_000, proc))
                return null
            delay(250)
            val results = probeAll(
                items.indices.map { BASE_PORT + 100 + it },
                fast, onProbe)
            items.forEachIndexed { i, (text, _) -> out[text] = results[i] }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            LogStore.error("NET", "تست واقعی پینگ sing-box: ${t.message}")
            return null
        } finally {
            proc?.let { CoreProcesses.unprotect(it); CoreProcesses.killTree(it) }
        }
        return out
    }
}
