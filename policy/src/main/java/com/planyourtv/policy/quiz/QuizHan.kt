package com.planyourtv.policy.quiz

/**
 * True when [codePoint] is a Han (CJK ideographic) character.
 *
 * Written as Unicode block ranges because [Character.UnicodeScript.of] needs
 * Android API 24 and the app still runs on API 21 TVs. The ranges cover the
 * blocks a question can realistically contain: Unified Ideographs, Extension A,
 * Compatibility Ideographs, the supplementary ideographic planes, and the few
 * standalone Han marks (々, 〇, canonical radicals).
 */
fun isHanCodePoint(codePoint: Int): Boolean = when (codePoint) {
    in 0x2E80..0x2EFF, // CJK Radicals Supplement
    in 0x2F00..0x2FDF, // Kangxi Radicals
    0x3005, 0x3007, // 々, 〇
    in 0x3021..0x3029, // Hangzhou numerals
    in 0x3038..0x303B, // counting rod numerals
    in 0x3400..0x4DBF, // Unified Ideographs Extension A
    in 0x4E00..0x9FFF, // Unified Ideographs
    in 0xF900..0xFAFF, // Compatibility Ideographs
    in 0x20000..0x2FA1F, // Extensions B–F and Compatibility Supplement
    in 0x30000..0x323AF, // Extensions G–H
    -> true

    else -> false
}