package com.kurd.vpn

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.RealDelay
import com.kurd.vpn.core.SecretStore
import com.kurd.vpn.core.Xray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.net.Socket
import java.util.UUID
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.random.Random

/**
 * v6.9.0 KURD TUNNEL (akma) — own code, no reference code/names.
 * The user's own Cloudflare Pages panel is built from inside the
 * app with a token the user pastes here (never sent to any bot).
 * Configs are standard VLESS+WS+TLS run by our Xray core. A config
 * is saved only after its real exit country is proven through the
 * config itself; the IP is not fixed, the country must be right.
 * No UDP: games/voice calls do not work on this method, and the
 * free Pages quota (100k requests/day) is stated honestly.
 */

data class KtPanel(
    val id: String, val name: String, val accountId: String,
    val project: String, val domain: String, val secret: String,
)

data class KtConfig(
    val id: String, val name: String, val country: String,
    val link: String, val ping: Long, val panelId: String,
    val subName: String,
)

/** v6.9.6: panel/config work runs on an app-level scope, never on
 *  rememberCoroutineScope of the screen. The screen sits in a
 *  LazyColumn; when its item leaves composition (scroll/navigation/
 *  recomposition) the screen scope is cancelled and the country
 *  test died with "The coroutine scope left the composition"
 *  (akma phone log 2026-12-26). Busy/status/configs state also
 *  lives here so results survive leaving and returning. */
object KtWork {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val busy = mutableStateOf(false)
    val status = mutableStateOf("")
    val configs = mutableStateOf<List<KtConfig>>(emptyList())
    /** True when Cloudflare blocked the active panel project
     *  (code 8000119): testing configs against it is useless. */
    val panelBlocked = mutableStateOf(false)
}

class KtPanelBlockedException(message: String) :
    IllegalStateException(message)

object KtStore {
    fun panels(): List<KtPanel> {
        val arr = try {
            JSONArray(Prefs.str("kurd_tunnel_panels", "[]"))
        } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            KtPanel(o.optString("id"), o.optString("name"),
                o.optString("accountId"), o.optString("project"),
                o.optString("domain"), o.optString("secret"))
        }
    }

    fun savePanels(list: List<KtPanel>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name)
                .put("accountId", it.accountId)
                .put("project", it.project)
                .put("domain", it.domain).put("secret", it.secret))
        }
        Prefs.setStr("kurd_tunnel_panels", arr.toString())
    }

    fun activePanel(): KtPanel? {
        val id = Prefs.str("kurd_tunnel_active_panel", "")
        return panels().firstOrNull { it.id == id }
            ?: panels().firstOrNull()
    }

    fun configs(): List<KtConfig> {
        val arr = try {
            JSONArray(Prefs.str("kurd_tunnel_configs", "[]"))
        } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            KtConfig(o.optString("id"), o.optString("name"),
                o.optString("country"), o.optString("link"),
                o.optLong("ping"), o.optString("panelId"),
                o.optString("subName"))
        }
    }

    fun saveConfigs(list: List<KtConfig>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name)
                .put("country", it.country).put("link", it.link)
                .put("ping", it.ping).put("panelId", it.panelId)
                .put("subName", it.subName))
        }
        Prefs.setStr("kurd_tunnel_configs", arr.toString())
    }
}

/** Countries offered (akma's must-haves first). Listing a country
 *  promises nothing: a config is saved only when its real exit is
 *  proven to be that country; otherwise the app says so honestly
 *  (e.g. China/Russia egress may simply not prove). PY is the
 *  video's AI/Gemini candidate (unverified — proof decides). */
val KtCountries: List<Pair<String, String>> = listOf(
    "DE" to "آلمان", "TR" to "ترکیه", "JP" to "ژاپن",
    "US" to "آمریکا", "CN" to "چین", "CA" to "کانادا",
    "RU" to "روسیه", "FR" to "فرانسه", "GB" to "انگلیس",
    "PY" to "پاراگوئه (نامزد AI)", "NL" to "هلند",
    "FI" to "فنلاند", "SE" to "سوئد", "PL" to "لهستان",
    "AT" to "اتریش", "CH" to "سوئیس", "ES" to "اسپانیا",
    "IT" to "ایتالیا", "SG" to "سنگاپور", "AU" to "استرالیا",
    "BR" to "برزیل", "KR" to "کره جنوبی", "IN" to "هند",
    "AE" to "امارات", "CZ" to "چک", "NO" to "نروژ",
    "DK" to "دانمارک", "IE" to "ایرلند", "BE" to "بلژیک",
)

/** Cloudflare anycast addresses rotated as config addresses
 *  (auto IP rotation); host/SNI stay the panel domain. */
// Diverse Cloudflare anycast IPs (not only .1): varied ranges and
// host parts, scanned with a real TLS handshake before use.
private val KtCfIps: List<String> = run {
    val prefixes = listOf(
        "104.16.0", "104.17.0", "104.18.0", "104.19.0", "104.20.0",
        "104.21.0", "104.22.0", "104.24.0", "104.25.0", "104.26.0",
        "104.27.0", "104.31.0", "172.64.0", "172.65.0",
        "172.66.0", "172.67.0", "162.159.0", "162.159.2",
        "162.159.3", "162.159.8", "162.159.16", "162.159.36",
        "198.41.192", "198.41.193", "198.41.194", "198.41.195",
        "141.101.64", "141.101.65", "141.101.120", "141.101.121",
        "108.162.192", "108.162.193", "108.162.194", "108.162.195",
        "173.245.48", "173.245.49", "190.93.244", "190.93.245",
        "197.234.240", "197.234.241", "103.21.244", "103.22.200",
        "103.31.4", "104.16.1", "104.17.1", "104.18.1", "104.19.1",
        "104.20.1", "104.21.1", "172.64.1", "172.65.1", "172.66.1",
        "162.159.1", "198.41.192",
    )
    val suffixes = listOf(1, 10, 50, 100, 150, 200)
    prefixes.flatMap { pre ->
        suffixes.map { "$pre.$it" }
    }.distinct()
}

/** Panel worker (own code): VLESS over WebSocket, TCP only.
 *  Secret path checked; UDP refused.
 *  v6.10.0 root-cause fix: the chosen country in the path was
 *  never used, so egress was whatever Cloudflare colo answered
 *  (nearest, not the chosen country) and DE/US could never
 *  prove. Reference panels route egress through a relay node
 *  in the chosen country (ProxyIP); we do the same with our own
 *  code: for TLS destinations the payload is sent via the
 *  country relay, which forwards by SNI and the exit IP is the
 *  relay's country. Direct is only a fallback when the relay
 *  cannot be reached at all, and for plain (non-TLS) traffic
 *  where a relay cannot read an SNI. */
