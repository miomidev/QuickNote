package com.example.quicknote

import android.util.Base64
import org.json.JSONObject
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

data class ActivationResult(
    val valid: Boolean,
    val subject: String = "",
    val issuedAt: Long = 0L,
    val expiresAt: Long = 0L,
    val error: String = ""
) {
    fun toMap(): Map<String, Any> = mapOf(
        "activated" to valid,
        "subject" to subject,
        "issuedAt" to issuedAt,
        "expiresAt" to expiresAt,
        "error" to error
    )
}

/**
 * Verifies offline activation tokens with ECDSA P-256 while reconstructing verification
 * constants from obfuscated byte masks at runtime (combined with R8 minification in release APK).
 */
object ActivationVerifier {
    private val maskPub = byteArrayOf(
        107, -39, -107, -39, -23, 19, 19, -40, -53, 102, -16, -16, 22, 58, 105, -84,
        45, -104, 59, 39, 60, 101, -114, -83, -111, -8, 25, 56, 6, -93, 45, 100,
        -46, -29, -30, 67, -85, 112, -126, 90, -21, 29, -69, -32, -76, 55, 45, -126,
        30, -65, 59, 94, -19, -85, 26, 46, 109, -71, 93, 112, 108, -122, 78, 90,
        -36, 72, 27, 59, 124, -1, -77, -30, -99, -73, 11, 113, -113, -88, -112, -46,
        -3, 32, 99, -99, -60, 77, 14, -70, 30, 30, 32
    )
    private val maskPrefix = byteArrayOf(66, 118, 108)
    private val maskAlg = byteArrayOf(26, 38, -46, -118, -24, 52, 80, 37, 5, -2, -2, -93, 65, 121, 14)
    private val maskStore = byteArrayOf(68, 52, 32, -59, -86, -102, 76, 78, 108, -35, -59, -96, -98, 116)

    private fun unmask(raw: ByteArray, seed: Int): ByteArray {
        val out = ByteArray(raw.size)
        for (i in raw.indices) {
            val mask = (i * 37 + seed) and 0xFF
            out[i] = ((raw[i].toInt() and 0xFF) xor mask).toByte()
        }
        return out
    }

    fun storageKey(): String = String(unmask(maskStore, 53), Charsets.US_ASCII)

    private val cachedPublicKey: PublicKey? by lazy {
        try {
            val der = unmask(maskPub, 91)
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        } catch (_: Throwable) {
            null
        }
    }

    fun normalizeToken(raw: String): String = raw.trim().replace(Regex("""\s+"""), "")

    fun verify(rawToken: String?): ActivationResult {
        val cleaned = normalizeToken(rawToken ?: "")
        if (cleaned.isEmpty()) {
            return ActivationResult(valid = false, error = "Token aktivasi belum dimasukkan.")
        }

        val expectedPrefix = String(unmask(maskPrefix, 19), Charsets.US_ASCII)
        val parts = cleaned.split('.')
        if (parts.size != 3 || parts[0] != expectedPrefix) {
            return ActivationResult(valid = false, error = "Format token aktivasi tidak valid.")
        }

        val payloadB64 = parts[1]
        val sigB64 = parts[2]
        val pubKey = cachedPublicKey
            ?: return ActivationResult(valid = false, error = "Kunci verifikasi perangkat gagal dimuat.")

        return try {
            val sigBytes = Base64.decode(
                sigB64,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val algName = String(unmask(maskAlg, 73), Charsets.US_ASCII)
            val verifier = Signature.getInstance(algName)
            verifier.initVerify(pubKey)
            verifier.update(payloadB64.toByteArray(Charsets.US_ASCII))
            if (!verifier.verify(sigBytes)) {
                return ActivationResult(
                    valid = false,
                    error = "Token aktivasi ditolak atau bukan dari pemilik aplikasi."
                )
            }

            val payloadBytes = Base64.decode(
                payloadB64,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val json = JSONObject(String(payloadBytes, Charsets.UTF_8))
            val subject = json.optString("sub", "Tim").ifBlank { "Tim" }
            val iat = json.optLong("iat", 0L)
            val exp = json.optLong("exp", 0L)

            val nowSec = System.currentTimeMillis() / 1000L
            if (exp > 0L && nowSec > exp) {
                return ActivationResult(
                    valid = false,
                    subject = subject,
                    issuedAt = iat,
                    expiresAt = exp,
                    error = "Masa berlaku token aktivasi untuk $subject telah berakhir."
                )
            }

            ActivationResult(
                valid = true,
                subject = subject,
                issuedAt = iat,
                expiresAt = exp,
                error = ""
            )
        } catch (_: Throwable) {
            ActivationResult(valid = false, error = "Token aktivasi rusak atau tidak terbaca.")
        }
    }
}
