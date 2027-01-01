package com.ioszhuyin.keyboard

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class ContextModelTest {
    private val model = ContextModel(ByteBuffer.wrap(listOf("src/main/assets", "app/src/main/assets")
        .map { File(it, "context_model.bin") }.first { it.isFile }.readBytes()))

    private fun best(before: String, vararg texts: String) = texts[model.choose(before, texts.toList(), texts.map { 0f })]

    @Test fun prefersTheSentenceThatMakesSense() {
        assertEquals("再打一次", best("", "在打一次", "再打一次"))
        assertEquals("整句都錯了", best("", "整具都錯了", "整句都錯了"))
        assertEquals("我在看書", best("", "我再看書", "我在看書"))
    }

    @Test fun textBeforeTheCursorCounts() {
        val texts = listOf("其中考", "期中考")
        val alone = model.score("", texts)
        val after = model.score("下週就是", texts)
        assertTrue(after[1] - after[0] > alone[1] - alone[0])
    }

    @Test fun keyboardsOwnCostCanOutweighTheModel() {
        assertEquals(0, model.choose("", listOf("在打一次", "再打一次"), listOf(0f, 20f)))
    }

    @Test fun resultsDoNotDependOnWhatWasScoredBefore() {
        val texts = listOf("今天天氣很好", "今天天氣很號")
        val fresh = model.fork().score("你看", texts)
        repeat(60) { model.score("前文$it 又換了", listOf("測試第${'一' + it}次", "完全不同的句子")) }
        assertArrayEquals(fresh, model.score("你看", texts), 0f)
    }

    @Test fun oddTextDoesNotFail() {
        val long = "很長".repeat(100)
        val scores = model.score(long + "abc123 \uD862\uDF86\n", listOf("好", "", "\uD862\uDF86", long))
        assertTrue(scores[0].isFinite() && scores[2].isFinite())
        assertEquals(Float.NEGATIVE_INFINITY, scores[3], 0f)
        assertEquals(0, model.choose("", listOf(long, long), listOf(0f, 0f)))
    }
}
