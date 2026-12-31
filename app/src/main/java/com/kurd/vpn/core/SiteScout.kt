package com.kurd.vpn.core

/** v6.13.62 Scout sites + quality lab (own code).
 * Probes YouTube/Gemini/ChatGPT THROUGH the connected tunnel SOCKS
 * (remote DNS inside tunnel via Pool.httpGetViaSocks). A site counts
 * open only on HTTP 200 with no known block/captcha marker; anything
 * else is reported honestly, never guessed. Results persist per
 * method so the quality lab can rank engines. */
object SiteScout {
    data class SiteResult(val name: String, val ok: Boolean,
        val ms: Long, val noteFa: String)

    private val sites = listOf(
        Triple("YouTube", "https://www.youtube.com/generate_204", ""),
        Triple("Gemini", "https://gemini.google.com/", "gemini"),
        Triple("ChatGPT", "https://chatgpt.com/", "chatgpt"),
    )

    private val blockMarkers = listOf(
        "not available in your country", "unsupported_country",
        "unavailable in your region", "captcha", "are you a robot",
        "verify you are human", "access denied", "403 forbidden",
    )

    fun probeAll(port: Int = Prefs.localPort): List<SiteResult> =
        sites.map { (name, url, _) ->
            val t0 = System.currentTimeMillis()
            val body = try {
                Pool.httpGetViaSocks(url, 12_000, port, probe = true)
            } catch (_: Throwable) { null }
            val ms = System.currentTimeMillis() - t0
            when {
                body == null -> SiteResult(name, false, ms,
                    "باز نشد (جواب نداد یا کشور/آی‌پی رد شد)")
                blockMarkers.any { body.contains(it, true) } ->
                    SiteResult(name, false, ms,
                        "صفحه آمد ولی محدودیت کشور/کپچا نشان داد")
                else -> SiteResult(name, true, ms, "واقعاً باز شد ✅")
            }
        }

    fun save(methodId: String, results: List<SiteResult>) {
        val enc = results.joinToString(";") {
            "${it.name}=${if (it.ok) 1 else 0}:${it.ms}"
        }
        Prefs.setStr("scout_sites_$methodId", enc)
        Prefs.setLong("scout_sites_at_$methodId",
            System.currentTimeMillis())
    }

    fun saved(methodId: String): List<SiteResult> =
        Prefs.str("scout_sites_$methodId", "").split(";")
            .mapNotNull { part ->
                val kv = part.split("=")
                if (kv.size != 2) return@mapNotNull null
                val vm = kv[1].split(":")
                val ok = vm.getOrNull(0) == "1"
                SiteResult(kv[0], ok,
                    vm.getOrNull(1)?.toLongOrNull() ?: 0L,
                    if (ok) "واقعاً باز شد ✅" else "باز نشد")
            }

    /** Quality score 0..100 from measured ping + site results.
     * -1 = not measured yet (never shown as zero). */
    fun qualityScore(methodId: String, pingMs: Long): Int {
        if (pingMs <= 0) return -1
        var score = when {
            pingMs < 120 -> 60
            pingMs < 250 -> 50
            pingMs < 450 -> 40
            pingMs < 800 -> 28
            pingMs < 1500 -> 16
            else -> 8
        }
        val s = saved(methodId)
        if (s.isNotEmpty()) score += s.count { it.ok } * 13
        else score += 20 // ping-only: neutral, sites unknown
        return score.coerceIn(0, 100)
    }
}
