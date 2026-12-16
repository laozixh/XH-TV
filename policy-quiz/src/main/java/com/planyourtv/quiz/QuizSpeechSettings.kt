package com.planyourtv.quiz

import org.json.JSONObject
import java.util.Locale

/** Local quiz voice source. The cloud QB bank does not use this choice. */
enum class QuizSpeechSource(val wire: String) {
    BING("bing"),
    DEEPSEEK("deepseek");

    companion object {
        fun fromWire(raw: String?): QuizSpeechSource? {
            val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.wire == value }
        }
    }
}

/**
 * Parent choices for quiz voice reading.
 *
 * Local speech defaults to Bing and is on without a separate speech consent:
 * the child-mode enable notice covers the default and the Bing data flow.
 * [enabled] now means automatic reading. The quiz page's one icon saves the
 * last tap in the shared TvStore (MMKV): stop turns later pages silent, while
 * read restores automatic reading and replays the current page. This mirrors
 * the phone quiz's remembered auto-read choice.
 * [initialized] is kept so older records that explicitly chose a source keep
 * their choice; an absent record is on by default.
 *
 * Cloud quiz speech comes from QB's TTS and does not use the local source, so
 * it uses [cloudActive] instead. This does not alter the remote-management
 * speech path.
 */
data class QuizSpeechSettings(
    val initialized: Boolean = true,
    val enabled: Boolean = true,
    val source: QuizSpeechSource = QuizSpeechSource.BING,
    val voice: String = QuizSpeechVoices.DEFAULT,
    val readPrompt: Boolean = true,
    val readOptions: Boolean = true,
    val readAnswer: Boolean = true,
) {
    val hasContent: Boolean get() = readPrompt || readOptions || readAnswer

    /** Local auto-read gate: a part was enabled and a source was saved on this build. */
    val active: Boolean get() = initialized && enabled && hasContent

    /**
     * Local manual replay gate. A child can always ask for the current page to
     * be read, even after stopping automatic reading.
     */
    val manualActive: Boolean get() = initialized && hasContent

    /**
     * Cloud auto-read gate. QB already owns the question text and generates/caches
     * the audio, so the local source and consent/key gate do not apply; the
     * parent's enabled and per-part choices still do.
     */
    val cloudActive: Boolean get() = enabled && hasContent

    /** Cloud manual replay gate: only the selected content parts matter. */
    val cloudManualActive: Boolean get() = hasContent

    /**
     * The source a local reading must use, or null when it has to stay silent.
     *
     * Every local page resolves the source here: the explicit Bing choice always
     * plays, DeepSeek plays only while its key and official host are available,
     * and an unavailable DeepSeek choice never falls back to another provider.
     * Question, answer, read-aloud and dictation clips all share this rule; the
     * cloud branches above do not consult it.
     */
    fun localPlaybackSource(deepSeekAvailable: Boolean): QuizSpeechSource? = when (source) {
        QuizSpeechSource.BING -> QuizSpeechSource.BING
        QuizSpeechSource.DEEPSEEK ->
            QuizSpeechSource.DEEPSEEK.takeIf { deepSeekAvailable }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("initialized", initialized)
        .put("enabled", enabled)
        .put("source", source.wire)
        .put("voice", QuizSpeechVoices.normalize(voice))
        .put("readPrompt", readPrompt)
        .put("readOptions", readOptions)
        .put("readAnswer", readAnswer)

    companion object {
        fun fromJson(raw: JSONObject?): QuizSpeechSettings {
            if (raw == null) return QuizSpeechSettings()
            val source = QuizSpeechSource.fromWire(raw.optString("source", ""))
            return QuizSpeechSettings(
                initialized = raw.optBoolean("initialized", true),
                enabled = raw.optBoolean("enabled", true),
                // A record from before the source switch now follows the same
                // keyless Bing default as a new install.
                source = source ?: QuizSpeechSource.BING,
                voice = QuizSpeechVoices.normalize(raw.optString("voice", "")),
                readPrompt = raw.optBoolean("readPrompt", true),
                readOptions = raw.optBoolean("readOptions", true),
                readAnswer = raw.optBoolean("readAnswer", true),
            )
        }
    }
}
