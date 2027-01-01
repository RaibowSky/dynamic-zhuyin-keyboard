package com.ioszhuyin.keyboard

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A small character language model that reads the text before the cursor and says how
 * natural each candidate sentence sounds. It only chooses among sentences the keyboard
 * already offers.
 *
 * The weights are Bopogram's "lite" model (CC BY-SA 4.0, see context_model_NOTICE.txt),
 * repacked by tools/build_context_model.py. Matrix products use 8-bit integers. Texts that
 * start alike share their work, so a new key usually costs only the characters that changed.
 *
 * Not thread-safe: one thread uses an instance; [fork] gives another thread its own.
 */
internal class ContextModel private constructor(private val weights: Weights) {
    constructor(source: ByteBuffer) : this(Weights(source))

    fun fork() = ContextModel(weights)

    private class Linear(val q: ByteArray, val scale: FloatArray, val bias: FloatArray)

    private class Layer(val norm1: FloatArray, val shift1: FloatArray, val norm2: FloatArray, val shift2: FloatArray,
        val qkv: Linear, val proj: Linear, val up: Linear, val down: Linear)

    private class Weights(source: ByteBuffer) {
        val d: Int
        val heads: Int
        val ff: Int
        val positions: Int
        val ids = HashMap<Char, Int>()
        val out: Linear
        val position: FloatArray
        val norm: FloatArray
        val shift: FloatArray
        val layers: List<Layer>

        init {
            val data = source.duplicate()
            require(data.int == MAGIC) { "Not a context model" }
            d = data.int
            val layerCount = data.int
            heads = data.int
            ff = data.int
            val characters = data.int
            positions = data.int
            repeat(characters) { id -> data.char.let { if (it.code != 0) ids[it] = id } }
            fun bytes(size: Int) = ByteArray(size).also { data.get(it) }
            fun floats(size: Int) = FloatArray(size).also {
                data.asFloatBuffer().get(it)
                data.position(data.position() + size * 4)
            }
            fun linear(inputs: Int, outputs: Int) = Linear(bytes(inputs * outputs), floats(outputs), floats(outputs))
            out = linear(d, characters)
            position = floats(positions * d)
            norm = floats(d)
            shift = floats(d)
            layers = List(layerCount) {
                Layer(floats(d), floats(d), floats(d), floats(d),
                    linear(d, 3 * d), linear(d, d), linear(d, ff), linear(ff, d))
            }
            require(!data.hasRemaining()) { "Unexpected context model size" }
        }
    }

    /** One character after everything above it in the tree, with what later characters need from it. */
    private class Node(val parent: Node?, val depth: Int, layers: Int, d: Int) {
        val children = HashMap<Int, Node>(2)
        val keys = Array(layers) { FloatArray(d) }
        val values = Array(layers) { FloatArray(d) }
        val hidden = FloatArray(d)
        /** Log of the sum over all next characters; NaN until asked for. */
        var total = Float.NaN
    }

    private val d = weights.d
    private val x = FloatArray(d)
    private val normed = FloatArray(d)
    private val qkv = FloatArray(3 * d)
    private val mixed = FloatArray(d)
    private val wide = FloatArray(weights.ff)
    private val small = FloatArray(d)
    private val rounded = ByteArray(d)
    private val roundedWide = ByteArray(weights.ff)
    private val logits = FloatArray(weights.out.bias.size)
    private val path = arrayOfNulls<Node>(weights.positions)
    private val share = FloatArray(weights.positions)
    private var root: Node? = null
    private var nodes = 0

    /**
     * Natural-log probability of each text after [context], plus [endWeight] of it ending there.
     */
    fun score(context: String, texts: List<String>, endWeight: Float = END_WEIGHT): FloatArray {
        if (nodes > MAX_NODES) { root = null; nodes = 0 }
        val longest = texts.maxOfOrNull { it.length } ?: 0
        var start = root ?: compute(null, START).also { root = it }
        for (id in encode(context).takeLast(minOf(MAX_CONTEXT, (weights.positions - 2 - longest).coerceAtLeast(0)))) {
            start = step(start, id)
        }
        return FloatArray(texts.size) { index ->
            var node = start
            var sum = 0f
            val ids = encode(texts[index])
            if (ids.size > weights.positions - 2) return@FloatArray Float.NEGATIVE_INFINITY
            for (id in ids) {
                sum += logProbability(node, id)
                node = step(node, id)
            }
            sum + endWeight * logProbability(node, START)
        }
    }

