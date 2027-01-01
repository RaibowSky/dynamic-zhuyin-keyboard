package com.ioszhuyin.keyboard

import kotlin.math.ln

internal data class ZhuyinSegment(
    val text: String,
    val start: Int,
    val end: Int,
    val hasTone: Boolean
)

internal data class CandidateChoice(
    val text: String,
    val reading: String,
    val start: Int,
    val end: Int,
    val isProvisional: Boolean = false
)

internal data class CandidateMatch(
    val reading: String,
    val candidates: List<String>,
    val start: Int,
    val end: Int,
    val isProvisional: Boolean = false,
    /** Other whole sentences for the first choice's span, best first, for a model to choose from. */
    val alternatives: List<String> = emptyList(),
    /** What this keyboard thinks of each whole phrase (lower is likelier), the user's own words included. */
    val costs: Map<String, Float> = emptyMap(),
    val choices: List<CandidateChoice> = candidates.map { candidate ->
        CandidateChoice(
            text = candidate,
            reading = reading,
            start = start,
            end = end,
            isProvisional = isProvisional
        )
    }
)

internal object ZhuyinComposition {
    private const val MAX_SYLLABLE_LENGTH = 3
    private const val MAX_FALLBACK_CANDIDATES = 9
    private const val MAX_LEADING_WORD_SYLLABLES = 8
    private const val NEUTRAL_FINAL_ALTERNATIVES = 2
    private const val NEUTRAL_FINAL_PENALTY = 3
    private const val MODEL_BEAM = 12
    private const val TONES = "ˉˊˇˋ˙"
    /** Tones are tried for this many syllables of one word; words typed without any use the toneless list. */
    private const val MAX_OPEN_TONES = 2
    /** A last syllable that may still grow (ㄧㄥˇㄆ) costs more than one that is complete. */
    private const val UNFINISHED_COST = 3.5f
    private const val SECOND_PLACE_RANGE = 4f
    private const val CLOSE_SECONDS = 2
    private const val MODEL_CHOICES = 16
    private const val MODEL_NEUTRAL_FINALS = 3
    private const val NEUTRAL_FINAL_COST = 3f
    /** People often pick words before the sentence is finished, so its end counts little. */
    private const val END_WEIGHT = .3f
    private const val FIRST_PLACE_MARGIN = 0.6f
    private const val SANDHI_COST = 3f
    private const val KNOWN_WORD_COST = 10f
    private const val PREFERRED_BONUS = 6f
    private const val LEARNED_BONUS = 2f
    private const val MAX_LEARNED_BONUS = 4f
    /** Characters like 是 are chosen all the time, which must not break up words such as 事件. */
    private const val MAX_LEARNED_CHARACTER_BONUS = 2.5f
    /** Other words with the same reading (註明 beside 著名) shown before single characters. */
    private const val SAME_READING_WORDS = 2
    private val toneChars = setOf('ˉ', '˙', 'ˊ', 'ˇ', 'ˋ')

    private val SYLLABLE = Regex("[ㄅ-ㄙ]?[ㄧㄨㄩ]?[ㄚ-ㄦ]?")

    /**
     * True when [value] is one syllable with [words] of its own. The dictionary also
     * lists toneless words, so ㄎㄜㄧ (可以) and ㄋㄥㄔ (能吃) are there but are two syllables.
     */
    fun isSyllable(value: String, words: List<String>?): Boolean =
        SYLLABLE.matches(value) && words.orEmpty().any(::isSingleCodePoint)

    fun splitSegments(
        text: String,
        isKnownUntonedSyllable: (String) -> Boolean
    ): List<ZhuyinSegment> {
        if (text.isEmpty()) return emptyList()
        val result = mutableListOf<ZhuyinSegment>()
        var index = 0
        while (index < text.length) {
            if (text[index] in toneChars) {
                result.add(
                    ZhuyinSegment(
                        text = text.substring(index, index + 1),
                        start = index,
                        end = index + 1,
                        hasTone = true
                    )
                )
                index++
                continue
            }

            val runStart = index
            while (index < text.length && text[index] !in toneChars) index++
            splitBaseRun(text, runStart, index, result, isKnownUntonedSyllable)

            if (index < text.length && text[index] in toneChars && result.isNotEmpty()) {
                val last = result.removeAt(result.lastIndex)
                result.add(
                    ZhuyinSegment(
                        text = text.substring(last.start, index + 1),
                        start = last.start,
                        end = index + 1,
                        hasTone = true
                    )
                )
                index++
            }
        }
        return result
    }