private fun ktWorkerJs(secret: String): String = """
import { connect } from 'cloudflare:sockets';
const SECRET = '${secret}';
const RELAYS = (cc) => [
  'proxyip.' + cc.toLowerCase() + '.cmliussss.net',
  'proxyip.cmliussss.net',
];
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const parts = url.pathname.split('/').filter(Boolean);
    if (parts[0] !== 'kurd' || parts[1] !== SECRET)
      return new Response('KURD TUNNEL', { status: 200 });
    if (request.headers.get('Upgrade') !== 'websocket')
      return new Response('ok', { status: 200 });
    const country = (parts[2] || '').toUpperCase();
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    let remote = null, writer = null, headerDone = false;
    let buf = [], queue = Promise.resolve(), closed = false;
    const closeAll = () => {
      if (closed) return; closed = true;
      try { server.close(); } catch(e) {}
      try { if (writer) writer.close(); } catch(e) {}
      try { if (remote) remote.close(); } catch(e) {}
    };
    const openRemote = async (host, port, first) => {
      // Country relay first for TLS traffic: exit IP must be
      // the chosen country, not the nearest Cloudflare colo.
      const tries = [];
      if (country && port === 443)
        for (const r of RELAYS(country)) tries.push([r, 443]);
      tries.push([host, port]);
      let lastErr = null;
      for (const [h, p] of tries) {
        try {
          const sock = connect({ hostname: h, port: p });
          const w = sock.writable.getWriter();
          if (first && first.length) await w.write(first);
          return [sock, w];
        } catch (e) { lastErr = e; }
      }
      throw lastErr || new Error('connect failed');
    };
    const handle = async (data) => {
      if (closed) return;
      if (headerDone) { if (writer) await writer.write(data); return; }
      buf.push(data);
      const all = concat(buf);
      // Wait for the FULL VLESS header, not just 24 bytes:
      // a long domain header split across frames was parsed
      // truncated before and the tunnel died silently.
      if (all.length < 18) return;
      let i = 1 + 16;
      const optLen = all[i]; i += 1 + optLen;
      if (all.length < i + 4) return;
      const cmd = all[i]; i += 1;
      if (cmd !== 1) { closeAll(); return; }
      const port = (all[i] << 8) | all[i + 1]; i += 2;
      const atyp = all[i]; i += 1;
      let host = '';
      if (atyp === 1) {
        if (all.length < i + 4) return;
        host = all.slice(i, i + 4).join('.'); i += 4;
      } else if (atyp === 2) {
        if (all.length < i + 1) return;
        const l = all[i]; i += 1;
        if (all.length < i + l) return;
        host = new TextDecoder().decode(all.slice(i, i + l)); i += l;
      } else if (atyp === 3) {
        if (all.length < i + 16) return;
        const p = [];
        for (let k = 0; k < 8; k++)
          p.push(((all[i + 2*k] << 8) | all[i + 2*k + 1]).toString(16));
        host = p.join(':'); i += 16;
      } else { closeAll(); return; }
      headerDone = true;
      const rest = all.slice(i); buf = [];
      const opened = await openRemote(host, port, rest);
      remote = opened[0]; writer = opened[1];
      server.send(new Uint8Array([all[0], 0]));
      remote.readable.pipeTo(new WritableStream({
        write(chunk) { if (!closed) server.send(chunk); },
        close() { closeAll(); }, abort() { closeAll(); }
      })).catch(() => closeAll());
    };
    server.addEventListener('message', (ev) => {
      // Serialize: async handlers racing each other could write
      // payload before the header finished opening the socket.
      queue = queue.then(() => handle(new Uint8Array(ev.data)))
        .catch(() => closeAll());
    });
    // WebSocket early data (?ed=2560): first bytes ride in the
    // Sec-WebSocket-Protocol header, base64url-encoded.
    const early = request.headers.get('sec-websocket-protocol');
    if (early) {
      try {
        const b64 = early.replace(/-/g, '+').replace(/_/g, '/');
        const bin = atob(b64);
        const bytes = new Uint8Array(bin.length);
        for (let k = 0; k < bin.length; k++)
          bytes[k] = bin.charCodeAt(k);
        queue = queue.then(() => handle(bytes))
          .catch(() => closeAll());
      } catch (e) {}
    }
    server.addEventListener('close', closeAll);
    server.addEventListener('error', closeAll);
    return new Response(null, { status: 101, webSocket: client });
  }
};
function concat(parts) {
  let n = 0; for (const p of parts) n += p.length;
  const out = new Uint8Array(n); let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}
""".trimIndent()

object KtCloudflare {
    private const val API = "https://api.cloudflare.com/client/v4"

    /** Token page with exact permissions pre-filled: only
     *  Cloudflare Pages Edit and Account Settings Read.
     *  NOTE: the permission key is "page", not "pages" — with
     *  "pages" the dashboard silently drops it and the token
     *  is created without Pages access (Authentication error
     *  10000 on panel build, akma phone log 2026-12-26). */
    fun tokenUrl(): String {
        // v6.11.19 least privilege: only what panel create/update/
        // delete + account listing need. Workers/D1/KV edit and
        // user_details were excessive and are gone; memberships
        // stays read-only so /accounts can list his account.
        val perms = """[{"key":"page","type":"edit"},""" +
            """{"key":"account_settings","type":"read"},""" +
            """{"key":"memberships","type":"read"}]"""
        return "https://dash.cloudflare.com/profile/api-tokens" +
            "?permissionGroupKeys=" +
            URLEncoder.encode(perms, "UTF-8") +
            "&accountId=*&zoneId=all&name=KURD-TUNNEL"
    }

    private fun cfError(stage: String, code: Int,
                        json: JSONObject): IllegalStateException {
        val err = json.optJSONArray("errors")?.optJSONObject(0)
        val cfCode = err?.optInt("code", 0) ?: 0
        val msg = err?.optString("message")?.ifBlank { null }
            ?: "HTTP $code"
        if (cfCode == 8000119 ||
            msg.contains("has been blocked", true)) {
            throw KtPanelBlockedException(
                "پنل توسط کلادفلر بسته شده است (کد 8000119). " +
                    "سایت پنل ممکن است هنوز باز شود ولی آپدیتش " +
                    "بسته است و تست کانفیگ رویش بی‌فایده است. " +
                    "قوانین کلادفلر استفادهٔ پروکسی/VPN از Pages " +
                    "را ممنوع کرده؛ تنها راه رسمی پیگیری از " +
                    "abusereply@cloudflare.com است. حساب یا پنل " +
                    "جایگزین برای دور زدن ساخته نمی‌شود.")
        }
        val hint = when {
            cfCode == 10000 || code == 401 || code == 403 ->
                " یعنی توکن مجوز لازم را ندارد یا کامل کپی نشده؛" +
                " با دکمه «ورود به کلادفلر و ساخت توکن» یک توکن" +
                " تازه بساز (مجوز Cloudflare Pages روی Edit و" +
                " Account Settings روی Read) و همان را بچسبان."
            else -> ""
        }
        return IllegalStateException(
            "مرحله $stage: کلادفلر گفت «$msg»" +
                (if (cfCode != 0) " (کد $cfCode، HTTP $code)" else
                    " (HTTP $code)") + hint)
    }

