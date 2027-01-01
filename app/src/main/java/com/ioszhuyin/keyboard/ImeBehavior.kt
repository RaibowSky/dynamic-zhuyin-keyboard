package com.ioszhuyin.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo

internal enum class EditorActionPlan(
    val committedText: String? = null,
    val allowsKeyEventFallback: Boolean = true
) {
    CUSTOM_ACTION,
    DEFAULT_ACTION,
    INSERT_NEWLINE(committedText = "\n", allowsKeyEventFallback = false)
}

internal enum class EditorKeyboardMode {
    ZHUYIN,
    ENGLISH,
    NUMBER
}

internal object ImeBehavior {
    private const val CANDIDATE_ROW_UNITS = 9

    @Suppress("InlinedApi")
    fun allowsPersonalizedLearning(inputType: Int?, imeOptions: Int?): Boolean {
        if (inputType == null || imeOptions == null) return false
        if ((imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return false

        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        if (inputClass != InputType.TYPE_CLASS_TEXT) return false

        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return variation !in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        )
    }

    /**
     * Whether copied text may go into the clipboard history. Selecting text on a page or in a
     * chat focuses something that is no editor (TYPE_NULL): that is not a private field.
     */
    @Suppress("InlinedApi")
    fun allowsClipboardCapture(inputType: Int?, imeOptions: Int?): Boolean {
        if (inputType == null || imeOptions == null) return true
        if (inputType == InputType.TYPE_NULL) return (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
        return allowsPersonalizedLearning(inputType, imeOptions)
    }

    fun editorActionPlan(hasCustomActionLabel: Boolean, imeOptions: Int): EditorActionPlan {
        if ((imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) {
            return EditorActionPlan.INSERT_NEWLINE
        }
        if (hasCustomActionLabel) return EditorActionPlan.CUSTOM_ACTION

        return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_NONE,
            EditorInfo.IME_ACTION_UNSPECIFIED -> EditorActionPlan.INSERT_NEWLINE
            else -> EditorActionPlan.DEFAULT_ACTION
        }
    }

    fun returnKeyLabel(actionLabel: CharSequence?, imeOptions: Int): String {
        if ((imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "換行"
        actionLabel?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_SEARCH -> "搜尋"
            EditorInfo.IME_ACTION_SEND -> "傳送"
            EditorInfo.IME_ACTION_NEXT -> "下一步"
            EditorInfo.IME_ACTION_DONE -> "完成"
            EditorInfo.IME_ACTION_PREVIOUS -> "上一個"
            else -> "換行"
        }
    }

    fun keyboardMode(inputType: Int?, imeOptions: Int? = null): EditorKeyboardMode {
        val forceAscii = imeOptions != null &&
            (imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) != 0
        if (inputType == null) {
            return if (forceAscii) EditorKeyboardMode.ENGLISH else EditorKeyboardMode.ZHUYIN
        }
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        when (inputClass) {
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_DATETIME,
            InputType.TYPE_CLASS_PHONE -> return EditorKeyboardMode.NUMBER
        }
        if (forceAscii) return EditorKeyboardMode.ENGLISH
        if (
            inputClass == InputType.TYPE_CLASS_TEXT &&
            variation in setOf(
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
        ) {
            return EditorKeyboardMode.ENGLISH
        }
        return EditorKeyboardMode.ZHUYIN
    }

    fun candidatePageSize(candidates: List<String>): Int {
        val longest = candidates.maxOfOrNull { candidate ->
            candidate.codePointCount(0, candidate.length)
        } ?: 1
        return (CANDIDATE_ROW_UNITS / longest.coerceAtLeast(1)).coerceIn(1, CANDIDATE_ROW_UNITS)
    }

    fun zhuyinControlLabels(
        showFinalPage: Boolean,
        returnLabel: String = "換行",
        composing: Boolean = false
    ): List<String> =
        if (showFinalPage) {
            listOf("123", "ABC", "一聲", "選定")
        } else {
            // While Zhuyin is being composed, Return only confirms it.
            listOf("123", "ABC", "空白", if (composing) "選定" else returnLabel)
        }
}

internal object CandidatePanelBehavior {
    fun rowCount(candidateCount: Int, columnCount: Int): Int {
        if (candidateCount <= 0) return 0
        return (candidateCount + columnCount.coerceAtLeast(1) - 1) /
            columnCount.coerceAtLeast(1)
    }

    fun clampScroll(offset: Float, contentHeight: Float, viewportHeight: Float): Float =
        offset.coerceIn(0f, (contentHeight - viewportHeight).coerceAtLeast(0f))

    fun pageAfterSwipe(currentPage: Int, delta: Int, pageCount: Int): Int {
        if (pageCount <= 0) return 0
        return (currentPage + delta).coerceIn(0, pageCount - 1)
    }
}

internal data class KeyboardHitBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val enabled: Boolean = true
)

/**
 * Tuning knobs for how a finger becomes a key. Adjust these on device if taps
 * still feel slightly high, low, or easy to cancel.
 */
internal object KeyboardTouchPolicy {
    /**
     * A finger-up still produces the key from finger-down when the contact stays
     * inside this radius. This is the natural roll of a tap, not a slide to a
     * different key.
     */
    const val TAP_HOLD_RADIUS_DP = 20f

    enum class KeyRelease {
        ORIGINAL,
        UNDER_FINGER,
        CANCEL
    }

    fun keyRelease(
        downX: Float,
        downY: Float,
        upX: Float,
        upY: Float,
        hadTarget: Boolean,
        stillOnOriginal: Boolean,
        fingerOnTypingKey: Boolean,
        holdRadiusPx: Float
    ): KeyRelease {
        if (!hadTarget) return KeyRelease.CANCEL
        val dx = upX - downX
        val dy = upY - downY
        if (dx * dx + dy * dy <= holdRadiusPx * holdRadiusPx) return KeyRelease.ORIGINAL
        if (stillOnOriginal) return KeyRelease.ORIGINAL
        if (fingerOnTypingKey) return KeyRelease.UNDER_FINGER
        return KeyRelease.CANCEL
    }
}

internal object KeyboardHitTesting {
    /**
     * Grows enabled keys so the gaps, staggered-row side margins, and the padding
     * around a row belong to a key. Disabled boxes stay uncovered. Visual rects
     * are unchanged; only the returned hit boxes grow, and they never shrink.
     */
    fun expandEnabledHits(
        boxes: List<KeyboardHitBox>,
        rows: List<Int>,
        leftBound: Float,
        rightBound: Float,
        topBound: Float,
        bottomBound: Float
    ): List<KeyboardHitBox> {
        require(boxes.size == rows.size)
        if (boxes.isEmpty()) return emptyList()
        val expanded = boxes.toMutableList()
        val rowIds = rows.distinct().sorted()
        val enabledByRow = rowIds.associateWith { row ->
            boxes.indices.filter { rows[it] == row && boxes[it].enabled }.sortedBy { boxes[it].left }
        }
        rowIds.forEachIndexed { rowPosition, row ->
            val members = enabledByRow.getValue(row)
            if (members.isEmpty()) return@forEachIndexed
            val spanTop = members.minOf { boxes[it].top }
            val spanBottom = members.maxOf { boxes[it].bottom }
            val proposedTop = if (rowPosition == 0) {
                topBound
            } else {
                val previous = rowIds[rowPosition - 1]
                // Disabled slots still define a row's geometry. An empty emoji
                // row must not let a neighboring key expand across the whole grid.
                val previousBottom = boxes.indices.filter { rows[it] == previous }
                    .maxOf { boxes[it].bottom }
                (previousBottom + spanTop) / 2f
            }
            val proposedBottom = if (rowPosition == rowIds.lastIndex) {
                bottomBound
            } else {
                val next = rowIds[rowPosition + 1]
                val nextTop = boxes.indices.filter { rows[it] == next }.minOf { boxes[it].top }
                (spanBottom + nextTop) / 2f
            }
            val barriers = boxes.indices
                .filter { rows[it] == row && !boxes[it].enabled }
                .map { boxes[it] }
                .filter { it.bottom > spanTop && it.top < spanBottom }
            members.forEachIndexed { index, boxIndex ->
                val box = boxes[boxIndex]
                val proposedLeft = if (index == 0) {
                    leftBound
                } else {
                    (boxes[members[index - 1]].right + box.left) / 2f
                }
                val proposedRight = if (index == members.lastIndex) {
                    rightBound
                } else {
                    (box.right + boxes[members[index + 1]].left) / 2f
                }
                var left = minOf(box.left, proposedLeft)
                var right = maxOf(box.right, proposedRight)
                barriers.filter { it.right <= box.left }.maxOfOrNull { it.right }?.let { barrier ->
                    left = maxOf(left, barrier)
                }
                barriers.filter { it.left >= box.right }.minOfOrNull { it.left }?.let { barrier ->
                    right = minOf(right, barrier)
                }
                val top = minOf(box.top, proposedTop)
                val bottom = maxOf(box.bottom, proposedBottom)
                if (left < right && top < bottom) {
                    expanded[boxIndex] = box.copy(left = left, top = top, right = right, bottom = bottom)
                }
            }
        }
        return expanded
    }

    fun nearestExpandedIndex(
        x: Float,
        y: Float,
        boxes: List<KeyboardHitBox>,
        horizontalSlop: Float,
        verticalSlop: Float
    ): Int = nearestIndex(x, y, boxes, horizontalSlop, verticalSlop, restrictToBounds = true)

    /** Caller must first restrict the point to the permitted keyboard region. */
    fun nearestVisibleIndex(x: Float, y: Float, boxes: List<KeyboardHitBox>): Int =
        nearestIndex(x, y, boxes, 0f, 0f, restrictToBounds = false)

    private fun nearestIndex(
        x: Float,
        y: Float,
        boxes: List<KeyboardHitBox>,
        horizontalSlop: Float,
        verticalSlop: Float,
        restrictToBounds: Boolean
    ): Int {
        var bestIndex = -1
        var bestEdgeDistance = Float.POSITIVE_INFINITY
        var bestCenterDistance = Float.POSITIVE_INFINITY

        boxes.forEachIndexed { index, box ->
            if (!box.enabled) return@forEachIndexed
            if (restrictToBounds && (
                x < box.left - horizontalSlop ||
                x > box.right + horizontalSlop ||
                y < box.top - verticalSlop ||
                y > box.bottom + verticalSlop
            )) {
                return@forEachIndexed
            }

            val dx = when {
                x < box.left -> box.left - x
                x > box.right -> x - box.right
                else -> 0f
            }
            val dy = when {
                y < box.top -> box.top - y
                y > box.bottom -> y - box.bottom
                else -> 0f
            }
            val edgeDistance = dx * dx + dy * dy
            val centerX = (box.left + box.right) / 2f
            val centerY = (box.top + box.bottom) / 2f
            val centerDx = x - centerX
            val centerDy = y - centerY
            val centerDistance = centerDx * centerDx + centerDy * centerDy

            if (
                edgeDistance < bestEdgeDistance ||
                (edgeDistance == bestEdgeDistance && centerDistance < bestCenterDistance)
            ) {
                bestIndex = index
                bestEdgeDistance = edgeDistance
                bestCenterDistance = centerDistance
            }
        }
        return bestIndex
    }
}

/**
 * One-handed mode shrinks the keys toward one edge. The candidate row and
 * toolbar keep the full width; the freed strip holds "move" and "full" buttons.
 */
internal object OneHandedLayout {
    const val OFF = "off"
    const val LEFT = "left"
    const val RIGHT = "right"
    /** Share of the width the strip may take, and its cap in dp on wide screens. */
    const val STRIP_FRACTION = 0.18f
    const val MAX_STRIP_DP = 80f

    fun normalize(side: String?): String = when (side) {
        LEFT, RIGHT -> side
        else -> OFF
    }

    fun otherSide(side: String): String = if (normalize(side) == LEFT) RIGHT else LEFT

    /** Left, full width and right lie in a row; a swipe on the space key moves one step along it. */
    fun afterSwipe(side: String, direction: Int): String {
        val row = listOf(LEFT, OFF, RIGHT)
        return row[(row.indexOf(normalize(side)) + direction).coerceIn(row.indices)]
    }

    fun stripWidth(width: Float, maxStripPx: Float): Float =
        minOf(width * STRIP_FRACTION, maxStripPx).coerceAtLeast(0f)

    /** Left and right edges of the key area. */
    fun keyArea(width: Float, side: String, maxStripPx: Float): Pair<Float, Float> {
        val strip = stripWidth(width, maxStripPx)
        return when (normalize(side)) {
            LEFT -> 0f to width - strip
            RIGHT -> strip to width
            else -> 0f to width
        }
    }

    /** Left and right edges of the button strip, or null when the mode is off. */
    fun stripArea(width: Float, side: String, maxStripPx: Float): Pair<Float, Float>? {
        val strip = stripWidth(width, maxStripPx)
        return when (normalize(side)) {
            LEFT -> width - strip to width
            RIGHT -> 0f to strip
            else -> null
        }
    }
}

/**
 * iOS-style key preview: a wider bubble that grows up out of the pressed key,
 * kept inside the view so edge keys lean inward.
 */
internal object KeyCalloutLayout {
    const val WIDTH_SCALE = 1.4f
    const val HEIGHT_SCALE = 1.05f

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun bubble(keyLeft: Float, keyTop: Float, keyRight: Float, keyBottom: Float, viewWidth: Float): Box {
        val keyWidth = keyRight - keyLeft
        val width = minOf(keyWidth * WIDTH_SCALE, viewWidth)
        val height = (keyBottom - keyTop) * HEIGHT_SCALE
        var left = (keyLeft + keyRight) / 2f - width / 2f
        left = left.coerceIn(0f, (viewWidth - width).coerceAtLeast(0f))
        // Never narrower than the key it grows from.
        left = minOf(left, keyLeft).coerceAtLeast(0f)
        val right = maxOf(left + width, keyRight).coerceAtMost(viewWidth)
        val bottom = keyTop
        val top = (bottom - height).coerceAtLeast(0f)
        return Box(left, top, right, bottom)
    }
}

/**
 * Holding Backspace starts with single characters, then speeds up to whole words
 * (a Latin word or a short run of Chinese characters), like iOS.
 */
internal object WordBackspace {
    const val MAX_CJK_RUN = 4

    /** UTF-16 units to delete for one word step, or 0 to fall back to one character. */
    fun codeUnitsToDelete(beforeCursor: CharSequence?): Int {
        if (beforeCursor.isNullOrEmpty()) return 0
        var end = beforeCursor.length
        while (end > 0 && beforeCursor[end - 1] == ' ') end--
        if (end == 0) return beforeCursor.length
        val last = beforeCursor[end - 1]
        var start = end
        when {
            isLatinWordChar(last) -> while (start > 0 && isLatinWordChar(beforeCursor[start - 1])) start--
            isCjk(last) -> {
                var count = 0
                while (start > 0 && count < MAX_CJK_RUN && isCjk(beforeCursor[start - 1])) {
                    start--; count++
                }
            }
            else -> return 0
        }
        return beforeCursor.length - start
    }

    private fun isLatinWordChar(c: Char): Boolean = c.isLetterOrDigit() && !isCjk(c) && c.code < 0x3000
    private fun isCjk(c: Char): Boolean = c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF
}

internal object IosAuxiliaryLayout {
    /** Like iOS, these full-width marks end the trip to the number/symbol page and go back to Zhuyin. */
    private val RETURN_TO_ZHUYIN = setOf("。", "，", "、", "？", "！")

    fun returnsToZhuyin(symbol: String): Boolean = symbol in RETURN_TO_ZHUYIN

    val NUMBER_ROWS: List<List<String>> = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("－", "／", "：", "；", "（", "）", "＄", "＠", "「", "」"),
        listOf("#+=", "。", "，", "、", "？", "！", "’", "⌫")
    )

    val SYMBOL_ROWS: List<List<String>> = listOf(
        listOf("【", "】", "『", "』", "＃", "％", "＾", "＊", "＋", "＝"),
        listOf("＿", "—", "＼", "｜", "～", "《", "》", "￥", "＆", "·"),
        listOf("123", "…", "，", "^_^", "？", "！", "’", "⌫")
    )

    val HALF_WIDTH_NUMBER_ROWS: List<List<String>> = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "\""),
        listOf("#+=", ".", ",", "?", "!", "'", "⌫")
    )

