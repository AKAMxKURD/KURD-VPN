package com.kurd.vpn.core

import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Local Telegram proxy (own code, Archa item 1): an MTProto
 * proxy on 127.0.0.1:1443 that only Telegram uses — NOT a
 * full VPN, other apps are untouched, no ad channel and no
 * stranger's proxy. Telegram speaks obfuscated2 to us; we
 * relay the plain MTProto transport over a WebSocket to
 * Telegram's own web endpoints (kws<dc>.web.telegram.org),
 * optionally through Cloudflare-fronted domains from the
 * signed emergency config. The proxy secret is generated on
 * this device, kept encrypted, never logged.
 */
object LocalTgProxy {
    const val PORT = 1443
    @Volatile private var server: ServerSocket? = null
    @Volatile var running = false
        private set

    fun secretHex(): String {
        var s = SecretStore.get("tg_local_secret").trim()
        if (s.length != 32) {
            val b = ByteArray(16)
            SecureRandom().nextBytes(b)
            s = b.joinToString("") { "%02x".format(it) }
            SecretStore.put("tg_local_secret", s)
        }
        return s
    }

    fun link(): String =
        "tg://proxy?server=127.0.0.1&port=$PORT" +
            "&secret=dd${secretHex()}"

    fun start(): String {
        if (running) return "پروکسی محلی تلگرام روشن است"
        secretHex()
        val srv = try { ServerSocket(PORT, 50,
            java.net.InetAddress.getByName("127.0.0.1")) }
            catch (e: Throwable) {
                return "روشن نشد: ${e.message}" }
        server = srv; running = true
        Thread {
            while (running) {
                val client = try { srv.accept() }
                    catch (_: Throwable) { break }
                Thread { handle(client) }.apply {
                    isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        LogStore.net("پروکسی محلی تلگرام روی 127.0.0.1:$PORT " +
            "روشن شد؛ فقط تلگرام، VPN کامل نیست")
        return "روشن شد"
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Throwable) {}
        server = null
        LogStore.net("پروکسی محلی تلگرام خاموش شد")
    }

    private fun hexBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) {
            hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }

    private fun aesCtr(key: ByteArray, iv: ByteArray): Cipher {
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"),
            IvParameterSpec(iv))
        return c
    }

    private fun handle(client: Socket) {
        var upstream: SSLSocket? = null
        try {
            client.soTimeout = 30_000
            val cin = client.getInputStream()
            val cout = client.getOutputStream()
            // obfuscated2 handshake: 64 bytes; key material
            // at 8..40, iv at 40..56; decrypt with
            // sha256(prekey + secret).
            val hs = ByteArray(64)
            var got = 0
            while (got < 64) {
                val n = cin.read(hs, got, 64 - got)
                if (n < 0) return
                got += n
            }
            val secret = hexBytes(secretHex())
            val decKey = MessageDigest.getInstance("SHA-256")
                .digest(hs.copyOfRange(8, 40) + secret)
            val decrypt = aesCtr(decKey, hs.copyOfRange(40, 56))
            val plain = decrypt.update(hs)
            val tag = plain.copyOfRange(56, 60)
            val dcRaw = (plain[60].toInt() and 0xFF) or
                ((plain[61].toInt() and 0xFF) shl 8)
            val dc = kotlin.math.abs(
                if (dcRaw > 32767) dcRaw - 65536 else dcRaw)
            if (dc !in 1..5) return
            // Reply stream uses reversed handshake material.
            val rev = hs.reversedArray()
            val encKey = MessageDigest.getInstance("SHA-256")
                .digest(rev.copyOfRange(8, 40) + secret)
            val encrypt = aesCtr(encKey, rev.copyOfRange(40, 56))
            upstream = dialWebSocket(dc) ?: return
            val uin = upstream.inputStream
            val uout = upstream.outputStream
            // Transport tag first, then raw MTProto bytes.
            wsSend(uout, tag)
            client.soTimeout = 0
            upstream.soTimeout = 0
            val up = Thread {
                try {
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = cin.read(buf)
                        if (n < 0) break
                        val data = decrypt.update(
                            buf.copyOf(n)) ?: continue
                        if (data.isNotEmpty()) wsSend(uout, data)
                    }
                } catch (_: Throwable) {}
                try { upstream.close() } catch (_: Throwable) {}
            }.apply { isDaemon = true }
            up.start()
            val reader = WsReader(uin)
            while (true) {
                val data = reader.next() ?: break
                val enc = encrypt.update(data) ?: continue
                if (enc.isNotEmpty()) {
                    cout.write(enc); cout.flush()
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { client.close() } catch (_: Throwable) {}
            try { upstream?.close() } catch (_: Throwable) {}
        }
    }

    /** WebSocket to Telegram web DC; CF domains from signed
     *  emergency config tried after the direct host. */
    private fun dialWebSocket(dc: Int): SSLSocket? {
        val host = "kws$dc.web.telegram.org"
        val fronts = Prefs.str("hot_tg_domains", "").lines()
            .map { it.trim() }.filter { it.isNotEmpty() }
        for (front in listOf(host) + fronts) {
            try {
                val raw = Socket()
                raw.connect(java.net.InetSocketAddress(front, 443),
                    12_000)
                val tls = (SSLSocketFactory.getDefault()
                    as SSLSocketFactory).createSocket(
                    raw, front, 443, true) as SSLSocket
                val params = tls.sslParameters
                params.serverNames = listOf(SNIHostName(front))
                tls.sslParameters = params
                tls.startHandshake()
                val key = android.util.Base64.encodeToString(
                    ByteArray(16).also {
                        SecureRandom().nextBytes(it) },
                    android.util.Base64.NO_WRAP)
                val req = "GET /apiws HTTP/1.1\r\n" +
                    "Host: $host\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\n" +
                    "Sec-WebSocket-Version: 13\r\n" +
                    "Sec-WebSocket-Protocol: binary\r\n\r\n"
                tls.outputStream.write(
                    req.toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()
                val head = readHead(tls.inputStream)
                if (head.contains(" 101")) return tls
                tls.close()
            } catch (_: Throwable) {}
        }
        LogStore.error("NET", "پروکسی محلی تلگرام: رسیدن به " +
            "سرور تلگرام نشد (DC$dc)")
        return null
    }

    private fun readHead(input: InputStream): String {
        val sb = StringBuilder()
        var matched = 0
        val end = "\r\n\r\n"
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) break
            sb.append(b.toChar())
            matched = if (b.toChar() == end[matched])
                matched + 1 else 0
            if (matched == 4) break
        }
        return sb.toString()
    }

