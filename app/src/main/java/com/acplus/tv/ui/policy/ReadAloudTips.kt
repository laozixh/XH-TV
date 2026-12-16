package com.acplus.tv.ui.policy

import android.util.Log

/**
 * Chinese pronunciation hints for the read-aloud feedback page's 发音小技巧
 * section. The read-aloud bank carries only the IPA string (no per-item tip),
 * so the hints are derived at runtime from this curated table: no schema and
 * no cloud change, and a future item gets tips automatically.
 *
 * The bank's IPA is a narrow subset (a unit test walks the whole asset). A
 * symbol missing from the table is skipped and logged by
 * [logUnmappedPhonemes]; nothing is guessed and no placeholder tip is
 * invented.
 */

internal data class PhoneticBreakdown(
    /** Distinct known IPA tokens, in the order they first appear. */
    val tokens: List<String>,
    /** Characters no table entry matched, for diagnostics only. */
    val unknown: List<String>,
)

private data class PhonemeHint(val token: String, val hint: String)

/**
 * Ordered by how much a child benefits from the hint: a word keeps the three
 * highest-priority distinct tokens. Easy consonants are included so even a
 * short word with one hard sound still fills the three lines with real tips.
 */
private val PHONEME_HINTS: List<PhonemeHint> = listOf(
    PhonemeHint("θ", "θ 咬舌音：舌尖轻放上下齿间，送气不振动"),
    PhonemeHint("ð", "ð 咬舌音：舌尖轻放上下齿间，声带振动"),
    PhonemeHint("ŋ", "ŋ 鼻音：舌根抬起，声音从鼻腔出来"),
    PhonemeHint("ʃ", "ʃ 清辅音：嘴唇微撅，气流从舌面送出"),
    PhonemeHint("ʒ", "ʒ 浊辅音：口型同 ʃ，声带振动"),
    PhonemeHint("tʃ", "tʃ 破擦音：先挡住气流再放开，一口气读出"),
    PhonemeHint("dʒ", "dʒ 破擦音：口型同 tʃ，声带振动"),
    PhonemeHint("æ", "æ 大口元音：嘴张大，舌位低，声音短"),
    PhonemeHint("ʌ", "ʌ 短元音：嘴放松半开，声音短而轻"),
    PhonemeHint("ɒ", "ɒ 短元音：嘴张大，嘴唇略圆"),
    PhonemeHint("ɔː", "ɔː 长元音：嘴唇收圆，声音拉长"),
    PhonemeHint("ɜː", "ɜː 长元音：嘴半开，舌头放平，声音拉长"),
    PhonemeHint("eɪ", "eɪ 双元音：从 e 滑到 ɪ，前重后轻"),
    PhonemeHint("aɪ", "aɪ 双元音：从 a 滑到 ɪ，前重后轻"),
    PhonemeHint("ɔɪ", "ɔɪ 双元音：从 ɔ 滑到 ɪ，前重后轻"),
    PhonemeHint("əʊ", "əʊ 双元音：从 ə 滑到 ʊ，前重后轻"),
    PhonemeHint("aʊ", "aʊ 双元音：从 a 滑到 ʊ，前重后轻"),
    PhonemeHint("ɪə", "ɪə 双元音：从 ɪ 滑到 ə，前重后轻"),
    PhonemeHint("eə", "eə 双元音：从 e 滑到 ə，前重后轻"),
    PhonemeHint("ʊə", "ʊə 双元音：从 ʊ 滑到 ə，前重后轻"),
    PhonemeHint("ɪ", "ɪ 短元音：嘴微开，舌头放松，声音短"),
    PhonemeHint("ʊ", "ʊ 短元音：嘴唇略圆，声音短促"),
    PhonemeHint("ə", "ə 弱读音：轻轻带过，不要重读"),
    PhonemeHint("iː", "iː 长元音：嘴角拉开，声音拉长"),
    PhonemeHint("uː", "uː 长元音：嘴唇收圆突出，声音拉长"),
    PhonemeHint("ɑː", "ɑː 长元音：嘴张大，声音拉长"),
    PhonemeHint("e", "e 短元音：嘴半开，声音短促"),
    PhonemeHint("i", "i 短元音：嘴角向两边，声音短"),
    PhonemeHint("u", "u 短元音：嘴唇收圆，声音短促"),
    PhonemeHint("ɑ", "ɑ 元音：嘴张大，声音短"),
    PhonemeHint("ɔ", "ɔ 元音：嘴唇收圆，声音短"),
    PhonemeHint("ɜ", "ɜ 元音：嘴半开，舌头放平"),
    PhonemeHint("a", "a 元音：嘴张大，声音短"),
    PhonemeHint("r", "r 卷舌音：舌尖向后卷，不碰上颚"),
    PhonemeHint("l", "l 舌侧音：舌尖抵上齿龈，气流从舌侧出"),
    PhonemeHint("w", "w 半元音：嘴唇收圆，快速滑向元音"),
    PhonemeHint("j", "j 半元音：舌面抬高，快速滑向元音"),
    PhonemeHint("h", "h 清辅音：轻轻送气，声带不振动"),
    PhonemeHint("v", "v 浊辅音：上齿轻触下唇，声带振动"),
    PhonemeHint("f", "f 清辅音：上齿轻触下唇，轻轻送气"),
    PhonemeHint("z", "z 浊辅音：口型同 s，声带振动"),
    PhonemeHint("s", "s 清辅音：舌尖靠近上齿龈，气流从缝隙出"),
    PhonemeHint("m", "m 鼻音：双唇闭拢，声音从鼻腔出来"),
    PhonemeHint("n", "n 鼻音：舌尖抵上齿龈，声音从鼻腔出来"),
    PhonemeHint("p", "p 清辅音：双唇闭紧再放开，送气"),
    PhonemeHint("b", "b 浊辅音：双唇放开，声带振动"),
    PhonemeHint("t", "t 清辅音：舌尖抵上齿龈再放开，送气"),
    PhonemeHint("d", "d 浊辅音：舌尖抵上齿龈再放开，声带振动"),
    PhonemeHint("k", "k 清辅音：舌根抵软腭再放开，送气"),
    PhonemeHint("ɡ", "ɡ 浊辅音：舌根放开，声带振动"),
)