    val HALF_WIDTH_SYMBOL_ROWS: List<List<String>> = listOf(
        listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "="),
        listOf("_", "\\", "|", "~", "<", ">", "$", "&", "@", "`"),
        listOf("123", ".", ",", "?", "!", "'", "⌫")
    )
}

internal object CompositionEditing {
    enum class SuffixState {
        NONE,
        COMPOSING,
        PLAIN,
        PENDING
    }

    data class CandidateSelection(
        val reading: String,
        val committedText: String,
        val remainingText: String
    )

    fun candidateSelection(
        raw: String,
        start: Int,
        end: Int,
        candidate: String
    ): CandidateSelection {
        val safeStart = start.coerceIn(0, raw.length)
        val safeEnd = end.coerceIn(safeStart, raw.length)
        return CandidateSelection(
            reading = raw.substring(safeStart, safeEnd),
            committedText = candidate,
            remainingText = raw.removeRange(safeStart, safeEnd)
        )
    }

    fun suffixState(
        hasSuffix: Boolean,
        composingAccepted: Boolean,
        plainFallbackAccepted: Boolean
    ): SuffixState = when {
        !hasSuffix -> SuffixState.NONE
        composingAccepted -> SuffixState.COMPOSING
        plainFallbackAccepted -> SuffixState.PLAIN
        else -> SuffixState.PENDING
    }
}