    fun resolveLeadingCandidates(
        raw: String,
        segments: List<ZhuyinSegment>,
        preferredPrefixCandidatesForReading: (String) -> List<String> = { emptyList() },
        prefixCandidatesForReading: (String) -> List<String> = { emptyList() },
        wordByWord: Boolean = false,
        model: SentenceModel? = null,
        learnedCount: (String, String) -> Int = { _, _ -> 0 },
        previous: String = "",
        /** The bundled words only, for the many spellings tried when a tone is missing. */
        dictionaryWords: ((String) -> List<String>)? = null,
        candidatesForReading: (String) -> List<String>
    ): CandidateMatch? {
        if (raw.isEmpty()) return null
        val context = model?.context(previous)
        val candidateEnds = (segments.map { it.end } + raw.length)
            .filter { it in 1..raw.length }
            .distinct()
            .sortedDescending()

        val fullCandidates = candidatesForReading(raw).let { candidates ->
            if (model == null || context == null || context === model.start) candidates
            else likeliestFirst(raw, candidates, model, context, learnedCount,
                preferredPrefixCandidatesForReading(raw))
        }
        // A word in the dictionary is not always what was meant: 就便 should not
        // hide 就變, and without its last tone ㄧㄠˋㄕ is 要是 rather than 藥師.
        val guesses = if (model == null || segments.size < 2 ||
            fullCandidates.isEmpty() && segments.all { it.hasTone }) emptyList()
        else composeWithModel(raw, segments, preferredPrefixCandidatesForReading, candidatesForReading,
            prefixCandidatesForReading, model, learnedCount, context ?: model.start,
            dictionaryWords ?: candidatesForReading)
        if (guesses.isNotEmpty() && !(wordByWord && fullCandidates.isEmpty())) {
            return likelyPhrases(guesses, fullCandidates, raw, segments,
                preferredPrefixCandidatesForReading(raw), candidatesForReading)
        }
        if (fullCandidates.isNotEmpty()) {
            return withLeadingCharacterAlternatives(
                match = CandidateMatch(
                    reading = raw,
                    candidates = fullCandidates,
                    start = 0,
                    end = raw.length
                ),
                raw = raw,
                segments = segments,
                candidatesForReading = candidatesForReading,
                wordsFirst = SAME_READING_WORDS
            )
        }

        val composedCandidates = composeSyllableCandidates(
            raw = raw,
            segments = segments,
            preferredCandidates = preferredPrefixCandidatesForReading,
            candidatesForReading = candidatesForReading,
            model = model,
            learnedCount = learnedCount,
            context = context
        )
        if (composedCandidates.isNotEmpty()) {
            val best = composedCandidates.first()
            val sentences = composedCandidates.map { it.text }
            return sentenceThenLeadingWords(
                sentence = if (wordByWord) best.firstWord else best.text,
                sentenceEnd = if (wordByWord) best.firstEnd else raw.length,
                raw = raw,
                segments = segments,
                preferredCandidates = preferredPrefixCandidatesForReading,
                candidatesForReading = candidatesForReading
            ).let { if (wordByWord) it else it.copy(alternatives = sentences,
                costs = if (model == null) emptyMap() else composedCandidates.associate { best -> best.text to best.cost }) }
        }

        // When a complete path is unavailable, preserve manual prefix correction.
        val phrasePrefixEnds = segments
            .drop(1)
            .map { it.end }
            .filter { it in 1 until raw.length }
            .distinct()
            .sortedDescending()
        for (end in phrasePrefixEnds) {
            val reading = raw.substring(0, end)
            if (preferredPrefixCandidatesForReading(reading).isNotEmpty()) {
                val candidates = candidatesForReading(reading)
                return withLeadingCharacterAlternatives(
                    match = CandidateMatch(
                        reading = reading,
                        candidates = candidates,
                        start = 0,
                        end = end
                    ),
                    raw = raw,
                    segments = segments,
                    candidatesForReading = candidatesForReading
                )
            }
        }

        if (segments.any { !it.hasTone }) {
            // The model compares half-typed words with everything else below, so
            // ㄕㄜˊㄇ offers 什麼 instead of the shortest reading, 蛇麻.
            val modelDecides = model != null && segments.size > 1 && segments.dropLast(1).all { it.hasTone }
            val prefixCandidates = if (modelDecides) emptyList() else prioritizePrefixCandidates(
                candidates = prefixCandidatesForReading(raw),
                raw = raw,
                segments = segments,
                candidatesForReading = candidatesForReading
            )
            if (prefixCandidates.isNotEmpty()) {
                return withLeadingCharacterAlternatives(
                    match = CandidateMatch(
                        reading = raw,
                        candidates = prefixCandidates,
                        start = 0,
                        end = raw.length,
                        isProvisional = true
                    ),
                    raw = raw,
                    segments = segments,
                    candidatesForReading = candidatesForReading
                )
            }
            val composedPartial = composeSyllableCandidates(raw, segments,
                preferredPrefixCandidatesForReading, candidatesForReading, prefixCandidatesForReading,
                model, learnedCount, context, dictionaryWords ?: candidatesForReading)
            val firstWord = composedPartial.firstOrNull()
            // After a partial pick, keep offering the rest word by word even
            // while its last syllable is still being typed.
            if (wordByWord && firstWord != null && firstWord.firstEnd in 1 until raw.length) {
                return sentenceThenLeadingWords(firstWord.firstWord, firstWord.firstEnd, raw, segments,
                    preferredPrefixCandidatesForReading, candidatesForReading)
            }
            val partial = composedPartial.map { it.text }
            if (partial.isNotEmpty()) {
                return withLeadingCharacterAlternatives(
                    CandidateMatch(raw, partial, 0, raw.length, isProvisional = true),
                    raw, segments, candidatesForReading)
            }
        }

        for (end in candidateEnds.filter { it < raw.length }) {
            val reading = raw.substring(0, end)
            val candidates = candidatesForReading(reading)
            if (candidates.isNotEmpty()) {
                return withLeadingCharacterAlternatives(
                    match = CandidateMatch(
                        reading = reading,
                        candidates = candidates,
                        start = 0,
                        end = end
                    ),
                    raw = raw,
                    segments = segments,
                    candidatesForReading = candidatesForReading
                )
            }
        }
        return null
    }