    /**
     * The index of the best text. [costs] are the keyboard's own (lower is better) and already
     * favour words the user added or keeps choosing; the first text stays unless another is
     * clearly better.
     */
    fun choose(context: String, texts: List<String>, costs: List<Float>): Int {
        val scores = score(context, texts)
        val totals = FloatArray(texts.size) { WEIGHT * scores[it] - costs[it] }
        val best = totals.indices.maxByOrNull { totals[it] } ?: return 0
        return if (totals[best] - totals[0] > MARGIN) best else 0
    }

    private fun encode(text: String): List<Int> {
        val out = ArrayList<Int>(text.length)
        var run = 0
        for (char in text) {
            val kind = if (char.isDigit()) NUMBER else if (char in 'a'..'z' || char in 'A'..'Z') LATIN else 0
            if (kind != 0) {
                if (run != kind) out += kind
                run = kind
                continue
            }
            run = 0
            if (!char.isWhitespace() && !char.isLowSurrogate()) out += weights.ids[char] ?: if (char in '\u4e00'..'\u9fff') UNKNOWN else OTHER
        }
        return out
    }

    private fun step(node: Node, id: Int) = node.children[id] ?: compute(node, id).also { node.children[id] = it }

    private fun logProbability(node: Node, id: Int): Float {
        val out = weights.out
        val scale = quantize(node.hidden, rounded)
        if (node.total.isNaN()) {
            multiply(out, rounded, scale, logits)
            var top = Float.NEGATIVE_INFINITY
            for (value in logits) if (value > top) top = value
            var sum = 0f
            for (value in logits) {
                val slot = ((top - value) * EXP_STEPS + .5f).toInt()
                if (slot < EXP.size) sum += EXP[slot]
            }
            node.total = top + ln(sum)
        }
        return dot(rounded, out.q, id * d, d) * (scale * out.scale[id]) + out.bias[id] - node.total
    }

    private fun compute(parent: Node?, id: Int): Node {
        nodes++
        val depth = if (parent == null) 0 else parent.depth + 1
        val node = Node(parent, depth, weights.layers.size, d)
        var above: Node? = node
        for (index in depth downTo 0) { path[index] = above; above = above!!.parent }
        val table = weights.out
        for (i in 0 until d) x[i] = table.q[id * d + i] * table.scale[id] + weights.position[depth * d + i]
        val headSize = d / weights.heads
        val soften = 1f / sqrt(headSize.toFloat())
        weights.layers.forEachIndexed { level, layer ->
            normalize(x, layer.norm1, layer.shift1, normed)
            multiply(layer.qkv, rounded, quantize(normed, rounded), qkv)
            qkv.copyInto(node.keys[level], 0, d, 2 * d)
            qkv.copyInto(node.values[level], 0, 2 * d, 3 * d)
            mixed.fill(0f)
            for (head in 0 until weights.heads) {
                val from = head * headSize
                val until = from + headSize
                var top = Float.NEGATIVE_INFINITY
                for (index in 0..depth) {
                    val key = path[index]!!.keys[level]
                    var sum = 0f
                    for (i in from until until) sum += qkv[i] * key[i]
                    share[index] = sum * soften
                    if (share[index] > top) top = share[index]
                }
                var total = 0f
                for (index in 0..depth) { share[index] = exp(share[index] - top); total += share[index] }
                for (index in 0..depth) {
                    val part = share[index] / total
                    val value = path[index]!!.values[level]
                    for (i in from until until) mixed[i] += part * value[i]
                }
            }
            multiply(layer.proj, rounded, quantize(mixed, rounded), small)
            for (i in 0 until d) x[i] += small[i]
            normalize(x, layer.norm2, layer.shift2, normed)
            multiply(layer.up, rounded, quantize(normed, rounded), wide)
            for (i in wide.indices) wide[i] = gelu(wide[i])
            multiply(layer.down, roundedWide, quantize(wide, roundedWide), small)
            for (i in 0 until d) x[i] += small[i]
        }
        normalize(x, weights.norm, weights.shift, node.hidden)
        path.fill(null, 0, depth + 1)
        return node
    }