internal object EditorSelectionBehavior {
    fun isSynchronizedWithoutConnection(
        composingLength: Int,
        compositionPending: Boolean
    ): Boolean = composingLength == 0 && !compositionPending

    fun hasSelection(start: Int, end: Int): Boolean =
        start >= 0 && end >= 0 && start != end

    fun collapsedAfterDeletingSelection(start: Int, end: Int): Int? =
        if (hasSelection(start, end)) minOf(start, end) else null

    fun composingCursorAfterSet(
        selectionStart: Int,
        selectionEnd: Int,
        composingStart: Int,
        composingEnd: Int,
        composingLength: Int
    ): Int? {
        if (composingLength < 0) return null
        val replacementStart = when {
            composingStart >= 0 && composingEnd >= composingStart -> composingStart
            selectionStart >= 0 && selectionEnd >= 0 -> minOf(selectionStart, selectionEnd)
            else -> return null
        }
        return replacementStart + composingLength
    }

    fun matchesExpectedCompositionUpdate(
        selectionStart: Int,
        selectionEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        expectedCursor: Int,
        expectedLength: Int,
        expectedComposingEnd: Int = expectedCursor,
        expectedSelectionEnd: Int = expectedCursor
    ): Boolean {
        if (
            expectedCursor < 0 ||
            expectedLength < 0 ||
            selectionStart != expectedCursor ||
            selectionEnd != expectedSelectionEnd
        ) {
            return false
        }
        return candidatesEnd < 0 || (
            candidatesStart >= 0 &&
                candidatesEnd == expectedComposingEnd &&
                candidatesEnd - candidatesStart == expectedLength
            )
    }