    /**
     * The likeliest reading of everything typed, then the dictionary's words for it,
     * then close seconds, then single characters for the first syllable.
     */
    private fun likelyPhrases(
        guesses: List<ComposedSentence>,
        words: List<String>,
        raw: String,
        segments: List<ZhuyinSegment>,
        preferred: List<String>,
        candidatesForReading: (String) -> List<String>
    ): CandidateMatch {
        val costs = guesses.associate { it.text to it.cost }
        val usual = words.firstOrNull()
        val best = guesses.first()
        // Familiar positions stay unless another reading is clearly likelier.
        val first = if (usual != null && (usual in preferred ||
                (costs[usual] ?: Float.MAX_VALUE) - best.cost < FIRST_PLACE_MARGIN)) usual else best.text
        val seconds = guesses.filter { it.cost - best.cost < SECOND_PLACE_RANGE }.map { it.text }
        // Words listed for other tones come after everything that fits the tones typed.
        val (fitting, others) = words.partition { segments.all(ZhuyinSegment::hasTone) || it in costs || it in preferred }
        val ordered = (listOf(first) + fitting.take(1 + SAME_READING_WORDS) + seconds.take(CLOSE_SECONDS) +
            fitting + others).distinct()
        val provisional = guesses.filter { it.isProvisional }.map { it.text }.toSet()
        val shown = ordered.take(1 + SAME_READING_WORDS + CLOSE_SECONDS).count { it in costs || it in fitting }
        return withLeadingCharacterAlternatives(
            match = CandidateMatch(raw, ordered, 0, raw.length, isProvisional = first in provisional,
                alternatives = if (usual == null) guesses.map { it.text } else emptyList(),
                costs = costs,
                choices = ordered.map { CandidateChoice(it, raw, 0, raw.length, isProvisional = it in provisional) }),
            raw = raw,
            segments = segments,
            candidatesForReading = candidatesForReading,
            wordsFirst = (shown - 1).coerceAtLeast(0)
        )
    }

