/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Self-signed certificate support for the Foxy LAN API. Peers are authenticated by fingerprint
 * pinning performed at the call site, so the trust manager accepts exactly the presented
 * certificate instead of a chain that a device-to-device setup never has.
 */
internal object JsClipboardSyncLanTls {
    private const val KEY_ALIAS = "foxy-lan"
    private const val STORE_PASSWORD = "foxy-lan-keystore"
    private const val CERT_VALIDITY_MS = 10L * 365L * 24L * 60L * 60L * 1000L
    private const val MAX_COMMON_NAME = 64
    private const val DEFAULT_KEY_SIZE = 2048
    private val SHA256_RSA_OID = intArrayOf(1, 2, 840, 113549, 1, 1, 11)
    private val COMMON_NAME_OID = intArrayOf(2, 5, 4, 3)

    data class Identity(val keyPair: KeyPair, val certificate: X509Certificate)

    fun generateIdentity(commonName: String, keySize: Int = DEFAULT_KEY_SIZE): Identity {
        require(keySize in DEFAULT_KEY_SIZE..4096) { "Unsupported key size" }
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(keySize, SecureRandom())
        val pair = generator.generateKeyPair()
        val now = System.currentTimeMillis()
        return Identity(pair, selfSigned(pair, commonName, now, now + CERT_VALIDITY_MS))
    }