    fun matchesCurrentComposition(
        selectionStart: Int,
        selectionEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        composingLength: Int
    ): Boolean =
        composingLength > 0 &&
            candidatesStart >= 0 &&
            candidatesEnd >= candidatesStart &&
            candidatesEnd - candidatesStart == composingLength &&
            selectionStart == candidatesEnd &&
            selectionEnd == candidatesEnd

    fun cursorAfterReplacingComposition(
        selectionStart: Int,
        selectionEnd: Int,
        composingLength: Int,
        replacementLength: Int
    ): Int? {
        if (selectionStart < 0 || selectionStart != selectionEnd) return null
        if (composingLength < 0 || replacementLength < 0 || selectionEnd < composingLength) {
            return null
        }
        return selectionEnd - composingLength + replacementLength
    }
}

internal enum class ExpectedCompositionMatchKind {
    STALE,
    CURRENT
}

internal data class ExpectedCompositionMatch(
    val kind: ExpectedCompositionMatchKind,
    val cursor: Int,
    val length: Int,
    val composingEnd: Int = cursor
)

internal data class ExpectedCompositionToken internal constructor(
    internal val id: Long,
    internal val previousCurrentId: Long?
)

internal class ExpectedCompositionUpdateTracker(
    private val maxPending: Int = 32
) {
    private data class Update(
        val id: Long,
        val cursor: Int,
        val length: Int,
        val composingEnd: Int,
        val selectionEnd: Int
    )

    private val pending = mutableListOf<Update>()
    private var nextId = 1L
    private var currentId: Long? = null

    init {
        require(maxPending > 0)
    }

    fun advance(): ExpectedCompositionToken {
        val token = ExpectedCompositionToken(nextId++, currentId)
        currentId = token.id
        return token
    }

    fun expect(
        cursor: Int,
        length: Int,
        composingEnd: Int = cursor,
        selectionEnd: Int = cursor
    ): ExpectedCompositionToken {
        require(cursor >= 0)
        require(length >= 0)
        val token = advance()
        pending.add(Update(token.id, cursor, length, composingEnd, selectionEnd))
        while (pending.size > maxPending) pending.removeAt(0)
        return token
    }

    fun advanceWithoutExpectation(cursor: Int, length: Int): ExpectedCompositionToken {
        require(cursor >= 0)
        require(length >= 0)
        return advance()
    }

    fun cancel(token: ExpectedCompositionToken) {
        pending.removeAll { it.id == token.id }
        if (currentId == token.id) currentId = token.previousCurrentId
    }

    fun discard(token: ExpectedCompositionToken) {
        pending.removeAll { it.id == token.id }
    }

    fun isPending(token: ExpectedCompositionToken): Boolean =
        pending.any { it.id == token.id }

    fun consume(
        selectionStart: Int,
        selectionEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ): ExpectedCompositionMatch? {
        val index = pending.indexOfLast { update ->
            EditorSelectionBehavior.matchesExpectedCompositionUpdate(
                selectionStart = selectionStart,
                selectionEnd = selectionEnd,
                candidatesStart = candidatesStart,
                candidatesEnd = candidatesEnd,
                expectedCursor = update.cursor,
                expectedLength = update.length,
                expectedComposingEnd = update.composingEnd,
                expectedSelectionEnd = update.selectionEnd
            )
        }
        if (index < 0) return null

        val update = pending.removeAt(index)
        return ExpectedCompositionMatch(
            kind = if (update.id == currentId) {
                ExpectedCompositionMatchKind.CURRENT
            } else {
                ExpectedCompositionMatchKind.STALE
            },
            cursor = update.cursor,
            length = update.length,
            composingEnd = update.composingEnd
        )
    }

    fun clear() {
        pending.clear()
        currentId = null
    }
}