    /**
     * A composed sentence is offered once (or, once the user has started
     * correcting it, only its first word). If it is wrong, the rest of the list
     * corrects it word by word from the start: the words that begin the reading,
     * longest first, then single characters. Choosing one commits only that part
     * and the remaining reading is composed again.
     */
    private fun sentenceThenLeadingWords(
        sentence: String,
        sentenceEnd: Int,
        raw: String,
        segments: List<ZhuyinSegment>,
        preferredCandidates: (String) -> List<String>,
        candidatesForReading: (String) -> List<String>
    ): CandidateMatch {
        val choices = mutableListOf(CandidateChoice(sentence, raw.substring(0, sentenceEnd), 0, sentenceEnd))
        val lastWordSegment = minOf(segments.size - 1, MAX_LEADING_WORD_SYLLABLES)
        for (count in lastWordSegment downTo 1) {
            val end = segments[count - 1].end
            val reading = raw.substring(0, end)
            val normalized = (0 until count).joinToString("") { index ->
                toneSandhiReading(segments[index], segments.getOrNull(index + 1)) ?: segments[index].text
            }
            val words = (preferredCandidates(reading) + candidatesForReading(normalized) +
                if (normalized != reading) candidatesForReading(reading) else emptyList())
                .distinct()
                .filter { count > 1 || isSingleCodePoint(it) }
            words.forEach { choices += CandidateChoice(it, reading, 0, end) }
        }
        val distinct = choices.distinctBy { Triple(it.text, it.start, it.end) }
        return CandidateMatch(
            reading = raw,
            candidates = distinct.map(CandidateChoice::text),
            start = 0,
            end = raw.length,
            choices = distinct
        )
    }

    private fun withLeadingCharacterAlternatives(
        match: CandidateMatch,
        raw: String,
        segments: List<ZhuyinSegment>,
        candidatesForReading: (String) -> List<String>,
        wordsFirst: Int = 0
    ): CandidateMatch {
        if (match.start != 0 || match.candidates.isEmpty()) return match
        val leadingSegment = segments.firstOrNull {
            it.start == 0 && it.end in 1 until match.end
        } ?: return match
        val leadingReading = raw.substring(0, leadingSegment.end)
        val leadingChoices = candidatesForReading(leadingReading)
            .asSequence()
            .filter(::isSingleCodePoint)
            .map { candidate ->
                CandidateChoice(
                    text = candidate,
                    reading = leadingReading,
                    start = 0,
                    end = leadingSegment.end
                )
            }
            .toList()
        if (leadingChoices.isEmpty()) return match

        val mixedChoices = buildList {
            addAll(match.choices.take(1 + wordsFirst))
            addAll(leadingChoices)
            addAll(match.choices.drop(1 + wordsFirst))
        }.distinctBy { choice -> Triple(choice.text, choice.start, choice.end) }
        return match.copy(
            candidates = mixedChoices.map(CandidateChoice::text),
            choices = mixedChoices
        )
    }

    private fun prioritizePrefixCandidates(
        candidates: List<String>,
        raw: String,
        segments: List<ZhuyinSegment>,
        candidatesForReading: (String) -> List<String>
    ): List<String> {
        if (candidates.size < 2) return candidates
        val leadingSegment = segments.firstOrNull {
            it.start == 0 && it.end < raw.length
        } ?: return candidates
        val leadingChoices = candidatesForReading(leadingSegment.text)
            .filter(::isSingleCodePoint)
        if (leadingChoices.isEmpty()) return candidates

        return candidates.withIndex()
            .sortedWith(
                compareBy<IndexedValue<String>> { indexed ->
                    leadingChoices.indexOfFirst(indexed.value::startsWith)
                        .takeIf { it >= 0 }
                        ?: Int.MAX_VALUE
                }.thenBy { it.index }
            )
            .map { it.value }
    }

