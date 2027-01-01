package com.ioszhuyin.keyboard

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * How likely one word is after another, in natural-log cost (lower is likelier).
 * Generated asset: app/src/main/assets/sentence_model.bin (tools/build_sentence_model.py).
 */
internal class SentenceModel(source: ByteBuffer) {
    private class Table(private val keys: IntArray, private val values: ShortArray) {
        fun find(key: Int): Float {
            val index = keys.binarySearch(key)
            return if (index < 0) Float.NaN else values[index] / SCALE
        }
    }

    private val unknownWord: Float
    private val words: Table
    private val backoff: Table
    private val pairs: Table
    private val charPairs: Table
    private val lefts: Table
    private val rights: Table

    init {
        val data = source.duplicate()
        require(data.int == MAGIC) { "Not a sentence model" }
        unknownWord = data.float
        fun table(): Table {
            val size = data.int
            val keys = IntArray(size)
            data.asIntBuffer().get(keys)
            data.position(data.position() + size * 4)
            val values = ShortArray(size)
            data.asShortBuffer().get(values)
            data.position(data.position() + size * 2)
            return Table(keys, values)
        }
        words = table()
        backoff = table()
        pairs = table()
        charPairs = table()
        lefts = table()
        rights = table()
    }

    /** A word with its lookups done once, since a sentence tries it after many others. */
    inner class Word(val text: String, costLimit: Float = Float.MAX_VALUE) {
        internal val hash = hash(text, HASH_START)
        internal val cost = min(costLimit, words.find(hash).let { if (it.isNaN()) unknownWord else it })
        internal val backoffCost = backoff.find(hash).let { if (it.isNaN()) 0f else it }
        internal val first = text.first()
        internal val last = text.last()
    }

    val start = Word("^")
    val end = Word("$")

    /** The word that text before the reading ends with, or [start] when there is none. */
    fun context(before: String): Word {
        for (size in minOf(before.length, MAX_CONTEXT) downTo 1) {
            val word = Word(before.takeLast(size))
            if (size == 1 || word.backoffCost > 0f) return word
        }
        return start
    }

    fun cost(previous: Word, next: Word): Float {
        val adjusted = if (previous === start || next === end) next.cost
            else max(MIN_COST, next.cost - pairFit(previous.last, next.first))
        val fallback = previous.backoffCost + adjusted
        val direct = pairs.find(pairKey(previous, next.text))
        return if (direct.isNaN()) fallback else -ln(min(1f, exp(-direct) + exp(-fallback)))
    }

    private fun pairKey(previous: Word, next: String) = hash(next, hash("\t", previous.hash))

    private fun pairFit(left: Char, right: Char): Float {
        val seen = charPairs.find(left.code shl 16 or right.code)
        if (!seen.isNaN()) return seen
        val a = lefts.find(left.code)
        val b = rights.find(right.code)
        if (a.isNaN() || b.isNaN()) return 0f
        val expected = exp(a + b)
        val prior = expected / (expected + 1f)
        return max(-PAIR_CAP, ln((prior + .05f) / (expected + prior + .05f)))
    }

    companion object {
        private const val ASSET_NAME = "sentence_model.bin"
        private const val MAGIC = 0x5A534D31 // ZSM1
        private const val SCALE = 256f
        private const val PAIR_CAP = 6f
        private const val MAX_CONTEXT = 4
        private const val MIN_COST = .01f
        private const val HASH_START = 0x811C9DC5.toInt()

        @Volatile private var loaded: SentenceModel? = null

        /** Null until [load] finishes; sentences then fall back to dictionary order. */
        fun get(): SentenceModel? = loaded

        @Synchronized
        fun load(context: Context): SentenceModel? = loaded ?: runCatching {
            SentenceModel(ByteBuffer.wrap(context.assets.open(ASSET_NAME).use { it.readBytes() }))
        }.getOrNull().also { loaded = it }

        private fun hash(text: String, start: Int): Int {
            var value = start
            for (char in text) value = (value xor char.code) * 0x01000193
            return value
        }
    }
}
