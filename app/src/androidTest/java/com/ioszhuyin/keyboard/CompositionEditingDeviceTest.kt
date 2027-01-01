package com.ioszhuyin.keyboard

import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Actual IME handlers and an Android EditText connection, including delayed selection reports. */
class CompositionEditingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private inner class Fixture {
        val ime = object : IOSZhuyinIME() {
            init { attachBaseContext(instrumentation.targetContext) }
            override fun getCurrentInputConnection() = connection
        }
        val editor = EditText(instrumentation.targetContext).apply {
            setText("前")
            setSelection(1)
        }
        val reports = mutableListOf<IntArray>()
        var immediateReports = false
        var rejectSelection = false
        private val connection = object : InputConnectionWrapper(
            editor.onCreateInputConnection(EditorInfo())!!, false
        ) {
            private fun report() {
                if (immediateReports) this@Fixture.report() else reports += snapshot()
            }
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
                super.setComposingText(text, newCursorPosition).also { report() }
            override fun setSelection(start: Int, end: Int): Boolean =
                if (rejectSelection) false else super.setSelection(start, end).also { report() }
            override fun setComposingRegion(start: Int, end: Int): Boolean =
                super.setComposingRegion(start, end).also { report() }
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                super.commitText(text, newCursorPosition).also { report() }
        }
        init {
            field("editorSelectionStart").setInt(ime, 1)
            field("editorSelectionEnd").setInt(ime, 1)
        }
        fun field(name: String) = IOSZhuyinIME::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun call(name: String, vararg args: Any): Any? = IOSZhuyinIME::class.java.getDeclaredMethod(name,
            *args.map { if (it is Int) Int::class.javaPrimitiveType!! else it.javaClass }.toTypedArray())
            .apply { isAccessible = true }.invoke(ime, *args)
        fun raw() = requireNotNull(field("composingText").get(ime)).toString()
        fun type(text: String) { text.forEach { call("onZhuyinKeyPressed", it.toString()) } }
        fun snapshot() = intArrayOf(editor.selectionStart, editor.selectionEnd,
            BaseInputConnection.getComposingSpanStart(editor.text),
            BaseInputConnection.getComposingSpanEnd(editor.text))
        fun report(value: IntArray = snapshot()) {
            ime.onUpdateSelection(0, 0, value[0], value[1], value[2], value[3])
        }
        fun flush() {
            val queued = reports.toList()
            reports.clear()
            queued.forEach(::report)
        }
        fun select(start: Int, end: Int = start) {
            flush()
            editor.setSelection(start, end)
            report()
        }
        fun assertReading(text: String, cursor: Int) {
            assertEquals(text, raw())
            assertEquals("前$text", editor.text.toString())
            assertEquals(cursor, editor.selectionStart)
            assertEquals(cursor, editor.selectionEnd)
            if (text.isNotEmpty()) {
                assertEquals(1, BaseInputConnection.getComposingSpanStart(editor.text))
                assertEquals(1 + text.length, BaseInputConnection.getComposingSpanEnd(editor.text))
            }
        }
    }

    private fun run(test: Fixture.() -> Unit) {
        ZhuyinDictionary.initialize(instrumentation.targetContext)
        instrumentation.runOnMainSync { Fixture().test() }
    }

    @Test fun movingLeftThenDeletingAndInsertingKeepsReadingUntilExplicitSelection() = run {
        type("ㄋㄧˇㄏㄠˇ")
        flush()
        assertTrue(call("moveEditingCursor", -4) as Boolean)
        flush()
        assertReading("ㄋㄧˇㄏㄠˇ", 3)
        call("handleBackspace")
        flush()
        assertReading("ㄋˇㄏㄠˇ", 2)
        type("ㄧ")
        flush()
        assertReading("ㄋㄧˇㄏㄠˇ", 3)
        assertTrue((field("allCandidates").get(ime) as List<*>).isNotEmpty())
        call("handleCandidateConfirm")
        flush()
        assertTrue(editor.text.toString().startsWith("前你"))
        assertFalse(editor.text.toString().contains("ㄋㄧˇ"))
    }

    @Test fun tappingAndSelectingInsideReadingReplacesOnlySelectedZhuyin() = run {
        type("ㄋㄧˇㄏㄠˇ")
        select(3, 2) // reversed selection over ㄧ
        type("ㄨ")
        flush()
        assertReading("ㄋㄨˇㄏㄠˇ", 3)
        select(1, 3)
        call("handleBackspace")
        flush()
        assertReading("ˇㄏㄠˇ", 1)
        call("handleBackspace") // at start must not erase the last syllable
        flush()
        assertReading("ˇㄏㄠˇ", 1)
    }

    @Test fun toneChangesTheSyllableAtTheCaretAndArrowsDoNotConvertIt() = run {
        type("ㄋㄧˇㄏㄠˇ")
        select(3)
        call("onToneSelected", "ˋ")
        flush()
        assertReading("ㄋㄧˋㄏㄠˇ", 4)
        call("handleEditAction", "◀")
        flush()
        assertReading("ㄋㄧˋㄏㄠˇ", 3)
        call("handleEditAction", "▶")
        flush()
        assertReading("ㄋㄧˋㄏㄠˇ", 4)
    }

    @Test fun toneAfterAStandaloneInitialAppliesToThatInitial() = run {
        type("ㄔ")
        call("onToneSelected", "ˊ")
        flush()
        assertReading("ㄔˊ", 3)
    }

    @Test fun toneAtCaretAfterAStandaloneInitialInsideAReadingAppliesToThatInitial() = run {
        type("ㄔㄕˋㄇㄟˊ")
        select(2) // after ㄔ
        call("onToneSelected", "ˊ")
        flush()
        assertReading("ㄔˊㄕˋㄇㄟˊ", 3)
    }

    @Test fun pickingPartOfASentenceContinuesWordByWord() = run {
        type("ㄨㄛˇㄍㄢˇㄐㄩㄝˊㄋㄧˇㄨˋㄏㄨㄟˋㄌㄜ˙")
        flush()
        @Suppress("UNCHECKED_CAST")
        fun choices() = field("candidateChoices").get(ime) as List<CandidateChoice>
        assertEquals(raw().length, choices().first().end) // a whole sentence first
        val wo = choices().indexOfFirst { it.text == "我" && it.end == 3 }
        assertTrue(wo > 0)
        call("handleCandidatePress", wo)
        reports.clear() // an editor reports a batch edit once, after it ends
        report()
        assertEquals("前我ㄍㄢˇㄐㄩㄝˊㄋㄧˇㄨˋㄏㄨㄟˋㄌㄜ˙", editor.text.toString())
        assertEquals("ㄍㄢˇㄐㄩㄝˊㄋㄧˇㄨˋㄏㄨㄟˋㄌㄜ˙", raw())
        assertEquals("感覺", choices().first().text)
        assertEquals("ㄍㄢˇㄐㄩㄝˊ".length, choices().first().end)
        type("ㄅ") // typing again returns to whole sentences
        flush()
        assertTrue(raw().endsWith("ㄅ"))
        assertEquals(raw().length, choices().first().end)
    }

    @Test fun wordByWordAlsoWhileTheLastSyllableHasNoToneYet() = run {
        @Suppress("UNCHECKED_CAST")
        fun choices() = field("candidateChoices").get(ime) as List<CandidateChoice>
        // Each key is reported back like a real editor before the next one.
        "ㄙㄨㄛˇㄧˇㄓㄜˋㄧˊㄎㄨㄞˋㄕˋㄉㄧㄢˋㄋㄠˇㄘㄞˊㄧㄡˇㄅㄢˋㄈㄚ".forEach { type(it.toString()); flush() }
        val suo = choices().indexOfFirst { it.text == "所" }
        assertTrue(choices().map { it.text }.toString(), suo > 0)
        call("handleCandidatePress", suo)
        reports.clear()
        report()
        assertEquals("ㄧˇㄓㄜˋㄧˊㄎㄨㄞˋㄕˋㄉㄧㄢˋㄋㄠˇㄘㄞˊㄧㄡˇㄅㄢˋㄈㄚ", raw())
        assertTrue(choices().map { it.text }.toString(), choices().first().end < raw().length)
        assertTrue(choices().first().text.length <= 3)
    }

    @Test fun sentencePunctuationReturnsToZhuyinLikeIos() = run {
        val view = ZhuyinKeyboardView(instrumentation.targetContext).apply { layout(0, 0, 1080, 1800) }
        field("keyboardView").set(ime, view)
        for (page in listOf(ZhuyinKeyboardView.Mode.NUMBER, ZhuyinKeyboardView.Mode.SYMBOL)) {
            for (mark in listOf("。", "，", "、", "？", "！")) {
                if (page == ZhuyinKeyboardView.Mode.SYMBOL && mark == "、") continue
                view.setMode(page)
                call("handleSymbolChar", mark)
                assertEquals("$page $mark", ZhuyinKeyboardView.Mode.ZHUYIN, view.getMode())
            }
        }
        // Digits and other marks keep the page, so numbers can be typed in a row.
        view.setMode(ZhuyinKeyboardView.Mode.NUMBER)
        call("handleSymbolChar", "1")
        call("handleSymbolChar", "（")
        assertEquals(ZhuyinKeyboardView.Mode.NUMBER, view.getMode())
        assertTrue(editor.text.toString().endsWith("1（"))
    }

    @Test fun particlesAppearWhateverToneWasTyped() {
        for ((reading, particle) in listOf("ㄇㄚˊ" to "嗎", "ㄇㄚˋ" to "嗎", "ㄇㄚˇ" to "嗎", "ㄍㄜˊ" to "個", "ㄍㄜˉ" to "個",
            "ㄧˊ" to "一", "ㄧˋ" to "一", "ㄅㄨˊ" to "不")) run {
            reading.forEach { type(it.toString()); flush() }
            val shown = (field("allCandidates").get(ime) as List<*>).take(4)
            assertTrue("$reading: $shown", particle in shown)
            if (reading == "ㄅㄨˊ") assertEquals("不", shown.first())
        }
    }

    @Test fun fullyTonedReadingDoesNotMatchWordsWithOtherTones() = run {
        type("ㄋㄧˇㄨˋㄏㄨㄟˋㄌㄜ˙")
        flush()
        @Suppress("UNCHECKED_CAST")
        val choices = field("candidateChoices").get(ime) as List<CandidateChoice>
        assertEquals("你誤會了", choices.first().text)
        assertTrue(choices.none { "泥污" in it.text || "回了" in it.text })
    }

    @Test fun aSyllableWithAnUnusedToneStillLetsTheSentenceCompose() = run {
        type("ㄖㄢˋㄨㄛˋㄕˋㄍㄢˋㄌㄧˊㄒㄧˉ") // no character reads ㄖㄢˋ
        flush()
        @Suppress("UNCHECKED_CAST")
        val choices = field("candidateChoices").get(ime) as List<CandidateChoice>
        assertTrue(choices.isNotEmpty())
        assertEquals(raw().length, choices.first().end)
    }

    @Test fun spaceDragStopsAtTheReadingEdgesInsteadOfLeavingIt() = run {
        type("ㄋㄧˇㄏㄠˇ")
        flush()
        call("moveCursorWithinReading", 3)
        flush()
        assertReading("ㄋㄧˇㄏㄠˇ", 7)
        call("moveCursorWithinReading", -20)
        flush()
        assertReading("ㄋㄧˇㄏㄠˇ", 1)
        call("moveCursorWithinReading", 20)
        flush()
        assertReading("ㄋㄧˇㄏㄠˇ", 7)
        assertTrue((field("allCandidates").get(ime) as List<*>).isNotEmpty())
    }

    @Test fun modelReplacesTheFirstSentenceThroughTheKeyboard() {
        val pushed = java.io.File("/data/local/tmp/zhuyin_rerank")
        org.junit.Assume.assumeTrue(java.io.File(pushed, RerankModelPack.MODEL).canRead())
        ZhuyinDictionary.initialize(instrumentation.targetContext)
        val model = CandidateReranker.open(pushed)
        lateinit var fixture: Fixture
        instrumentation.runOnMainSync {
            fixture = Fixture().apply {
                field("reranker").set(ime, model)
                type("ㄏㄡˋㄒㄩㄢˇㄗˋㄅㄨˊㄗㄞˋㄉㄧˋㄧˉㄍㄜ˙")
                flush()
                @Suppress("UNCHECKED_CAST")
                val first = (field("candidateChoices").get(ime) as List<CandidateChoice>).first().text
                assertTrue(first, first.endsWith("的一個")) // the dictionary's own choice, shown at once
            }
        }
        var first = ""
        var waits = 0
        while (!first.endsWith("第一個") && waits++ < 50) {
            Thread.sleep(100)
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                first = (fixture.field("candidateChoices").get(fixture.ime) as List<CandidateChoice>).first().text
            }
        }
        model.close()
        assertTrue(first, first.endsWith("第一個"))
    }

    @Test fun delayedCallbacksCannotResetTheCaretOrLoseRapidEdits() = run {
        type("ㄋㄧˇㄏㄠˇ")
        flush()
        call("moveEditingCursor", -4)
        call("handleBackspace")
        type("ㄧ")
        flush()
        assertReading("ㄋㄧˇㄏㄠˇ", 3)
        call("handleBackspace")
        flush()
        assertReading("ㄋˇㄏㄠˇ", 2)
    }

    @Test fun returnAfterToneConfirmsWithoutBreakingTheLine() = run {
        type("ㄋㄧˇ")
        flush()
        assertTrue((field("allCandidates").get(ime) as List<*>).isNotEmpty())
        call("handleReturn")
        flush()
        assertEquals("", raw())
        assertEquals("前你", editor.text.toString())
        call("handleReturn")
        flush()
        assertEquals("前你\n", editor.text.toString())
    }

    @Test fun returnAfterToneCanConfirmAndBreakTheLineWhenEnabled() = run {
        ReturnKeyOptions.setConfirmThenNewline(instrumentation.targetContext, true)
        try {
            type("ㄋㄧˇ")
            flush()
            call("handleReturn")
            flush()
            assertEquals("", raw())
            assertEquals("前你\n", editor.text.toString())
        } finally {
            ReturnKeyOptions.setConfirmThenNewline(instrumentation.targetContext, false)
        }
    }

    @Test fun leavingReadingPreservesLiteralZhuyinAndDoesNotChooseFirstCandidate() = run {
        type("ㄋㄧˇ")
        flush()
        call("moveEditingCursor", -4)
        flush()
        assertEquals("", raw())
        assertEquals("前ㄋㄧˇ", editor.text.toString())
        assertEquals(0, editor.selectionStart)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
    }

    @Test fun boundslessEditorCanReattachReadingAtAnInternalCaretWithoutDuplicatingIt() = run {
        type("ㄋㄧˇ")
        flush()
        call("moveEditingCursor", -1)
        flush()
        report(intArrayOf(3, 3, -1, -1))
        call("handleBackspace")
        flush()
        assertReading("ㄋˇ", 2)
    }

    @Test fun deletingTheWholeReadingThenTypingBeforeCallbacksKeepsCorrectPosition() = run {
        type("ㄋ")
        flush()
        call("handleBackspace")
        type("ㄏㄠˇ")
        flush()
        assertReading("ㄏㄠˇ", 4)
        call("moveEditingCursor", -2)
        flush()
        assertReading("ㄏㄠˇ", 2)
    }

    @Test fun synchronousSelectionReportsKeepInteriorCaretAndCandidateCommitWorking() = run {
        immediateReports = true
        type("ㄋㄧˇㄏㄠˇ")
        call("moveEditingCursor", -4)
        call("handleBackspace")
        type("ㄧ")
        assertReading("ㄋㄧˇㄏㄠˇ", 3)
        call("handleCandidateConfirm")
        assertTrue(editor.text.toString().startsWith("前你"))
        assertFalse(editor.text.toString().contains("ㄋㄧˇ"))
    }

    @Test fun copyToolPreservesRawReadingRatherThanAutoSelectingCandidate() = run {
        type("ㄋㄧˇ")
        select(1, 4)
        call("handleEditAction", "複製")
        assertEquals("前ㄋㄧˇ", editor.text.toString())
        assertEquals("", raw())
        assertEquals(1, editor.selectionStart)
        assertEquals(4, editor.selectionEnd)
    }

    @Test fun boundslessReversedSelectionCanBeReplacedWithoutShiftingTheReading() = run {
        type("ㄋㄧˇ")
        select(3, 2)
        // Mark the existing span uncertain, as a boundsless editor report would.
        field("editorCompositionPending").setBoolean(ime, true)
        type("ㄨ")
        flush()
        assertReading("ㄋㄨˇ", 3)
    }

    @Test fun rejectedCaretRestoreFallsBackToTheActualEditorCaretForFurtherTyping() = run {
        type("ㄋㄧˇ")
        flush()
        call("moveEditingCursor", -1)
        flush()
        rejectSelection = true
        type("ㄨ")
        flush()
        assertReading("ㄋㄧㄨˇ", 5)
        rejectSelection = false
        type("ㄏ")
        flush()
        assertReading("ㄋㄧㄨˇㄏ", 6)
    }

    /** 「我們」 has just been chosen and its suggestions are showing. */
    private fun Fixture.suggestAfterWomen(): ZhuyinKeyboardView {
        val view = ZhuyinKeyboardView(instrumentation.targetContext)
        view.layout(0, 0, 1080, 2200)
        field("keyboardView").set(ime, view)
        field("personalizationAllowed").setBoolean(ime, true)
        editor.setText("前我們")
        editor.setSelection(3)
        field("editorSelectionStart").setInt(ime, 3)
        field("editorSelectionEnd").setInt(ime, 3)
        field("lastCommittedWord").set(ime, "我們")
        call("showNextWordSuggestions", "", "")
        assertTrue(field("showingNextWordSuggestions").getBoolean(ime))
        return view
    }
    private fun Fixture.suggestions() = field("allCandidates").get(ime) as List<*>

    @Test fun firstBackspaceDeletesAndSuggestsForWhatIsLeft() = run {
        suggestAfterWomen()
        call("handleBackspaceDown")
        call("handleBackspaceUp")
        report()
        assertEquals("前我", editor.text.toString())
        assertEquals("們", suggestions().first())
        call("handleCandidatePress", 0) // One tap undoes a slip.
        assertEquals("前我們", editor.text.toString())
        repeat(2) { call("handleBackspace"); report() }
        assertEquals("前", editor.text.toString())
        assertTrue("The tools return once the word is gone", suggestions().isEmpty())
        call("handleBackspace")
        assertEquals("", editor.text.toString())
    }

    @Test fun deletingAMarkOffersOtherMarks() = run {
        suggestAfterWomen()
        for ((before, left) in listOf("好嗎。" to "好嗎", "ok。" to "ok", "好？？" to "好？")) {
            editor.setText(before)
            editor.setSelection(before.length)
            field("editorSelectionStart").setInt(ime, before.length)
            field("editorSelectionEnd").setInt(ime, before.length)
            field("lastCommittedWord").set(ime, "")
            call("showNextWordSuggestions", "", "")
            call("handleBackspace")
            report()
            assertEquals(left, editor.text.toString())
            assertEquals(8, suggestions().size)
            assertEquals(before.takeLast(1), suggestions().last())
            call("handleCandidatePress", 1)
            assertEquals(left.length + 1, editor.text.length)
            assertTrue(suggestions().isEmpty())
        }
    }

    @Test fun wordChosenBeforeItsLastToneStillGetsSuggestions() = run {
        suggestAfterWomen()
        field("lastCommittedWord").set(ime, "")
        type("ㄏㄠˇㄇㄚ")
        flush()
        call("handleCandidateConfirm")
        flush()
        assertTrue(editor.text.toString(), editor.text.toString().endsWith("嗎"))
        assertEquals("？", suggestions().first())
    }

    @Test fun dismissingSuggestionsKeepsTheTextAndWordDeletionClearsThem() = run {
        val view = suggestAfterWomen()
        view.onSuggestionsDismiss = { call("dismissNextWordSuggestions") }
        view.onSuggestionsDismiss?.invoke()
        assertEquals("前我們", editor.text.toString())
        assertTrue(suggestions().isEmpty())
        suggestAfterWomen()
        call("handleBackspaceWord")
        assertTrue(suggestions().isEmpty())
        assertTrue(editor.text.length < 3)
    }

    @Test fun backspaceWithTheCaretMovedElsewhereDoesNotSuggestForTheOldWord() = run {
        suggestAfterWomen()
        editor.setSelection(1)
        call("handleBackspace")
        assertEquals("我們", editor.text.toString())
        assertTrue(suggestions().isEmpty())
    }
}