    // A bounded beam at each syllable boundary; input length is not capped.
    // Candidate order already incorporates bundled frequency and allowed learning.
    private fun composeSyllableCandidates(
        raw: String,
        segments: List<ZhuyinSegment>,
        preferredCandidates: (String) -> List<String>,
        candidatesForReading: (String) -> List<String>,
        partialCandidates: (String) -> List<String> = { emptyList() },
        model: SentenceModel? = null,
        learnedCount: (String, String) -> Int = { _, _ -> 0 },
        context: SentenceModel.Word? = null,
        dictionaryWords: (String) -> List<String> = candidatesForReading
    ): List<ComposedSentence> {
        if (segments.size < 2 || segments.first().start != 0 ||
            segments.last().end != raw.length || segments.any { !it.hasTone } && model != null ||
            segments.dropLast(1).any { !it.hasTone }) return emptyList()
        if (model != null) return composeWithModel(raw, segments, preferredCandidates,
            candidatesForReading, partialCandidates, model, learnedCount,
            context ?: model.start, dictionaryWords)
        data class Path(val text: String, val cost: Int, val firstWord: String = "", val firstEnd: Int = 0)
        val beams = Array(segments.size + 1) { mutableListOf<Path>() }
        beams[0].add(Path("", 0))
        val order = compareBy<Path> { it.cost }.thenBy { it.text }
        for (start in segments.indices) {
            if (beams[start].isEmpty()) continue
            val prefixes = beams[start].sortedWith(order).distinctBy { it.text }
                .take(MAX_FALLBACK_CANDIDATES)
            for (end in start + 1..minOf(segments.size, start + 16)) {
                val span = end - start
                val reading = raw.substring(segments[start].start, segments[end - 1].end)
                val normalized = (start until end).joinToString("") { index ->
                    toneSandhiReading(segments[index], segments.getOrNull(index + 1))
                        ?: segments[index].text
                }
                val preferred = preferredCandidates(reading).toSet()
                val incomplete = end == segments.size && !segments.last().hasTone
                val normalizedChoices = if (incomplete) partialCandidates(reading) else candidatesForReading(normalized)
                val choices = (normalizedChoices +
                    if (normalized != reading) candidatesForReading(reading) else emptyList())
                    .distinct().filter { span > 1 || isSingleCodePoint(it) }.take(4)
                // Sentence-final particles (嗎, 吧, 呢) are often typed with a full
                // tone. Offer the neutral-tone characters as costlier sentences so a
                // model can choose them; the dictionary's own choice stays first.
                if (end == segments.size && span == 1) {
                    val last = segments[start]
                    val mark = last.text.lastOrNull()
                    if (last.hasTone && mark != '˙') {
                        candidatesForReading(last.text.dropLast(1) + "˙")
                            .filter { isSingleCodePoint(it) && it !in choices }
                            .take(NEUTRAL_FINAL_ALTERNATIVES)
                            .forEach { particle ->
                                for (prefix in prefixes) beams[end].add(Path(prefix.text + particle,
                                    prefix.cost + 12 - 2 + NEUTRAL_FINAL_PENALTY, prefix.firstWord, prefix.firstEnd))
                            }
                    }
                }
                for ((rank, choice) in choices.withIndex()) {
                    // Fewer phrase boundaries beat naive character concatenation.
                    // Bonuses are bounded, so one learned word cannot dominate a sentence.
                    val sandhiPenalty = if (normalized != reading && choice !in normalizedChoices && choice !in preferred) 16 else 0
                    val edgeCost = 12 + rank * 2 - minOf(span, 8) * 2 + sandhiPenalty -
                        (if (choice in preferred) 6 else 0)
                    for (prefix in prefixes) beams[end].add(
                        if (start == 0) Path(choice, edgeCost, choice, segments[end - 1].end)
                        else Path(prefix.text + choice, prefix.cost + edgeCost, prefix.firstWord, prefix.firstEnd)
                    )
                }
                if (beams[end].size > MAX_FALLBACK_CANDIDATES) {
                    val best = beams[end].sortedWith(order).distinctBy { it.text }
                        .take(MAX_FALLBACK_CANDIDATES)
                    beams[end].clear()
                    beams[end].addAll(best)
                }
            }
            beams[start].clear()
        }
        return beams.last().sortedWith(order).distinctBy { it.text }
            .map { ComposedSentence(it.text, it.firstWord, it.firstEnd) }
    }

