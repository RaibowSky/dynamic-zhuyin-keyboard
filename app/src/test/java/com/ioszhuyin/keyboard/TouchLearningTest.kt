package com.ioszhuyin.keyboard

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class TouchLearningTest {
    // Two rows of three 40×40 keys, 5 apart; F is a fixed key like ⌫.
    private val keys = listOf("A", "B", "C", "D", "E", "F")
    private val boxes = keys.indices.map { i ->
        val x = (i % 3) * 45f; val y = (i / 3) * 45f
        KeyboardHitBox(x, y, x + 40f, y + 40f, true)
    }
    private val learnable = keys.map { it != "F" }
    private fun tap(key: String, x: Float, y: Float) = TouchLearning.Tap("p:", key, x, y, boxes[keys.indexOf(key)])
    private fun TouchLearning.at(x: Float, y: Float, priors: List<Double?> = emptyList()) =
        keys[TouchLearning.resolve(x, y, boxes, learnable, requireNotNull(offsets("p:", keys)), priors)]
    private fun low() = TouchLearning().apply {
        repeat(40) { val k = keys[it % 5]; val b = boxes[it % 5]; tap(tap(k, b.left + 20, b.top + 32)) }
        confirm()
    }

    @Test fun lowTapsMoveTheEdgeButNeverTheMiddleOrAFixedKey() {
        val m = low()
        assertEquals("D", keys[KeyboardHitTesting.nearestVisibleIndex(20f, 47f, boxes)])
        assertEquals("A", m.at(20f, 47f))
        for ((i, b) in boxes.withIndex()) for (fx in listOf(.21f, .5f, .79f)) for (fy in listOf(.21f, .5f, .79f))
            assertEquals(keys[i], m.at(b.left + 40 * fx, b.top + 40 * fy))
        for (fx in listOf(.01f, .99f)) for (fy in listOf(.01f, .99f)) assertEquals("F", m.at(boxes[5].left + 40 * fx, boxes[5].top + 40 * fy))
    }

    @Test fun nothingChangesBeforeEnoughTaps() {
        val m = TouchLearning()
        repeat(29) { m.tap(tap("A", 20f, 35f)) }
        m.confirm()
        assertNull(m.offsets("p:", keys))
        m.tap(tap("A", 20f, 35f)); m.confirm()
        assertNotNull(m.offsets("p:", keys))
        assertNull("Each layout learns on its own", m.offsets("q:", keys))
    }

    @Test fun zeroOffsetsMatchTheOrdinaryRules() {
        val none = keys.map { FloatArray(2) }
        val priors = listOf(.5, .0, .2, .0, .3, null)
        var x = -3f
        while (x < 138f) { var y = -3f; while (y < 88f) {
            assertEquals(KeyboardHitTesting.nearestVisibleIndex(x, y, boxes), TouchLearning.resolve(x, y, boxes, learnable, none, emptyList()))
            val seen = KeyboardHitTesting.nearestVisibleIndex(x, y, boxes)
            if (seen != 5) assertEquals("$x,$y", PredictiveHitTesting.resolve(x, y, boxes, priors), TouchLearning.resolve(x, y, boxes, learnable, none, priors))
            y += 1.7f }; x += 1.3f }
    }

    @Test fun aCorrectedTapTeachesTheKeyItWasMeantFor() {
        val m = TouchLearning()
        m.tap(tap("D", 20f, 47f)); m.backspace(); m.tap(tap("A", 20f, 20f)); m.confirm()
        assertTrue(m.encode().startsWith("p:A\t") && "p:D" !in m.encode())
        assertEquals(2, m.count)
        // Two deletions, or a far-away key, say nothing about the first tap.
        val n = TouchLearning()
        n.tap(tap("D", 20f, 47f)); n.backspace(); n.backspace(); n.tap(tap("A", 20f, 20f)); n.confirm()
        assertEquals(1, n.count)
        val far = TouchLearning()
        far.tap(tap("D", 20f, 65f)); far.backspace(); far.tap(tap("C", 110f, 20f)); far.confirm()
        assertEquals(1, far.count)
    }

    @Test fun savedOffsetsSurviveAndBadLinesAreIgnored() {
        val m = low(); val text = m.encode()
        assertFalse(m.changed)
        assertEquals(text, TouchLearning.decode(text + "\nbad\np:B\tNaN\t0\t3\np:C\t9\t0\t3").encode())
        assertEquals("A", TouchLearning.decode(text).at(20f, 47f))
    }

    /** TAP_RUNS=file: replays recorded taps through the real rules, off against on. */
    @Test fun measureOnRequest() {
        val file = System.getenv("TAP_RUNS")
        assumeTrue(file != null)
        val prediction = KeyPrediction(KeyPrediction.parse(File("src/main/assets/zhuyin_syllable_frequency.tsv").readText()))
        val pages = HashMap<String, Pair<List<String>, List<KeyboardHitBox>>>()
        val report = StringBuilder()
        var person = ""; var learning = TouchLearning(); val sum = IntArray(4)
        fun flush() { if (sum[0] > 0) report.append("$person taps=${sum[0]} off=${sum[1]} on=${sum[2]} broke=${sum[3]}\n"); sum.fill(0) }
        for (line in File(file!!).readLines()) {
            val p = line.split('\t')
            when (p[0]) {
                "PERSON" -> { flush(); person = p[1]; learning = TouchLearning(); pages.clear() }
                "RUN" -> { flush(); person = person.substringBefore(" run") + " run" + p[1]; learning.confirm() }
                "PAGE" -> pages[p[1]] = p[2].split(' ').map { it.substringBefore(':') } to p[2].split(' ').map { k ->
                    k.substringAfter(':').split(',').map(String::toFloat).let { KeyboardHitBox(it[0], it[1], it[2], it[3], true) } }
                "BACK" -> learning.backspace()
                "OTHER" -> learning.confirm()
                "TAP" -> {
                    val (labels, rects) = pages.getValue(p[1])
                    val x = p[4].toFloat(); val y = p[5].toFloat()
                    val able = labels.map { it !in "⇧⌫" }
                    val prefix = p[3]
                    val map = if (prefix.isEmpty()) emptyMap() else prediction.priors(prefix)
                    val priors = labels.map { if (it in "⇧⌫ˊˇˋ˙") null else map[it] ?: 0.0 }
                    val plain = (if (map.isEmpty()) -1 else PredictiveHitTesting.resolve(x, y, rects, priors))
                        .takeIf { it >= 0 } ?: KeyboardHitTesting.nearestVisibleIndex(x, y, rects)
                    val group = p[1] + ":"
                    val hit = learning.offsets(group, labels)?.let {
                        TouchLearning.resolve(x, y, rects, able, it, if (map.isEmpty()) emptyList() else priors) } ?: plain
                    if (p[2].isNotEmpty() && p[2] in labels) {
                        sum[0]++; if (labels[plain] != p[2]) sum[1]++; if (labels[hit] != p[2]) sum[2]++
                        if (labels[plain] == p[2] && labels[hit] != p[2]) sum[3]++
                    }
                    if (able[hit]) learning.tap(TouchLearning.Tap(group, labels[hit], x, y, rects[hit])) else learning.confirm()
                }
            }
        }
        flush()
        File(System.getenv("TAP_OUT")).writeText(report.toString())
    }
}