internal data class CandidateEditorTransactionResult(
    val batchStarted: Boolean,
    val candidateCommitted: Boolean,
    val suffixComposed: Boolean,
    val plainSuffixCommitted: Boolean,
    val operationFailure: RuntimeException?,
    val batchCompletionAccepted: Boolean?,
    val batchCompletionFailure: RuntimeException?
)

internal object CandidateEditorTransaction {
    fun execute(
        hasSuffix: Boolean,
        beginBatchEdit: () -> Boolean,
        commitCandidate: () -> Boolean,
        setComposingSuffix: () -> Boolean,
        commitPlainSuffix: () -> Boolean,
        endBatchEdit: () -> Boolean
    ): CandidateEditorTransactionResult {
        var batchStarted = false
        var candidateCommitted = false
        var suffixComposed = !hasSuffix
        var plainSuffixCommitted = false
        var operationFailure: RuntimeException? = null
        var batchCompletionAccepted: Boolean? = null
        var batchCompletionFailure: RuntimeException? = null

        try {
            batchStarted = beginBatchEdit()
            if (batchStarted) {
                candidateCommitted = commitCandidate()
                if (candidateCommitted && hasSuffix) {
                    suffixComposed = setComposingSuffix()
                    if (!suffixComposed) plainSuffixCommitted = commitPlainSuffix()
                }
            }
        } catch (error: RuntimeException) {
            operationFailure = error
        } finally {
            if (batchStarted) {
                try {
                    batchCompletionAccepted = endBatchEdit()
                } catch (error: RuntimeException) {
                    batchCompletionFailure = error
                }
            }
        }

        return CandidateEditorTransactionResult(
            batchStarted = batchStarted,
            candidateCommitted = candidateCommitted,
            suffixComposed = suffixComposed,
            plainSuffixCommitted = plainSuffixCommitted,
            operationFailure = operationFailure,
            batchCompletionAccepted = batchCompletionAccepted,
            batchCompletionFailure = batchCompletionFailure
        )
    }
}