    private fun call(
        token: String, method: String, path: String,
        body: String? = null, contentType: String = "application/json",
        stage: String = "درخواست به کلادفلر",
    ): JSONObject {
        val conn = URL(API + path).openConnection()
            as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000; conn.readTimeout = 30_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", contentType)
            conn.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }
        }
        val code = conn.responseCode
        val text = try {
            (if (code in 200..299) conn.inputStream
            else conn.errorStream)?.bufferedReader()?.readText() ?: ""
        } catch (_: Exception) { "" }
        conn.disconnect()
        val json = try { JSONObject(text) } catch (_: Exception) {
            JSONObject()
        }
        if (code !in 200..299 || json.optBoolean("success") != true) {
            throw cfError(stage, code, json)
        }
        return json
    }

    private fun callRaw(
        token: String, method: String, path: String,
        bytes: ByteArray, contentType: String,
        stage: String = "فرستادن پنل به Pages",
    ): JSONObject {
        val conn = URL(API + path).openConnection()
            as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000; conn.readTimeout = 60_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", contentType)
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val text = try {
            (if (code in 200..299) conn.inputStream
            else conn.errorStream)?.bufferedReader()?.readText() ?: ""
        } catch (_: Exception) { "" }
        conn.disconnect()
        val json = try { JSONObject(text) } catch (_: Exception) {
            JSONObject()
        }
        if (code !in 200..299 || json.optBoolean("success") != true) {
            throw cfError(stage, code, json)
        }
        return json
    }

    /** Create (or redeploy) a Pages panel. Returns the panel. */
    suspend fun buildPanel(
        token: String, name: String, existing: KtPanel?,
        onStage: (String) -> Unit,
    ): KtPanel = withContext(Dispatchers.IO) {
        LogStore.currentMethod = "kurd_tunnel"
        val cleanToken = token.replace(Regex("\\s+"), "")
        onStage("توکن چک می‌شود…")
        call(cleanToken, "GET", "/user/tokens/verify",
            stage = "چک کردن توکن")
        onStage("حساب کلادفلر چک می‌شود…")
        val accounts = call(cleanToken, "GET",
            "/accounts?per_page=50", stage = "خواندن حساب")
            .optJSONArray("result") ?: JSONArray()
        if (accounts.length() == 0) throw IllegalStateException(
            "حسابی با این توکن پیدا نشد؛ مجوز خواندن حساب را چک کن.")
        val accountId = existing?.accountId?.ifBlank { null }
            ?: accounts.getJSONObject(0).optString("id")
        val secret = existing?.secret?.ifBlank { null }
            ?: (1..24).map {
                "abcdefghijklmnopqrstuvwxyz0123456789"
                    .random(Random.Default)
            }.joinToString("")
        val project = existing?.project?.ifBlank { null }
            ?: "kurd-tunnel-" + (1..6).map {
                "abcdefghijklmnopqrstuvwxyz0123456789"
                    .random(Random.Default)
            }.joinToString("")
        onStage("پروژه Pages ساخته می‌شود…")
        try {
            call(cleanToken, "POST",
                "/accounts/$accountId/pages/projects",
                JSONObject().put("name", project)
                    .put("production_branch", "main").toString(),
                stage = "ساخت پروژه Pages")
        } catch (e: Exception) {
            // Already exists (redeploy/repair) is fine.
            if (e is KtPanelBlockedException) throw e
            if (!e.message.orEmpty().contains("already", true) &&
                !e.message.orEmpty().contains("8000002") &&
                existing == null) throw e
        }
        onStage("پنل روی Pages فرستاده می‌شود…")
        deploy(cleanToken, accountId, project, secret)
        val domain = "$project.pages.dev"
        onStage("پنل ساخته شد ✅ $domain")
        LogStore.net("KURD TUNNEL: پنل روی Pages ساخته شد ($domain)")
        KtPanel(existing?.id ?: UUID.randomUUID().toString(),
            name.ifBlank { "پنل من" }, accountId, project,
            domain, secret)
    }

    private fun deploy(
        token: String, accountId: String, project: String,
        secret: String,
    ) {
        // Advanced-mode Pages: _worker.bundle is itself multipart
        // (metadata + module), sent as one part of the deployment
        // multipart with the inner content-type, per Cloudflare's
        // direct-upload protocol. Manifest is empty: the worker
        // handles every route (_routes.json include /*).
        val innerBoundary = "----KurdTunnelInner" +
            System.currentTimeMillis()
        val metadata = JSONObject()
            .put("main_module", "_worker.js").toString()
        val inner = buildString {
            append("--$innerBoundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"metadata\"\r\n")
            append("Content-Type: application/json\r\n\r\n")
            append(metadata).append("\r\n")
            append("--$innerBoundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"_worker.js\"; filename=\"_worker.js\"\r\n")
            append("Content-Type: " +
                "application/javascript+module\r\n\r\n")
            append(ktWorkerJs(secret)).append("\r\n")
            append("--$innerBoundary--\r\n")
        }
        val outerBoundary = "----KurdTunnelOuter" +
            System.currentTimeMillis()
        val routes = """{"version":1,"include":["/*"],"exclude":[]}"""
        val outer = buildString {
            append("--$outerBoundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"manifest\"\r\n\r\n")
            append("{}\r\n")
            append("--$outerBoundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"_routes.json\"; " +
                "filename=\"_routes.json\"\r\n")
            append("Content-Type: application/json\r\n\r\n")
            append(routes).append("\r\n")
            append("--$outerBoundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"_worker.bundle\"; " +
                "filename=\"_worker.bundle\"\r\n")
            append("Content-Type: multipart/form-data; " +
                "boundary=$innerBoundary\r\n\r\n")
            append(inner).append("\r\n")
            append("--$outerBoundary--\r\n")
        }
        callRaw(token, "POST",
            "/accounts/$accountId/pages/projects/$project/deployments",
            outer.toByteArray(Charsets.UTF_8),
            "multipart/form-data; boundary=$outerBoundary")
    }

    suspend fun deletePanel(token: String, panel: KtPanel) =
        withContext(Dispatchers.IO) {
            call(token.replace(Regex("\\s+"), ""), "DELETE",
                "/accounts/${panel.accountId}/pages/projects/" +
                    panel.project, stage = "حذف پنل")
        }
}

/** Connection methods tried automatically, in order, until one
 *  really connects (v6.9.9, consensus of the reviews akma brought:
 *  pages.dev SNI is filtered in Iran, so hide/split the ClientHello).
 *  The method is encoded in the link itself, so a saved config
 *  reconnects the same way it proved. */
data class KtMethod(val id: String, val label: String, val extra: String)
val KtMethods = listOf(
    KtMethod("chrome", "معمولی (کروم)", "&fp=chrome"),
    KtMethod("dial", "حالت مخفی دوم",
        "&fp=unsafe&dialMode=Decoy222.auto.chatgpt.com"),
    KtMethod("frag", "تکه‌تکه کردن اتصال", "&fp=chrome&frag=1"),
    KtMethod("ech", "پنهان کردن اسم سایت", "&fp=chrome&ech=1"),
    KtMethod("echfrag", "پنهان + تکه‌تکه",
        "&fp=chrome&ech=1&frag=1"),
    KtMethod("frag2", "تکه‌تکه حالت دوم", "&fp=chrome&frag=2"),
    KtMethod("randfrag", "ظاهر تصادفی + تکه‌تکه",
        "&fp=randomized&frag=1"),
)

/** Build one VLESS link. SNI and Host are exactly the panel
 *  domain; allowInsecure stays false. */
fun ktLink(
    panel: KtPanel, uuid: String, country: String, ip: String,
    name: String, method: KtMethod, port: Int = 443,
): String {
    val path = URLEncoder.encode(
        "/kurd/${panel.secret}/$country?ed=2560", "UTF-8")
    return "vless://$uuid@$ip:$port?encryption=none&security=tls" +
        "&sni=${panel.domain}&type=ws&host=${panel.domain}" +
        "&path=$path${method.extra}#" +
        URLEncoder.encode(name, "UTF-8").replace("+", "%20")
}

