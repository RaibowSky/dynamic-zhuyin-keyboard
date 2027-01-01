package com.ioszhuyin.keyboard

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** Prints accuracy on short pieces and missing tones, looking words up the way the keyboard does. PIECES_CASES, PIECES_LOG, PIECES_OUT. */
class TypedPiecesTest {
    private fun asset(name: String) = ByteBuffer.wrap(listOf("src/main/assets", "app/src/main/assets")
        .map { File(it, name) }.first { it.isFile }.readBytes())
    private val dictionary = SortedTsvDictionary(asset("zhuyin_cedict.tsv"))
    private val model = SentenceModel(asset("sentence_model.bin"))
    private val tones = "ˉˊˇˋ˙"
    private fun words(key: String) = SpokenReadings.merge(key, dictionary.getCandidates(key)).orEmpty()
    private fun split(raw: String) = ZhuyinComposition.splitSegments(raw) { ZhuyinComposition.isSyllable(it, dictionary.getCandidates(it)) }
    private val cache = HashMap<String, List<String>>()

    private fun typed(raw: String): List<String> = cache.getOrPut(raw) {
        val parts = split(raw)
        val last = parts.last()
        val neutral = if (last.hasTone) raw.dropLast(1) + "˙" else raw + "˙"
        val keys = linkedSetOf(raw, neutral)
        if (parts.any { !it.hasTone }) keys += raw.filter { it !in tones }
        keys += parts.joinToString("") { if (it.hasTone) it.text else it.text + "ˉ" }
        keys.flatMap { words(it) }.distinct()
    }

    private fun pick(raw: String, previous: String) = ZhuyinComposition.resolveLeadingCandidates(raw, split(raw),
        prefixCandidatesForReading = { dictionary.getPrefixCandidates(it, 18) },
        model = model, previous = previous, dictionaryWords = ::words, candidatesForReading = ::typed)?.candidates.orEmpty()

    @Test fun missingLastToneStillOffersTheCommonPhrase() {
        // With no tone yet, ㄙ used to be read as first tone only: 孝思, 藥師.
        assertEquals("笑死", pick("ㄒㄧㄠˋㄙ", "").first())
        assertEquals("要是", pick("ㄧㄠˋㄕ", "").first())
        assertEquals("沒辦法", pick("ㄇㄟˊㄅㄢˋㄈㄚ", "").first())
    }

    @Test fun missingToneInTheMiddleKeepsTheWholeSentence() {
        assertEquals("手機沒辦法", pick("ㄕㄡˇㄐㄧˉㄇㄟㄅㄢˋㄈㄚˇ", "").first())
        assertEquals("你可以走了", pick("ㄋㄧˇㄎㄜㄧˇㄗㄡˇㄌㄜ˙", "").first())
        assertEquals("現在不能出外", pick("ㄒㄧㄢˋㄗㄞˋㄅㄨˋㄋㄥㄔㄨˉㄨㄞˋ", "").first())
        assertEquals("我希望", pick("ㄨㄛㄒㄧㄨㄤ", "").first())
    }

    @Test fun rareWordDoesNotHideTheEverydayPhrase() {
        assertEquals("就變", pick("ㄐㄧㄡˋㄅㄧㄢˋ", "").first())
        assertTrue("就便" in pick("ㄐㄧㄡˋㄅㄧㄢˋ", "").take(3))
        assertEquals("噢", pick("ㄡ", "").first())
        assertEquals("快", pick("ㄎㄨㄞˋ", "").first())
    }

    @Test fun syllablesAreNotJoinedByWordsListedWithoutTones() {
        assertEquals(listOf("ㄎㄜ", "ㄧ"), split("ㄎㄜㄧ").map { it.text })
        assertEquals(listOf("ㄋㄥ", "ㄔㄨ"), split("ㄋㄥㄔㄨ").map { it.text })
        assertEquals(listOf("ㄒㄧㄢ"), split("ㄒㄧㄢ").map { it.text })
    }

    private fun same(text: String) = text.map { mapOf('她' to '他', '妳' to '你', '它' to '他', '牠' to '他', '臺' to '台', '裡' to '裏')[it] ?: it }

    @Test fun measureOnRequest() {
        val out = File(System.getenv("PIECES_OUT") ?: return)
        val rows = File(System.getenv("PIECES_CASES")).readLines().filter { it.isNotBlank() }.map { it.split("\t") }
            .map { (text, reading) -> text to reading.split(" ").map { if (it.last() in tones) it else it + "ˉ" } }
            .filter { it.first.length == it.second.size }
        val report = StringBuilder()
        fun count(name: String, cases: List<Triple<String, String, String>>) {
            var first = 0; var four = 0
            val misses = StringBuilder()
            val begin = System.nanoTime()
            for ((want, raw, previous) in cases) {
                val got = pick(raw, previous)
                if (got.firstOrNull()?.let(::same) == same(want)) first++ else misses.append("$want\t$raw\t$previous\t${got.take(5)}\n")
                if (got.take(4).any { same(it) == same(want) }) four++
            }
            report.append("$name first=$first four=$four of ${cases.size} ms=${(System.nanoTime() - begin) / 1e6 / maxOf(1, cases.size)}\n")
            File(out.path + "." + name).writeText(misses.toString())
        }
        fun String.bare() = trimEnd { it in tones }
        val some = rows.filterIndexed { index, _ -> index % 2 == 0 }
        for (size in 2..3) {
            val pieces = some.filter { it.second.size >= size + 2 }
            count("start$size", pieces.map { (t, r) -> Triple(t.take(size), r.take(size).joinToString(""), "") })
            count("start${size}open", pieces.map { (t, r) -> Triple(t.take(size), r.take(size).joinToString("").bare(), "") })
            count("mid${size}open", pieces.map { (t, r) -> Triple(t.substring(2, 2 + size), r.subList(2, 2 + size).joinToString("").bare(), t.take(2)) })
        }
        val long = some.filter { it.second.size in 4..12 }
        count("whole", long.map { (t, r) -> Triple(t, r.joinToString(""), "") })
        count("wholeopen", long.map { (t, r) -> Triple(t, r.joinToString("").bare(), "") })
        count("onemissing", long.mapIndexed { i, (t, r) -> val at = i % (r.size - 1)
            Triple(t, r.mapIndexed { j, s -> if (j == at) s.bare() else s }.joinToString(""), "") })
        count("notones", long.map { (t, r) -> Triple(t, r.joinToString("") { it.bare() }, "") })
        System.getenv("PIECES_LOG")?.let { path ->
            count("log", File(path).readLines().drop(2).map { it.split("\t") }
                .filter { it[1] == "選錯" && '…' !in it[4] && split(it[2]).size == it[4].length }
                .map { Triple(it[4], it[2], "") })
        }
        out.writeText(report.toString())
    }
}
