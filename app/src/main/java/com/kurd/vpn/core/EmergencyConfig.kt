package com.kurd.vpn.core

import android.util.Base64
import org.json.JSONObject
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.net.ssl.HttpsURLConnection

/**
 * Signed emergency config (own code, Archa item 2): a small
 * JSON file fetched when filtering changes, so a method can
 * be fixed without a full app update. Safety rules, hard:
 *  - Only OUR config is accepted: Ed25519 signature checked
 *    against the public key embedded below. The PRIVATE key
 *    never lives in the app or the public repo; Akam keeps it
 *    offline and only publishes the signed file.
 *  - Older/equal version is rejected (anti-rollback).
 *  - It can only set a small whitelist of plain settings
 *    (bridge lines, domain lists, front names). It can never
 *    download code/engines or run anything.
 * Until Akam generates the keypair and the public key is
 * embedded in a build, this stays inert and says so in log.
 */
object EmergencyConfig {
    // Base64 X.509 Ed25519 public key. Empty until Akam's
    // keypair exists; private half stays with him offline.
    private const val PUBLIC_KEY_B64 = ""
    private const val URL_HOT =
        "https://raw.githubusercontent.com/AKAMxKURD/" +
            "KURD-VPN/main/hot.json"

    fun isArmed(): Boolean = PUBLIC_KEY_B64.isNotBlank()

    /** Fetch + verify + apply. Returns Persian status. */
    fun fetchAndApply(): String {
        if (!isArmed()) {
            LogStore.net("کانفیگ اضطراری: هنوز کلید عمومی " +
                "داخل برنامه نیست؛ غیرفعال است")
            return "هنوز فعال نشده"
        }
        val body = try {
            val conn = URL(URL_HOT).openConnection()
                as HttpsURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.inputStream.bufferedReader().readText()
        } catch (e: Throwable) {
            return "گرفتن کانفیگ اضطراری نشد: ${e.message}"
        }
        return applySigned(body)
    }

    /** Verify envelope {version, settings, sig}; sig is
     *  Ed25519 over "version\nsettings-json". */
    fun applySigned(body: String): String {
        if (!isArmed()) return "هنوز فعال نشده"
        val root = try { JSONObject(body) } catch (_: Throwable) {
            return "کانفیگ اضطراری خوانا نیست؛ رد شد"
        }
        val version = root.optLong("version", -1L)
        val settings = root.optJSONObject("settings")
            ?: return "کانفیگ اضطراری تنظیمات ندارد؛ رد شد"
        val sigB64 = root.optString("sig", "")
        if (version <= Prefs.long("hot_version", 0L))
            return "کانفیگ اضطراری قدیمی است؛ رد شد"
        val ok = try {
            val key = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(
                    Base64.decode(PUBLIC_KEY_B64, Base64.DEFAULT)))
            val sig = Signature.getInstance("Ed25519")
            sig.initVerify(key)
            sig.update("$version\n$settings"
                .toByteArray(Charsets.UTF_8))
            sig.verify(Base64.decode(sigB64, Base64.DEFAULT))
        } catch (e: Throwable) {
            LogStore.error("NET", "کانفیگ اضطراری: بررسی " +
                "امضا نشد (${e.javaClass.simpleName})؛ رد شد")
            false
        }
        if (!ok) return "امضای کانفیگ اضطراری درست نیست؛ رد شد"
        // Whitelist only — plain strings/lists, nothing else.
        fun lines(name: String): String {
            val arr = settings.optJSONArray(name)
                ?: return ""
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty() && v.length < 500) out += v
            }
            return out.joinToString("\n")
        }
        lines("webtunnel_bridges").takeIf { it.isNotBlank() }
            ?.let { Prefs.setStr("hot_webtunnel_bridges", it) }
        lines("tg_domains").takeIf { it.isNotBlank() }
            ?.let { Prefs.setStr("hot_tg_domains", it) }
        lines("moat_fronts").takeIf { it.isNotBlank() }
            ?.let { Prefs.setStr("hot_moat_fronts", it) }
        settings.optString("firefox_server_host", "")
            .trim().takeIf { it.matches(
                Regex("^[a-z0-9.-]+$")) }
            ?.let { Prefs.setStr("hot_firefox_host", it) }
        Prefs.setLong("hot_version", version)
        LogStore.net("کانفیگ اضطراری نسخهٔ $version با امضای " +
            "درست اعمال شد (فقط تنظیمات محدود)")
        return "کانفیگ اضطراری $version اعمال شد"
    }
}
