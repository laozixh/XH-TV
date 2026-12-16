package com.planyourtv.quiz

import org.json.JSONObject
import java.nio.charset.Charset
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Wire contract for the Tencent Smart Oral Evaluation (SOE, new WebSocket API,
 * product 1774). Kept free of Android calls so signing, URL building, result
 * parsing and error classification are unit-tested; [com.planyourtv.quiz.
 * TencentSoeClient] in `:app` only carries bytes.
 *
 * Request URL: `wss://soe.cloud.tencent.com/soe/api/<appid>?<params>`.
 * Signature original: sorted `key=value` pairs (no URL encoding, no scheme)
 * prefixed with `soe.cloud.tencent.com/soe/api/<appid>?`, HMAC-SHA1 with the
 * SecretKey, Base64, then URL-encoded in the actual query.
 */
object TencentSoeProtocol {
    const val HOST = "soe.cloud.tencent.com"
    const val PATH_PREFIX = "/soe/api/"
    const val ENGINE_ENGLISH = "16k_en"
    const val SIGNATURE_TTL_SEC = 3_600L
    const val DEFAULT_SCORE_COEFF = "1.0"

    const val EVAL_WORD = 0
    const val EVAL_SENTENCE = 1
    const val VOICE_FORMAT_WAV = 1
    const val TEXT_MODE_PLAIN = 0
    const val REC_MODE_RECORDING = 1
    const val SENTENCE_INFO_ENABLED = 1

    private val UTF8 = Charset.forName("UTF-8")
    private val random = SecureRandom()

    data class Params(val values: LinkedHashMap<String, String>) {
        /** The sorted `key=value&...` query used for signing. */
        fun canonicalQuery(): String = values.keys.sorted()
            .joinToString("&") { key -> "$key=${values.getValue(key)}" }

        /** The percent-encoded query actually sent on the wire. */
        fun encodedQuery(): String = values.keys.sorted()
            .joinToString("&") { key ->
                "${percentEncode(key)}=${percentEncode(values.getValue(key))}"
            }
    }

    data class SoeResult(
        val suggestedScore: Double?,
        val accuracy: Double?,
        val fluency: Double?,
        val completion: Double?,
    ) {
        /**
         * The engine reports "not evaluated" as a negative value (the doc's
         * intermediate sample is `SuggestedScore:-0.36 PronAccuracy:-1`). Such
         * a result cannot be a wrong answer; it must ask for a re-recording.
         */
        fun isUsable(): Boolean {
            val total = suggestedScore ?: return false
            if (total < 0.0) return false
            if (accuracy != null && accuracy < 0.0) return false
            return true
        }

        /** 0..100 rounded total, or null when the value is out of range. */
        fun roundedScore(): Int? {
            val total = suggestedScore ?: return null
            val rounded = Math.round(total).toInt()
            return if (rounded in 0..100) rounded else null
        }
    }

    data class Message(
        val code: Int,
        val message: String,
        val voiceId: String?,
        val final: Boolean,
        val result: SoeResult?,
        /** Raw result text, kept only for logs (never shown to the child). */
        val rawResult: String?,
    )

    data class Engine(val engineType: String, val evalMode: Int)

    /** Words use word mode; anything with whitespace is read as a phrase. */
    fun engineFor(refText: String): Engine =
        if (refText.trim().contains(Regex("\\s+"))) {
            Engine(ENGINE_ENGLISH, EVAL_SENTENCE)
        } else {
            Engine(ENGINE_ENGLISH, EVAL_WORD)
        }

    fun newVoiceId(): String = java.util.UUID.randomUUID().toString()

    fun newNonce(): Long = (random.nextDouble() * 9_000_000_000L).toLong() + 1_000_000L

    /**
     * Parameters for one recording-mode connection. [timestampSec] and [nonce]
     * are injected so the signature test is deterministic.
     */
    fun params(
        appId: String,
        secretId: String,
        refText: String,
        voiceId: String,
        timestampSec: Long,
        nonce: Long,
        scoreCoeff: String = DEFAULT_SCORE_COEFF,
    ): Params {
        val engine = engineFor(refText)
        val values = linkedMapOf(
            "secretid" to secretId,
            "timestamp" to timestampSec.toString(),
            "expired" to (timestampSec + SIGNATURE_TTL_SEC).toString(),
            "nonce" to nonce.toString(),
            "server_engine_type" to engine.engineType,
            "voice_id" to voiceId,
            "voice_format" to VOICE_FORMAT_WAV.toString(),
            "text_mode" to TEXT_MODE_PLAIN.toString(),
            "ref_text" to refText.trim(),
            "eval_mode" to engine.evalMode.toString(),
            "score_coeff" to scoreCoeff,
            "rec_mode" to REC_MODE_RECORDING.toString(),
            "sentence_info_enabled" to SENTENCE_INFO_ENABLED.toString(),
        )
        return Params(values)
    }

