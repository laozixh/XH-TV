package com.acplus.tv.quiz

import com.planyourtv.quiz.QuizSpeechVoices
import com.planyourtv.quiz.QuizTtsCache
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Keyless Bing speech synthesis.
 *
 * The protocol is the same public `tfettts` flow used by the browser translator:
 * fetch the translator page for a short-lived token, then post one SSML phrase.
 * No API key or account is involved. The endpoint is not a documented, stable
 * API, so every failure stays local and voice is never a gate on answering.
 *
 * Nothing here logs the question text, token, key or response body. Exceptions
 * carry a short code only.
 */
internal object BingTtsClient {
    const val DEFAULT_VOICE = QuizSpeechVoices.DEFAULT

    val VOICES: List<QuizSpeechVoices.Voice> get() = QuizSpeechVoices.ALL

    fun voice(id: String?): QuizSpeechVoices.Voice? = QuizSpeechVoices.voice(id)

    /** The stored voice id, or the default when the saved value is unknown. */
    fun normalizeVoice(id: String?): String = QuizSpeechVoices.normalize(id)

    fun namespace(voiceId: String): String = QuizSpeechVoices.namespace(voiceId)

    private const val AUTH_PATH = "/translator"
    private const val TTS_PATH = "/tfettts?isVertical=1&&IG=%s&IID=%s&SFX=0"
    private const val AUTH_TTL_MS = 3_000_000L
    private const val AUTH_MARGIN_MS = 60_000L
    private const val AUTH_MIN_BODY_CHARS = 20_000
    private const val AUTH_MAX_BODY_BYTES = 2 * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val AUTH_READ_TIMEOUT_MS = 8_000
    private const val TTS_CONNECT_TIMEOUT_MS = 8_000
    private const val TTS_READ_TIMEOUT_MS = 25_000
    private const val MAX_AUDIO_BYTES = 2 * 1024 * 1024
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"
    private const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8"
    private const val ACCEPT_HTML = "text/html,application/xhtml+xml,*/*;q=0.8"

    private val HOSTS = listOf("cn.bing.com", "www.bing.com")

    private val ABUSE_RE = Regex(
        """params_AbusePreventionHelper\s*=\s*\[\s*(\d+)\s*,\s*"([^"]+)"\s*,\s*(\d+)\s*\]""",
    )
    private val IG_RE = Regex("""IG\s*:\s*"([0-9A-Fa-f]{16,64})"""")
    private val IID_RE = Regex("""data-iid\s*=\s*"([^"]+)"""")

    private data class Auth(
        val host: String,
        val ig: String,
        val iid: String,
        val key: String,
        val token: String,
        val expiresAt: Long,
    )

    private val lock = Any()
    @Volatile private var auth: Auth? = null

    /** Synthesizes [text] into MP3 bytes, or throws a short-coded exception. */
    fun synthesize(text: String, voiceId: String = DEFAULT_VOICE): ByteArray {
        require(text.isNotBlank()) { "BING_TEXT_EMPTY" }
        val voice = voice(voiceId) ?: throw IllegalArgumentException("BING_VOICE_INVALID")
        val current = auth() ?: throw IOException("BING_AUTH")
        val response = post(current, text, voice)
        if (response.status in 401..403) {
            // The token can expire early. Invalidate it and retry once with a
            // fresh translator page; never retry on a normal audio error.
            synchronized(lock) {
                if (auth === current) auth = null
            }
            val retry = auth() ?: throw IOException("BING_AUTH")
            return audio(post(retry, text, voice))
        }
        return audio(response)
    }

    private fun audio(response: AudioResponse): ByteArray {
        if (response.status !in 200..299) throw IOException("BING_HTTP_${response.status}")
        return response.bytes
    }

    private data class AudioResponse(val status: Int, val bytes: ByteArray)

    private fun auth(): Auth? {
        val cached = auth
        if (cached != null && cached.expiresAt > System.currentTimeMillis() + AUTH_MARGIN_MS) {
            return cached
        }
        synchronized(lock) {
            val again = auth
            if (again != null && again.expiresAt > System.currentTimeMillis() + AUTH_MARGIN_MS) {
                return again
            }
            auth = null
            for (host in HOSTS) {
                val fetched = fetchAuth(host) ?: continue
                auth = fetched
                return fetched
            }
            return null
        }
    }

    private fun fetchAuth(host: String): Auth? {
        val connection = (URL("https://$host$AUTH_PATH").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = AUTH_READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", ACCEPT_HTML)
            connection.setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.use { readLimited(it, AUTH_MAX_BODY_BYTES) }
                .toString(Charsets.UTF_8)
            if (body.length < AUTH_MIN_BODY_CHARS) return null
            val abuse = ABUSE_RE.find(body) ?: return null
            val ig = IG_RE.find(body)?.groupValues?.get(1) ?: return null
            val iid = IID_RE.find(body)?.groupValues?.get(1) ?: return null
            if (iid.isBlank()) return null
            return Auth(
                host = host,
                ig = ig,
                iid = iid,
                key = abuse.groupValues[1],
                token = abuse.groupValues[2],
                expiresAt = System.currentTimeMillis() + AUTH_TTL_MS,
            )
        } catch (e: Exception) {
            return null
        } finally {
            connection.disconnect()
        }
    }

    private fun post(auth: Auth, text: String, voice: QuizSpeechVoices.Voice): AudioResponse {
        val ssml = buildSsml(text, voice)
        val body = (
            "&ssml=" + encode(ssml) +
                "&token=" + encode(auth.token) +
                "&key=" + encode(auth.key)
            ).toByteArray(Charsets.UTF_8)
        val url = "https://${auth.host}" + String.format(
            Locale.ROOT,
            TTS_PATH,
            encode(auth.ig),
            encode(auth.iid),
        )
        val connection = (URL(url).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doInput = true
            connection.doOutput = true
            connection.connectTimeout = TTS_CONNECT_TIMEOUT_MS
            connection.readTimeout = TTS_READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
            connection.setRequestProperty(
                "Content-Type",
                "application/x-www-form-urlencoded; charset=utf-8",
            )
            connection.setRequestProperty("Origin", "https://${auth.host}")
            connection.setRequestProperty("Referer", "https://${auth.host}$AUTH_PATH")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status !in 200..299) {
                return AudioResponse(status, ByteArray(0))
            }
            val bytes = connection.inputStream.use { readLimited(it, MAX_AUDIO_BYTES) }
            if (bytes.isEmpty()) throw IOException("BING_AUDIO_EMPTY")
            QuizTtsCache.validateMp3(bytes)
            return AudioResponse(status, bytes)
        } finally {
            connection.disconnect()
        }
    }

    internal fun buildSsml(text: String, voice: QuizSpeechVoices.Voice): String =
        "<speak version='1.0' xml:lang='${voice.locale}'>" +
            "<voice xml:lang='${voice.locale}' xml:gender='${voice.gender}' " +
            "name='${voice.id}'>" +
            "<prosody rate='-10%'>${escapeSsml(text)}</prosody>" +
            "</voice></speak>"

    internal fun escapeSsml(text: String): String = buildString(text.length + 16) {
        text.forEach { ch ->
            when {
                ch == '&' -> append("&amp;")
                ch == '<' -> append("&lt;")
                ch == '>' -> append("&gt;")
                ch == '\n' || ch == '\t' -> append(ch)
                ch.code < 0x20 || ch.code == 0x7f -> Unit
                else -> append(ch)
            }
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("%7E", "~")

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw IOException("BING_RESPONSE_TOO_LARGE")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    internal fun clearAuth() {
        synchronized(lock) { auth = null }
    }
}