    companion object {
        private const val ASSET_NAME = "context_model.bin"
        private const val MAGIC = 0x5A434D31 // ZCM1
        private const val UNKNOWN = 1
        private const val NUMBER = 2
        private const val LATIN = 3
        private const val OTHER = 4
        private const val START = 5
        private const val MAX_CONTEXT = 24
        private const val MAX_NODES = 400
        private const val END_WEIGHT = .3f
        private const val WEIGHT = 1f
        private const val MARGIN = 1.25f
        private const val EPSILON = 1e-5f

        private const val EXP_STEPS = 256f
        private val EXP = FloatArray(16 * 256) { exp(-it / EXP_STEPS) }
        private const val GELU_LIMIT = 6f
        private const val GELU_STEPS = 256f
        private val GELU = FloatArray((2 * GELU_LIMIT * GELU_STEPS).toInt() + 2) {
            val value = it / GELU_STEPS.toDouble() - GELU_LIMIT
            (.5 * value * (1 + erf(value / sqrt(2.0)))).toFloat()
        }

        private fun erf(value: Double): Double {
            val size = abs(value)
            val t = 1 / (1 + 0.3275911 * size)
            val curve = ((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t
            return (1 - curve * exp(-size * size)).let { if (value < 0) -it else it }
        }

        private fun gelu(value: Float): Float {
            if (value >= GELU_LIMIT) return value
            if (value <= -GELU_LIMIT) return 0f
            val at = (value + GELU_LIMIT) * GELU_STEPS
            val slot = at.toInt()
            return GELU[slot] + (at - slot) * (GELU[slot + 1] - GELU[slot])
        }

        private fun normalize(from: FloatArray, scale: FloatArray, shift: FloatArray, to: FloatArray) {
            var mean = 0f
            for (value in from) mean += value
            mean /= from.size
            var spread = 0f
            for (value in from) spread += (value - mean) * (value - mean)
            val factor = 1f / sqrt(spread / from.size + EPSILON)
            for (i in from.indices) to[i] = (from[i] - mean) * factor * scale[i] + shift[i]
        }

        /** Rounds to 8 bits and returns what one step is worth. */
        private fun quantize(from: FloatArray, to: ByteArray): Float {
            var top = 0f
            for (value in from) { val size = abs(value); if (size > top) top = size }
            if (top == 0f) { to.fill(0); return 0f }
            val factor = 127f / top
            for (i in from.indices) to[i] = (from[i] * factor).roundToInt().toByte()
            return top / 127f
        }

        private fun multiply(by: Linear, input: ByteArray, scale: Float, to: FloatArray) {
            val size = input.size
            for (row in to.indices) to[row] = dot(input, by.q, row * size, size) * (scale * by.scale[row]) + by.bias[row]
        }

        /** Kept this plain so the phone's compiler turns it into vector instructions. */
        private fun dot(a: ByteArray, b: ByteArray, offset: Int, size: Int): Int {
            var sum = 0
            for (i in 0 until size) sum += a[i] * b[offset + i]
            return sum
        }

        private const val PREFS = "context_model"
        private const val KEY_ENABLED = "enabled"

        /** How long the latest choice took, for the settings page; nothing typed is kept. */
        @Volatile var lastMillis = -1L

        fun enabled(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

        fun setEnabled(context: Context, enabled: Boolean) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()

        fun open(context: Context) =
            ContextModel(ByteBuffer.wrap(context.assets.open(ASSET_NAME).use { it.readBytes() }))
    }
}
