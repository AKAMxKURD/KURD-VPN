package com.kurd.vpn.core

import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * SSH Payload (own code, 2027-01-02): a tiny local HTTP proxy
 * that sing-box's SSH outbound detours through. For each
 * CONNECT it dials the user's remote proxy, sends the user's
 * payload template with [host]/[port]/[host_port]/[crlf]
 * substituted, checks the proxy accepted (200/101), then
 * relays raw bytes. The payload text and credentials are
 * never logged. No template = this never starts.
 */
object SshPayload {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false

    data class Spec(val template: String, val remoteHost: String,
                    val remotePort: Int)

    /** From link query (payload=, remote_proxy=) or v2kurd
     *  settings (ssh_payload / ssh_remote_proxy). Null = off. */
    fun specFor(link: String): Spec? {
        fun q(name: String): String {
            val m = Regex("[?&]" + name + "=([^&#]*)").find(link)
                ?: return ""
            return try {
                URLDecoder.decode(m.groupValues[1], "UTF-8")
            } catch (_: Throwable) { m.groupValues[1] }
        }
        var template = q("payload")
        var remote = q("remote_proxy")
        val scope = V2Settings.activeScope
        if (template.isBlank() && scope.isNotBlank())
            template = V2Settings.str(scope, "ssh_payload", "")
        if (remote.isBlank() && scope.isNotBlank())
            remote = V2Settings.str(scope, "ssh_remote_proxy", "")
        template = template.trim()
        remote = remote.trim()
        if (template.isBlank() || remote.isBlank()) return null
        val host = remote.substringBeforeLast(":").trim('[', ']')
        val port = remote.substringAfterLast(":").toIntOrNull()
            ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        return Spec(template, host, port)
    }

    fun render(template: String, host: String, port: Int): String =
        template
            .replace("[host_port]", "$host:$port")
            .replace("[host]", host)
            .replace("[port]", port.toString())
            .replace("[ssh]", "$host:$port")
            .replace("[protocol]", "HTTP/1.1")
            .replace("[crlf]", "\r\n")
            .replace("[cr]", "\r")
            .replace("[lf]", "\n")

    /** Starts listener; returns local port or -1. */
    @Synchronized
    fun start(spec: Spec): Int {
        stop()
        return try {
            val ss = ServerSocket()
            ss.bind(InetSocketAddress("127.0.0.1", 0))
            server = ss; running = true
            thread(isDaemon = true, name = "ssh-payload") {
                while (running) {
                    val client = try { ss.accept() }
                    catch (_: Throwable) { break }
                    thread(isDaemon = true) { handle(client, spec) }
                }
            }
            LogStore.net("SSH Payload فعال شد؛ قالب به پروکسی راه دور " +
                "فرستاده می‌شود (متن قالب در لاگ نمی‌آید).")
            ss.localPort
        } catch (t: Throwable) {
            LogStore.error("NET", "SSH Payload شروع نشد: ${t.message}")
            -1
        }
    }

    @Synchronized
    fun stop() {
        running = false
        try { server?.close() } catch (_: Throwable) {}
        server = null
    }

    private fun readHead(input: InputStream): String? {
        val buf = StringBuilder()
        var last4 = ""
        while (buf.length < 8192) {
            val b = input.read()
            if (b < 0) return null
            buf.append(b.toChar())
            last4 = (last4 + b.toChar()).takeLast(4)
            if (last4 == "\r\n\r\n" || buf.endsWith("\n\n"))
                return buf.toString()
        }
        return null
    }

    private fun relay(a: InputStream, b: OutputStream) {
        try {
            val buf = ByteArray(8192)
            while (true) {
                val n = a.read(buf)
                if (n < 0) break
                b.write(buf, 0, n); b.flush()
            }
        } catch (_: Throwable) {}
        try { b.close() } catch (_: Throwable) {}
    }

    private fun handle(client: Socket, spec: Spec) {
        var remote: Socket? = null
        try {
            client.soTimeout = 20_000
            val head = readHead(client.getInputStream()) ?: return
            val first = head.lineSequence().firstOrNull() ?: return
            val target = first.split(" ").getOrNull(1) ?: return
            val host = target.substringBeforeLast(":").trim('[', ']')
            val port = target.substringAfterLast(":").toIntOrNull()
                ?: return
            remote = Socket()
            remote.connect(
                InetSocketAddress(spec.remoteHost, spec.remotePort),
                15_000)
            remote.soTimeout = 20_000
            val payload = render(spec.template, host, port)
            remote.getOutputStream().write(
                payload.toByteArray(Charsets.ISO_8859_1))
            remote.getOutputStream().flush()
            val resp = readHead(remote.getInputStream())
            val status = resp?.lineSequence()?.firstOrNull() ?: ""
            if (!status.contains(" 200") && !status.contains(" 101")) {
                LogStore.error("NET",
                    "SSH Payload: پروکسی راه دور قبول نکرد " +
                        "(${status.take(60)}). قالب یا پروکسی را چک کن.")
                try {
                    client.getOutputStream().write(
                        ("HTTP/1.1 502 Bad Gateway\r\n" +
                            "Content-Length: 0\r\n\r\n")
                            .toByteArray())
                } catch (_: Throwable) {}
                return
            }
            client.getOutputStream().write(
                ("HTTP/1.1 200 Connection Established\r\n\r\n")
                    .toByteArray())
            client.getOutputStream().flush()
            client.soTimeout = 0; remote.soTimeout = 0
            val r = remote
            thread(isDaemon = true) {
                relay(r.getInputStream(), client.getOutputStream())
            }
            relay(client.getInputStream(), r.getOutputStream())
        } catch (t: Throwable) {
            LogStore.error("NET",
                "SSH Payload خطا داد: ${t.javaClass.simpleName}")
        } finally {
            try { remote?.close() } catch (_: Throwable) {}
            try { client.close() } catch (_: Throwable) {}
        }
    }
}
