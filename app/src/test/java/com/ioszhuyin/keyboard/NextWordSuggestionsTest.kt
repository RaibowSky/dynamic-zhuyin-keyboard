package com.ioszhuyin.keyboard

import org.junit.Assert.*
import org.junit.Test

class NextWordSuggestionsTest {
    @Test fun removedMarkOffersTheOthersFirst() {
        assertEquals(listOf("，", "！", "？", "、", "～", "…", "：", "。"), NextWordSuggestions.marksInsteadOf("。", "天氣"))
        assertEquals("？", NextWordSuggestions.marksInsteadOf("。", "好嗎").first())
        assertEquals("＠", NextWordSuggestions.marksInsteadOf("＠", "好").last())
        assertEquals("好嗎", NextWordSuggestions.tail("ok好嗎"))
        assertEquals("k", NextWordSuggestions.tail("好ok"))
        assertEquals("😊", NextWordSuggestions.tail("好😊"))
        assertEquals("", NextWordSuggestions.tail(""))
        assertTrue(listOf("。", "?", "～", "」").all(NextWordSuggestions::isMark))
        assertFalse(listOf("好", "a", "1", " ", "", "……").any(NextWordSuggestions::isMark))
    }

    @Test fun learnedWordsPrecedeStarterSuggestionsWithoutDuplicates() {
        assertEquals(listOf("您", "你", "大家", "幫忙"),
            NextWordSuggestions.suggest("謝謝", listOf("您", "你", "您")))
        assertEquals(listOf("快樂"), NextWordSuggestions.suggest("生日", emptyList()))
    }
    @Test fun sentenceBoundariesAndNonChineseInputAreNotLearningContexts() {
        for (word in listOf("", "test@example.com", "你好！", "123456", "你 好")) {
            assertFalse(NextWordSuggestions.eligible(word))
            assertTrue(NextWordSuggestions.suggest(word, listOf("你")).isEmpty())
        }
        assertEquals(emptyList<String>(), NextWordSuggestions.suggest("未知", listOf("123", "😀")))
        assertTrue(NextWordSuggestions.learningKey("你好").startsWith("@next:"))
    }
}

class NextWordTableTest {
    private val table = NextWordTable.parse(
        sequenceOf("# header", "測\t試 驗 量", "測試\t版 儀", "試\t用", "").asSequence()
    )

    @Test fun parseSkipsCommentsAndBlankLines() {
        assertEquals(setOf("測", "測試", "試"), table.keys)
        assertEquals(listOf("試", "驗", "量"), table["測"])
    }

    @Test fun longerPrefixWinsThenFallsBackToLastCharacters() {
        assertEquals(listOf("版", "儀", "用"), NextWordTable.lookup(table, "測試"))
        assertEquals(listOf("試", "驗", "量"), NextWordTable.lookup(table, "測"))
        assertTrue(NextWordTable.lookup(table, "未知").isEmpty())
    }

    @Test fun restOfALongerWordIsOfferedOnlyForTheWholeCommittedText() {
        val marked = NextWordTable.parse(sequenceOf("邊\t+緣 走", "一邊\t說"))
        assertEquals(listOf("緣", "走"), NextWordTable.lookup(marked, "邊"))
        assertEquals(listOf("說", "走"), NextWordTable.lookup(marked, "一邊"))
    }

    @Test fun questionParticleIsFollowedByAQuestionMarkNotMorphine() {
        val real = java.io.File("src/main/assets/next_word.tsv").useLines { NextWordTable.parse(it) }
        for (text in listOf("嗎", "裡面有嗎")) assertFalse("啡" in NextWordTable.lookup(real, text))
        assertEquals(listOf("？", "，", "。", "！"), NextWordSuggestions.punctuationAfter("有嗎"))
        assertEquals("，", NextWordSuggestions.punctuationAfter("你好").first())
        assertTrue("們" in NextWordTable.lookup(real, "我"))
    }

    @Test fun bundledContinuationsFollowLearnedAndStarterSuggestions() {
        assertEquals(listOf("您", "你", "大家", "幫忙", "妳"),
            NextWordSuggestions.suggest("謝謝", listOf("您"), listOf("你", "妳", "123")))
        assertEquals(listOf("試", "驗"), NextWordSuggestions.suggest("測", emptyList(), listOf("試", "驗")))
    }

    @Test fun deletedCharacterLeadsTheSuggestionsOnce() {
        assertEquals(listOf("們", "想", "的"), NextWordSuggestions.withRestored("們", listOf("想", "們", "的")))
        assertEquals(listOf("想"), NextWordSuggestions.withRestored("", listOf("想")))
        assertEquals(8, NextWordSuggestions.withRestored("零", "一二三四五六七八".map(Char::toString)).size)
    }
}
