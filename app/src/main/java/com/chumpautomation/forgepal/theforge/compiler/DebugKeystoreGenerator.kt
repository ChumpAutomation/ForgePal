package com.chumpautomation.forgepal.theforge.compiler

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class KeystoreMaterial(
    val keystoreFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String,
    val storeType: String = "PKCS12",
)

/**
 * Generates an Android-compatible RSA-2048 self-signed X.509v3 certificate
 * using a minimal pure-Kotlin ASN.1 DER encoder (zero sun.security.x509 or
 * BouncyCastle dependency) and stores it in PKCS12 format (`debug.p12`).
 */
object DebugKeystoreGenerator {
    const val DEBUG_KEYSTORE_FILENAME = "debug.p12"
    const val DEBUG_PASSWORD = "android"
    const val DEBUG_ALIAS = "androiddebugkey"

    private val OID_SHA256_WITH_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)
    private val OID_COMMON_NAME = intArrayOf(2, 5, 4, 3)
    private val OID_ORGANIZATION = intArrayOf(2, 5, 4, 10)
    private val OID_COUNTRY = intArrayOf(2, 5, 4, 6)
    private val OID_BASIC_CONSTRAINTS = intArrayOf(2, 5, 29, 19)
    private val OID_SUBJECT_KEY_ID = intArrayOf(2, 5, 29, 14)

    @Synchronized
    fun ensureDebugKeystore(keysDir: File): KeystoreMaterial {
        if (!keysDir.exists()) keysDir.mkdirs()
        val keystoreFile = File(keysDir, DEBUG_KEYSTORE_FILENAME)
        if (keystoreFile.isFile && keystoreFile.length() > 0L) {
            val valid = runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                keystoreFile.inputStream().use { ks.load(it, DEBUG_PASSWORD.toCharArray()) }
                val cert = ks.getCertificate(DEBUG_ALIAS) as? X509Certificate
                cert?.checkValidity()
                ks.getKey(DEBUG_ALIAS, DEBUG_PASSWORD.toCharArray()) != null && cert != null
            }.getOrDefault(false)
            if (valid) {
                return KeystoreMaterial(
                    keystoreFile = keystoreFile,
                    storePassword = DEBUG_PASSWORD,
                    keyAlias = DEBUG_ALIAS,
                    keyPassword = DEBUG_PASSWORD,
                    storeType = "PKCS12",
                )
            }
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()

        val utc = TimeZone.getTimeZone("UTC")
        val nowCal = Calendar.getInstance(utc).apply {
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val notBefore = nowCal.time
        val afterCal = Calendar.getInstance(utc).apply {
            time = notBefore
            add(Calendar.DAY_OF_YEAR, 10_000)
        }
        val notAfter = afterCal.time

        val serialBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        serialBytes[0] = (serialBytes[0].toInt() and 0x7F).toByte()
        if (serialBytes.all { it == 0.toByte() }) serialBytes[15] = 1
        val serial = BigInteger(1, serialBytes)

        val dn = buildDistinguishedName(cn = "Android Debug", o = "Android", c = "US")
        val sigAlgId = derSequence(derOid(OID_SHA256_WITH_RSA), derNull())
        val spki = keyPair.public.encoded
        val skiDigest = MessageDigest.getInstance("SHA-1").digest(spki)

        val basicConstraintsExt = derSequence(
            derOid(OID_BASIC_CONSTRAINTS),
            derOctetString(derSequence()), // CA=false (default)
        )
        val skiExt = derSequence(
            derOid(OID_SUBJECT_KEY_ID),
            derOctetString(derOctetString(skiDigest)),
        )
        val extensions = derTlv(0xA3, derSequence(basicConstraintsExt, skiExt))

        val tbsCert = derSequence(
            derTlv(0xA0, derInteger(BigInteger.valueOf(2))), // X.509 v3
            derInteger(serial),
            sigAlgId,
            dn, // issuer
            derSequence(derTime(notBefore), derTime(notAfter)),
            dn, // subject
            spki,
            extensions,
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCert)
        val signatureBytes = signer.sign()

        val certDer = derSequence(
            tbsCert,
            sigAlgId,
            derBitString(signatureBytes),
        )

        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(DEBUG_ALIAS, keyPair.private, DEBUG_PASSWORD.toCharArray(), arrayOf(cert))

        val tmpFile = File(keysDir, "$DEBUG_KEYSTORE_FILENAME.tmp")
        FileOutputStream(tmpFile).use { out ->
            ks.store(out, DEBUG_PASSWORD.toCharArray())
        }
        if (keystoreFile.exists()) keystoreFile.delete()
        if (!tmpFile.renameTo(keystoreFile)) {
            tmpFile.copyTo(keystoreFile, overwrite = true)
            tmpFile.delete()
        }

        return KeystoreMaterial(
            keystoreFile = keystoreFile,
            storePassword = DEBUG_PASSWORD,
            keyAlias = DEBUG_ALIAS,
            keyPassword = DEBUG_PASSWORD,
            storeType = "PKCS12",
        )
    }

    private fun buildDistinguishedName(cn: String, o: String, c: String): ByteArray =
        derSequence(
            derSet(derSequence(derOid(OID_COMMON_NAME), derUtf8String(cn))),
            derSet(derSequence(derOid(OID_ORGANIZATION), derUtf8String(o))),
            derSet(derSequence(derOid(OID_COUNTRY), derPrintableString(c))),
        )

    private fun derTime(date: Date): ByteArray {
        val utc = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(utc).apply { time = date }
        val year = cal.get(Calendar.YEAR)
        return if (year < 2050) {
            // RFC 5280: dates through 2049 MUST use UTCTime (tag 0x17)
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = utc }
            derTlv(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
        } else {
            // RFC 5280: dates 2050 or later MUST use GeneralizedTime (tag 0x18)
            val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = utc }
            derTlv(0x18, fmt.format(date).toByteArray(Charsets.US_ASCII))
        }
    }

    private fun derInteger(value: BigInteger): ByteArray {
        val raw = value.toByteArray() // BigInteger already emits minimal two's-complement positive sign byte
        return derTlv(0x02, raw)
    }

    private fun derBitString(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size + 1)
        out[0] = 0x00 // zero unused bits
        System.arraycopy(bytes, 0, out, 1, bytes.size)
        return derTlv(0x03, out)
    }

    private fun derOctetString(bytes: ByteArray): ByteArray = derTlv(0x04, bytes)

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8String(text: String): ByteArray = derTlv(0x0C, text.toByteArray(Charsets.UTF_8))

    private fun derPrintableString(text: String): ByteArray = derTlv(0x13, text.toByteArray(Charsets.US_ASCII))

    private fun derOid(arcs: IntArray): ByteArray {
        require(arcs.size >= 2)
        val body = ByteArrayOutputStream()
        body.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val enc = ByteArrayOutputStream()
            enc.write(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                enc.write((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            val rev = enc.toByteArray()
            for (j in rev.size - 1 downTo 0) {
                body.write(rev[j].toInt())
            }
        }
        return derTlv(0x06, body.toByteArray())
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derTlv(0x30, concat(*items))

    private fun derSet(vararg items: ByteArray): ByteArray = derTlv(0x31, concat(*items))

    private fun derTlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) {
            out.write(len)
            return
        }
        val tmp = ByteArrayOutputStream()
        var v = len
        while (v > 0) {
            tmp.write(v and 0xFF)
            v = v ushr 8
        }
        val lenBytes = tmp.toByteArray()
        out.write(0x80 or lenBytes.size)
        for (i in lenBytes.size - 1 downTo 0) {
            out.write(lenBytes[i].toInt())
        }
    }

    private fun concat(vararg items: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) out.write(item)
        return out.toByteArray()
    }
}
