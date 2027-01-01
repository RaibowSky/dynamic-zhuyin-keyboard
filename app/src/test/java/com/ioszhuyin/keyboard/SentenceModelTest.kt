package com.ioszhuyin.keyboard

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** Whole sentences on the bundled dictionary and sentence model. */
class SentenceModelTest {
    private fun asset(name: String) = ByteBuffer.wrap(listOf("src/main/assets", "app/src/main/assets")
        .map { File(it, name) }.first { it.isFile }.readBytes())
    private val dictionary = SortedTsvDictionary(asset("zhuyin_cedict.tsv"))
    private var model = SentenceModel(asset("sentence_model.bin"))

    private fun match(reading: String, preferred: Map<String, List<String>> = emptyMap(),
        learned: Map<Pair<String, String>, Int> = emptyMap(), useModel: Boolean = true,
        previous: String = "", toned: Boolean = true): CandidateMatch? {
        val raw = StringBuilder()
        val segments = reading.split(" ").map { part ->
            val text = if (part.last() in "ˊˇˋ˙" || !toned && reading.endsWith(" $part")) part else part + "ˉ"
            ZhuyinSegment(text, raw.length, raw.length + text.length, text.last() in "ˊˇˋ˙ˉ").also { raw.append(text) }
        }
        return ZhuyinComposition.resolveLeadingCandidates(raw.toString(), segments,
            preferredPrefixCandidatesForReading = { preferred[it].orEmpty() },
            prefixCandidatesForReading = { dictionary.getPrefixCandidates(it, 18) },
            model = if (useModel) model else null,
            learnedCount = { key, word -> learned[key to word] ?: 0 },
            previous = previous
        ) { preferred[it].orEmpty() + SpokenReadings.merge(it, dictionary.getCandidates(it)).orEmpty() }
    }

    private fun first(reading: String) = match(reading)?.candidates?.firstOrNull()

    private fun rows(file: List<String>) = file.filter { it.isNotBlank() }.map { it.split("\t") }

    @Test fun everydaySentencesAreMostlyRightAtOnce() {
        val rows = rows(javaClass.getResource("/everyday_sentences.tsv")!!.readText().lines())
        val wrong = rows.mapNotNull { (want, reading) -> first(reading).takeIf { it != want }?.let { "$want → $it" } }
        assertTrue("${wrong.size} of ${rows.size} wrong: $wrong", wrong.size <= 5)
    }

    @Test fun questionParticleTypedWithFirstToneStillEndsTheSentence() {
        assertEquals("你有空嗎", first("ㄋㄧˇ ㄧㄡˇ ㄎㄨㄥˋ ㄇㄚ"))
        assertEquals("你有空嗎", first("ㄋㄧˇ ㄧㄡˇ ㄎㄨㄥˋ ㄇㄚ˙"))
    }

    @Test fun ownWordsAndRepeatedChoicesWinOverTheModel() {
        val reading = "ㄨㄛˇ ㄧㄠˋ ㄓㄠˇ ㄒㄧㄠˇ ㄩˇ"
        assertEquals("我要找筱羽", match(reading, preferred = mapOf("ㄒㄧㄠˇㄩˇ" to listOf("筱羽")))!!.candidates.first())
        // The model alone says 他; after choosing 她 a few times the sentence follows.
        val she = "ㄊㄚ ㄐㄧㄣ ㄊㄧㄢ ㄏㄣˇ ㄎㄞ ㄒㄧㄣ"
        fun after(times: Int) = match(she, learned = mapOf(("ㄊㄚˉ" to "她") to times))!!.candidates.first()
        assertEquals("他今天很開心", after(0))
        assertEquals("她今天很開心", after(4))
        // But the bonus is bounded: it does not turn 我在家 into 我再家.
        assertEquals("我在家", match("ㄨㄛˇ ㄗㄞˋ ㄐㄧㄚ", learned = mapOf(("ㄗㄞˋ" to "再") to 500))!!.candidates.first())
        val names = match(she)!!.alternatives
        assertTrue(names.size > 1)
        assertEquals(names.distinct(), names)
    }

    @Test fun spokenOhWorksAloneAndInASentence() {
        assertEquals("噢", first("ㄡˋ"))
        assertEquals("噢我知道了", first("ㄡˋ ㄨㄛˇ ㄓ ㄉㄠˋ ㄌㄜ˙"))
        assertEquals("後面", first("ㄏㄡˋ ㄇㄧㄢˋ"))
        assertEquals("我愛你", first("ㄨㄛˇ ㄞˋ ㄋㄧˇ"))
    }