internal object PressedKeyRemapping {
    fun remapIndex(
        previousLabels: List<String>,
        nextLabels: List<String>,
        previousIndex: Int
    ): Int {
        val label = previousLabels.getOrNull(previousIndex) ?: return -1
        return nextLabels.indexOf(label)
    }
}

internal class BackspaceRepeater(
    private val deleteOnce: () -> Unit,
    private val schedule: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    /** Runs before each automatic repeat; the first press already gave touch-down feedback. */
    private val onRepeat: () -> Unit = {},
    private val initialDelayMillis: Long = 400L,
    private val repeatDelayMillis: Long = 80L,
    /** After this many single-character repeats, each step deletes a word instead. */
    private val repeatsBeforeWords: Int = 25,
    private val wordDelayMillis: Long = 150L,
    private val deleteWord: () -> Unit = deleteOnce
) {
    private var held = false
    private var repeatTask: Runnable? = null

    fun press() {
        release()
        held = true
        deleteOnce()
        var repeats = 0
        val task = object : Runnable {
            override fun run() {
                if (!held) return
                onRepeat()
                if (repeats >= repeatsBeforeWords) {
                    deleteWord()
                    schedule(this, wordDelayMillis)
                } else {
                    repeats++
                    deleteOnce()
                    schedule(this, repeatDelayMillis)
                }
            }
        }
        repeatTask = task
        schedule(task, initialDelayMillis)
    }

    fun release() {
        held = false
        repeatTask?.let(cancel)
        repeatTask = null
    }
}

