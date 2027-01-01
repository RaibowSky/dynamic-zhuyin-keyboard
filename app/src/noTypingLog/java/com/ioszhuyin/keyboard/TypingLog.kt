package com.ioszhuyin.keyboard

import android.app.Activity
import android.content.Context
import android.view.View

/** Published builds record nothing: these calls are empty and there is no code behind them. */
@Suppress("UNUSED_PARAMETER")
internal object TypingLog {
    const val TOUCHES = false
    fun touched(context: Context, page: String, seen: String, got: String, x: Float, y: Float,
        endX: Float, endY: Float, box: KeyboardHitBox?, heldMs: Long) = Unit
    fun committed(context: Context, raw: String, offered: String, chosen: String, remaining: String) = Unit
    fun readingEdited(raw: String) = Unit
    fun textRemoved(text: String) = Unit
    fun forget() = Unit
    fun settingsView(activity: Activity): View? = null
}