    /**
     * The same walk over syllable boundaries, but scored by how common each word
     * is and how well it follows the one before, so 把錢轉給你 beats 把前轉給你.
     * A word the user added or keeps choosing gets cheaper by a bounded amount.
     */
    private fun composeWithModel(
        raw: String,
        segments: List<ZhuyinSegment>,
        preferredCandidates: (String) -> List<String>,
        candidatesForReading: (String) -> List<String>,
        partialCandidates: (String) -> List<String>,
        model: SentenceModel,
        learnedCount: (String, String) -> Int,
        context: SentenceModel.Word,
        dictionaryWords: (String) -> List<String>
    ): List<ComposedSentence> {
        class Path(val text: String, val cost: Float, val last: SentenceModel.Word,
            val firstWord: String, val firstEnd: Int, val provisional: Boolean)
        val order = compareBy<Path> { it.cost }.thenBy { it.text }
        val beams = Array(segments.size + 1) { mutableListOf<Path>() }
        beams[0].add(Path("", 0f, context, "", 0, false))
        for (start in segments.indices) {
            val prefixes = beams[start].sortedWith(order).distinctBy { it.text }.take(MODEL_BEAM)
            beams[start].clear()
            if (prefixes.isEmpty()) continue
            for (end in start + 1..minOf(segments.size, start + 16)) {
                val span = end - start
                val parts = segments.subList(start, end)
                val reading = raw.substring(parts.first().start, parts.last().end)
                val preferred = preferredCandidates(reading).toSet()
                val open = parts.count { !it.hasTone }
                val last = end == segments.size
                val expected: List<String>
                val asTyped: List<String>
                if (open == 0) {
                    val normalized = canonicalReading(parts, segments.getOrNull(end))
                    expected = candidatesForReading(normalized)
                    asTyped = if (normalized != reading) candidatesForReading(reading) else emptyList()
                } else {
                    expected = (wordsWithAnyTone(parts, segments.getOrNull(end), open, candidatesForReading, dictionaryWords) +
                        candidatesForReading(reading).filter { it in preferred || learnedCount(reading, it) > 0 })
                        .distinct()
                    asTyped = emptyList()
                }
                val growing = if (last && !parts.last().hasTone) partialCandidates(reading) - expected.toSet()
                    else emptyList()

                fun add(choice: String, extraCost: Float, provisional: Boolean = false) {
                    val (word, bonus) = scored(model, choice, choice in preferred, learnedCount(reading, choice))
                    for (prefix in prefixes) {
                        var cost = prefix.cost + model.cost(prefix.last, word) + extraCost - bonus
                        if (last && !provisional) cost += END_WEIGHT * model.cost(word, model.end)
                        beams[end].add(Path(prefix.text + choice, cost, word,
                            if (start == 0) choice else prefix.firstWord,
                            if (start == 0) parts.last().end else prefix.firstEnd, provisional))
                    }
                }

                val choices = (expected + asTyped).distinct()
                    .filter { span > 1 || isSingleCodePoint(it) }.take(MODEL_CHOICES)
                for (choice in choices) {
                    add(choice, if (choice !in expected && choice !in preferred) SANDHI_COST else 0f)
                }
                for (choice in growing.filter { span > 1 || isSingleCodePoint(it) }.take(MODEL_CHOICES)) {
                    add(choice, if (expected.isEmpty()) 0f else UNFINISHED_COST, provisional = true)
                }
                // 嗎, 吧 and 呢 are often typed with a full tone at the end of a sentence.
                val only = parts[0]
                if (last && span == 1 && only.hasTone && only.text.last() != '˙') {
                    candidatesForReading(only.text.dropLast(1) + "˙")
                        .filter { isSingleCodePoint(it) && it !in choices }
                        .take(MODEL_NEUTRAL_FINALS)
                        .forEach { add(it, NEUTRAL_FINAL_COST) }
                }
            }
        }
        return beams.last().sortedWith(order).distinctBy { it.text }.take(MAX_FALLBACK_CANDIDATES)
            .map { ComposedSentence(it.text, it.firstWord, it.firstEnd, it.cost, it.provisional) }
    }

    private fun canonicalReading(parts: List<ZhuyinSegment>, next: ZhuyinSegment?): String =
        parts.indices.joinToString("") { toneSandhiReading(parts[it], parts.getOrNull(it + 1) ?: next) ?: parts[it].text }

