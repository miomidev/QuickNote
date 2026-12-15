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
 * Verifies offline activation tokens signed with the developer's private ECDSA P-256 key.
 * Only the public key is embedded here, so public source inspection cannot forge valid tokens.
 */
object ActivationVerifier {
    private const val TOKEN_PREFIX = "QN1"
    private const val PUBLIC_KEY_X509_BASE64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEemEvnLIpw6cpJMRbpMhV1nID6yykVc+u5DKvM2AeIeCSa6ofLEeI/jFTq8p8Xl8GQ9jUMRQWMFbHu+nHVA0mfQ=="

    private val cachedPublicKey: PublicKey? by lazy {
        try {
            val der = Base64.decode(PUBLIC_KEY_X509_BASE64, Base64.DEFAULT)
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

        val parts = cleaned.split('.')
        if (parts.size != 3 || parts[0] != TOKEN_PREFIX) {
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
            val verifier = Signature.getInstance("SHA256withECDSA")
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
