package com.planyourtv.quiz

import com.planyourtv.policy.quiz.QuizItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizPinyinAnnotatorTest {
    @Test
    fun annotatesEveryHanCharacterAtItsUtf16Index() {
        val text = "盘子里有3个苹果，OK"
        val spans = QuizPinyinAnnotator.pinyinFor(text)
        assertEquals(7, spans.size)
        assertEquals(0, spans[0].index)
        assertEquals("pán", spans[0].pinyin)
        assertEquals("zi", spans[1].pinyin)
        assertEquals(5, spans[4].index)
        assertEquals("个", text.substring(spans[4].index, spans[4].index + 1))
    }

    @Test
    fun trustsMultiCharacterPhraseReadings() {
        val spans = QuizPinyinAnnotator.pinyinFor("一年级")
        assertEquals(listOf("yī", "nián", "jí"), spans.map { it.pinyin })
    }

    @Test
    fun appliesYiAndBuToneSandhi() {
        assertEquals(
            listOf("yí", "gè"),
            QuizPinyinAnnotator.pinyinFor("一个").map { it.pinyin },
        )
        assertEquals(
            listOf("bú", "duì"),
            QuizPinyinAnnotator.pinyinFor("不对").map { it.pinyin },
        )
    }

    @Test
    fun keepsCitationAndOrdinalYi() {
        assertEquals(
            listOf("dì", "yī"),
            QuizPinyinAnnotator.pinyinFor("第一").map { it.pinyin },
        )
        assertEquals(
            listOf("shí", "yī"),
            QuizPinyinAnnotator.pinyinFor("十一").map { it.pinyin },
        )
        assertEquals(
            listOf("yī"),
            QuizPinyinAnnotator.pinyinFor("一（ ）").map { it.pinyin },
        )
    }

    @Test
    fun usesNeutralToneInReduplicatedPatterns() {
        assertEquals(
            listOf("kàn", "yi", "kàn"),
            QuizPinyinAnnotator.pinyinFor("看一看").map { it.pinyin },
        )
        assertEquals(
            listOf("yí", "dòng", "bu", "dòng"),
            QuizPinyinAnnotator.pinyinFor("一动不动").map { it.pinyin },
        )
    }

    @Test
    fun annotatesItemFieldsAndKeepsEnglishUntouched() {
        val item = QuizItem(
            questionId = "q1",
            prompt = "3个苹果",
            options = listOf("2个", "3个"),
            answerIndex = 1,
            explanation = "原来有3个",
        )
        val annotated = QuizPinyinAnnotator.annotate(item)
        assertEquals(listOf("gè", "píng", "guǒ"), annotated.promptPinyin.map { it.pinyin })
        assertEquals(2, annotated.optionPinyin.size)
        assertEquals(listOf("gè"), annotated.optionPinyin[0].map { it.pinyin })
        assertEquals(listOf("yuán", "lái", "yǒu", "gè"), annotated.explanationPinyin.map { it.pinyin })
        assertEquals(0, annotated.listenTextPinyin.size)
    }

    @Test
    fun seedAnnotationOnlyCoversGradesZeroToTwo() {
        fun item(grade: String, scopeGrade: Int?) = QuizItem(
            questionId = "q",
            prompt = "一个",
            options = listOf("一", "二"),
            answerIndex = 0,
            grade = grade,
            scopeGrade = scopeGrade,
        )
        assertTrue(QuizPinyinAnnotator.annotateSeed(item("2", 2)).promptPinyin.isNotEmpty())
        assertTrue(QuizPinyinAnnotator.annotateSeed(item("0", 0)).promptPinyin.isNotEmpty())
        assertTrue(QuizPinyinAnnotator.annotateSeed(item("3", 3)).promptPinyin.isEmpty())
    }
}