    fun saveIdentity(identity: Identity, bytes: ByteArrayOutputStream) {
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(KEY_ALIAS, identity.keyPair.private, STORE_PASSWORD.toCharArray(), arrayOf(identity.certificate))
        }
        store.store(bytes, STORE_PASSWORD.toCharArray())
    }

    fun loadIdentity(bytes: ByteArray): Identity {
        val store = KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(), STORE_PASSWORD.toCharArray()) }
        val key = store.getKey(KEY_ALIAS, STORE_PASSWORD.toCharArray()) as java.security.PrivateKey
        val certificate = store.getCertificate(KEY_ALIAS) as X509Certificate
        val pair = KeyPair(certificate.publicKey, key)
        return Identity(pair, certificate)
    }

    fun selfSigned(keyPair: KeyPair, commonName: String, notBeforeMs: Long, notAfterMs: Long): X509Certificate {
        val name = normalizeCommonName(commonName)
        require(notAfterMs > notBeforeMs) { "Invalid certificate validity" }
        val subject = name(COMMON_NAME_OID, name)
        val algorithm = sequence(oid(SHA256_RSA_OID), tag(0x05, ByteArray(0)))
        val tbs = sequence(
            tag(0xA0, integer(BigInteger.valueOf(2))),
            integer(randomSerial()),
            algorithm,
            subject,
            sequence(time(notBeforeMs), time(notAfterMs)),
            subject,
            keyPair.public.encoded,
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbs)
            sign()
        }
        val encoded = sequence(tbs, algorithm, tag(0x03, byteArrayOf(0) + signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream()) as X509Certificate
    }

    fun pem(certificate: X509Certificate): String {
        val newline = "\n"
        val body = base64(certificate.encoded).chunked(64).joinToString(newline)
        return "-----BEGIN CERTIFICATE-----" + newline + body + newline + "-----END CERTIFICATE-----" + newline
    }

    fun base64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)

    fun publicKeyId(certificate: X509Certificate): String =
        hex(MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded))

    fun fingerprint(certificate: X509Certificate): String =
        hex(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))

    /** Accepts the KDE style `AA:BB:..` form and the bare 64 character form; anything else is empty. */
    fun normalizeFingerprint(value: String): String {
        val cleaned = value.filter { !it.isWhitespace() && it != ':' }
        if (cleaned.length != 64 || cleaned.any { it !in "0123456789abcdefABCDEF" }) return ""
        return cleaned.lowercase(Locale.ROOT)
    }

    fun serverSocketFactory(identity: Identity): SSLSocketFactory = upgradeSafe(context(identity).socketFactory, client = false)

    fun clientSocketFactory(identity: Identity): SSLSocketFactory = upgradeSafe(context(identity).socketFactory, client = true)

    private fun context(identity: Identity): SSLContext {
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(KEY_ALIAS, identity.keyPair.private, STORE_PASSWORD.toCharArray(), arrayOf(identity.certificate))
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(store, STORE_PASSWORD.toCharArray()) }
        return SSLContext.getInstance("TLS").apply {
            init(managers.keyManagers, arrayOf(PINNED_PEER), SecureRandom())
        }
    }

    /**
     * The peer certificate is pinned by fingerprint at the call site, so this manager only stops
     * the platform from rejecting a self-signed leaf. It never delegates to a system anchor.
     */
    private val PINNED_PEER = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            require(!chain.isNullOrEmpty()) { "LAN peer presented no certificate" }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            require(!chain.isNullOrEmpty()) { "LAN peer presented no certificate" }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Only the layered upgrade is used, so a second implicit handshake cannot pick its own peer. */
    private fun upgradeSafe(base: SSLSocketFactory, client: Boolean): SSLSocketFactory = object : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
        override fun createSocket(socket: java.net.Socket, host: String, port: Int, autoClose: Boolean): java.net.Socket {
            val ssl = base.createSocket(socket, host, port, autoClose) as SSLSocket
            ssl.useClientMode = client
            if (!client) ssl.needClientAuth = true
            ssl.enabledProtocols = modernProtocols(ssl)
            return ssl
        }
        override fun createSocket(): java.net.Socket = base.createSocket()
        override fun createSocket(host: String, port: Int): java.net.Socket = base.createSocket(host, port)
        override fun createSocket(host: String, port: Int, local: java.net.InetAddress, localPort: Int): java.net.Socket =
            base.createSocket(host, port, local, localPort)
        override fun createSocket(host: java.net.InetAddress, port: Int): java.net.Socket = base.createSocket(host, port)
        override fun createSocket(host: java.net.InetAddress, port: Int, local: java.net.InetAddress, localPort: Int): java.net.Socket =
            base.createSocket(host, port, local, localPort)
    }

    private fun modernProtocols(ssl: SSLSocket): Array<String> {
        val available = ssl.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
        return if (available.isEmpty()) ssl.supportedProtocols else available.toTypedArray()
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun normalizeCommonName(value: String): String {
        val cleaned = value.trim().replace(Regex("[^A-Za-z0-9._-]"), "-").trim('-')
        require(cleaned.isNotEmpty()) { "Invalid certificate name" }
        return cleaned.take(MAX_COMMON_NAME)
    }

    private fun randomSerial(): BigInteger {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        bytes[0] = (bytes[0].toInt() and 0x7F).toByte()
        return BigInteger(1, bytes).max(BigInteger.ONE)
    }

    private fun name(type: IntArray, value: String): ByteArray =
        sequence(tag(0x31, sequence(oid(type), tag(0x0C, value.toByteArray(Charsets.UTF_8)))))

    private fun oid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (index in 2 until arcs.size) {
            var arc = arcs[index]
            val chunk = ArrayList<Int>()
            chunk.add(arc and 0x7F)
            arc = arc shr 7
            while (arc > 0) { chunk.add((arc and 0x7F) or 0x80); arc = arc shr 7 }
            for (item in chunk.asReversed()) out.write(item)
        }
        return tag(0x06, out.toByteArray())
    }

    private fun integer(value: BigInteger): ByteArray = tag(0x02, value.toByteArray())

    /** RFC 5280 wants UTCTime through 2049 and GeneralizedTime from 2050. */
    private fun time(milliseconds: Long): ByteArray {
        val date = Date(milliseconds)
        val year = SimpleDateFormat("yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date).toInt()
        return if (year in 1950..2049) {
            tag(0x17, (format(date, "yyMMddHHmmss") + "Z").toByteArray(Charsets.US_ASCII))
        } else {
            tag(0x18, (format(date, "yyyyMMddHHmmss") + "Z").toByteArray(Charsets.US_ASCII))
        }
    }

    private fun format(date: Date, pattern: String): String =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date)

    private fun sequence(vararg items: ByteArray): ByteArray = sequence(items.asList())

    private fun sequence(items: List<ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach(body::write)
        return tag(0x30, body.toByteArray())
    }

    private fun tag(tag: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        when {
            body.size < 0x80 -> out.write(body.size)
            body.size < 0x100 -> { out.write(0x81); out.write(body.size) }
            body.size < 0x10000 -> { out.write(0x82); out.write(body.size shr 8); out.write(body.size and 0xFF) }
            else -> { out.write(0x83); out.write(body.size shr 16); out.write((body.size shr 8) and 0xFF); out.write(body.size and 0xFF) }
        }
        out.write(body)
        return out.toByteArray()
    }
}