private const val MAX_PHONEME_HINTS = 3

/** Longest token first so 双元音 and 破擦音 win over their single letters. */
private val PHONEME_BY_LENGTH: List<PhonemeHint> =
    PHONEME_HINTS.sortedByDescending { it.token.length }

private val PHONEME_PRIORITY: Map<String, Int> =
    PHONEME_HINTS.mapIndexed { index, hint -> hint.token to index }.toMap()

private val PHONEME_HINT_BY_TOKEN: Map<String, String> =
    PHONEME_HINTS.associate { it.token to it.hint }

/**
 * Everything that separates tokens: /…/ framing, optional (r) parentheses,
 * stress marks, spaces and the bank's punctuation. A stress mark is a reading
 * cue, not a sound, so it never becomes an unknown-symbol warning.
 */
private val PHONETIC_MARKS: Set<Char> = setOf(
    '/', '[', ']', '(', ')', ',', ';', '-', ' ', '\t', '\n',
    '\'', 'ˈ', 'ˌ',
)

internal fun phoneticBreakdown(phonetic: String): PhoneticBreakdown {
    val tokens = LinkedHashSet<String>()
    val unknown = mutableListOf<String>()
    var index = 0
    while (index < phonetic.length) {
        val char = phonetic[index]
        if (char in PHONETIC_MARKS) {
            index++
            continue
        }
        val match = PHONEME_BY_LENGTH.firstOrNull { phonetic.startsWith(it.token, index) }
        if (match != null) {
            tokens += match.token
            index += match.token.length
        } else {
            unknown += char.toString()
            index++
        }
    }
    return PhoneticBreakdown(tokens.toList(), unknown)
}

/** The most useful distinct hints of a phonetic, in priority order, at most three. */
internal fun readAloudPhonemeHints(phonetic: String): List<String> =
    phoneticBreakdown(phonetic).tokens
        .sortedBy { PHONEME_PRIORITY[it] ?: Int.MAX_VALUE }
        .take(MAX_PHONEME_HINTS)
        .mapNotNull { PHONEME_HINT_BY_TOKEN[it] }

/**
 * The clean 发音小技巧 narration: the title, the IPA-derived hints and the slow
 * reading reminder. The "先点「重听」" instruction sits outside this block and
 * must not be included. The server's `readAloudTips` part uses the same order
 * and table for remote rounds.
 */
internal fun readAloudTipsText(phonetic: String, title: String, slow: String): String =
    (listOf(title) + readAloudPhonemeHints(phonetic) + slow).joinToString("。")

/**
 * A curated bank should never hit this. Log the exact symbol instead of
 * showing a made-up tip; the rest of the tips stay usable.
 */
internal fun logUnmappedPhonemes(phonetic: String) {
    val unknown = phoneticBreakdown(phonetic).unknown
    if (unknown.isNotEmpty()) {
        Log.w("ReadAloudTips", "unmapped IPA ${unknown.joinToString("")} in $phonetic")
    }
}