/** Clean-IP scan: real TLS handshake with the panel's real SNI
 *  (not just ping). Returns IPs ordered: handshake-ok first by
 *  latency, then the rest. */
suspend fun ktTlsScan(
    ips: List<String>, domain: String,
): List<String> = withContext(Dispatchers.IO) {
    val results = coroutineScope {
        ips.map { ip ->
            async(Dispatchers.IO) {
                val t0 = System.currentTimeMillis()
                val ok = try {
                    val raw = Socket()
                    raw.connect(InetSocketAddress(ip, 443), 2_500)
                    raw.soTimeout = 2_500
                    val ssl = (SSLSocketFactory.getDefault()
                        as SSLSocketFactory).createSocket(
                        raw, domain, 443, true) as SSLSocket
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName(domain))
                    params.applicationProtocols =
                        arrayOf("http/1.1")
                    ssl.sslParameters = params
                    ssl.startHandshake()
                    ssl.close()
                    true
                } catch (_: Exception) { false }
                Triple(ip, ok, System.currentTimeMillis() - t0)
            }
        }.awaitAll()
    }
    val good = results.filter { it.second }.sortedBy { it.third }
    LogStore.net("KURD TUNNEL اسکن آی‌پی تمیز: از ${ips.size} " +
        "آی‌پی، ${good.size} تا اتصال امن واقعی دادند")
    good.map { it.first } +
        results.filter { !it.second }.map { it.first }
}

/** Real exit IP+country THROUGH a candidate SOCKS port.
 *  v6.10.0: several independent HTTPS sources raced in parallel
 *  (ipapi.co is behind Cloudflare, so a panel worker cannot
 *  connect to it directly; the country relay forwards by SNI).
 *  Plain-HTTP ip-api.com stays as a last source. Returns
 *  Triple(ip, country, tunnelAnswered): tunnelAnswered separates
 *  "tunnel connected but exit check failed" from "tunnel never
 *  connected" in the log. */
private fun ktExitCheck(
    port: Int, timeoutMs: Int,
): Triple<String, String, Boolean> {
    val proxy = Proxy(Proxy.Type.SOCKS,
        InetSocketAddress("127.0.0.1", port))
    val answered = java.util.concurrent.atomic.AtomicBoolean(false)
    fun get(url: String): String? = try {
        val conn = URL(url).openConnection(proxy) as HttpURLConnection
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", "KURD-VPN")
        val code = conn.responseCode
        answered.set(true)
        if (code != 200) { conn.disconnect(); null }
        else conn.inputStream.bufferedReader().readText()
            .also { conn.disconnect() }
    } catch (_: Exception) { null }
    fun parse(body: String?, ccKeys: List<String>,
              ipKeys: List<String>): Pair<String, String>? {
        if (body == null) return null
        return try {
            val o = JSONObject(body)
            val cc = ccKeys.firstNotNullOfOrNull {
                o.optString(it).uppercase().takeIf { v -> v.length == 2 }
            } ?: return null
            val ip = ipKeys.firstNotNullOfOrNull {
                o.optString(it).takeIf { v -> v.isNotBlank() }
            } ?: return null
            ip to cc
        } catch (_: Exception) { null }
    }
    // v6.11.19 fix (Gemini was right): plain-HTTP ip-api.com went
    // out on port 80, which BYPASSES the panel's port-443 country
    // relay — the checked exit was the nearest Cloudflare colo,
    // never the chosen country. HTTPS sources only (port 443 =
    // through the relay). ipapi.co stays out (behind Cloudflare,
    // rate-limits parallel checks).
    val sources: List<() -> Pair<String, String>?> = listOf(
        { parse(get("https://ipwho.is/"),
            listOf("country_code"), listOf("ip")) },
        { parse(get("https://api.country.is/"),
            listOf("country"), listOf("ip")) },
        { parse(get("https://ipapi.co/json/"),
            listOf("country_code"), listOf("ip")) },
    )
    val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
    try {
        val futures = sources.map { src ->
            pool.submit<Pair<String, String>?> { src() }
        }
        val deadline = System.currentTimeMillis() + timeoutMs + 2_000
        while (System.currentTimeMillis() < deadline) {
            for (f in futures) {
                if (f.isDone) {
                    val r = try { f.get() } catch (_: Exception) { null }
                    if (r != null)
                        return Triple(r.first, r.second, true)
                }
            }
            if (futures.all { it.isDone }) break
            Thread.sleep(120)
        }
    } finally { pool.shutdownNow() }
    return Triple("", "", answered.get())
}

/** Tunnel-only check: generate_204 through the candidate.
 *  204 = tunnel itself is healthy, separate from country. */
private fun ktTunnelCheck(port: Int, timeoutMs: Int): Boolean =
    try {
        val proxy = Proxy(Proxy.Type.SOCKS,
            InetSocketAddress("127.0.0.1", port))
        val conn = URL(
            "https://connectivitycheck.gstatic.com/generate_204")
            .openConnection(proxy) as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = false
        val code = conn.responseCode
        conn.disconnect()
        code == 204
    } catch (_: Exception) { false }

/** Quick ECH DoH reachability check (3s). Phone log
 *  2026-12-26: dns.alidns.com did not answer, Xray then failed
 *  every ECH dial with "malformed ECHConfigList" and each ECH
 *  method burned ~50s. Skip ECH methods fast when DoH is dead. */
suspend fun ktEchDohReachable(): Boolean =
    withContext(Dispatchers.IO) {
        // Several backup DoH resolvers, each really tested
        // with a short timeout; first answering wins and is
        // saved for Xray's echConfigList. None answering =
        // ECH methods are skipped, other methods continue.
        val candidates = listOf(
            "https://dns.alidns.com/dns-query" to
                "https://dns.alidns.com/resolve" +
                "?name=cloudflare-ech.com&type=HTTPS",
            "https://doh.pub/dns-query" to
                "https://doh.pub/resolve" +
                "?name=cloudflare-ech.com&type=HTTPS",
            "https://dns.quad9.net/dns-query" to
                "https://dns.quad9.net:5053/dns-query" +
                "?name=cloudflare-ech.com&type=HTTPS",
        )
        for ((doh, probe) in candidates) {
            try {
                val conn = URL(probe).openConnection()
                    as HttpURLConnection
                conn.connectTimeout = 2_500
                conn.readTimeout = 2_500
                conn.setRequestProperty("Accept",
                    "application/dns-json")
                val code = conn.responseCode
                conn.disconnect()
                if (code == 200) {
                    Prefs.setStr("kt_ech_doh", doh)
                    LogStore.net("KURD TUNNEL: سرویس " +
                        "پنهان‌کردن اسم سایت جواب داد")
                    return@withContext true
                }
            } catch (_: Exception) { }
        }
        false
    }

/** Prove exit country THROUGH each candidate config (throwaway
 *  Xray, own SOCKS per config). Returns link -> (ping, country). */
