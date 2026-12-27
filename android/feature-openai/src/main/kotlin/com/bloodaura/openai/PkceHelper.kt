package com.bloodaura.openai

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** RFC 7636 PKCE pair + OAuth CSRF state. */
data class PkcePair(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
)

/**
 * RFC 7636 Proof Key for Code Exchange helper.
 *
 * `code_verifier` = 64 random bytes base64url (no padding) = 86 chars (within 43..128).
 * `code_challenge` = BASE64URL(SHA-256(ASCII(code_verifier))) — method S256.
 */
object PkceHelper {
    private const val VERIFIER_BYTES = 64
    private const val STATE_BYTES = 32
    private val URL_SAFE = Base64.getUrlEncoder().withoutPadding()

    fun generateCodeVerifier(
        random: SecureRandom = SecureRandom(),
        byteLength: Int = VERIFIER_BYTES,
    ): String {
        require(byteLength in 32..96) { "PKCE verifier must be 32..96 random bytes (43..128 base64url chars)" }
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return URL_SAFE.encodeToString(bytes)
    }

    fun generateState(random: SecureRandom = SecureRandom(), byteLength: Int = STATE_BYTES): String {
        require(byteLength >= 16) { "OAuth state must have at least 128 bits of entropy" }
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return URL_SAFE.encodeToString(bytes)
    }

    fun codeChallengeS256(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return URL_SAFE.encodeToString(digest)
    }

    fun generate(random: SecureRandom = SecureRandom()): PkcePair {
        val verifier = generateCodeVerifier(random)
        return PkcePair(
            codeVerifier = verifier,
            codeChallenge = codeChallengeS256(verifier),
            state = generateState(random),
        )
    }
}
