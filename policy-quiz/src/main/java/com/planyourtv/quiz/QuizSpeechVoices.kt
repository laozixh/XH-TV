package com.planyourtv.quiz

/**
 * The local quiz voice catalogue.
 *
 * The ids are the public Bing translator voice names; the shared settings and every shell's
 * TTS client resolve through this one list so a saved voice always maps back to the same id.
 * [ALL] is the parent-selectable Chinese set and stays unchanged; [EN_ALL] is the fixed
 * English set used by the read-aloud prompt/correction and dictation prompt clips when the
 * parent chose the Bing source, never offered in the Chinese picker.
 */
object QuizSpeechVoices {
    const val DEFAULT = "zh-CN-XiaoxiaoNeural"

    data class Voice(
        val id: String,
        val gender: String,
        /** SSML language of this voice; a Chinese voice must not read English text. */
        val locale: String = "zh-CN",
    )

    val ALL: List<Voice> = listOf(
        Voice("zh-CN-XiaoxiaoNeural", "Female"),
        Voice("zh-CN-YunxiNeural", "Male"),
        Voice("zh-CN-XiaoyanNeural", "Female"),
        Voice("zh-CN-YunxiaNeural", "Male"),
    )

    /** English correction voices; the first one is the read-aloud teacher voice. */
    val EN_ALL: List<Voice> = listOf(
        Voice("en-US-JennyNeural", "Female", "en-US"),
        Voice("en-US-GuyNeural", "Male", "en-US"),
    )

    fun voice(id: String?): Voice? {
        val normalized = id?.trim().orEmpty()
        return (ALL + EN_ALL).firstOrNull { it.id.equals(normalized, ignoreCase = true) }
    }

    /** The stored voice id, or the default when the saved value is unknown. */
    fun normalize(id: String?): String = voice(id)?.id ?: DEFAULT

    fun namespace(voiceId: String): String = "bing:${normalize(voiceId)}"
}