    private fun wsSend(out: OutputStream, data: ByteArray) {
        val mask = ByteArray(4).also {
            SecureRandom().nextBytes(it) }
        val head = mutableListOf<Byte>()
        head += 0x82.toByte() // FIN + binary
        when {
            data.size < 126 ->
                head += (0x80 or data.size).toByte()
            data.size < 65536 -> {
                head += (0x80 or 126).toByte()
                head += (data.size shr 8).toByte()
                head += data.size.toByte()
            }
            else -> {
                head += (0x80 or 127).toByte()
                for (i in 7 downTo 0)
                    head += (data.size.toLong() shr (i * 8))
                        .toByte()
            }
        }
        head += mask.toList()
        val masked = ByteArray(data.size) {
            (data[it].toInt() xor mask[it % 4].toInt()).toByte()
        }
        synchronized(out) {
            out.write(head.toByteArray())
            out.write(masked)
            out.flush()
        }
    }

    /** Minimal WS frame reader (server frames unmasked). */
    private class WsReader(private val input: InputStream) {
        private fun readFully(n: Int): ByteArray? {
            val buf = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(buf, got, n - got)
                if (r < 0) return null
                got += r
            }
            return buf
        }
        fun next(): ByteArray? {
            val acc = java.io.ByteArrayOutputStream()
            while (true) {
                val h = readFully(2) ?: return null
                val fin = h[0].toInt() and 0x80 != 0
                val opcode = h[0].toInt() and 0x0F
                var len = (h[1].toInt() and 0x7F).toLong()
                if (len == 126L) {
                    val e = readFully(2) ?: return null
                    len = ((e[0].toInt() and 0xFF) shl 8 or
                        (e[1].toInt() and 0xFF)).toLong()
                } else if (len == 127L) {
                    val e = readFully(8) ?: return null
                    len = 0
                    for (b in e) len = (len shl 8) or
                        (b.toInt() and 0xFF).toLong()
                }
                if (len > 4_000_000) return null
                val payload = readFully(len.toInt()) ?: return null
                when (opcode) {
                    8 -> return null // close
                    9, 10 -> continue // ping/pong
                    else -> {
                        acc.write(payload)
                        if (fin) return acc.toByteArray()
                    }
                }
            }
        }
    }
}
