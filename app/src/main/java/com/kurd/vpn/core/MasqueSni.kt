package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * v6.13.6 (akma): clean-SNI finder/rotation for the MASQUE family.
 *
 * Mechanism learned from Bridge-app (src/main/warp.ts + snilist.ts,
 * GPL-3.0) and reimplemented in our own code: filtering learns the
 * server name (SNI) a MASQUE tunnel shows and cuts it later, so
 * candidate names are really tested on the user's own network
 * (TLS handshake to a Cloudflare edge address carrying that name),
 * the clean ones are kept, and the connect order rotates to the
 * next clean name when one is cut. www.chess.com — proven on
 * akma's phone — always stays first unless it was recently cut.
 */
object MasqueSni {
    /** Candidate names, best first. chess/chatgpt are the proven
     *  pair; the rest are well-known sites served by Cloudflare. */
    val candidates: List<String> = listOf(
        "www.chess.com", "chatgpt.com", "stackoverflow.com",
        "www.riotgames.com", "nodejs.org", "www.hubspot.com",
        "openai.com", "www.leagueoflegends.com", "getbootstrap.com",
        "www.ikea.com", "www.shopify.com", "leetcode.com",
        "lichess.org", "react.dev", "www.roblox.com",
        "www.gsmarena.com", "www.speedtest.net", "www.adidas.com",
        "playvalorant.com", "www.freecodecamp.org", "www.paypal.com",
        "codepen.io", "www.unicef.org", "www.linkedin.com",
        "vuejs.org", "api.chess.com", "www.cloudflare.com",
        "cdn.cloudflare.com", "one.one.one.one",
    )

    private const val CUT_FORGET_MS = 6L * 3600_000

    fun cleanNames(): List<String> =
        Prefs.str("masque_sni_clean", "").split(",")
            .map { it.trim() }.filter { it.isNotEmpty() }

    private fun cutAt(): Map<String, Long> =
        Prefs.str("masque_sni_cut", "").split(",")
            .mapNotNull {
                val kv = it.split("=")
                if (kv.size == 2) kv[0] to (kv[1].toLongOrNull() ?: 0)
                else null
            }.toMap()

    fun recentlyCut(name: String): Boolean {
        val at = cutAt()[name] ?: return false
        return System.currentTimeMillis() - at < CUT_FORGET_MS
    }

    /** True when the plain internet answers at all right now:
     *  a TCP connect to any of three public resolver addresses.
     *  Used so a dead connection (airplane mode, no signal, kill
     *  switch blackhole) never brands a clean SNI as "cut". */
    fun hasInternet(): Boolean {
        val targets = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val threads = targets.map { ip ->
            Thread {
                try {
                    Socket().use {
                        it.connect(InetSocketAddress(ip, 443), 1_500)
                    }
                    ok.set(true)
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
        }
        val deadline = System.currentTimeMillis() + 1_800
        for (t in threads) {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 0) break
            try { t.join(remain) } catch (_: Exception) {}
            if (ok.get()) break
        }
        return ok.get()
    }

    /** Mark a name as cut (connect failed with it first); it moves
     *  to the back of the order for a few hours, never deleted.
     *  Never marks when there is no internet: that failure says
     *  nothing about the name. [internetOk] lets a caller that
     *  already knows the network state skip the probe. */
    fun markCut(name: String, internetOk: Boolean? = null) {
        if (name.isBlank()) return
        if (internetOk == false ||
            (internetOk == null && !hasInternet())) {
            LogStore.net("اسم سرور ماسک $name علامت نخورد؛ " +
                "اینترنت الان جواب نمی‌دهد و قطع شدن اسم ثابت نشد")
            return
        }
        val now = System.currentTimeMillis()
        val kept = cutAt().filterValues { now - it < CUT_FORGET_MS }
            .toMutableMap()
        kept[name] = now
        Prefs.setStr("masque_sni_cut",
            kept.entries.joinToString(",") { "${it.key}=${it.value}" })
        LogStore.net("اسم سرور ماسک $name قطع‌شده علامت خورد؛ " +
            "اسم تمیز بعدی اول می‌آید")
    }

    /** Connect order for --masque-sni: proven chess first (unless
     *  recently cut), then chatgpt, then finder-clean names, then
     *  the rest; recently-cut names go last. */
    fun order(): List<String> {
        val base = (listOf("www.chess.com", "chatgpt.com") +
            cleanNames() + candidates).distinct()
        val (cut, ok) = base.partition { recentlyCut(it) }
        return ok + cut
    }

    fun orderArg(): String = order().take(8).joinToString(",")

    data class Result(
        val clean: List<Pair<String, Long>>,
        val tested: Int,
        val message: String,
    )

    /** Real test: TLS handshake to a Cloudflare edge address with
     *  each candidate as SNI. A name the filter cuts fails the
     *  handshake (reset/timeout); a clean name completes it. The
     *  edge address is the saved clean IP when there is one. */
    suspend fun find(
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Result = withContext(Dispatchers.IO) {
        val edge = Prefs.str("clean_ip_best", "").trim()
            .ifBlank { "162.159.192.1" }
        val sem = Semaphore(6)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val results = candidates.map { name ->
            async {
                sem.withPermit {
                    val ms = testName(edge, name)
                    onProgress(done.incrementAndGet(), candidates.size)
                    name to ms
                }
            }
        }.awaitAll()
        val clean = results.filter { it.second > 0 }
            .sortedBy { it.second }
        if (clean.isNotEmpty()) {
            // Keep proven order: chess/chatgpt first when clean,
            // then the rest fastest-first.
            val proven = clean.filter {
                it.first in listOf("www.chess.com", "chatgpt.com") }
            val rest = clean.filter {
                it.first !in listOf("www.chess.com", "chatgpt.com") }
            Prefs.setStr("masque_sni_clean",
                (proven + rest).joinToString(",") { it.first })
            Prefs.setLong("masque_sni_found_at",
                System.currentTimeMillis())
        }
        Result(clean, candidates.size, when {
            clean.isEmpty() ->
                "هیچ اسم تمیزی پیدا نشد؛ اینترنت را چک کن و دوباره بزن. " +
                    "اسم‌های قبلی سر جایشان ماندند."
            else -> "${clean.size} اسم تمیز پیدا شد و ذخیره شد؛ " +
                "ماسک از این به بعد با همین‌ها وصل می‌شود و اگر یکی " +
                "قطع شد خودش می‌رود سراغ بعدی."
        })
    }

    private fun testName(edge: String, name: String): Long = try {
        val t0 = System.currentTimeMillis()
        val raw = Socket()
        raw.connect(InetSocketAddress(edge, 443), 4_000)
        raw.soTimeout = 4_000
        val ssl = SSLContext.getDefault().socketFactory
            .createSocket(raw, name, 443, true) as SSLSocket
        ssl.sslParameters = ssl.sslParameters.apply {
            serverNames = listOf(SNIHostName(name))
            // The edge certificate is for Cloudflare names, not
            // this SNI; we test whether the handshake survives
            // filtering, not the certificate. No traffic is sent.
            endpointIdentificationAlgorithm = null
        }
        ssl.startHandshake()
        val ms = System.currentTimeMillis() - t0
        ssl.close()
        ms.coerceAtLeast(1)
    } catch (_: Exception) {
        -1L
    }
}
