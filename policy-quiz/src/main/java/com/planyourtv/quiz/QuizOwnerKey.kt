package com.planyourtv.quiz

import java.security.MessageDigest

/**
 * Stable, non-reversible job-owner key.
 *
 * Staged generation jobs outlive one HTTP request, so they must never store the admin
 * token itself. The digest is also what the web login keeps of its token, which is why
 * both live behind this one implementation.
 */
object QuizOwnerKey {
    fun fingerprint(token: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}