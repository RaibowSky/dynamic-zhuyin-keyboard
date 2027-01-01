package com.ioszhuyin.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalloutAndWordBackspaceTest {
    @Test fun calloutIsWiderAndSitsAboveTheKey() {
        val box = KeyCalloutLayout.bubble(100f, 200f, 140f, 250f, 400f)
        assertEquals(56f, box.right - box.left, 0.01f)
        assertEquals(120f, (box.left + box.right) / 2f, 0.01f)
        assertEquals(200f, box.bottom, 0.01f)
        assertEquals(147.5f, box.top, 0.01f)
    }

    @Test fun edgeKeyCalloutsLeanInward() {
        val left = KeyCalloutLayout.bubble(0f, 200f, 40f, 250f, 400f)
        assertEquals(0f, left.left, 0.01f)
        assertTrue(left.right >= 40f)
        val right = KeyCalloutLayout.bubble(360f, 200f, 400f, 250f, 400f)
        assertEquals(400f, right.right, 0.01f)
        assertTrue(right.left <= 360f)
    }

    @Test fun calloutNeverLeavesTheTopOfTheView() {
        val box = KeyCalloutLayout.bubble(100f, 20f, 140f, 70f, 400f)
        assertEquals(0f, box.top, 0.01f)
    }

    @Test fun wordBackspaceDeletesLatinWordWithTrailingSpaces() {
        assertEquals(6, WordBackspace.codeUnitsToDelete("hello world "))
        assertEquals(5, WordBackspace.codeUnitsToDelete("hello"))
    }

    @Test fun wordBackspaceDeletesShortChineseRuns() {
        assertEquals(4, WordBackspace.codeUnitsToDelete("今天天氣很好"))
        assertEquals(2, WordBackspace.codeUnitsToDelete("好，天氣"))
    }

    @Test fun wordBackspaceFallsBackForPunctuationAndEmpty() {
        assertEquals(0, WordBackspace.codeUnitsToDelete("今天，"))
        assertEquals(0, WordBackspace.codeUnitsToDelete(""))
        assertEquals(0, WordBackspace.codeUnitsToDelete(null))
        assertEquals(3, WordBackspace.codeUnitsToDelete("   "))
    }

    @Test fun repeaterSwitchesToWordsAfterHolding() {
        val tasks = ArrayList<Runnable>()
        val log = ArrayList<String>()
        val repeater = BackspaceRepeater(
            deleteOnce = { log += "char" },
            schedule = { task, _ -> tasks += task },
            cancel = { },
            repeatsBeforeWords = 2,
            deleteWord = { log += "word" }
        )
        repeater.press()
        repeat(4) { tasks.removeAt(0).run() }
        assertEquals(listOf("char", "char", "char", "word", "word"), log)
        repeater.release()
    }
}
