package com.ioszhuyin.keyboard

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.max

/**
 * Remembers how far from each Zhuyin key's center this person usually lands, so taps near an
 * edge can go to the key they meant. Only running averages are kept, never what was typed.
 */
internal class TouchLearning {
    /** One finished tap; [dx] and [dy] are from the center of [key], in key widths and heights. */
    class Tap(val group: String, val key: String, val x: Float, val y: Float, val box: KeyboardHitBox)

    private class Mean(var dx: Float, var dy: Float, var count: Int)

    private val means = LinkedHashMap<String, Mean>()
    private var last: Tap? = null
    private var removed: Tap? = null
    var changed = false
        private set
    /** Which clearing of the stored records this was loaded after. */
    var generation = 0L
    val count: Int get() = means.values.sumOf { it.count }

    /** A tap counts as right once something else follows it. */
    fun tap(tap: Tap) {
        val mistake = removed
        confirm()
        if (mistake != null && mistake.group == tap.group) record(tap.group, tap.key, mistake.x, mistake.y, tap.box)
        last = tap
    }

    /** Deleting one symbol and pressing a neighbor tells which key the deleted tap was meant for. */
    fun backspace() {
        removed = last
        last = null
    }

    fun confirm() {
        last?.let { record(it.group, it.key, it.x, it.y, it.box) }
        forgetPending()
    }

    fun forgetPending() {
        last = null
        removed = null
    }

    private fun record(group: String, key: String, x: Float, y: Float, box: KeyboardHitBox) {
        val dx = (x - (box.left + box.right) / 2) / (box.right - box.left)
        val dy = (y - (box.top + box.bottom) / 2) / (box.bottom - box.top)
        if (!(abs(dx) <= 1f && abs(dy) <= 1f)) return // Another key altogether, not a slip.
        val mean = means.getOrPut("$group$key") { Mean(0f, 0f, 0) }
        mean.count = minOf(mean.count + 1, MEMORY)
        mean.dx += (dx - mean.dx) / mean.count
        mean.dy += (dy - mean.dy) / mean.count
        changed = true
    }

    /** Usual offset per key of [group], leaning on the overall habit until a key has enough taps. */
    fun offsets(group: String, keys: List<String>): List<FloatArray>? {
        val known = means.filterKeys { it.startsWith(group) }.values
        val total = known.sumOf { it.count }
        if (total < MIN_TAPS) return null
        val baseX = known.sumOf { (it.dx * it.count).toDouble() }.toFloat() / total
        val baseY = known.sumOf { (it.dy * it.count).toDouble() }.toFloat() / total
        return keys.map { key ->
            val mean = means["$group$key"]
            val weight = (mean?.count ?: 0).let { it / (it + TRUST) }
            floatArrayOf(
                (weight * (mean?.dx ?: 0f) + (1 - weight) * baseX).coerceIn(-LIMIT, LIMIT),
                (weight * (mean?.dy ?: 0f) + (1 - weight) * baseY).coerceIn(-LIMIT, LIMIT)
            )
        }
    }

    fun encode(): String {
        changed = false
        return means.entries.joinToString("\n") { (id, m) -> "$id\t${m.dx}\t${m.dy}\t${m.count}" }
    }

    companion object {
        /** Older taps fade once a key has this many, so a new grip or phone case is picked up. */
        private const val MEMORY = 40
        private const val TRUST = 5f
        private const val MIN_TAPS = 30
        private const val LIMIT = 0.3f
        private const val CORE_FRACTION = 0.6f

        fun decode(text: String): TouchLearning = TouchLearning().apply {
            for (line in text.lineSequence()) {
                val part = line.split('\t')
                val dx = part.getOrNull(1)?.toFloatOrNull() ?: continue
                val dy = part.getOrNull(2)?.toFloatOrNull() ?: continue
                val n = part.getOrNull(3)?.toIntOrNull() ?: continue
                if (abs(dx) <= 1f && abs(dy) <= 1f && n in 1..MEMORY) means[part[0]] = Mean(dx, dy, n)
            }
        }

        /**
         * Index of the key meant by a tap. [learnable] is false for keys that never move (⇧, ⌫, empty
         * slots); a tap whose nearest drawn key is one of those, or on the middle of any drawn key,
         * is never changed. [priors] is empty when key prediction is off.
         */
        fun resolve(
            x: Float,
            y: Float,
            boxes: List<KeyboardHitBox>,
            learnable: List<Boolean>,
            offsets: List<FloatArray>,
            priors: List<Double?>
        ): Int {
            val seen = KeyboardHitTesting.nearestVisibleIndex(x, y, boxes)
            if (seen < 0 || !learnable[seen]) return seen
            boxes[seen].let { box ->
                val w = box.right - box.left
                val h = box.bottom - box.top
                if (abs(x - (box.left + box.right) / 2) <= w * CORE_FRACTION / 2 &&
                    abs(y - (box.top + box.bottom) / 2) <= h * CORE_FRACTION / 2) return seen
            }
            val moved = boxes.mapIndexed { i, box ->
                val dx = offsets[i][0] * (box.right - box.left)
                val dy = offsets[i][1] * (box.bottom - box.top)
                box.copy(left = box.left + dx, right = box.right + dx, top = box.top + dy, bottom = box.bottom + dy)
            }
            var best = seen
            var bestScore = Float.POSITIVE_INFINITY
            for (i in moved.indices) {
                if (!learnable[i]) continue
                val box = moved[i]
                val w = box.right - box.left
                val h = box.bottom - box.top
                val fromX = abs(x - (box.left + box.right) / 2)
                val fromY = abs(y - (box.top + box.bottom) / 2)
                val outX = max(0f, fromX - w / 2)
                val outY = max(0f, fromY - h / 2)
                val outside = outX * outX + outY * outY
                // Inside a moved key scores below zero, the nearest center winning where two overlap.
                val score = if (outside > 0f) outside else (fromX / w) * (fromX / w) + (fromY / h) * (fromY / h) - 1f
                if (score < bestScore) { bestScore = score; best = i }
            }
            if (priors.isEmpty()) return best
            if (bestScore <= 0f && (priors[best] ?: 1.0) >= PredictiveHitTesting.PRIOR_FLOOR) return best
            return PredictiveHitTesting.likeliest(x, y, moved, priors.mapIndexed { i, p -> p.takeIf { learnable[i] } })
                .takeIf { it >= 0 } ?: best
        }
    }
}

/** Whether taps follow the person's usual finger offset (on by default), and where it is kept. */
internal object TouchLearningStore {
    private const val PREFS_NAME = "touch_learning"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_OFFSETS = "offsets"
    private const val KEY_CLEARED = "cleared"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)
    fun setEnabled(context: Context, enabled: Boolean) = prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    fun load(context: Context): TouchLearning =
        TouchLearning.decode(prefs(context).getString(KEY_OFFSETS, "").orEmpty())
            .also { it.generation = prefs(context).getLong(KEY_CLEARED, 0L) }

    /** Does nothing when the records were cleared after [learning] was loaded. */
    fun save(context: Context, learning: TouchLearning) {
        if (!learning.changed || learning.generation != prefs(context).getLong(KEY_CLEARED, 0L)) return
        prefs(context).edit().putString(KEY_OFFSETS, learning.encode()).apply()
    }

    fun clear(context: Context) = prefs(context).edit().remove(KEY_OFFSETS)
        .putLong(KEY_CLEARED, prefs(context).getLong(KEY_CLEARED, 0L) + 1).apply()
}