internal object UnicodeBackspace {
    private const val ZERO_WIDTH_JOINER = 0x200D
    private const val CARRIAGE_RETURN = 0x000D
    private const val LINE_FEED = 0x000A
    private const val REGIONAL_INDICATOR_START = 0x1F1E6
    private const val REGIONAL_INDICATOR_END = 0x1F1FF
    private const val EMOJI_MODIFIER_START = 0x1F3FB
    private const val EMOJI_MODIFIER_END = 0x1F3FF

    /** Returns the UTF-16 code units occupied by the final user-perceived character. */
    fun codeUnitsToDelete(textBeforeCursor: CharSequence?): Int {
        if (textBeforeCursor.isNullOrEmpty()) return 0
        val text = textBeforeCursor.toString()
        var clusterStart = consumeCharacterWithSuffixes(text, text.length)
        val finalCodePoint = Character.codePointAt(text, clusterStart)

        if (finalCodePoint == LINE_FEED && clusterStart > 0) {
            val previous = Character.codePointBefore(text, clusterStart)
            if (previous == CARRIAGE_RETURN) {
                clusterStart -= Character.charCount(previous)
            }
        }

        if (isRegionalIndicator(finalCodePoint) && clusterStart > 0) {
            var scan = clusterStart
            var count = 1
            while (scan > 0) {
                val previous = Character.codePointBefore(text, scan)
                if (!isRegionalIndicator(previous)) break
                scan -= Character.charCount(previous)
                count++
            }
            if (count % 2 == 0) {
                clusterStart -= Character.charCount(Character.codePointBefore(text, clusterStart))
            }
        }

        while (clusterStart > 0) {
            val previous = Character.codePointBefore(text, clusterStart)
            if (previous != ZERO_WIDTH_JOINER) break
            clusterStart -= Character.charCount(previous)
            clusterStart = consumeCharacterWithSuffixes(text, clusterStart)
        }
        return text.length - clusterStart
    }

    private fun consumeCharacterWithSuffixes(text: String, endExclusive: Int): Int {
        var start = endExclusive
        while (start > 0) {
            val codePoint = Character.codePointBefore(text, start)
            if (!isSuffix(codePoint)) break
            start -= Character.charCount(codePoint)
        }
        if (start > 0) {
            val base = Character.codePointBefore(text, start)
            start -= Character.charCount(base)
        }
        return start
    }

    private fun isSuffix(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            codePoint == 0xFE0E || codePoint == 0xFE0F ||
            codePoint in 0xE0100..0xE01EF ||
            codePoint in 0xE0020..0xE007F ||
            codePoint in EMOJI_MODIFIER_START..EMOJI_MODIFIER_END
    }

    private fun isRegionalIndicator(codePoint: Int): Boolean =
        codePoint in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END
}