    @Test fun halfTypedWordOffersTheCommonWord() {
        assertEquals("什麼", match("ㄕㄜˊ ㄇ", toned = false)!!.candidates.first())
    }

    @Test fun textBeforeDecidesBetweenSameSounds() {
        assertEquals("要測", first("ㄧㄠˋ ㄘㄜˋ"))
        assertEquals("測", match("ㄘㄜˋ", previous = "要")!!.candidates.first())
        assertEquals("策", first("ㄘㄜˋ")) // no text before: the usual order
    }

    @Test fun oftenChosenCharacterDoesNotSplitAWord() {
        val learned = mapOf(("ㄕˋ" to "是") to 500)
        assertEquals("爆料事件反轉", match("ㄅㄠˋ ㄌㄧㄠˋ ㄕˋ ㄐㄧㄢˋ ㄈㄢˇ ㄓㄨㄢˇ", learned = learned)!!.candidates.first())
    }

    @Test fun wordsWithTheSameReadingComeBeforeCharacters() {
        assertEquals(listOf("著名", "註明", "注明"), match("ㄓㄨˋ ㄇㄧㄥˊ")!!.candidates.take(3))
        assertEquals(listOf("公用", "功用", "公"), match("ㄍㄨㄥ ㄩㄥˋ")!!.candidates.take(3))
    }

    @Test fun embarrassingWordsAreOnlyShownWhenTypedInFull() {
        val half = match("ㄧㄡˇ ㄉㄚˇ ㄧㄣ ㄐㄧ", toned = false)!!.candidates.first()
        assertTrue(half, SpokenReadings.guessable(half) && half.startsWith("有打"))
        assertTrue("陰莖" in match("ㄧㄣ ㄐㄧㄥ")!!.candidates)
    }

    /** Prints accuracy on a private list: SENTENCE_CASES=<tsv> SENTENCE_OUT=<file>, SENTENCE_MODELS=<other model files;…>. */
    @Test fun measureOnRequest() {
        val cases = System.getenv("SENTENCE_CASES") ?: return
        val same = { text: String? -> text.orEmpty().map { mapOf('她' to '他', '妳' to '你', '它' to '他', '牠' to '他', '臺' to '台', '裡' to '裏', '祂' to '他')[it] ?: it } }
        val rows = rows(File(cases).readLines())
        fun run(useModel: Boolean): String {
            rows.take(200).forEach { match(it[1], useModel = useModel) }
            val start = System.nanoTime()
            val results = rows.map { it[0] to match(it[1], useModel = useModel) }
            val ms = (System.nanoTime() - start) / 1e6 / rows.size
            val right = results.count { same(it.second?.candidates?.firstOrNull()) == same(it.first) }
            val top = results.count { row -> row.second?.alternatives.orEmpty().any { same(it) == same(row.first) } }
            // Typing in pieces: the second half after the first was chosen, one character at a time,
            // and the last syllable only begun.
            var after = 0; var afterAll = 0; var one = 0; var oneAll = 0; var half = 0; var halfAll = 0
            for ((text, reading) in rows) {
                val parts = reading.split(" ")
                if (parts.size < 6) continue
                val cut = parts.size / 2
                fun ok(m: CandidateMatch?, want: String) = same(m?.candidates?.firstOrNull()) == same(want)
                afterAll++; oneAll++; halfAll++
                val before = text.take(cut).takeLast(4)
                if (ok(match(parts.drop(cut).joinToString(" "), useModel = useModel, previous = before), text.drop(cut))) after++
                if (ok(match(parts[cut], useModel = useModel, previous = before), text.substring(cut, cut + 1))) one++
                val begun = match(parts.take(cut).joinToString(" ") + " " + parts[cut].take(1), useModel = useModel, toned = false)
                if (same(begun?.candidates?.firstOrNull()?.take(cut)) == same(text.take(cut))) half++
            }
            return "model=$useModel secondHalf=${100 * after / afterAll} oneChar=${100 * one / oneAll} lastBegun=${100 * half / halfAll} right=$right top9=$top of ${rows.size} avgMs=$ms"
        }
        File(System.getenv("SENTENCE_OUT")).writeText(run(false) + "\n" + run(true) + "\n" +
            System.getenv("SENTENCE_MODELS").orEmpty().split(";").filter { it.isNotBlank() }.joinToString("") { path ->
                model = SentenceModel(ByteBuffer.wrap(File(path).readBytes()))
                "$path\n${run(true)}\n"
            })
    }
}
