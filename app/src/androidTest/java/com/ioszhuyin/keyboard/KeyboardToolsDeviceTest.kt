package com.ioszhuyin.keyboard

import android.content.Intent
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class KeyboardToolsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun keys(view: ZhuyinKeyboardView, field: String): List<Pair<String, RectF>> =
        (view.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(view) as List<*>).map {
            val key = requireNotNull(it)
            val label = key.javaClass.getDeclaredField("label").apply { isAccessible = true }.get(key) as String
            val rect = key.javaClass.getDeclaredField("rect").apply { isAccessible = true }.get(key) as RectF
            label to RectF(rect)
        }

    private fun tap(view: ZhuyinKeyboardView, label: String, field: String = "zhuyinKeys", handled: Boolean = true) {
        val rect = keys(view, field).single { it.first == label }.second
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now + 20, action, rect.centerX(), rect.centerY(), 0)
            try { if (action == MotionEvent.ACTION_DOWN) assertEquals(handled, view.onTouchEvent(event)) else view.onTouchEvent(event) } finally { event.recycle() }
        }
    }

    @Test fun symbolsEmojiAndToolbarDispatchThroughMeasuredTouchRegions() {
        instrumentation.runOnMainSync {
            val view = ZhuyinKeyboardView(instrumentation.targetContext)
            view.layout(0, 0, 1080, 2200)
            val typed = StringBuilder()
            view.onSymbolChar = { typed.append(it) }
            view.setMode(ZhuyinKeyboardView.Mode.NUMBER)
            tap(view, "「"); tap(view, "」")
            view.setMode(ZhuyinKeyboardView.Mode.SYMBOL)
            for (symbol in listOf("『", "』", "【", "】")) tap(view, symbol)
            view.setMode(ZhuyinKeyboardView.Mode.HALF_WIDTH_NUMBER)
            tap(view, "?"); tap(view, "!")
            view.setMode(ZhuyinKeyboardView.Mode.EMOJI)
            tap(view, "😀")
            tap(view, "符號", "toolKeys")
            tap(view, "❤️")
            assertEquals("「」『』【】?!😀❤️", typed.toString())
            var width = 0; var emoji = 0; var paste = 0; var settings = 0
            view.onWidthToggle = { width++ }
            view.onEmoji = { emoji++; view.setMode(ZhuyinKeyboardView.Mode.ZHUYIN) }
            view.onPaste = { paste++ }
            view.onSettings = { settings++ }
            tap(view, "返回", "controlKeys")
            for (label in listOf("全形", "😊", "剪貼簿", "設定")) tap(view, label, "toolKeys")
            assertEquals(listOf(1, 2, 1, 1), listOf(width, emoji, paste, settings))
            assertTrue(keys(view, "toolKeys").all { it.second.top >= view.keyboardContentTop })
        }
    }

    @Test fun toolsCompositionAndPredictionShareOneHeaderWithoutMovingKeys() {
        instrumentation.runOnMainSync {
            val view = ZhuyinKeyboardView(instrumentation.targetContext)
            view.layout(0, 0, 1080, 2200)
            val initialKeys = keys(view, "zhuyinKeys")
            val initialTop = view.keyboardContentTop
            assertEquals(listOf("全形", "😊", "剪貼簿", "編輯", "設定"), keys(view, "toolKeys").map { it.first })
            for ((words, composing) in listOf(listOf("我", "握") to true,
                emptyList<String>() to true, listOf("想", "是", "要", "的") to false)) {
                view.updateCandidateState(words, 0, -1, false, false, composing)
                view.refresh()
                assertTrue(keys(view, "toolKeys").isEmpty())
                assertEquals(initialTop, view.keyboardContentTop, 0.01f)
                assertEquals(initialKeys, keys(view, "zhuyinKeys"))
            }
            view.updateCandidateState(emptyList(), 0, -1, false, false)
            view.refresh()
            assertEquals(5, keys(view, "toolKeys").size)
            assertEquals(initialKeys, keys(view, "zhuyinKeys"))
        }
    }

    @Test fun suggestionsEndInAButtonThatBringsTheToolsBack() {
        instrumentation.runOnMainSync {
            val view = ZhuyinKeyboardView(instrumentation.targetContext)
            view.layout(0, 0, 1080, 2200)
            fun button() = view.javaClass.getDeclaredField("candidateToggleRect")
                .apply { isAccessible = true }.get(view) as RectF
            var dismissed = 0; var expanded = 0; var chosen = 0
            view.onSuggestionsDismiss = { dismissed++ }
            view.onCandidateExpansionToggle = { expanded++ }
            view.onCandidatePress = { chosen++ }
            fun tapButton() {
                val rect = RectF(button())
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now + 20, action, rect.centerX(), rect.centerY(), 0)
                    try { view.onTouchEvent(event) } finally { event.recycle() }
                }
            }
            val words = listOf("想", "是", "要", "的")
            for (hasMore in listOf(false, true)) {
                view.updateCandidateState(words, 0, -1, hasMore, false, dismissible = true)
                view.refresh()
                assertTrue(button().width() > 0f && button().right <= 1080f)
                tapButton()
            }
            assertEquals(listOf(2, 0, 0), listOf(dismissed, expanded, chosen))
            // The second tap of a double tap lands where 「設定」 now is and must do nothing.
            var settings = 0
            view.onSettings = { settings++ }
            view.updateCandidateState(emptyList(), 0, -1, false, false)
            view.refresh()
            tap(view, "設定", "toolKeys", handled = false)
            assertEquals(0, settings)
            SystemClock.sleep(450)
            tap(view, "設定", "toolKeys")
            assertEquals(1, settings)
            // Candidates being composed keep the expand arrow, and none when they all fit.
            view.updateCandidateState(words, 0, 0, true, false, composing = true)
            view.refresh()
            tapButton()
            assertEquals(listOf(2, 1, 0), listOf(dismissed, expanded, chosen))
            view.updateCandidateState(words, 0, 0, false, false, composing = true)
            view.refresh()
            assertEquals(0f, button().width(), 0f)
        }
    }

    @Test fun touchLearningMovesBordersFromRealTouchesAndRespectsPrivateFields() {
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val view = ZhuyinKeyboardView(context)
            view.layout(0, 0, 1080, 2200)
            val learning = TouchLearning()
            view.touchLearning = learning
            val typed = mutableListOf<String>()
            view.onKeyPress = { typed += it }
            fun touch(x: Float, y: Float): String? {
                typed.clear()
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now + 20, action, x, y, 0)
                    try { view.onTouchEvent(event) } finally { event.recycle() }
                }
                return typed.firstOrNull()
            }
            val rects = keys(view, "zhuyinKeys").toMap()
            val top = rects.getValue("ㄊ"); val below = keys(view, "zhuyinKeys").map { it.second }
                .single { it.top > top.bottom && it.top < top.bottom + top.height() && it.contains(top.centerX() - 20, it.centerY()) }
            val edgeX = top.centerX() - 20; val edgeY = below.top + 3
            val before = touch(edgeX, edgeY)
            assertNotEquals("ㄊ", before)
            fun lowTaps() = repeat(12) { for (key in listOf("ㄅ", "ㄆ", "ㄉ", "ㄊ")) {
                val r = rects.getValue(key); assertEquals(key, touch(r.centerX(), r.top + r.height() * .85f)) } }
            learning.forgetPending()
            lowTaps()
            assertEquals("Private fields teach nothing", 0, learning.count)
            assertEquals(before, touch(edgeX, edgeY))
            view.recordTouches = true
            lowTaps()
            assertEquals("ㄊ", touch(edgeX, edgeY))
            // The middle of every key and all of ⌫ and ⇧ stay put.
            for ((label, r) in rects) if (label !in listOf("⌫", "⇧")) assertEquals(label, touch(r.centerX(), r.centerY()))
            var deletes = 0
            view.onBackspace = { deletes++ }
            val back = rects.getValue("⌫")
            for (fx in listOf(.02f, .5f, .98f)) for (fy in listOf(.02f, .98f)) touch(back.left + back.width() * fx, back.top + back.height() * fy)
            assertEquals(6, deletes)
            // Pressing ㄆ, deleting it and pressing ㄊ-side neighbor ㄅ records both taps for ㄅ.
            val fresh = TouchLearning(); view.touchLearning = fresh
            touch(rects.getValue("ㄆ").left + 2, rects.getValue("ㄆ").centerY())
            touch(back.centerX(), back.centerY())
            touch(rects.getValue("ㄅ").centerX(), rects.getValue("ㄅ").centerY())
            fresh.confirm()
            assertEquals(2, fresh.count)
            assertTrue(fresh.encode().lines().single().contains("ㄅ"))
            view.touchLearning = null
            assertEquals(before, touch(edgeX, edgeY))
            // Clearing wins over a keyboard that still holds old records.
            val prefs = TouchLearningStore.prefs(context); val old = prefs.all.toMap()
            try {
                TouchLearningStore.clear(context)
                val open = TouchLearningStore.load(context)
                val box = KeyboardHitBox(0f, 0f, 40f, 40f, true)
                open.tap(TouchLearning.Tap("g:", "ㄅ", 20f, 30f, box)); open.confirm()
                TouchLearningStore.save(context, open)
                assertEquals(1, TouchLearningStore.load(context).count)
                open.tap(TouchLearning.Tap("g:", "ㄅ", 20f, 30f, box)); open.confirm()
                TouchLearningStore.clear(context)
                TouchLearningStore.save(context, open)
                assertEquals(0, TouchLearningStore.load(context).count)
            } finally {
                prefs.edit().clear().apply { for ((k, v) in old) when (v) {
                    is String -> putString(k, v); is Boolean -> putBoolean(k, v); is Long -> putLong(k, v) } }.commit()
            }
        }
    }

    @Test fun restrictedEditorsCannotEnterEmojiOrUseClipboardTools() {
        instrumentation.runOnMainSync {
            val view = ZhuyinKeyboardView(instrumentation.targetContext)
            view.layout(0, 0, 1080, 2200)
            view.setMode(ZhuyinKeyboardView.Mode.EMOJI)
            view.setZhuyinModeAllowed(false)
            assertEquals(ZhuyinKeyboardView.Mode.ENGLISH, view.getMode())
            assertEquals(listOf("設定"), keys(view, "toolKeys").map { it.first })
            view.setMode(ZhuyinKeyboardView.Mode.EMOJI)
            assertEquals(ZhuyinKeyboardView.Mode.ENGLISH, view.getMode())
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test fun publicSettingsPresetsRefreshSlidersAndChangeKeyboardGeometry() {
        val context = instrumentation.targetContext
        val prefs = KeyboardMetrics.prefs(context)
        val previous = prefs.all.toMap()
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            instrumentation.runOnMainSync {
                val views = descendants(activity.window.decorView)
                views.filterIsInstance<Button>().single { it.text == "字體大小、鍵盤高度與外觀" }.performClick()
                val label = views.filterIsInstance<TextView>().single { it.text.startsWith("按鍵高度:") }
                val slider = (label.parent as ViewGroup).getChildAt(1) as SeekBar
                assertEquals(View.VISIBLE, (label.parent.parent as View).visibility)
                val keyboard = ZhuyinKeyboardView(activity)
                keyboard.layout(0, 0, 1080, 2200)
                views.filterIsInstance<Button>().single { it.text == "Pixel 預設" }.performClick()
                keyboard.refresh()
                val pixel = keys(keyboard, "zhuyinKeys").first().second.height()
                assertEquals("按鍵高度: 45.0", label.text.toString())
                assertEquals(110, slider.progress)
                views.filterIsInstance<Button>().single { it.text == "iOS 預設" }.performClick()
                keyboard.refresh()
                val ios = keys(keyboard, "zhuyinKeys").first().second.height()
                assertEquals("按鍵高度: 47.0", label.text.toString())
                assertTrue(ios > pixel)
                val sizeLabel = views.filterIsInstance<TextView>().single { it.text.startsWith("注音字大小:") }
                val sizeSlider = (sizeLabel.parent as ViewGroup).getChildAt(1) as SeekBar
                assertEquals("注音字大小: 28.0", sizeLabel.text.toString())
                sizeSlider.layout(0, 0, 600, 80)
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now + 20, action, 570f, 40f, 0)
                    try { sizeSlider.onTouchEvent(event) } finally { event.recycle() }
                }
                assertTrue(KeyboardMetrics.current(context).zhuyinFontSize > 28f)
                assertFalse(sizeLabel.text.toString() == "注音字大小: 28.0")
                views.filterIsInstance<Button>().single { it.text == "iOS 預設" }.performClick()
                assertEquals("注音字大小: 28.0", sizeLabel.text.toString())
                val bottomBefore = keys(keyboard, "controlKeys").first().second.bottom
                prefs.edit().putFloat(KeyboardMetrics.KEY_BOTTOM_PADDING, 30f).commit()
                keyboard.refresh()
                assertTrue(keys(keyboard, "controlKeys").first().second.bottom < bottomBefore)
                prefs.edit().putFloat(KeyboardMetrics.KEY_KEY_HEIGHT, 70f)
                    .putFloat(KeyboardMetrics.KEY_BOTTOM_PADDING, 50f)
                    .putFloat(KeyboardMetrics.KEY_VERTICAL_GAP, 14f)
                    .putFloat(KeyboardMetrics.KEY_CANDIDATE_BAR_HEIGHT, 64f).commit()
                keyboard.updateCandidateState(listOf("我", "我們"), 0, -1, false, false)
                keyboard.layout(0, 0, 2400, 900)
                keyboard.refresh()
                assertTrue("Keep the editor visible", keyboard.keyboardContentTop >= 269f)
                for (field in listOf("zhuyinKeys", "controlKeys", "toolKeys")) {
                    assertTrue("$field must fit a short landscape window", keys(keyboard, field).all {
                        it.second.top >= 0f && it.second.bottom <= 900.1f && it.second.height() > 0f
                    })
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.finish()
                val edit = prefs.edit().clear()
                for ((key, value) in previous) when (value) {
                    is Float -> edit.putFloat(key, value)
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                }
                edit.commit()
            }
        }
    }
}
