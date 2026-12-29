package com.kurd.vpn.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import kotlin.random.Random

/** KURD BRIDGE STUN opener (own code): two STUN binding requests over UDP
 *  before the QUIC/MASQUE handshake. Best-effort; failure is logged,
 *  never faked as success. */
object StunOpener {
    fun open() {
        try {
            val addr = InetAddress.getByName("stun.cloudflare.com")
            DatagramSocket().use { sock ->
                sock.soTimeout = 1_500
                repeat(2) {
                    val req = ByteArray(20)
                    req[0] = 0; req[1] = 1 // binding request
                    req[4] = 0x21; req[5] = 0x12; req[6] = 0xA4.toByte()
                    req[7] = 0x42 // magic cookie
                    Random.nextBytes(req, 8, 20)
                    sock.send(DatagramPacket(req, req.size, addr, 3478))
                    try {
                        val buf = ByteArray(512)
                        sock.receive(DatagramPacket(buf, buf.size))
                    } catch (_: Throwable) { /* opener only */ }
                }
            }
            LogStore.net("KURD BRIDGE: STUN opener فرستاده شد (قبل از ماسک HTTP/3)")
        } catch (t: Throwable) {
            LogStore.error("NET", "KURD BRIDGE: STUN opener نشد: ${t.message}")
        }
    }
}

/**
 * Encrypted on-device secret storage (Android Keystore AES-GCM).
 * Used for the Geph account code created in-app: the code never sits
 * in plain prefs and is never logged.
 */
object SecretStore {
    private const val ALIAS = "kurd_vpn_secret"

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
        (ks.getEntry(ALIAS, null) as?
            java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder(
            ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(
                android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(
                android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return gen.generateKey()
    }

    fun put(prefKey: String, value: String): Boolean = try {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = android.util.Base64.encodeToString(
            iv + ct, android.util.Base64.NO_WRAP)
        // v6.8.4: commit() + readback, so a created Geph account
        // is really on disk before we tell the user it is saved.
        Prefs.setStrSync(prefKey, "enc1:$blob") &&
            get(prefKey) == value
    } catch (t: Throwable) {
        LogStore.error("NET", "ذخیرهٔ رمزنگاری‌شده نشد: ${t.message}")
        false
    }

    fun get(prefKey: String): String {
        val raw = Prefs.str(prefKey, "")
        if (!raw.startsWith("enc1:")) return raw
        return try {
            val blob = android.util.Base64.decode(
                raw.removePrefix("enc1:"), android.util.Base64.NO_WRAP)
            val iv = blob.copyOfRange(0, 12)
            val ct = blob.copyOfRange(12, blob.size)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(),
                javax.crypto.spec.GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (t: Throwable) {
            LogStore.error("NET", "خواندن راز ذخیره‌شده نشد: ${t.message}")
            ""
        }
    }
}