    /** Words for [parts] when some tones were left out; tones that were typed still have to match. */
    private fun wordsWithAnyTone(
        parts: List<ZhuyinSegment>,
        next: ZhuyinSegment?,
        open: Int,
        candidatesForReading: (String) -> List<String>,
        dictionaryWords: (String) -> List<String>
    ): List<String> {
        val fits = { word: String -> word.codePointCount(0, word.length) == parts.size }
        if (open == parts.size) return candidatesForReading(parts.joinToString("") { it.text }).filter(fits)
        if (open > MAX_OPEN_TONES) return emptyList()
        var spellings = listOf(emptyList<ZhuyinSegment>())
        for (part in parts) {
            val forms = if (part.hasTone) listOf(part) else TONES.map { part.copy(text = part.text + it, hasTone = true) }
            spellings = spellings.flatMap { before -> forms.map { before + it } }
        }
        // Each spelling's most used word first, so none is cut off by the limit.
        val found = spellings.map { dictionaryWords(canonicalReading(it, next)).filter(fits) }
        return (0 until (found.maxOfOrNull { it.size } ?: 0)).flatMap { rank -> found.mapNotNull { it.getOrNull(rank) } }
            .distinct()
    }

    private fun scored(model: SentenceModel, choice: String, liked: Boolean, learned: Int) =
        model.Word(choice, if (liked || learned > 0) KNOWN_WORD_COST else Float.MAX_VALUE) to
            (if (liked) PREFERRED_BONUS else 0f) + minOf(
                if (isSingleCodePoint(choice)) MAX_LEARNED_CHARACTER_BONUS else MAX_LEARNED_BONUS,
                LEARNED_BONUS * ln(1f + learned))

    /**
     * After 要, ㄘㄜˋ means 測 rather than 策. Only the first place changes, and only
     * when the text before clearly favours another word, so familiar positions stay.
     */
    private fun likeliestFirst(
        reading: String,
        candidates: List<String>,
        model: SentenceModel,
        context: SentenceModel.Word,
        learnedCount: (String, String) -> Int,
        preferred: List<String>
    ): List<String> {
        if (candidates.size < 2) return candidates
        fun cost(choice: String): Float {
            val (word, bonus) = scored(model, choice, choice in preferred, learnedCount(reading, choice))
            return model.cost(context, word) + END_WEIGHT * model.cost(word, model.end) - bonus
        }
        val best = candidates.take(MODEL_CHOICES).minBy(::cost)
        if (best == candidates[0] || cost(candidates[0]) - cost(best) < FIRST_PLACE_MARGIN) return candidates
        return listOf(best) + (candidates - best)
    }

    internal data class ComposedSentence(val text: String, val firstWord: String, val firstEnd: Int,
        val cost: Float = 0f, val isProvisional: Boolean = false)

    private fun toneSandhiReading(
        segment: ZhuyinSegment,
        next: ZhuyinSegment?
    ): String? {
        val currentTone = segment.text.lastOrNull()?.takeIf { it in toneChars } ?: return null
        val nextTone = next?.text?.lastOrNull()?.takeIf { it in toneChars } ?: return null
        val base = segment.text.dropLast(1)
        return when {
            base == "ㄧ" && currentTone == 'ˊ' && nextTone == 'ˋ' -> "ㄧˉ"
            base == "ㄧ" && currentTone == 'ˋ' && nextTone in setOf('ˉ', 'ˊ', 'ˇ') -> "ㄧˉ"
            base == "ㄅㄨ" && currentTone == 'ˊ' && nextTone == 'ˋ' -> "ㄅㄨˋ"
            else -> null
        }
    }

    private fun isSingleCodePoint(value: String): Boolean =
        value.isNotEmpty() && value.codePointCount(0, value.length) == 1

    private fun splitBaseRun(
        text: String,
        start: Int,
        end: Int,
        result: MutableList<ZhuyinSegment>,
        isKnownUntonedSyllable: (String) -> Boolean
    ) {
        var position = start
        while (position < end) {
            var foundEnd = -1
            for (length in minOf(MAX_SYLLABLE_LENGTH, end - position) downTo 1) {
                val candidate = text.substring(position, position + length)
                if (isKnownUntonedSyllable(candidate)) {
                    foundEnd = position + length
                    break
                }
            }
            if (foundEnd < 0) foundEnd = position + 1
            result.add(
                ZhuyinSegment(
                    text = text.substring(position, foundEnd),
                    start = position,
                    end = foundEnd,
                    hasTone = false
                )
            )
            position = foundEnd
        }
    }
}