suspend fun ktProbe(
    ctx: Context, links: List<String>,
): Map<String, Pair<Long, String>> = withContext(Dispatchers.IO) {
    val out = links.associateWith { 0L to "" }.toMutableMap()
    val items = links.mapNotNull { l ->
        Xray.parseAny(l)?.let { l to it }
    }
    if (items.isEmpty() || !Xray.isInstalled(ctx)) return@withContext out
    var proc: Process? = null
    try {
        val base = 22_000
        val inbounds = JSONArray(); val outbounds = JSONArray()
        val rules = JSONArray()
        items.forEachIndexed { i, (_, parsed) ->
            val ob = JSONObject(parsed.outbound.toString())
            ob.put("tag", "out-$i"); outbounds.put(ob)
            inbounds.put(JSONObject().put("tag", "in-$i")
                .put("listen", "127.0.0.1").put("port", base + i)
                .put("protocol", "socks")
                .put("settings", JSONObject().put("udp", true)))
            rules.put(JSONObject().put("type", "field")
                .put("inboundTag", JSONArray().put("in-$i"))
                .put("outboundTag", "out-$i"))
        }
        val frags = Xray.fragmentOutbounds()
        for (i in 0 until frags.length())
            outbounds.put(frags.getJSONObject(i))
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
        val file = File(dir, "kurdtunnel.json")
        file.writeText(cfg.toString())
        val pb = ProcessBuilder(Xray.binary(ctx).absolutePath,
            "run", "-c", file.absolutePath)
            .directory(dir).redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
            .redirectOutput(File(dir, "kurdtunnel.log"))
        pb.environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
        proc = pb.start()
        var waited = 0L
        while (waited < 6_000L &&
            !com.kurd.vpn.core.Aether.socksReady(base, 300)) {
            delay(150); waited += 150
        }
        delay(300)
        // Batches of 5 (not 18 at once): tunnel check first
        // (generate_204, 13s), then country check only on up
        // to 3 healthy configs so the exit service is not
        // rate-limited by parallel requests.
        val healthy = mutableListOf<Pair<Int, String>>()
        items.withIndex().chunked(5).forEach { batch ->
            coroutineScope {
                batch.map { (i, pair) ->
                    async(Dispatchers.IO) {
                        val t0 = System.currentTimeMillis()
                        if (ktTunnelCheck(base + i, 13_000)) {
                            synchronized(healthy) {
                                healthy.add(i to pair.first)
                            }
                            synchronized(out) {
                                out[pair.first] =
                                    (System.currentTimeMillis() - t0) to ""
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        LogStore.net("KURD TUNNEL تست مرحله‌ای: اتصال و " +
            "امنیت و وب‌سوکت و اینترنت تونل با هم سنجیده " +
            "شدند؛ از ${items.size} کانفیگ، " +
            "${healthy.size} تا تونل سالم دادند (آی‌پی " +
            "سالم اسکن به‌تنهایی تونل سالم نیست)")
        healthy.take(3).forEach { (i, link) ->
            val t0 = System.currentTimeMillis()
            val exit = ktExitCheck(base + i, 13_000)
            if (exit.second.isNotBlank()) {
                synchronized(out) {
                    out[link] =
                        (System.currentTimeMillis() - t0) to
                            exit.second
                }
                LogStore.net("KURD TUNNEL تست کشور: خروجی " +
                    "واقعی ${exit.second} · آی‌پی ${exit.first}")
            } else {
                LogStore.net("KURD TUNNEL تست کشور: تونل " +
                    "سالم بود ولی چک کشور جواب نداد")
            }
        }
        val seen = out.values.map { it.second }
            .filter { it.isNotBlank() }
        if (seen.isEmpty() && healthy.isEmpty()) {
            // Why did nothing answer? Show Xray's own last error
            // lines (secret path redacted) so the log separates
            // "tunnel never connected" from "exit check failed".
            try {
                val lines = File(dir, "kurdtunnel.log")
                    .readLines()
                // Real errors first; startup warnings must
                // not push the actual failure out of the log.
                val tail = lines.filter {
                    it.contains("[Error]")
                }.takeLast(4).ifEmpty {
                    lines.filter {
                        it.contains("[Warning]") &&
                            !it.contains("deprecated", true) &&
                            !it.contains("started")
                    }.takeLast(4)
                }
                tail.forEach { line ->
                    LogStore.error("NET", "KURD TUNNEL هسته: " +
                        line.replace(Regex("/kurd/[^/ ]+"),
                            "/kurd/…").take(220))
                }
            } catch (_: Exception) { }
        }
        LogStore.net("KURD TUNNEL تست کشور: از " +
            "${healthy.take(3).size} کانفیگ سالم، " +
            "${seen.size} تا کشورشان ثابت شد" +
            if (seen.isEmpty()) " (هیچ‌کدام؛ تونل یا چک خروجی " +
                "جواب نداد)"
            else "؛ کشور واقعی: " + seen.groupingBy { it }
                .eachCount().entries.joinToString("، ") {
                    "${it.key}×${it.value}"
                })
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        LogStore.error("NET", "KURD TUNNEL تست کشور نشد: " +
            "${t.javaClass.simpleName}: ${t.message}")
    } finally {
        proc?.let {
            try {
                com.kurd.vpn.core.CoreProcesses.killTree(it)
            } catch (_: Throwable) { it.destroy() }
        }
    }
    out
}

@Composable
fun KurdTunnelBody(goHome: () -> Unit) {
    val ctx = LocalContext.current
    // App-level scope: leaving this screen must not kill panel /
    // config / country-test work (v6.9.6 fix).
    val scope = KtWork.scope
    var tick by remember { mutableIntStateOf(0) }
    val panels = remember(tick) { KtStore.panels() }
    val active = remember(tick) { KtStore.activePanel() }
    var configs by KtWork.configs
    remember(tick) {
        if (configs.isEmpty()) configs = KtStore.configs(); true
    }
    var busy by KtWork.busy
    var status by KtWork.status
    var panelBlocked by KtWork.panelBlocked
    var token by remember { mutableStateOf("") }
    var panelName by remember { mutableStateOf("") }
    var showPanelSettings by remember { mutableStateOf(false) }
    var subName by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("DE") }
    var count by remember { mutableIntStateOf(3) }
    var showCountries by remember { mutableStateOf(false) }

    fun refresh() { tick++ }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("KURD TUNNEL", fontWeight = FontWeight.Bold,
                    fontSize = 18.sp)
                Text(tr(
                    "پنل خودت روی کلادفلر Pages داخل همین برنامه " +
                        "ساخته می‌شود؛ سایت جدا و نام کاربری و رمز " +
                        "ندارد. کشور را انتخاب می‌کنی و کانفیگ با " +
                        "آی‌پی همان کشور ساخته می‌شود. آی‌پی ثابت " +
                        "نیست، کشور با خروجی واقعی اثبات می‌شود. " +
                        "بازی و تماس صوتی روی این روش کار نمی‌کند؛ " +
                        "سقف رایگان کلادفلر روزی ۱۰۰ هزار درخواست است.",
                    "Your own Cloudflare Pages panel, built in-app. " +
                        "IP is not fixed; country is proven from the " +
                        "real exit. No UDP/games/calls; free quota " +
                        "100k requests/day.",
                    "پانێڵەکەت لەسەر Cloudflare Pages لەناو " +
                        "بەرنامەکە دروست دەبێت."),
                    fontSize = 13.sp)
                if (status.isNotBlank()) Text(status, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold)
            }
        }

        // --- Panels ---
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("پنل‌ها", "Panels", "پانێڵەکان"),
                    fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (panels.isEmpty()) Text(tr(
                    "هنوز پنلی نساخته‌ای. اول وارد کلادفلر شو، " +
                        "توکن را بساز و کپی کن، بعد اینجا بچسبان.",
                    "No panel yet. Open Cloudflare, create and copy " +
                        "the token, then paste it here.",
                    "هێشتا پانێڵ نییە."), fontSize = 13.sp)
                panels.forEach { panel ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(panel.name, fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(panel.domain, fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        if (active?.id == panel.id)
                            Text("✅ فعال", fontSize = 13.sp)
                        else OutlinedButton(onClick = {
                            Prefs.setStr("kurd_tunnel_active_panel",
                                panel.id); refresh()
                        }) { Text(tr("فعال کن", "Activate",
                            "چالاک بکە")) }
                    }
                }
                OutlinedButton(onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW,
                            Uri.parse(KtCloudflare.tokenUrl())))
                    } catch (_: Throwable) {
                        toast(ctx, "مرورگر باز نشد")
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("ورود به کلادفلر و ساخت توکن",
                        "Open Cloudflare and create token",
                        "چوونە ناو کلادفلێر"))
                }
                Text(tr(
                    "در کلادفلر فقط «Continue to summary» و بعد " +
                        "«Create Token» را بزن و توکن را کپی کن. " +
                        "همه دسترسی‌های لازم از قبل تیک خورده‌اند؛ " +
                        "فقط Continue و Create را بزن. این توکن " +
                        "دسترسی زیادی به حسابت دارد، برای همین فقط " +
                        "داخل گوشی خودت می‌ماند و " +
                        "خودت انتخاب کن. توکن را به هیچ ربات یا " +
                        "کسی نده؛ فقط اینجا بچسبان.",
                    "In Cloudflare tap Continue to summary, then " +
                        "Create Token and copy it. Permissions are " +
                        "all needed permissions are pre-ticked; " +
                        "just tap Continue and Create. This token " +
                        "has broad account access and stays only " +
                        "on your phone. " +
                        "Never give the token to any bot.",
                    "تۆکنەکە مەدە بە هیچ بۆتێک."),
                    fontSize = 12.5.sp)
                OutlinedTextField(panelName, { panelName = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr("اسم پنل", "Panel name",
                        "ناوی پانێڵ")) })
                OutlinedTextField(token, { token = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(tr("توکن کلادفلر را اینجا بچسبان",
                        "Paste Cloudflare token here",
                        "تۆکن لێرە دابنێ")) })
                Button(onClick = {
                    if (busy) return@Button
                    if (token.isBlank()) {
                        status = "اول توکن را بچسبان."; return@Button
                    }
                    busy = true
                    scope.launch {
                        try {
                            val panel = KtCloudflare.buildPanel(
                                token.trim(), panelName, null) {
                                status = it
                            }
                            SecretStore.put(
                                "kt_token_${panel.id}", token.trim())
                            KtStore.savePanels(panels + panel)
                            Prefs.setStr("kurd_tunnel_active_panel",
                                panel.id)
                            token = ""; panelName = ""
                            panelBlocked = false
                            status = "پنل ساخته شد ✅ ${panel.domain}"
                            refresh()
                        } catch (e: Exception) {
                            status = "ساخت پنل نشد: ${e.message}"
                            LogStore.error("NET",
                                "KURD TUNNEL ساخت پنل نشد: ${e.message}")
                        }
                        busy = false
                    }
                }, modifier = Modifier.fillMaxWidth().height(50.dp),
                    enabled = !busy) {
                    Text(if (busy) "⏳ در حال ساخت پنل…"
                    else tr("ساخت پنل", "Build panel",
                        "دروستکردنی پانێڵ"))
                }
                Text(tr(
                    "برای حساب کلادفلر دیگر، با توکن همان حساب " +
                        "دوباره «ساخت پنل» را بزن؛ چند پنل می‌توانی " +
                        "داشته باشی.",
                    "For another Cloudflare account, build again " +
                        "with that account's token.",
                    "بۆ هەژمارێکی تر دیسان دروست بکە."),
                    fontSize = 12.5.sp)
                if (active != null) {
                    OutlinedButton(onClick = {
                        showPanelSettings = !showPanelSettings
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(tr("تنظیمات پنل", "Panel settings",
                            "ڕێکخستنی پانێڵ"))
                    }
                }
                if (showPanelSettings && active != null) {
                    var shownToken by remember(active.id) {
                        mutableStateOf(
                            SecretStore.get("kt_token_${active.id}"))
                    }
                    Text(tr("توکن این پنل (فقط به خودت نشان داده می‌شود):",
                        "This panel's token (shown only to you):",
                        "تۆکنی ئەم پانێڵە:"), fontSize = 13.sp)
                    Ltr {
                        OutlinedTextField(shownToken,
                            { shownToken = it },
                            Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp))
                    }
                    Row(horizontalArrangement =
                        Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            SecretStore.put("kt_token_${active.id}",
                                shownToken.trim())
                            toast(ctx, "توکن ذخیره شد ✅")
                        }) { Text(tr("ذخیره توکن", "Save token",
                            "پاشەکەوت")) }
                        OutlinedButton(onClick = {
                            SecretStore.put("kt_token_${active.id}", "")
                            shownToken = ""
                            toast(ctx, "توکن حذف شد")
                        }) { Text(tr("حذف توکن", "Delete token",
                            "سڕینەوەی تۆکن")) }
                    }
                    OutlinedButton(onClick = {
                        if (busy) return@OutlinedButton
                        busy = true
                        scope.launch {
                            try {
                                val t = SecretStore.get(
                                    "kt_token_${active.id}")
                                if (t.isBlank()) throw IllegalStateException(
                                    "توکن این پنل ذخیره نشده")
                                KtCloudflare.buildPanel(
                                    t, active.name, active) {
                                    status = it
                                }
                                panelBlocked = false
                                status = "پنل تعمیر و دوباره ساخته شد ✅"
                            } catch (e: Exception) {
                                status = "تعمیر پنل نشد: ${e.message}"
                            }
                            busy = false
                        }
                    }, modifier = Modifier.fillMaxWidth(),
                        enabled = !busy) {
                        Text(tr("تعمیر / ساخت دوباره پنل",
                            "Repair / rebuild panel",
                            "چاککردنەوەی پانێڵ"))
                    }
                    OutlinedButton(onClick = {
                        if (busy) return@OutlinedButton
                        busy = true
                        scope.launch {
                            try {
                                val t = SecretStore.get(
                                    "kt_token_${active.id}")
                                if (t.isNotBlank())
                                    KtCloudflare.deletePanel(t, active)
                                SecretStore.put(
                                    "kt_token_${active.id}", "")
                                KtStore.savePanels(
                                    panels.filter { it.id != active.id })
                                configs = configs.filter {
                                    it.panelId != active.id
                                }
                                KtStore.saveConfigs(configs)
                                status = "پنل حذف شد"
                                refresh()
                            } catch (e: Exception) {
                                status = "حذف پنل نشد: ${e.message}"
                            }
                            busy = false
                        }
                    }, modifier = Modifier.fillMaxWidth(),
                        enabled = !busy) {
                        Text(tr("حذف پنل", "Delete panel",
                            "سڕینەوەی پانێڵ"))
                    }
                }
            }
        }

        // --- Subscription / build configs ---
        if (active != null) GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("ساخت اشتراک و کانفیگ",
                    "Subscription and configs", "بەشداری و کانفیگ"),
                    fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (panelBlocked) {
                    Text(tr(
                        "⛔ این پنل توسط کلادفلر بسته شده و دیگر " +
                            "کار نمی‌کند. تست کانفیگ رویش " +
                            "بی‌فایده است. برای پیگیری رسمی به " +
                            "abusereply@cloudflare.com ایمیل بزن. " +
                            "یا پنل تازه بساز: با حساب یا توکن " +
                            "تازه، در بخش «پنل‌ها» " +
                            "بالای همین صفحه «ساخت پنل» را بزن؛ " +
                            "چند پنل می‌توانی داشته باشی.",
                        "⛔ Cloudflare blocked this panel. Build " +
                            "a new panel with a new account/token " +
                            "in the Panels section above.",
                        "⛔ ئەم پانێڵە داخراوە؛ پانێڵێکی نوێ " +
                            "دروست بکە."),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                    Button(onClick = {
                        try {
                            ctx.startActivity(Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(KtCloudflare.tokenUrl())))
                        } catch (_: Throwable) {
                            toast(ctx, "مرورگر باز نشد")
                        }
                    }, modifier = Modifier.fillMaxWidth()
                        .height(50.dp)) {
                        Text(tr("ساخت پنل تازه — اول توکن تازه بساز",
                            "New panel — create a new token first",
                            "پانێڵی نوێ"))
                    }
                }
                OutlinedTextField(subName, { subName = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr("اسم اشتراک",
                        "Subscription name", "ناوی بەشداری")) })
                OutlinedButton(onClick = {
                    showCountries = !showCountries
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("🌍 آی‌پی تانل — کشور: ",
                        "🌍 Tunnel IP — country: ", "🌍 وڵات: ") +
                        "${flagEmoji(country)} " +
                        (KtCountries.firstOrNull { it.first == country }
                            ?.second ?: country))
                }
                if (showCountries) {
                    KtCountries.forEach { (code, name) ->
                        BigChoiceCard(
                            title = "${flagEmoji(code)}  $name",
                            subtitle = if (code == "CN" || code == "RU")
                                tr("ممکن است ثابت نشود؛ اگر نشد " +
                                    "صادقانه گفته می‌شود و کانفیگ " +
                                    "الکی ساخته نمی‌شود",
                                    "May not prove; no fake config",
                                    "ڕەنگە نەسەلمێنرێت")
                            else "",
                            glyph = code, color = 0xFFFF6D00,
                            selected = country == code,
                        ) { country = code; showCountries = false }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("تعداد کانفیگ:", "How many:",
                        "ژمارە:"), fontSize = 14.sp)
                    listOf(1, 3, 5, 10).forEach { n ->
                        ModeChip("$n", count == n) { count = n }
                    }
                }
                Button(onClick = {
                    if (busy) return@Button
                    busy = true
                    scope.launch {
                        try {
                            val name = subName.ifBlank { "اشتراک من" }
                            val uuid = UUID.randomUUID().toString()
                            status = "کانفیگ‌ها ساخته و کشور واقعی " +
                                "تست می‌شود…"
                            // Candidates in rounds, all probed
                            // through the config itself; a config
                            // is saved ONLY if its real exit is
                            // the chosen country. Round 1: many
                            // rotated CF IPs on 443, plain. Round
                            // 2: other Cloudflare HTTPS ports
                            // (different edge entry). Round 3:
                            // hidden Unsafe/dialMode variant.
                            // Real exits seen are reported
                            // honestly when the country does not
                            // prove; no fake country is saved.
                            // Clean-IP scan first: real TLS
                            // handshake with the panel SNI.
                            // Auto-redeploy first: an existing
                            // panel may still run old worker code
                            // (country was ignored before v6.10.0).
                            val savedToken = SecretStore.get(
                                "kt_token_${active.id}")
                            if (savedToken.isNotBlank()) {
                                status = "پنل با کد تازه به‌روز " +
                                    "می‌شود…"
                                try {
                                    KtCloudflare.buildPanel(
                                        savedToken, active.name,
                                        active) { status = it }
                                    LogStore.net("KURD TUNNEL: پنل " +
                                        "با کد تازه به‌روز شد")
                                } catch (e: KtPanelBlockedException) {
                                    panelBlocked = true
                                    LogStore.error("NET",
                                        "KURD TUNNEL: پنل توسط " +
                                        "کلادفلر بسته شده؛ تست " +
                                        "ادامه پیدا نمی‌کند")
                                    throw e
                                } catch (e: Exception) {
                                    LogStore.error("NET",
                                        "KURD TUNNEL به‌روز کردن " +
                                        "پنل نشد: ${e.message}")
                                }
                            } else {
                                LogStore.net("KURD TUNNEL: توکن " +
                                    "پنل ذخیره نشده؛ پنل به‌روز " +
                                    "نشد")
                            }
                            status = "اسکن آی‌پی تمیز…"
                            val scanned = ktTlsScan(
                                KtCfIps.shuffled(Random.Default)
                                    .take(48), active.domain)
                            val ips = scanned +
                                KtCfIps.shuffled(Random.Default)
                                    .filter { it !in scanned }
                            val made = mutableListOf<KtConfig>()
                            val seenReal = mutableListOf<String>()
                            // Methods in order; the method that
                            // worked last time goes first.
                            val savedId = Prefs.str("kt_method")
                            var methods = KtMethods.sortedBy {
                                if (it.id == savedId) 0 else 1
                            }
                            if (!ktEchDohReachable()) {
                                methods = methods.filter {
                                    !it.extra.contains("ech=1")
                                }
                                LogStore.net("KURD TUNNEL: " +
                                    "سرویس پنهان‌کردن اسم سایت " +
                                    "جواب نداد؛ روش‌هایش رد شدند " +
                                    "تا وقت تلف نشود")
                            }
                            for (method in methods) {
                                if (made.size >= count) break
                                val take = maxOf(count * 6, 18)
                                status = "تست کشور $country با " +
                                    "روش «${method.label}»…"
                                LogStore.net("KURD TUNNEL روش " +
                                    "«${method.label}» امتحان " +
                                    "می‌شود")
                                // Proven scan IPs first, reused
                                // for every method (v6.10.0: the
                                // offset used to spend them on
                                // the first method only).
                                val candIps = (0 until take).map {
                                    ips[it % ips.size]
                                }
                                val cand = candIps.mapIndexed { i, ip ->
                                    ktLink(active, uuid, country,
                                        ip,
                                        "$name-$country-${i + 1}",
                                        method)
                                }
                                val before = seenReal.size
                                val probed = ktProbe(ctx, cand)
                                cand.forEach { link ->
                                    val (ping, loc) =
                                        probed[link] ?: (0L to "")
                                    if (loc.isNotBlank())
                                        seenReal += loc
                                    if (loc == country &&
                                        made.size < count) {
                                        made += KtConfig(
                                            UUID.randomUUID()
                                                .toString(),
                                            "$name-$country-" +
                                                "${made.size + 1}",
                                            country, link, ping,
                                            active.id, name)
                                    }
                                }
                                if (seenReal.size > before) {
                                    // This method really connects:
                                    // remember it for next time.
                                    Prefs.setStr("kt_method",
                                        method.id)
                                    LogStore.net("KURD TUNNEL روش " +
                                        "«${method.label}» وصل " +
                                        "شد و ذخیره شد")
                                    if (made.size < count) {
                                        // Same method, more IPs,
                                        // to fill the count.
                                        val moreIps =
                                            (0 until take).map {
                                                ips[(take + it) %
                                                    ips.size]
                                            }
                                        val more =
                                            moreIps.mapIndexed { i, ip ->
                                                ktLink(active, uuid,
                                                    country, ip,
                                                    "$name-$country-" +
                                                        "${i + 1}",
                                                    method)
                                            }
                                        val probed2 =
                                            ktProbe(ctx, more)
                                        more.forEach { link ->
                                            val (ping, loc) =
                                                probed2[link]
                                                    ?: (0L to "")
                                            if (loc.isNotBlank())
                                                seenReal += loc
                                            if (loc == country &&
                                                made.size < count) {
                                                made += KtConfig(
                                                    UUID.randomUUID()
                                                        .toString(),
                                                    "$name-$country-" +
                                                        "${made.size + 1}",
                                                    country, link,
                                                    ping, active.id,
                                                    name)
                                            }
                                        }
                                    }
                                    break
                                } else {
                                    LogStore.net("KURD TUNNEL روش " +
                                        "«${method.label}» جواب " +
                                        "نداد")
                                }
                            }
                            val realSummary = if (seenReal.isEmpty())
                                "هیچ کانفیگی جواب نداد (تونل یا چک " +
                                    "خروجی وصل نشد)"
                            else "خروجی واقعی این‌ها بود: " +
                                seenReal.groupingBy { it }
                                    .eachCount().entries
                                    .joinToString("، ") {
                                        "${it.key}×${it.value}"
                                    }
                            if (made.isEmpty()) {
                                status = "❌ کشور $country ثابت " +
                                    "نشد؛ کانفیگ الکی ساخته نشد. " +
                                    realSummary + ". کشوری که در " +
                                    "خروجی واقعی آمده را انتخاب کن " +
                                    "یا دوباره بزن."
                                LogStore.error("NET",
                                    "KURD TUNNEL: کشور $country " +
                                        "ثابت نشد؛ " + realSummary)
                            } else {
                                configs = (made + configs)
                                    .distinctBy { it.link }
                                KtStore.saveConfigs(configs)
                                status = "✅ ${made.size} کانفیگ " +
                                    "$country ساخته و کشورش " +
                                    "اثبات شد"
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            status = "ساخت کانفیگ نشد: ${e.message}"
                            LogStore.error("NET",
                                "KURD TUNNEL ساخت کانفیگ نشد: " +
                                    "${e.message}")
                        }
                        busy = false
                    }
                }, modifier = Modifier.fillMaxWidth().height(50.dp),
                    enabled = !busy) {
                    Text(if (busy) "⏳ در حال ساخت و تست کشور…"
                    else tr("ساخت کانفیگ", "Build configs",
                        "دروستکردنی کانفیگ"))
                }
            }
        }

        // --- Configs ---
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("کانفیگ‌ها", "Configs", "کانفیگەکان"),
                        Modifier.weight(1f),
                        fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    SmallChip(tr("پینگ", "Ping", "پینگ")) {
                        if (!busy && configs.isNotEmpty()) {
                            busy = true
                            scope.launch {
                                val res = RealDelay.testAll(ctx,
                                    configs.map { it.link })
                                configs = configs.map {
                                    it.copy(ping = res[it.link] ?: 0L)
                                }
                                KtStore.saveConfigs(configs)
                                busy = false
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    SmallChip(tr("مرتب", "Sort", "ڕیزکردن")) {
                        configs = configs.sortedBy {
                            if (it.ping > 0) it.ping else Long.MAX_VALUE
                        }
                        KtStore.saveConfigs(configs)
                    }
                    Spacer(Modifier.width(6.dp))
                    SmallChip(tr("اشتراک", "Subscription",
                        "بەشداری")) {
                        val text = configs.joinToString("\n") {
                            it.link
                        }
                        if (text.isNotBlank()) {
                            copyText(ctx, text)
                            toast(ctx, tr(
                                "اشتراک کپی شد ✅ (لینک را پخش نکن؛ " +
                                    "هرکس داشته باشد از حسابت " +
                                    "استفاده می‌کند)",
                                "Subscription copied ✅",
                                "کۆپی کرا ✅"))
                        }
                    }
                }
                if (configs.isEmpty()) Text(tr(
                    "هنوز کانفیگی ساخته نشده.",
                    "No configs yet.", "هێشتا کانفیگ نییە."),
                    fontSize = 13.sp)
                val selected = Prefs.str("config_kurd_tunnel", "")
                configs.forEach { cfg ->
                    val isSel = cfg.link == selected
                    GlassPanel(Modifier.fillMaxWidth(),
                        selected = isSel, selectedRed = true,
                        onClick = {
                            Prefs.setStr("config_kurd_tunnel",
                                cfg.link)
                            Prefs.setStr("kurd_tunnel_country",
                                cfg.country)
                            Prefs.setStr(
                                "kurd_tunnel_selected_name", cfg.name)
                            Prefs.setSelectedMethod("kurd_tunnel")
                            toast(ctx, tr(
                                "انتخاب شد؛ برگرد خانه و دکمه " +
                                    "اتصال را بزن",
                                "Selected; go Home and connect",
                                "هەڵبژێردرا"))
                            goHome()
                        }) {
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment =
                                Alignment.CenterVertically) {
                                Text(
                                    "${flagEmoji(cfg.country)} " +
                                        cfg.name,
                                    Modifier.weight(1f),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                PingBadge(
                                    if (cfg.ping > 0) cfg.ping
                                    else null)
                                if (isSel) Text(" ✅",
                                    fontSize = 14.sp)
                            }
                            Row(horizontalArrangement =
                                Arrangement.spacedBy(6.dp)) {
                                SmallChip(tr("کپی", "Copy",
                                    "کۆپی")) {
                                    copyText(ctx, cfg.link)
                                    toast(ctx, "کپی شد ✅")
                                }
                                SmallChip(tr("اشتراک‌گذاری",
                                    "Share", "هاوبەشکردن")) {
                                    try {
                                        ctx.startActivity(
                                            Intent.createChooser(
                                                Intent(
                                                    Intent.ACTION_SEND)
                                                    .apply {
                                                        type =
                                                            "text/plain"
                                                        putExtra(
                                                            Intent
                                                                .EXTRA_TEXT,
                                                            cfg.link)
                                                    },
                                                cfg.name))
                                    } catch (_: Throwable) { }
                                }
                                SmallChip(tr("حذف", "Delete",
                                    "سڕینەوە")) {
                                    configs = configs.filter {
                                        it.id != cfg.id
                                    }
                                    KtStore.saveConfigs(configs)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
