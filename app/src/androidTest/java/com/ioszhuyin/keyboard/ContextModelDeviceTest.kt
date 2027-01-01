package com.ioszhuyin.keyboard

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Loads the bundled model on the device and reports how long a choice takes, key by key. */
class ContextModelDeviceTest {
    @Test fun choosesWithinOneSentence() {
        val started = System.nanoTime()
        // -e contextModel <pushed file> times another model.
        val model = InstrumentationRegistry.getArguments().getString("contextModel")
            ?.let { ContextModel(java.nio.ByteBuffer.wrap(java.io.File(it).readBytes())) }
            ?: ContextModel.open(InstrumentationRegistry.getInstrumentation().targetContext)
        Log.i("ContextBenchmark", "loadMs=${(System.nanoTime() - started) / 1e6}")
        val sentence = "我現在再打一次看看會不會比較快"
        val swaps = listOf("在" to "再", "再" to "在", "次" to "刺", "會" to "匯", "較" to "叫", "看" to "砍", "打" to "達")
        val times = ArrayList<Double>()
        for (round in 0 until 30) {
            val before = "昨天那個版本第${'一' + round}次打開的時候有點慢所以"
            for (size in 2..sentence.length) {
                val text = sentence.take(size)
                val texts = (listOf(text) + swaps.map { (a, b) -> text.replace(a, b) }).distinct()
                val begin = System.nanoTime()
                model.choose(before, texts, texts.map { 0f })
                if (round >= 10) times += (System.nanoTime() - begin) / 1e6
            }
        }
        times.sort()
        Log.i("ContextBenchmark", "chooseMs p50=${times[times.size / 2]} p95=${times[times.size * 95 / 100]} max=${times.last()}")
        assertEquals(1, model.choose("", listOf("在打一次", "再打一次"), listOf(0f, 0f)))
    }

    @Test fun typingOnTheKeyboardShowsTheModelsSentence() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        ZhuyinDictionary.initialize(context)
        SentenceModel.load(context)
        val ime = IOSZhuyinIME()
        android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }.invoke(ime, context)
        fun field(name: String) = ime.javaClass.getDeclaredField(name).apply { isAccessible = true }
        fun type(text: String): String {
            instrumentation.runOnMainSync {
                ime.javaClass.getDeclaredMethod("resetToInitial").apply { isAccessible = true }.invoke(ime)
                val press = ime.javaClass.getDeclaredMethod("onZhuyinKeyPressed", String::class.java).apply { isAccessible = true }
                for (key in text) {
                    field("editorCompositionPending").setBoolean(ime, false) // no editor is attached
                    press.invoke(ime, key.toString())
                }
            }
            val executor = field("rerankExecutor").get(ime) as java.util.concurrent.ExecutorService
            executor.submit {}.get(10, java.util.concurrent.TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            var first = ""
            instrumentation.runOnMainSync { first = (field("allCandidates").get(ime) as List<*>).first().toString() }
            return first
        }
        UserDictionaryStore(context).use { store ->
            instrumentation.runOnMainSync {
                field("keyboardView").set(ime, ZhuyinKeyboardView(context).apply { layout(0, 0, 1080, 1800) })
                field("userDictionaryStore").set(ime, store)
            }
            assertEquals("整具都錯了", type("ㄓㄥˇㄐㄩˋㄉㄡˉㄘㄨㄛˋㄌㄜ˙"))
            field("contextModel").set(ime, ContextModel.open(context))
            assertEquals("整句都錯了", type("ㄓㄥˇㄐㄩˋㄉㄡˉㄘㄨㄛˋㄌㄜ˙"))
            assertEquals("再打一次", type("ㄗㄞˋㄉㄚˇㄧˉㄘˋ"))
            assertEquals("今天天氣很好", type("ㄐㄧㄣˉㄊㄧㄢˉㄊㄧㄢˉㄑㄧˋㄏㄣˇㄏㄠˇ"))
        }
    }
}
