package com.ioszhuyin.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenReadingsTest {
    @Test fun ohIsFirstUnderTheReadingPeopleType() {
        assertEquals(listOf("噢", "漚", "慪"), SpokenReadings.merge("ㄡˋ", listOf("漚", "慪")))
        assertEquals(listOf("噢"), SpokenReadings.merge("ㄡ˙", null))
        assertEquals(listOf("不", "醭"), SpokenReadings.merge("ㄅㄨˊ", listOf("醭")))
    }

    @Test fun everydayWordsStayInFrontAndNothingRepeats() {
        assertEquals(listOf("後", "候", "厚", "吼", "齁", "后"),
            SpokenReadings.merge("ㄏㄡˋ", listOf("後", "候", "厚", "后")))
        val again = SpokenReadings.merge("ㄡˋ", listOf("漚", "噢"))!!
        assertEquals(again.distinct(), again)
        assertTrue("噢" in again)
    }

    @Test fun otherReadingsAreUntouched() {
        assertNull(SpokenReadings.merge("ㄅㄆ", null))
        assertEquals(listOf("我"), SpokenReadings.merge("ㄨㄛˇ", listOf("我")))
    }
}