    /** Base64(HMAC-SHA1(SecretKey, original)), before URL encoding. */
    fun signature(secretKey: String, appId: String, params: Params): String {
        val original = "$HOST$PATH_PREFIX$appId?${params.canonicalQuery()}"
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secretKey.toByteArray(UTF8), "HmacSHA1"))
        return base64(mac.doFinal(original.toByteArray(UTF8)))
    }

    /**
     * Full `wss://` URL. The signature itself is excluded from the signed
     * query and appended after percent-encoding.
     */
    fun signedUrl(secretKey: String, appId: String, params: Params): String {
        val sig = signature(secretKey, appId, params)
        return "wss://$HOST$PATH_PREFIX$appId?${params.encodedQuery()}" +
            "&signature=${percentEncode(sig)}"
    }

    /**
     * URL-encodes one value for the WebSocket query. `+` and `=` must become
     * `%2B` / `%3D`; the docs explicitly call out intermittent auth failures
     * when a naive encoder leaves them alone. Spaces become `%20`.
     */
    fun percentEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Parses one text message; a malformed frame is null, never an exception. */
    fun parseMessage(text: String): Message? {
        val json = try {
            JSONObject(text)
        } catch (error: Exception) {
            return null
        }
        val rawResult = when (val raw = json.opt("result")) {
            is JSONObject -> raw.toString()
            is String -> raw
            null, JSONObject.NULL -> null
            else -> raw.toString()
        }
        return Message(
            code = json.optInt("code", -1),
            message = json.optString("message", ""),
            voiceId = json.optString("voice_id", "").takeIf { it.isNotEmpty() },
            final = json.optInt("final", 0) == 1,
            result = rawResult?.let(::parseResult),
            rawResult = rawResult,
        )
    }

    /**
     * The `result` field is either a JSON object or a lenient string with
     * unquoted keys and no commas between fields:
     * `{SuggestedScore:-0.36 PronAccuracy:-1 PronFluency:-1 ...}`.
     */
    fun parseResult(raw: String): SoeResult? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null && json.has("SuggestedScore")) {
                return SoeResult(
                    suggestedScore = jsonNumber(json, "SuggestedScore"),
                    accuracy = jsonNumber(json, "PronAccuracy"),
                    fluency = jsonNumber(json, "PronFluency"),
                    completion = jsonNumber(json, "PronCompletion"),
                )
            }
        }
        val score = lenientNumber(trimmed, "SuggestedScore") ?: return null
        return SoeResult(
            suggestedScore = score,
            accuracy = lenientNumber(trimmed, "PronAccuracy"),
            fluency = lenientNumber(trimmed, "PronFluency"),
            completion = lenientNumber(trimmed, "PronCompletion"),
        )
    }

    fun classifyError(code: Int): ScoreFailureKind = when (code) {
        4002 -> ScoreFailureKind.AUTH
        4003 -> ScoreFailureKind.SERVICE_NOT_OPENED
        4004, 4005, 4006 -> ScoreFailureKind.QUOTA
        4000, 4007, 4011, 4014, 4105, 4106, 4107, 4108, 4115 ->
            ScoreFailureKind.INVALID_AUDIO
        4102, 4103, 4104, 4110, 4111, 4112, 4113, 4114 ->
            ScoreFailureKind.REF_TEXT_REJECTED
        4008, 5000, 5001, 5002 -> ScoreFailureKind.SERVER
        4009 -> ScoreFailureKind.NETWORK
        4001, 4010, 4109 -> ScoreFailureKind.INVALID_RESPONSE
        else -> ScoreFailureKind.SERVER
    }

    fun retryable(kind: ScoreFailureKind): Boolean = when (kind) {
        ScoreFailureKind.NETWORK,
        ScoreFailureKind.TIMEOUT,
        ScoreFailureKind.SERVER,
        -> true
        else -> false
    }

    private fun jsonNumber(json: JSONObject, key: String): Double? {
        if (!json.has(key)) return null
        return json.optDouble(key).takeIf { !it.isNaN() }
    }

    private fun lenientNumber(text: String, key: String): Double? {
        val match = Regex("$key\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(text) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    /** API 21-safe standard Base64 with padding (java.util.Base64 is API 26+). */
    fun base64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < bytes.size) {
            val n = ((bytes[i].toInt() and 0xFF) shl 16) or
                ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                (bytes[i + 2].toInt() and 0xFF)
            out.append(alphabet[(n ushr 18) and 0x3F])
            out.append(alphabet[(n ushr 12) and 0x3F])
            out.append(alphabet[(n ushr 6) and 0x3F])
            out.append(alphabet[n and 0x3F])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val n = (bytes[i].toInt() and 0xFF) shl 16
                out.append(alphabet[(n ushr 18) and 0x3F])
                out.append(alphabet[(n ushr 12) and 0x3F])
                out.append("==")
            }
            2 -> {
                val n = ((bytes[i].toInt() and 0xFF) shl 16) or
                    ((bytes[i + 1].toInt() and 0xFF) shl 8)
                out.append(alphabet[(n ushr 18) and 0x3F])
                out.append(alphabet[(n ushr 12) and 0x3F])
                out.append(alphabet[(n ushr 6) and 0x3F])
                out.append('=')
            }
        }
        return out.toString()
    }
}