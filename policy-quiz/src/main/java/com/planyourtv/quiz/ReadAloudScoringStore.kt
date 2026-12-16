package com.planyourtv.quiz

import android.util.Log
import com.planyourtv.policy.TvStore
import org.json.JSONObject

/**
 * Tencent Smart Oral Evaluation credentials for English read-aloud scoring.
 *
 * The secret lives only in the encrypted record (Keystore AES/GCM through
 * [QuizCrypto]); the meta record is clear text so the parent page can show
 * which key is active without decrypting anything. Credentials are device
 * level, not per child: one Tencent Cloud account serves the family.
 *
 * Read-aloud is refused outright until both a saved key and a recorded consent
 * exist. A failed decrypt or parse is reported as "not configured" and logged
 * without any secret content; there is no plaintext fallback.
 */
object ReadAloudScoringStore {
    const val CONSENT_VERSION = 1

    private const val TAG = "ReadAloudScoring"
    private const val KEY_CREDENTIALS = "quiz.readAloudScoring"
    private const val KEY_META = "quiz.readAloudScoringMeta"

    private val lock = Any()

    data class Credentials(
        val appId: String,
        val secretId: String,
        val secretKey: String,
    ) {
        fun toJson(): String = JSONObject()
            .put("appId", appId)
            .put("secretId", secretId)
            .put("secretKey", secretKey)
            .toString()

        /** Safe to log or show; the secret key never leaves [secretKey]. */
        override fun toString(): String =
            "Credentials(appId=$appId, secretId=${maskSecret(secretId)})"
    }

    data class Meta(
        val appId: String,
        val secretIdMasked: String,
        val consentVersion: Int,
        val consentAt: Long,
    ) {
        fun toJson(): String = JSONObject()
            .put("appId", appId)
            .put("secretIdMasked", secretIdMasked)
            .put("consentVersion", consentVersion)
            .put("consentAt", consentAt)
            .toString()
    }

    fun configured(): Boolean = credentials() != null

    fun credentials(): Credentials? = synchronized(lock) {
        val raw = TvStore.getString(KEY_CREDENTIALS) ?: return null
        val json = QuizCrypto.decrypt(raw) ?: run {
            Log.e(TAG, "stored read-aloud scoring key cannot be decrypted")
            return null
        }
        val parsed = try {
            JSONObject(json)
        } catch (error: Exception) {
            Log.e(TAG, "stored read-aloud scoring key is not valid JSON", error)
            return null
        }
        val credentials = Credentials(
            appId = parsed.optString("appId", "").trim(),
            secretId = parsed.optString("secretId", "").trim(),
            secretKey = parsed.optString("secretKey", "").trim(),
        ).normalized()
        if (credentials == null) {
            Log.e(TAG, "stored read-aloud scoring key has empty fields")
        }
        credentials
    }

    /**
     * Persists [credentials] and keeps the previous consent: replacing a key
     * does not re-ask the disclosure. Returns false when normalization fails
     * or either record cannot be written.
     */
    fun saveCredentials(credentials: Credentials): Boolean = synchronized(lock) {
        val clean = credentials.normalized()
        if (clean == null) {
            Log.e(TAG, "refusing to save empty read-aloud scoring key")
            return false
        }
        val encrypted = QuizCrypto.encrypt(clean.toJson()) ?: run {
            Log.e(TAG, "read-aloud scoring key encryption unavailable")
            return false
        }
        // A failed save must leave a previously working key untouched, so the
        // meta record goes first and is restored if the key write fails.
        val previousMeta = meta()
        val next = Meta(
            appId = clean.appId,
            secretIdMasked = maskSecret(clean.secretId),
            consentVersion = previousMeta?.consentVersion ?: 0,
            consentAt = previousMeta?.consentAt ?: 0L,
        )
        if (!TvStore.putStringDurable(KEY_META, next.toJson())) return false
        if (!TvStore.putStringDurable(KEY_CREDENTIALS, encrypted)) {
            if (previousMeta != null) {
                TvStore.putStringDurable(KEY_META, previousMeta.toJson())
            } else {
                TvStore.removeDurable(KEY_META)
            }
            return false
        }
        true
    }

    /** Records the parent's explicit consent to upload recordings for scoring. */
    fun recordConsent(nowMs: Long): Boolean = synchronized(lock) {
        val current = credentials() ?: return false
        if (nowMs <= 0L) return false
        val previous = meta()
        val next = Meta(
            appId = current.appId,
            secretIdMasked = maskSecret(current.secretId),
            consentVersion = CONSENT_VERSION,
            consentAt = nowMs,
        )
        TvStore.putStringDurable(KEY_META, next.toJson())
    }

    /**
     * Withdraws the recording-upload consent without touching the saved key:
     * the next round's start gate rejects read-aloud until consent is given
     * again. A round already running keeps scoring its current question.
     */
    fun revokeConsent(): Boolean = synchronized(lock) {
        val current = meta() ?: return false
        if (current.consentVersion == 0 && current.consentAt == 0L) return true
        TvStore.putStringDurable(
            KEY_META,
            Meta(
                appId = current.appId,
                secretIdMasked = current.secretIdMasked,
                consentVersion = 0,
                consentAt = 0L,
            ).toJson(),
        )
    }

    fun consentAccepted(): Boolean {
        val meta = meta() ?: return false
        return meta.consentVersion == CONSENT_VERSION && meta.consentAt > 0L
    }

    fun meta(): Meta? = synchronized(lock) {
        val raw = TvStore.getString(KEY_META) ?: return null
        return try {
            val json = JSONObject(raw)
            val meta = Meta(
                appId = json.optString("appId", "").trim(),
                secretIdMasked = json.optString("secretIdMasked", "").trim(),
                consentVersion = json.optInt("consentVersion", 0),
                consentAt = json.optLong("consentAt", 0L),
            )
            if (meta.appId.isEmpty()) null else meta
        } catch (error: Exception) {
            Log.e(TAG, "stored read-aloud scoring meta is not valid JSON", error)
            null
        }
    }

    fun clear(): Boolean = synchronized(lock) {
        val removedKey = TvStore.removeDurable(KEY_CREDENTIALS)
        val removedMeta = TvStore.removeDurable(KEY_META)
        removedKey && removedMeta
    }

    /**
     * The Tencent console shows the full SecretId, so the masked form is a
     * confirmation aid rather than a secret. Very short ids stay fully hidden.
     */
    private fun maskSecret(value: String): String {
        if (value.length <= 8) return "****"
        return value.take(4) + "****" + value.takeLast(4)
    }

    private fun Credentials.normalized(): Credentials? {
        val app = appId.trim()
        val id = secretId.trim()
        val key = secretKey.trim()
        if (app.isEmpty() || id.isEmpty() || key.isEmpty()) return null
        return Credentials(app, id, key)
    }
}