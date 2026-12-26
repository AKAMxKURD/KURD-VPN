package com.kurd.vpn.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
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
    private const val CHUNK = 16

    /** Returns map text -> real delay ms (0 = failed). */
    suspend fun testAll(
        ctx: Context, texts: List<String>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        val out = mutableMapOf<String, Long>()
        val unique = texts.distinct()
        unique.forEach { out[it] = 0L }
        val xrayItems = mutableListOf<Pair<String, Xray.Parsed>>()
        val singItems = mutableListOf<Pair<String, SingBox.Parsed>>()
        for (t in unique) {
            val engine = Engines.forConfig("v2kurd", t)
            val sp = if (engine == EngineId.SINGBOX) SingBox.parseAny(t) else null
            val xp = if (sp == null) Xray.parseAny(t) else null
            when {
                sp != null -> singItems += t to sp
                xp != null -> xrayItems += t to xp
                else -> SingBox.parseAny(t)?.let { singItems += t to it }
            }
        }
        var done = unique.size - xrayItems.size - singItems.size
        onProgress(done, unique.size)
        for (chunk in xrayItems.chunked(CHUNK)) {
            val res = xrayBatch(ctx, chunk)
            out.putAll(res); done += chunk.size
            onProgress(done, unique.size)
        }
        for (chunk in singItems.chunked(CHUNK)) {
            val res = singBatch(ctx, chunk)
            out.putAll(res); done += chunk.size
            onProgress(done, unique.size)
        }
        out
    }

    suspend fun testOne(ctx: Context, text: String): Long =
        testAll(ctx, listOf(text))[text] ?: 0L

    private suspend fun httpThroughSocks(port: Int, timeoutMs: Int): Long =
        withContext(Dispatchers.IO) {
            try {
                val proxy = Proxy(Proxy.Type.SOCKS,
                    InetSocketAddress("127.0.0.1", port))
                val t0 = System.currentTimeMillis()
                val conn = URL("https://www.gstatic.com/generate_204")
                    .openConnection(proxy) as HttpURLConnection
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.requestMethod = "HEAD"
                conn.instanceFollowRedirects = false
                val code = conn.responseCode
                conn.disconnect()
                if (code == 204 || code == 200)
                    System.currentTimeMillis() - t0 else 0L
            } catch (_: Throwable) { 0L }
        }

    private suspend fun probeAll(ports: List<Int>): List<Long> =
        coroutineScope {
            val sem = Semaphore(3) // max 3 heavy probes at once (weak phone/network)
            ports.map { port ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        var ms = httpThroughSocks(port, 6_000)
                        if (ms <= 0) ms = httpThroughSocks(port, 6_000)
                        ms
                    }
                }
            }.awaitAll()
        }

    private suspend fun waitSocks(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (Aether.socksReady(port, 300)) return true
            delay(120)
        }
        return false
    }

    private suspend fun xrayBatch(
        ctx: Context, items: List<Pair<String, Xray.Parsed>>,
    ): Map<String, Long> {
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
                .put("dns", JSONObject().put("servers",
                    JSONArray().put("1.1.1.1")))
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
            if (!waitSocks(BASE_PORT, 6_000)) return out
            delay(250)
            val results = probeAll(items.indices.map { BASE_PORT + it })
            items.forEachIndexed { i, (text, _) -> out[text] = results[i] }
        } catch (t: Throwable) {
            LogStore.error("NET", "تست واقعی پینگ Xray: ${t.message}")
        } finally {
            proc?.let { CoreProcesses.killTree(it) }
        }
        return out
    }

    private suspend fun singBatch(
        ctx: Context, items: List<Pair<String, SingBox.Parsed>>,
    ): Map<String, Long> {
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
                    // ShadowTLS detour points at its carrier tag; keep
                    // the carrier but rename both consistently.
                    val detour = ob.optString("detour")
                    ob.put("tag", tag)
                    outbounds.put(ob)
                    parsed.extra?.let { extra ->
                        for (j in 0 until extra.length()) {
                            val e = JSONObject(extra.getJSONObject(j).toString())
                            if (e.optString("tag") == detour)
                                e.put("tag", "carrier-$i")
                            outbounds.put(e)
                        }
                        if (detour.isNotBlank())
                            ob.put("detour", "carrier-$i")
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
                .put("dns", JSONObject().put("servers", JSONArray()
                    .put(JSONObject().put("type", "udp").put("tag", "dns")
                        .put("server", "1.1.1.1"))).put("final", "dns"))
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
            if (!waitSocks(BASE_PORT + 100, 6_000)) return out
            delay(250)
            val results = probeAll(items.indices.map { BASE_PORT + 100 + it })
            items.forEachIndexed { i, (text, _) -> out[text] = results[i] }
        } catch (t: Throwable) {
            LogStore.error("NET", "تست واقعی پینگ sing-box: ${t.message}")
        } finally {
            proc?.let { CoreProcesses.killTree(it) }
        }
        return out
    }
}
