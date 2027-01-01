package com.ioszhuyin.keyboard

import android.content.res.Configuration
import android.content.Intent
import android.content.ClipboardManager
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import java.io.File
import java.util.concurrent.Executors

open class IOSZhuyinIME : InputMethodService() {

    private var keyboardView: ZhuyinKeyboardView? = null
    private var bopomofoTypeface: Typeface? = null
    private var vibrator: android.os.Vibrator? = null
    private lateinit var userDictionaryStore: UserDictionaryStore

    private val composingText = StringBuilder()
    // UTF-16 offsets within the unconverted reading; -1 follows its end.
    private var composingSelectionStart = -1
    private var correctingWordByWord = false
    private var composingSelectionEnd = -1
    private var allCandidates: List<String> = emptyList()
    private var candidateChoices: List<CandidateChoice> = emptyList()
    private var selectedCandidateIndex: Int = -1
    private var candidatePage: Int = 0
    private var candidatesExpanded: Boolean = false
    private var showingNextWordSuggestions: Boolean = false
    private var lastCommittedWord = ""
    private var nextWordCandidates: Set<String> = emptySet()
    private var modeBeforeEmoji = ZhuyinKeyboardView.Mode.ZHUYIN
    private var showFinalPage: Boolean = false

    private var personalizationAllowed = false
    private var clipboardCaptureAllowed = true
    private lateinit var clipboardHistory: ClipboardHistory
    private var inputContainer: ClipboardInputView? = null
    private var clipboardBackHandled = false
    private var editorKeyboardMode = EditorKeyboardMode.ZHUYIN
    private var editorReturnKeyLabel = "換行"
    private var performingEditorEdit = false
    private var editorCompositionPending = false
    private var editorSelectionStart = -1
    private var editorSelectionEnd = -1
    private var editorComposingStart = -1
    private var editorComposingEnd = -1
    private val expectedCompositionUpdates = ExpectedCompositionUpdateTracker()
    /** Reading -> how often each word was chosen for it; only readings with a record. */
    private val learnedCountCache = HashMap<String, Map<String, Int>>()
    private val sortedCandidateCache = object : LinkedHashMap<String, List<String>>(
        CANDIDATE_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<String>>?
        ): Boolean = size > CANDIDATE_CACHE_CAPACITY
    }
    private val userCandidateCache = object : LinkedHashMap<String, List<String>>(
        CANDIDATE_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<String>>?
        ): Boolean = size > CANDIDATE_CACHE_CAPACITY
    }

    private enum class CandidateCommitResult {
        SUCCESS,
        NO_CANDIDATE,
        EDITOR_REJECTED,
        PARTIAL
    }

    private fun wordSelected(reading: String, word: String) {
        if (!personalizationAllowed) { lastCommittedWord = ""; return }
        runCatching {
            if (CandidateLearningSettings.isEnabled(this)) {
                userDictionaryStore.recordSelection(reading, word)
                learnContinuation(word)
                CandidateLearningSettings.notifyRecordsChanged(this)
                sortedCandidateCache.clear()
                learnedCountCache.clear()
            }
        }.onFailure {
            Log.w(TAG, "Unable to record candidate learning", it)
        }
        lastCommittedWord = word.takeIf(NextWordSuggestions::eligible).orEmpty()
    }

    private fun learnContinuation(word: String) {
        val previous = lastCommittedWord
        if (!NextWordSuggestions.eligible(previous) || !NextWordSuggestions.eligible(word)) return
        if (currentInputConnection?.getTextBeforeCursor(previous.length + word.length, 0)?.toString() == previous + word) {
            userDictionaryStore.recordSelection(NextWordSuggestions.learningKey(previous), word)
        }
    }

    private fun getSortedCandidates(raw: String): List<String> {
        sortedCandidateCache[raw]?.let { return it }
        val dictionaryCandidates = candidatesForKey(raw)
        if (!personalizationAllowed) {
            sortedCandidateCache[raw] = dictionaryCandidates
            return dictionaryCandidates
        }

        val userCandidates = userCandidatesForKey(raw)
        val lookupReadings = lookupVariants(raw)
        val learnedCounts = runCatching {
            userDictionaryStore.getLearningCounts(lookupReadings)
        }.onFailure {
            Log.w(TAG, "Unable to load candidate learning", it)
        }.getOrDefault(emptyMap())
        if (learnedCounts.isNotEmpty()) learnedCountCache[raw] = learnedCounts
        val learnedCandidates = runCatching {
            userDictionaryStore.getLearnedCandidates(lookupReadings)
        }.onFailure {
            Log.w(TAG, "Unable to load learned candidates", it)
        }.getOrDefault(emptyList())
        if (
            dictionaryCandidates.isEmpty() &&
            userCandidates.isEmpty() &&
            learnedCandidates.isEmpty()
        ) {
            sortedCandidateCache[raw] = emptyList()
            return emptyList()
        }
        return CandidateRanking.order(
            manualCandidates = userCandidates,
            dictionaryCandidates = dictionaryCandidates,
            learnedCounts = learnedCounts,
            learnedCandidates = learnedCandidates
        ).also {
            sortedCandidateCache[raw] = it
        }
    }

    private fun userCandidatesForKey(raw: String): List<String> {
        if (!personalizationAllowed || !::userDictionaryStore.isInitialized) return emptyList()
        userCandidateCache[raw]?.let { return it }
        return userDictionaryStore.getCandidates(lookupVariants(raw)).also {
            userCandidateCache[raw] = it
        }
    }

    private fun candidatesForKey(raw: String): List<String> {
        val merged = mutableListOf<String>()
        for (key in lookupVariants(raw)) {
            val candidates = ZhuyinDictionary.getCandidates(key)
            candidates?.forEach { candidate ->
                if (candidate !in merged) merged.add(candidate)
            }
        }
        // A single syllable typed with a tone no character has (ㄖㄢˋ) still
        // offers its other tones, so one slip does not empty the whole sentence.
        if (merged.isEmpty() && splitSegments(raw).size == 1) {
            ZhuyinDictionary.getCandidates(stripTones(raw))?.let(merged::addAll)
        }
        promoteNeutralToneParticles(raw, merged)
        return merged
    }

    /**
     * Particles such as 嗎, 個, 的, 了 are often typed with whatever tone is
     * nearest (ㄇㄚˋ, ㄍㄜˊ). For a single toned syllable, move its two most common
     * neutral-tone characters up to the third and fourth slots so they are on screen.
     */
    private fun promoteNeutralToneParticles(raw: String, merged: MutableList<String>) {
        val segments = splitSegments(raw)
        if (segments.size != 1 || !raw.endsWith(segments[0].text)) return
        val mark = raw.lastOrNull()
        if (mark == null || mark !in TONE_CHARS || mark == '˙') return
        val base = raw.dropLast(1)
        val particles = (COMMON_PARTICLES[base].orEmpty() + ZhuyinDictionary.getCandidates("$base˙").orEmpty())
            .filter { it.codePointCount(0, it.length) == 1 }
            .distinct()
            .take(NEUTRAL_PARTICLES)
        if (particles.isEmpty() || merged.isEmpty()) return
        var slot = minOf(NEUTRAL_PARTICLE_SLOT, merged.size)
        for (particle in particles) {
            val existing = merged.indexOf(particle)
            if (existing in 0 until slot) continue
            if (existing >= 0) merged.removeAt(existing)
            merged.add(minOf(slot, merged.size), particle)
            slot++
        }
    }

    private fun prefixCandidatesForKey(raw: String): List<String> =
        ZhuyinDictionary.getPrefixCandidates(raw, PREFIX_CANDIDATE_LIMIT)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val backspaceRepeater = BackspaceRepeater(
        deleteOnce = { handleBackspace() },
        schedule = { task, delay ->
            mainHandler.postDelayed(task, delay)
        },
        cancel = { task ->
            mainHandler.removeCallbacks(task)
        },
        onRepeat = { KeyboardSound.play(this, AudioManager.FX_KEYPRESS_DELETE) },
        deleteWord = { handleBackspaceWord() }
    )

    override fun onCreate() {
        super.onCreate()
        clipboardHistory = ClipboardHistory(this) { clipboardCaptureAllowed }
        Thread({ ClipboardImage.clear(this) }, "clipboard-image-clear").start()
        NextWordTable.preload(this)
        @Suppress("DEPRECATION")
        vibrator = getSystemService(VIBRATOR_SERVICE) as? android.os.Vibrator
        userDictionaryStore = UserDictionaryStore(this)
        migrateLegacyLearning()
        ZhuyinDictionary.initialize(this)
        ZhuyinDictionary.preloadForTyping(this, PREFIX_CANDIDATE_LIMIT)
        Thread({ SentenceModel.load(applicationContext) }, "sentence-model-load").apply { isDaemon = true }.start()
        bopomofoTypeface = KeyboardFont.defaultTypeface(this)
    }

    // Experimental model reranking (off unless a model pack is imported and enabled).
    private val rerankExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "zhuyin-rerank").apply { isDaemon = true }
    }
    @Volatile private var reranker: CandidateReranker? = null
    private var rerankerLoading = false
    private var rerankerStamp = 0L
    @Volatile private var rerankGeneration = 0
    private var candidateAlternatives: List<String> = emptyList()
    private var candidateCosts: Map<String, Float> = emptyMap()
    // The built-in model; an imported one takes its place while it is loaded.
    @Volatile private var contextModel: ContextModel? = null
    private var contextModelWanted = false
    private var contextText = ""
    private var contextStart = -1

    private fun updateContextModel() {
        val wanted = ContextModel.enabled(this)
        if (wanted == contextModelWanted) return
        contextModelWanted = wanted
        if (!wanted) {
            contextModel = null
            return
        }
        val appContext = applicationContext
        rerankExecutor.execute {
            val loaded = runCatching { ContextModel.open(appContext) }
                .onFailure { Log.w(TAG, "Unable to load context model", it) }.getOrNull()
            mainHandler.post { if (contextModelWanted) contextModel = loaded }
        }
    }

    private fun updateReranker() {
        val wanted = BuildConfig.RERANK_ENGINE && RerankModelPack.enabled(this) && RerankModelPack.installed(this)
        if (!wanted) {
            val old = reranker
            reranker = null
            if (old != null) rerankExecutor.execute { old.close() }
            return
        }
        val stamp = RerankModelPack.stamp(this)
        if ((reranker != null && stamp == rerankerStamp) || rerankerLoading) return
        reranker?.let { old -> rerankExecutor.execute { old.close() } }
        reranker = null
        rerankerLoading = true
        val dir = RerankModelPack.dir(this)
        val appContext = applicationContext
        rerankExecutor.execute {
            val started = SystemClock.elapsedRealtime()
            val result = runCatching { CandidateReranker.open(dir) }
            val ms = SystemClock.elapsedRealtime() - started
            result.onFailure { Log.w(TAG, "Unable to load rerank model", it) }
            Log.i(TAG, "rerank load ms=$ms ok=${result.isSuccess}")
            RerankModelPack.setStatus(appContext, RerankModelPack.KEY_LOAD_STATUS, result.fold(
                onSuccess = { "鍵盤已載入模型（$ms 毫秒）" },
                onFailure = { "鍵盤載入模型失敗：${it.message ?: it.javaClass.simpleName}" }
            ))
            val loaded = result.getOrNull()
            mainHandler.post {
                rerankerLoading = false
                reranker = loaded
                rerankerStamp = stamp
            }
        }
    }

    /**
     * Text before the reading being composed. Empty when it cannot be read
     * reliably: the model still works without context, and must never see the
     * zhuyin being typed as if it were preceding text.
     */
    private fun rerankContext(): String {
        // Password and no-learning fields: choose without looking at other text.
        if (editorCompositionPending || !personalizationAllowed) return ""
        // Asking the app is slow, and this text stays the same while one reading is typed.
        if (editorComposingStart >= 0 && editorComposingStart == contextStart) return contextText
        val ic = currentInputConnection ?: return ""
        val typed = composingText.substring(0, composingSelection().first)
        val before = runCatching { ic.getTextBeforeCursor(RERANK_CONTEXT + typed.length, 0)?.toString() }
            .getOrNull() ?: return ""
        if (!before.endsWith(typed)) return ""
        return before.dropLast(typed.length).takeLast(RERANK_CONTEXT).also {
            contextText = it
            contextStart = editorComposingStart
        }
    }

    /**
     * Lets the model choose among whole sentences (or, for a single word, among
     * the candidates of the same reading). The dictionary order is shown at once;
     * the model's choice replaces it only if nothing changed while it ran and the
     * user has not moved the selection.
     */
    private fun scheduleRerank() {
        val imported = reranker
        val builtIn = if (imported == null) contextModel ?: return else null
        val costs = candidateCosts
        val choices = candidateChoices
        val first = choices.firstOrNull()?.takeUnless { it.isProvisional } ?: return
        val raw = composingText.toString()
        val syllables = splitSegments(raw.substring(first.start, first.end)).map { it.text }
        val sentences = candidateAlternatives.take(RERANK_CANDIDATES)
        val group = if (sentences.size >= 2) emptyList() else choices.indices.filter {
            val choice = choices[it]
            !choice.isProvisional && choice.start == first.start && choice.end == first.end &&
                (builtIn == null || choice.text in costs)
        }.take(RERANK_CANDIDATES)
        val texts = if (sentences.size >= 2) sentences else group.map { choices[it].text }
        if (texts.size < 2 || syllables.size < 2) return
        if (builtIn != null && (texts[0] != first.text || texts.any { it !in costs })) return
        val context = rerankContext()
        val generation = ++rerankGeneration
        val appContext = applicationContext
        rerankExecutor.execute {
            if (generation != rerankGeneration) return@execute // superseded while queued
            val started = SystemClock.elapsedRealtime()
            val order = runCatching {
                imported?.rank(context, syllables, texts)
                    ?: builtIn?.choose(context, texts, texts.map(costs::getValue))
                        ?.let { best -> listOf(best) + (texts.indices - best) }
            }
                .onFailure { Log.w(TAG, "Rerank failed", it) }
                .getOrNull()
            val ms = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "rerank ms=$ms n=${texts.size} syllables=${syllables.size}")
            if (imported == null) ContextModel.lastMillis = ms
            else RerankModelPack.setStatus(appContext, RerankModelPack.KEY_LAST_CHOICE, when {
                order == null -> "最近一次：模型無法判斷這組候選（$ms 毫秒）"
                order.first() == 0 -> "最近一次：從 ${texts.size} 個候選中維持「${texts[0]}」（$ms 毫秒）"
                else -> "最近一次：從 ${texts.size} 個候選中把「${texts[0]}」換成「${texts[order.first()]}」（$ms 毫秒）"
            })
            if (order == null || order.first() == 0) return@execute
            mainHandler.post {
                if (generation != rerankGeneration || candidateChoices !== choices ||
                    composingText.toString() != raw || selectedCandidateIndex != 0
                ) return@post
                val reordered = choices.toMutableList()
                if (group.isEmpty()) {
                    reordered[0] = first.copy(text = texts[order.first()])
                } else {
                    order.forEachIndexed { slot, source -> reordered[group[slot]] = choices[group[source]] }
                }
                candidateChoices = reordered
                allCandidates = reordered.map(CandidateChoice::text)
                syncKeyboardView()
            }
        }
    }

    override fun onDestroy() {
        rerankGeneration++
        reranker?.let { old -> rerankExecutor.execute { old.close() } }
        reranker = null
        rerankExecutor.shutdown()
        inputContainer?.closeClipboard()
        inputContainer = null
        if (::clipboardHistory.isInitialized) clipboardHistory.close()
        keyboardView?.cancelCursorGesture()
        stopBackspaceRepeat()
        if (::userDictionaryStore.isInitialized) userDictionaryStore.close()
        keyboardView = null
        super.onDestroy()
    }

    override fun onCreateCandidatesView(): View = LinearLayout(this)
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onComputeInsets(outInsets: Insets) {
        val view = keyboardView
        if (view != null && view.height > 0) {
            val top = view.keyboardContentTop.toInt().coerceAtLeast(0)
            outInsets.contentTopInsets = top
            outInsets.visibleTopInsets = top
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_CONTENT
            outInsets.touchableRegion.setEmpty()
        } else {
            super.onComputeInsets(outInsets)
        }
    }

    override fun onCreateInputView(): View {
        val view = ZhuyinKeyboardView(this)
        view.customTypeface = KeyboardFont.load(this)
        view.bopomofoTypeface = bopomofoTypeface ?: Typeface.create("sans-serif", Typeface.NORMAL)
        view.textTypeface = KeyboardFont.defaultTypeface(this)

        view.onKeyPress = { key -> onZhuyinKeyPressed(key) }
        view.onBackspace = { handleBackspaceDown() }
        view.onBackspaceRelease = { handleBackspaceUp() }
        view.onSpace = { handleSpace() }
        view.onWidthToggle = {
            if (editorKeyboardMode == EditorKeyboardMode.ZHUYIN && drainComposing(recordLearning = true)) {
                val target = when (view.getMode()) {
                    ZhuyinKeyboardView.Mode.ZHUYIN,
                    ZhuyinKeyboardView.Mode.EMOJI,
                    ZhuyinKeyboardView.Mode.NUMBER -> ZhuyinKeyboardView.Mode.HALF_WIDTH_NUMBER
                    ZhuyinKeyboardView.Mode.SYMBOL -> ZhuyinKeyboardView.Mode.HALF_WIDTH_SYMBOL
                    ZhuyinKeyboardView.Mode.HALF_WIDTH_SYMBOL -> ZhuyinKeyboardView.Mode.SYMBOL
                    else -> ZhuyinKeyboardView.Mode.NUMBER
                }
                view.setMode(target)
                showNextWordSuggestions()
                vibrateLight()
            }
        }
        view.onEmoji = {
            if (editorKeyboardMode == EditorKeyboardMode.ZHUYIN && drainComposing(recordLearning = true)) {
                if (view.getMode() == ZhuyinKeyboardView.Mode.EMOJI) view.setMode(modeBeforeEmoji)
                else { modeBeforeEmoji = view.getMode(); view.setMode(ZhuyinKeyboardView.Mode.EMOJI) }
                showNextWordSuggestions()
            }
        }
        view.onPaste = { openClipboard() }
        view.onSettings = {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        view.onCursorGestureStart = {
            (currentInputConnection != null).also { if (it) vibrateLight(force = true) }
        }
        view.onCursorMove = { steps ->
            lastCommittedWord = ""
            moveCursorWithinReading(steps)
        }
        view.onEditAction = { label -> handleEditAction(label) }
        view.onReturn = { handleReturn() }
        view.onCandidateConfirm = { handleCandidateConfirm() }
        view.onCandidatePress = { candidateIndex -> handleCandidatePress(candidateIndex) }
        view.onCandidateExpansionToggle = { toggleCandidateExpansion() }
        view.onSuggestionsDismiss = { dismissNextWordSuggestions() }
        view.onCandidatePageSwipe = { delta -> moveCandidatePage(delta) }
        view.onEnglishMode = { handleEnglishMode() }
        view.onNumberMode = { handleNumberMode() }
        view.onSymbolMode = { handleSymbolMode() }
        view.onSymbolChar = { ch -> handleSymbolChar(ch) }
        view.onToggleToZhuyin = { handleToggleToZhuyin() }
        view.onToneSelected = { tone -> onToneSelected(tone) }
        view.onKeyFeedback = { vibrateLight(force = true) }

        keyboardView = view
        view.setReturnKeyLabel(editorReturnKeyLabel)
        view.returnConfirmsComposition = !ReturnKeyOptions.confirmThenNewline(this)
        applyEditorKeyboardMode()
        syncKeyboardView()
        applySystemTheme()
        return ClipboardInputView(this, view, clipboardHistory, ::pasteHistoryText, ::pasteClipboard)
            .also { inputContainer = it }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemTheme()
    }

    private fun onZhuyinKeyPressed(key: String) {
        if (key == "⇧") {
            showFinalPage = !showFinalPage
            syncKeyboardView()
            vibrateLight()
            return
        }

        if (key.isEmpty()) return
        if (!synchronizePendingComposition()) return
        correctingWordByWord = false
        val (start, end) = composingSelection()
        composingText.replace(start, end, key)
        composingSelectionStart = start + key.length
        composingSelectionEnd = composingSelectionStart
        showFinalPage = true
        refreshCandidates(resetSelection = true)
        vibrateLight()
    }

    private fun onToneSelected(tone: String) {
        if (composingText.isEmpty()) return
        if (!synchronizePendingComposition()) return
        correctingWordByWord = false
        applyToneAtCaret(tone)
        showFinalPage = false
        refreshCandidates(resetSelection = true)
        vibrateLight()
    }

    private fun applyToneAtCaret(tone: String) {
        val segments = splitSegments(composingText.toString())
        val cursor = composingSelection().first
        val last = segments.firstOrNull { cursor > it.start && cursor <= it.end }
            ?: segments.firstOrNull() ?: return

        // The dictionary may read "ㄔㄕ" as one untoned run; a caret right after a
        // complete syllable such as ㄔ means the tone belongs to that syllable.
        val baseEnd = if (last.hasTone) last.end - 1 else last.end
        if (cursor in last.start + 1 until baseEnd &&
            ZhuyinDictionary.isLegalBaseSyllable(composingText.substring(last.start, cursor))
        ) {
            composingText.insert(cursor, tone)
            composingSelectionStart = cursor + tone.length
            composingSelectionEnd = composingSelectionStart
            return
        }

        if (last.hasTone && last.end > last.start) {
            composingText.deleteCharAt(last.end - 1)
        }
        composingText.insert(if (last.hasTone) last.end - 1 else last.end, tone)
        composingSelectionStart = last.end + if (last.hasTone) 0 else tone.length
        composingSelectionEnd = composingSelectionStart
    }

    private fun refreshCandidates(
        resetSelection: Boolean,
        clearEmptyEditorComposition: Boolean = false,
        syncEditorComposition: Boolean = true
    ): Boolean {
        if (resetSelection) candidatesExpanded = false
        val raw = composingText.toString()
        if (raw.isEmpty()) {
            contextStart = -1
            contextText = ""
            nextWordCandidates = emptySet()
            allCandidates = emptyList()
            candidateChoices = emptyList()
            selectedCandidateIndex = -1
            candidatePage = 0
            candidatesExpanded = false
            showingNextWordSuggestions = false
            val editorAccepted = !syncEditorComposition ||
                syncEditorComposing(clearEmptyComposition = clearEmptyEditorComposition)
            syncKeyboardView()
            return editorAccepted
        }

        showingNextWordSuggestions = false

        val match = ZhuyinComposition.resolveLeadingCandidates(
            raw = raw,
            segments = splitSegments(raw),
            preferredPrefixCandidatesForReading = ::userCandidatesForKey,
            prefixCandidatesForReading = ::prefixCandidatesForKey,
            wordByWord = correctingWordByWord,
            model = SentenceModel.get(),
            learnedCount = { reading, word -> learnedCountCache[reading]?.get(word) ?: 0 },
            previous = lastCommittedWord,
            dictionaryWords = { ZhuyinDictionary.getCandidates(it).orEmpty() },
            candidatesForReading = ::getSortedCandidates
        )
        candidateChoices = match?.choices.orEmpty()
        candidateAlternatives = match?.alternatives.orEmpty()
        candidateCosts = match?.costs.orEmpty()
        allCandidates = candidateChoices.map(CandidateChoice::text)
        if (resetSelection) scheduleRerank()

        selectedCandidateIndex = when {
            allCandidates.isEmpty() -> -1
            resetSelection || selectedCandidateIndex !in allCandidates.indices -> 0
            else -> selectedCandidateIndex
        }
        val pageSize = ImeBehavior.candidatePageSize(allCandidates)
        candidatePage = if (selectedCandidateIndex >= 0) selectedCandidateIndex / pageSize else 0
        val editorAccepted = !syncEditorComposition || syncEditorComposing()
        syncKeyboardView()
        return editorAccepted
    }

    private fun syncEditorComposing(clearEmptyComposition: Boolean = false): Boolean {
        val ic = currentInputConnection
        if (ic == null) {
            if (composingText.isNotEmpty()) {
                editorCompositionPending = true
            }
            return EditorSelectionBehavior.isSynchronizedWithoutConnection(
                composingLength = composingText.length,
                compositionPending = editorCompositionPending
            )
        }

        val desiredText = composingText.toString()
        val desiredSelection = composingSelection()
        val reattachExistingComposition = if (
            desiredText.isNotEmpty() && editorCompositionPending
        ) {
            compositionAtSelection(ic, desiredText) ?: run {
                Log.w(TAG, "Cannot safely locate pending editor composition")
                return false
            }
        } else {
            false
        }
        val expectedCursor = if (desiredText.isNotEmpty()) {
            if (reattachExistingComposition) {
                maxOf(editorSelectionStart, editorSelectionEnd) - desiredSelection.second + desiredText.length
            } else {
                EditorSelectionBehavior.composingCursorAfterSet(
                    selectionStart = editorSelectionStart,
                    selectionEnd = editorSelectionEnd,
                    composingStart = editorComposingStart,
                    composingEnd = editorComposingEnd,
                    composingLength = desiredText.length
                )
            }
        } else if (clearEmptyComposition && editorComposingStart >= 0) {
            editorComposingStart
        } else {
            null
        }
        val geometryUnchanged = !reattachExistingComposition &&
            desiredText.isNotEmpty() &&
            expectedCursor != null &&
            EditorSelectionBehavior.matchesCurrentComposition(
                selectionStart = editorSelectionStart,
                selectionEnd = editorSelectionEnd,
                candidatesStart = editorComposingStart,
                candidatesEnd = editorComposingEnd,
                composingLength = desiredText.length
            )
        val expectedToken = if (desiredText.isNotEmpty()) {
            when {
                reattachExistingComposition -> expectedCompositionUpdates.expect(
                    editorSelectionStart, desiredText.length,
                    requireNotNull(expectedCursor), editorSelectionEnd
                )
                geometryUnchanged -> expectedCompositionUpdates.advanceWithoutExpectation(
                    cursor = requireNotNull(expectedCursor),
                    length = desiredText.length
                )
                expectedCursor != null -> expectedCompositionUpdates.expect(
                    expectedCursor,
                    desiredText.length
                )
                else -> expectedCompositionUpdates.advance()
            }
        } else if (expectedCursor != null) {
            expectedCompositionUpdates.expect(expectedCursor, 0)
        } else {
            expectedCompositionUpdates.advance()
        }
        performingEditorEdit = true
        val accepted = try {
            if (desiredText.isEmpty()) {
                val cleared = !clearEmptyComposition || ic.setComposingText("", 1)
                val finished = ic.finishComposingText()
                cleared && finished
            } else if (reattachExistingComposition) {
                val start = maxOf(editorSelectionStart, editorSelectionEnd) - desiredSelection.second
                ic.setComposingRegion(start, start + desiredText.length)
            } else {
                ic.setComposingText(desiredText, 1)
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Editor composing-text synchronization failed", error)
            false
        } finally {
            performingEditorEdit = false
        }

        if (accepted) {
            if (desiredText.isEmpty()) {
                editorCompositionPending = false
                editorComposingStart = -1
                editorComposingEnd = -1
                expectedCursor?.let {
                    editorSelectionStart = it
                    editorSelectionEnd = it
                }
            } else if (geometryUnchanged) {
                editorCompositionPending = false
            } else if (
                expectedCursor != null &&
                expectedCompositionUpdates.isPending(expectedToken)
            ) {
                editorCompositionPending = false
                editorComposingStart = expectedCursor - desiredText.length
                editorComposingEnd = expectedCursor
                editorSelectionStart = expectedCursor
                editorSelectionEnd = expectedCursor
            } else if (desiredText.isNotEmpty() && expectedCursor == null) {
                editorCompositionPending = true
                editorComposingStart = -1
                editorComposingEnd = -1
            }
        } else {
            expectedCompositionUpdates.discard(expectedToken)
            editorCompositionPending = true
            Log.w(
                TAG,
                if (desiredText.isEmpty()) {
                    "Editor rejected composition cleanup"
                } else {
                    "Editor rejected composing-text synchronization"
                }
            )
        }
        if (accepted && desiredText.isNotEmpty() && expectedCursor != null &&
            desiredSelection != (desiredText.length to desiredText.length)
        ) {
            val restored = setCompositionSelection(desiredSelection.first, desiredSelection.second)
            if (!restored) {
                // The text write succeeded but this editor rejected cursor restoration.
                composingSelectionStart = editorSelectionStart - editorComposingStart
                composingSelectionEnd = editorSelectionEnd - editorComposingStart
            }
            return restored
        }
        return accepted
    }

    private fun compositionAtSelection(
        ic: android.view.inputmethod.InputConnection,
        composition: String
    ): Boolean? {
        if (
            composition.isEmpty() ||
            editorSelectionStart < 0 ||
            editorSelectionEnd < 0
        ) {
            return null
        }
        return try {
            val (start, end) = composingSelection()
            val before = ic.getTextBeforeCursor(start, 0) ?: return null
            val selected = if (start == end) "" else ic.getSelectedText(0) ?: return null
            val after = ic.getTextAfterCursor(composition.length - end, 0) ?: return null
            before.toString() + selected + after == composition
        } catch (error: RuntimeException) {
            Log.w(TAG, "Unable to inspect pending composition around selection", error)
            null
        }
    }

    private fun clearExpectedCompositionUpdates() = expectedCompositionUpdates.clear()

    private fun syncKeyboardView() {
        val view = keyboardView ?: return
        val pageSize = ImeBehavior.candidatePageSize(allCandidates)
        val start = candidatePage * pageSize
        view.updateCandidateState(
            newCandidates = allCandidates,
            pageStart = start,
            selectedIndex = selectedCandidateIndex,
            hasMore = allCandidates.size > pageSize,
            expanded = candidatesExpanded,
            composing = composingText.isNotEmpty(),
            dismissible = showingNextWordSuggestions && composingText.isEmpty()
        )
        view.setFinalPage(showFinalPage)
        view.keyPriors = if (keyPredictionEnabled && editorKeyboardMode == EditorKeyboardMode.ZHUYIN) {
            // At a syllable start every initial is plausible; only weigh keys
            // once part of the syllable is typed.
            currentSyllablePrefix().takeIf { it.isNotEmpty() }?.let { prefix ->
                runCatching { KeyPrediction.get(this).priors(prefix) }
                    .onFailure { Log.w(TAG, "Key prediction unavailable", it) }
                    .getOrNull()
            }.orEmpty()
        } else {
            emptyMap()
        }
        view.refresh()
    }

    private var keyPredictionEnabled = true

    /** The untoned symbols of the syllable being typed before the caret ("" at a syllable start). */
    private fun currentSyllablePrefix(): String {
        val before = composingText.substring(0, composingSelection().first)
        if (before.isEmpty() || before.last() in TONE_CHARS) return ""
        return splitSegments(before).lastOrNull()?.takeUnless { it.hasTone }?.text.orEmpty()
    }

    private fun toggleCandidateExpansion() {
        if (allCandidates.size <= ImeBehavior.candidatePageSize(allCandidates)) return
        candidatesExpanded = !candidatesExpanded
        syncKeyboardView()
        vibrateLight()
    }

    private fun handleCandidatePress(candidateIndex: Int) {
        if (showingNextWordSuggestions && composingText.isEmpty()) {
            allCandidates.getOrNull(candidateIndex)?.let(::commitNextWordSuggestion)
        } else {
            commitSelectedCandidate(candidateIndexOverride = candidateIndex)
        }
    }

    private fun moveCandidatePage(delta: Int) {
        if (allCandidates.isEmpty()) return
        val pageSize = ImeBehavior.candidatePageSize(allCandidates)
        val pageCount = (allCandidates.size + pageSize - 1) / pageSize
        val newPage = CandidatePanelBehavior.pageAfterSwipe(candidatePage, delta, pageCount)
        if (newPage == candidatePage) return
        candidatePage = newPage
        selectedCandidateIndex = candidatePage * pageSize
        syncKeyboardView()
        vibrateLight()
    }

    private fun cycleCandidate() {
        if (allCandidates.isEmpty()) return
        selectedCandidateIndex = (selectedCandidateIndex + 1).floorMod(allCandidates.size)
        candidatePage = selectedCandidateIndex / ImeBehavior.candidatePageSize(allCandidates)
        syncKeyboardView()
        vibrateLight()
    }

    private fun commitSelectedCandidate(
        candidateIndexOverride: Int? = null,
        provideFeedback: Boolean = true,
        recordLearning: Boolean = true
    ): CandidateCommitResult {
        if (editorCompositionPending && !syncEditorComposing()) {
            return CandidateCommitResult.EDITOR_REJECTED
        }
        val ic = currentInputConnection ?: return CandidateCommitResult.EDITOR_REJECTED
        if (candidateChoices.isEmpty()) return CandidateCommitResult.NO_CANDIDATE

        val choice = candidateChoices.getOrNull(
            candidateIndexOverride ?: selectedCandidateIndex
        )
            ?: return CandidateCommitResult.NO_CANDIDATE
        val start = choice.start.coerceIn(0, composingText.length)
        val end = choice.end.coerceIn(start, composingText.length)
        val raw = composingText.toString()
        val edit = CompositionEditing.candidateSelection(
            raw = raw,
            start = start,
            end = end,
            candidate = choice.text
        )
        val tracksCurrentComposition = editorComposingStart >= 0 &&
            editorComposingEnd - editorComposingStart == raw.length
        val candidateCursor = if (tracksCurrentComposition) {
            editorComposingStart + edit.committedText.length
        } else {
            null
        }
        val suffixCursor = candidateCursor?.plus(edit.remainingText.length)
        val suffixExpectation = if (edit.remainingText.isNotEmpty()) {
            suffixCursor?.let { cursor ->
                expectedCompositionUpdates.expect(cursor, edit.remainingText.length)
            } ?: expectedCompositionUpdates.advance()
        } else {
            null
        }

        performingEditorEdit = true
        val transaction = try {
            CandidateEditorTransaction.execute(
                hasSuffix = edit.remainingText.isNotEmpty(),
                beginBatchEdit = ic::beginBatchEdit,
                commitCandidate = { ic.commitText(edit.committedText, 1) },
                setComposingSuffix = { ic.setComposingText(edit.remainingText, 1) },
                commitPlainSuffix = { ic.commitText(edit.remainingText, 1) },
                endBatchEdit = ic::endBatchEdit
            )
        } finally {
            performingEditorEdit = false
        }

        transaction.operationFailure?.let { error ->
            Log.w(TAG, "Editor candidate transaction failed", error)
        }
        if (!transaction.batchStarted) {
            Log.w(TAG, "Editor rejected candidate batch edit")
        }
        if (transaction.batchCompletionAccepted == false) {
            Log.w(TAG, "Editor rejected candidate batch completion")
        }
        transaction.batchCompletionFailure?.let { error ->
            Log.w(TAG, "Editor candidate batch completion failed", error)
        }
        if (!transaction.candidateCommitted) {
            suffixExpectation?.let(expectedCompositionUpdates::cancel)
            Log.w(TAG, "Editor rejected candidate commit")
            return CandidateCommitResult.EDITOR_REJECTED
        }
        if (personalizationAllowed) {
            TypingLog.committed(this, raw, candidateChoices.first().text, edit.committedText, edit.remainingText)
        } else TypingLog.forget()
        val suffixState = CompositionEditing.suffixState(
            hasSuffix = edit.remainingText.isNotEmpty(),
            composingAccepted = transaction.suffixComposed,
            plainFallbackAccepted = transaction.plainSuffixCommitted
        )
        return when (suffixState) {
            CompositionEditing.SuffixState.NONE,
            CompositionEditing.SuffixState.COMPOSING -> {
                composingText.clear()
                composingText.append(edit.remainingText)
                composingSelectionStart = -1
                composingSelectionEnd = -1
                if (edit.remainingText.isEmpty()) {
                    editorCompositionPending = false
                    clearExpectedCompositionUpdates()
                    editorComposingStart = -1
                    editorComposingEnd = -1
                    candidateCursor?.let { cursor ->
                        editorSelectionStart = cursor
                        editorSelectionEnd = cursor
                    }
                } else if (
                    candidateCursor != null &&
                    suffixCursor != null &&
                    suffixExpectation != null &&
                    expectedCompositionUpdates.isPending(suffixExpectation)
                ) {
                    editorCompositionPending = false
                    editorComposingStart = candidateCursor
                    editorComposingEnd = suffixCursor
                    editorSelectionStart = suffixCursor
                    editorSelectionEnd = suffixCursor
                } else if (suffixCursor == null) {
                    editorCompositionPending = true
                    editorComposingStart = -1
                    editorComposingEnd = -1
                } else {
                    // A synchronous callback already supplied the current bounds.
                }
                if (recordLearning) {
                    if (!choice.isProvisional) wordSelected(edit.reading, edit.committedText)
                    // Not learned, since the last syllable has no tone yet, but still what comes next follows.
                    else lastCommittedWord = edit.committedText.takeIf {
                        personalizationAllowed && NextWordSuggestions.eligible(it)
                    }.orEmpty()
                }
                // Picking part of the reading means the sentence was wrong:
                // offer the rest word by word instead of as another sentence.
                correctingWordByWord = edit.remainingText.isNotEmpty()
                recomputePageFromComposing()
                refreshCandidates(
                    resetSelection = true,
                    syncEditorComposition = false
                )
                if (composingText.isEmpty()) showNextWordSuggestions()
                if (provideFeedback) vibrateLight()
                CandidateCommitResult.SUCCESS
            }
            CompositionEditing.SuffixState.PLAIN -> {
                Log.w(TAG, "Remaining composition was preserved as plain text")
                candidateCursor?.plus(edit.remainingText.length)?.let { cursor ->
                    editorSelectionStart = cursor
                    editorSelectionEnd = cursor
                }
                if (recordLearning) {
                    if (!choice.isProvisional) wordSelected(edit.reading, edit.committedText)
                    // Not learned, since the last syllable has no tone yet, but still what comes next follows.
                    else lastCommittedWord = edit.committedText.takeIf {
                        personalizationAllowed && NextWordSuggestions.eligible(it)
                    }.orEmpty()
                }
                resetToInitial()
                if (provideFeedback) vibrateLight()
                CandidateCommitResult.SUCCESS
            }
            CompositionEditing.SuffixState.PENDING -> {
                suffixExpectation?.let(expectedCompositionUpdates::discard)
                Log.w(TAG, "Editor rejected both composing and plain-text suffix preservation")
                composingText.clear()
                composingText.append(edit.remainingText)
                composingSelectionStart = -1
                composingSelectionEnd = -1
                editorCompositionPending = true
                candidateCursor?.let { cursor ->
                    editorSelectionStart = cursor
                    editorSelectionEnd = cursor
                }
                editorComposingStart = -1
                editorComposingEnd = -1
                correctingWordByWord = edit.remainingText.isNotEmpty()
                recomputePageFromComposing()
                refreshCandidates(
                    resetSelection = true,
                    syncEditorComposition = false
                )
                CandidateCommitResult.PARTIAL
            }
        }
    }

    private fun splitSegments(text: String): List<ZhuyinSegment> {
        return ZhuyinComposition.splitSegments(text, ::isKnownUntonedSyllable)
    }

    private fun isKnownUntonedSyllable(value: String): Boolean =
        value in STANDALONE_FINALS || ZhuyinComposition.isSyllable(value, ZhuyinDictionary.getCandidates(value))

    private fun recomputePageFromComposing() {
        val prefix = composingText.substring(0, composingSelection().first)
        val last = splitSegments(prefix).lastOrNull()
        showFinalPage = prefix.isNotEmpty() && last?.hasTone != true
    }

    private fun handleBackspaceDown() {
        backspaceRepeater.press()
    }

    private fun handleBackspaceUp() {
        stopBackspaceRepeat()
    }

    private fun stopBackspaceRepeat() {
        backspaceRepeater.release()
    }

    /** Puts the tools back without touching the text. */
    private fun dismissNextWordSuggestions() {
        lastCommittedWord = ""
        showNextWordSuggestions()
        vibrateLight()
    }

    /**
     * After Backspace took the last character of the suggested-for word: suggest for what is
     * left of it, the removed character first so a slip is one tap to undo.
     */
    private fun suggestAfterBackspace() {
        val removed = lastCommittedWord.takeLast(1)
        lastCommittedWord = lastCommittedWord.dropLast(1)
        showNextWordSuggestions(restore = removed)
    }

    /** A long-held Backspace deletes whole words; composition and selections keep the normal path. */
    private fun handleBackspaceWord() {
        val ic = currentInputConnection
        if (ic == null || composingText.isNotEmpty() || editorSelectionStart != editorSelectionEnd) {
            handleBackspace()
            return
        }
        if (!synchronizePendingComposition() || composingText.isNotEmpty()) {
            handleBackspace()
            return
        }
        var units = 0
        val deleted = safeEditorOperation("backspace word") {
            if (!ic.getSelectedText(0).isNullOrEmpty()) return@safeEditorOperation false
            val before = ic.getTextBeforeCursor(MAX_BACKSPACE_CONTEXT, 0)
            units = WordBackspace.codeUnitsToDelete(before)
            TypingLog.textRemoved(before?.takeLast(units)?.toString().orEmpty())
            units > 0 && ic.deleteSurroundingText(units, 0)
        }
        if (!deleted) {
            handleBackspace()
            return
        }
        if (showingNextWordSuggestions) {
            lastCommittedWord = ""
            showNextWordSuggestions()
        } else syncKeyboardView()
        vibrateLight()
    }

    private fun handleBackspace() {
        if (!synchronizePendingComposition()) return
        if (composingText.isNotEmpty()) {
            val (start, end) = composingSelection()
            if (start == 0 && end == 0) return
            val deleteStart = if (start == end) start - 1 else start
            if (personalizationAllowed) TypingLog.readingEdited(composingText.toString())
            composingText.delete(deleteStart, end)
            composingSelectionStart = deleteStart
            composingSelectionEnd = deleteStart
            recomputePageFromComposing()
            refreshCandidates(
                resetSelection = true,
                clearEmptyEditorComposition = composingText.isEmpty()
            )
        } else {
            val ic = currentInputConnection
            val suggestAgain = showingNextWordSuggestions && isAtLastCommittedWord()
            var removedMark = ""
            var textLeft = ""
            if (ic != null) {
                val collapsedSelection = EditorSelectionBehavior.collapsedAfterDeletingSelection(
                    editorSelectionStart,
                    editorSelectionEnd
                )
                val deleted = safeEditorOperation("backspace") {
                    val selectedText = ic.getSelectedText(0)
                    if (collapsedSelection != null || !selectedText.isNullOrEmpty()) {
                        ic.commitText("", 1)
                    } else {
                        val beforeCursor = ic.getTextBeforeCursor(MAX_BACKSPACE_CONTEXT, 0)
                        val codeUnits = UnicodeBackspace.codeUnitsToDelete(beforeCursor)
                        val removed = beforeCursor?.takeLast(codeUnits)?.toString().orEmpty()
                        TypingLog.textRemoved(removed)
                        if (NextWordSuggestions.isMark(removed)) {
                            removedMark = removed
                            textLeft = beforeCursor?.dropLast(codeUnits)?.toString().orEmpty()
                        }
                        when {
                            codeUnits > 0 -> ic.deleteSurroundingText(codeUnits, 0)
                            else -> ic.deleteSurroundingTextInCodePoints(1, 0)
                        }
                    }
                }
                if (deleted && collapsedSelection != null) {
                    editorSelectionStart = collapsedSelection
                    editorSelectionEnd = collapsedSelection
                }
                if (!deleted) {
                    safeEditorOperation("backspace key event fallback") {
                        val downAccepted = ic.sendKeyEvent(
                            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)
                        )
                        val upAccepted = ic.sendKeyEvent(
                            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)
                        )
                        downAccepted && upAccepted
                    }
                }
            }
            when {
                removedMark.isNotEmpty() -> {
                    lastCommittedWord = NextWordSuggestions.tail(textLeft)
                    showNextWordSuggestions(removedMark = removedMark)
                }
                suggestAgain -> suggestAfterBackspace()
                showingNextWordSuggestions -> {
                    lastCommittedWord = ""
                    showNextWordSuggestions()
                }
                else -> syncKeyboardView()
            }
        }
        vibrateLight()
    }

    private fun handleSpace() {
        if (composingText.isNotEmpty()) {
            if (!synchronizePendingComposition()) return
            if (showFinalPage) {
                applyToneAtCaret(FIRST_TONE)
                showFinalPage = false
                refreshCandidates(resetSelection = true)
                vibrateLight()
            } else {
                cycleCandidate()
            }
        } else {
            lastCommittedWord = ""
            if (safeEditorOperation("space commit") {
                    currentInputConnection?.commitText(" ", 1) == true
                }
            ) {
                vibrateLight()
            }
        }
    }

    private fun handleCandidateConfirm() {
        if (composingText.isEmpty()) return
        if (allCandidates.isNotEmpty()) {
            when (commitSelectedCandidate()) {
                CandidateCommitResult.SUCCESS,
                CandidateCommitResult.EDITOR_REJECTED,
                CandidateCommitResult.PARTIAL -> return
                CandidateCommitResult.NO_CANDIDATE -> Unit
            }
        }
        commitRawComposition(provideFeedback = true)
    }

    private fun handleReturn() {
        // With Zhuyin still composing (e.g. after a tone sends the keyboard back
        // to the initials page), Return confirms like 選定 and does not break the
        // line unless the user turned on "confirm, then break the line".
        if (composingText.isNotEmpty() && !ReturnKeyOptions.confirmThenNewline(this)) {
            handleCandidateConfirm()
            return
        }
        if (!drainComposing(recordLearning = true)) return
        lastCommittedWord = ""
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val actionPlan = ImeBehavior.editorActionPlan(
            hasCustomActionLabel = info?.actionLabel != null,
            imeOptions = info?.imeOptions ?: EditorInfo.IME_ACTION_NONE
        )
        val handled = safeEditorOperation("editor action") {
            when (actionPlan) {
                EditorActionPlan.CUSTOM_ACTION -> ic.performEditorAction(info?.actionId ?: 0)
                EditorActionPlan.DEFAULT_ACTION -> sendDefaultEditorAction(true)
                EditorActionPlan.INSERT_NEWLINE -> ic.commitText(
                    requireNotNull(actionPlan.committedText),
                    1
                )
            }
        }
        val accepted = handled || (
            actionPlan.allowsKeyEventFallback &&
                safeEditorOperation("return key event fallback") {
                    val downAccepted = ic.sendKeyEvent(
                        KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
                    )
                    val upAccepted = ic.sendKeyEvent(
                        KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
                    )
                    downAccepted && upAccepted
                }
            )
        if (accepted) vibrateLight()
    }

    private fun handleEnglishMode() {
        if (!drainComposing(recordLearning = true)) {
            android.widget.Toast.makeText(
                this, "輸入框暫時無法接收組字，已保留內容，請再試一次。",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        keyboardView?.setMode(ZhuyinKeyboardView.Mode.ENGLISH)
        refreshNextWordSuggestionsForCurrentMode()
        vibrateLight()
    }

    private fun handleNumberMode() {
        if (!drainComposing(recordLearning = true)) return
        val view = keyboardView ?: return
        view.setMode(
            when (view.getMode()) {
                ZhuyinKeyboardView.Mode.ENGLISH,
                ZhuyinKeyboardView.Mode.HALF_WIDTH_NUMBER,
                ZhuyinKeyboardView.Mode.HALF_WIDTH_SYMBOL ->
                    ZhuyinKeyboardView.Mode.HALF_WIDTH_NUMBER
                else -> ZhuyinKeyboardView.Mode.NUMBER
            }
        )
        refreshNextWordSuggestionsForCurrentMode()
        vibrateLight()
    }

    private fun handleSymbolMode() {
        if (!drainComposing(recordLearning = true)) return
        val view = keyboardView ?: return
        view.setMode(
            if (view.getMode() == ZhuyinKeyboardView.Mode.HALF_WIDTH_NUMBER) {
                ZhuyinKeyboardView.Mode.HALF_WIDTH_SYMBOL
            } else {
                ZhuyinKeyboardView.Mode.SYMBOL
            }
        )
        refreshNextWordSuggestionsForCurrentMode()
        vibrateLight()
    }

    private fun handleSymbolChar(ch: String) {
        if (!drainComposing(recordLearning = true)) return
        lastCommittedWord = ""
        val committed = safeEditorOperation("symbol commit") {
            currentInputConnection?.commitText(ch, 1) == true
        }
        if (!committed) return
        val view = keyboardView
        if (view != null && editorKeyboardMode == EditorKeyboardMode.ZHUYIN &&
            view.getMode() in setOf(ZhuyinKeyboardView.Mode.NUMBER, ZhuyinKeyboardView.Mode.SYMBOL) &&
            IosAuxiliaryLayout.returnsToZhuyin(ch)
        ) {
            view.setMode(ZhuyinKeyboardView.Mode.ZHUYIN)
            syncKeyboardView()
        }
        showNextWordSuggestions()
        vibrateLight()
    }

    private fun commitNextWordSuggestion(word: String) {
        val isNextWord = word in nextWordCandidates
        // The editor may move its cursor without immediately delivering selection callbacks.
        if (!isNextWord || !isAtLastCommittedWord()) {
            lastCommittedWord = ""
            showNextWordSuggestions()
            return
        }
        val committed = safeEditorOperation("next word suggestion commit") {
            currentInputConnection?.commitText(word, 1) == true
        }
        if (!committed) return
        if (NextWordSuggestions.isMark(word)) {
            lastCommittedWord = ""
        } else if (personalizationAllowed) {
            if (CandidateLearningSettings.isEnabled(this)) {
                runCatching { learnContinuation(word); CandidateLearningSettings.notifyRecordsChanged(this) }
            }
            lastCommittedWord = word
        } else lastCommittedWord = ""
        showNextWordSuggestions()
        vibrateLight()
    }

    private fun showNextWordSuggestions(restore: String = "", removedMark: String = "") {
        if (composingText.isNotEmpty()) return
        val mode = keyboardView?.getMode() ?: return
        val previous = lastCommittedWord
        nextWordCandidates = if (personalizationAllowed && mode == ZhuyinKeyboardView.Mode.ZHUYIN &&
            isAtLastCommittedWord()
        ) {
            if (removedMark.isNotEmpty()) NextWordSuggestions.marksInsteadOf(removedMark, previous).toSet() else {
            val learned = runCatching {
                userDictionaryStore.getLearnedCandidates(listOf(NextWordSuggestions.learningKey(previous)))
            }.getOrDefault(emptyList())
            NextWordSuggestions.withRestored(
                restore,
                NextWordSuggestions.suggest(previous, learned, NextWordTable.continuations(this, previous))
                    .ifEmpty { NextWordSuggestions.punctuationAfter(previous) }
            ).toSet()
            }
        } else emptySet()
        allCandidates = nextWordCandidates.toList()
        candidateChoices = emptyList()
        showingNextWordSuggestions = nextWordCandidates.isNotEmpty()
        selectedCandidateIndex = -1
        candidatePage = 0
        candidatesExpanded = false
        syncKeyboardView()
    }

    private fun isAtLastCommittedWord(): Boolean = lastCommittedWord.isNotEmpty() && runCatching {
        currentInputConnection?.getSelectedText(0).isNullOrEmpty() &&
            currentInputConnection?.getTextBeforeCursor(lastCommittedWord.length, 0)?.toString() == lastCommittedWord
    }.getOrDefault(false)

    private fun composingSelection(): Pair<Int, Int> {
        val start = if (composingSelectionStart < 0) composingText.length
            else composingSelectionStart.coerceIn(0, composingText.length)
        val end = if (composingSelectionEnd < 0) composingText.length
            else composingSelectionEnd.coerceIn(0, composingText.length)
        return minOf(start, end) to maxOf(start, end)
    }

    private fun setCompositionSelection(start: Int, end: Int): Boolean {
        val connection = currentInputConnection ?: return false
        if (editorComposingStart < 0 ||
            editorComposingEnd - editorComposingStart != composingText.length
        ) return false
        val absoluteStart = editorComposingStart + start
        val absoluteEnd = editorComposingStart + end
        val token = expectedCompositionUpdates.expect(
            absoluteStart, composingText.length, editorComposingEnd, absoluteEnd
        )
        val accepted = safeEditorOperation("composition cursor movement") {
            connection.setSelection(absoluteStart, absoluteEnd)
        }
        if (!accepted) {
            expectedCompositionUpdates.cancel(token)
            return false
        }
        composingSelectionStart = start
        composingSelectionEnd = end
        editorSelectionStart = absoluteStart
        editorSelectionEnd = absoluteEnd
        recomputePageFromComposing()
        syncKeyboardView()
        return true
    }

    private fun moveEditingCursor(steps: Int): Boolean {
        if (!synchronizePendingComposition()) return false
        val connection = currentInputConnection ?: return false
        if (composingText.isEmpty()) {
            return safeEditorOperation("cursor movement") { CursorNavigation.move(connection, steps) }
        }
        if (steps == 0) return true
        val (start, end) = composingSelection()
        val anchor = if (steps > 0) end else start
        val remaining = steps.coerceIn(-64, 64) -
            if (start == end) 0 else if (steps > 0) 1 else -1
        val target = anchor + remaining
        if (target !in 0..composingText.length) {
            // Leaving the reading keeps its literal text; navigation never picks a candidate.
            if (!finishRawCompositionForEditing()) return false
            return safeEditorOperation("cursor movement") { CursorNavigation.move(connection, steps) }
        }
        return setCompositionSelection(target, target)
    }

    /**
     * Space-bar dragging stays inside the reading: overshooting its first or
     * last position stops there instead of committing the zhuyin as text.
     * The ◀ ▶ edit keys still leave the reading.
     */
    private fun moveCursorWithinReading(steps: Int): Boolean {
        if (composingText.isEmpty()) return moveEditingCursor(steps)
        if (!synchronizePendingComposition()) return false
        if (steps == 0) return true
        val (start, end) = composingSelection()
        val anchor = if (steps > 0) end else start
        val target = (anchor + steps.coerceIn(-64, 64)).coerceIn(0, composingText.length)
        if (start == end && target == start) return true
        return setCompositionSelection(target, target)
    }

    private fun finishRawCompositionForEditing(): Boolean {
        if (!synchronizePendingComposition()) return false
        if (composingText.isEmpty()) return true
        if (!safeEditorOperation("finish reading for editing") {
                currentInputConnection?.finishComposingText() == true
            }
        ) return false
        resetToInitial()
        return true
    }

    private fun handleEditAction(label: String) {
        if (editorKeyboardMode != EditorKeyboardMode.ZHUYIN) return
        lastCommittedWord = ""
        if (label == "◀" || label == "▶") {
            if (moveEditingCursor(if (label == "◀") -1 else 1)) vibrateLight()
            return
        }
        if (!finishRawCompositionForEditing()) return
        val connection = currentInputConnection ?: return
        val handled = safeEditorOperation("edit tool $label") {
            when (label) {
                "全選" -> connection.performContextMenuAction(android.R.id.selectAll)
                "複製" -> connection.performContextMenuAction(android.R.id.copy)
                "剪下" -> connection.performContextMenuAction(android.R.id.cut)
                "貼上" -> connection.performContextMenuAction(android.R.id.pasteAsPlainText)
                else -> false
            }
        }
        if (handled) vibrateLight()
        showNextWordSuggestions()
    }

    private fun refreshNextWordSuggestionsForCurrentMode() {
        if (composingText.isEmpty()) showNextWordSuggestions()
    }

    private fun openClipboard() {
        if (editorKeyboardMode != EditorKeyboardMode.ZHUYIN || !personalizationAllowed) return
        if (!finishRawCompositionForEditing()) return
        lastCommittedWord = ""
        showNextWordSuggestions()
        inputContainer?.openClipboard()
    }

    private fun pasteClipboard() {
        if (editorKeyboardMode != EditorKeyboardMode.ZHUYIN) return
        val clip = runCatching {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        }.getOrNull()?.takeIf { it.itemCount > 0 }
        val uri = clip?.getItemAt(0)?.uri
        if (uri != null && ClipboardImage.isImage(clip.description)) {
            pasteImage(uri, clip.description)
            return
        }
        val text = clip?.getItemAt(0)?.text?.toString()
        if (text.isNullOrEmpty()) {
            inputContainer?.showHint("沒有可貼上的內容")
            return
        }
        pasteHistoryText(text)
    }

    private fun pasteImage(uri: android.net.Uri, description: android.content.ClipDescription) {
        if (!personalizationAllowed || !drainComposing(recordLearning = false)) return
        lastCommittedWord = ""
        val info = currentInputEditorInfo
        val type = ClipboardImage.acceptedType(this, uri, description, info)
        if (type == null) {
            pasteImageThroughApp(uri)
            return
        }
        Thread({
            val file = ClipboardImage.copy(this, uri, type)
            mainHandler.post {
                val connection = currentInputConnection
                // The user may have moved to another text box while the picture was copied.
                if (connection == null || currentInputEditorInfo !== info) return@post
                if (file == null || !safeEditorOperation("paste image") {
                        ClipboardImage.commit(this, connection, info, file, type)
                    }
                ) pasteImageThroughApp(uri)
            }
        }, "clipboard-image").start()
    }

    private fun pasteImageThroughApp(uri: android.net.Uri) {
        val pasted = safeEditorOperation("paste image through app") {
            currentInputConnection?.let { ClipboardImage.pasteThroughApp(it, uri) } == true
        }
        if (!pasted) inputContainer?.showHint("這裡不能貼圖片")
    }

    private fun pasteHistoryText(text: String) {
        if (editorKeyboardMode != EditorKeyboardMode.ZHUYIN || !personalizationAllowed) return
        if (!drainComposing(recordLearning = false)) return
        lastCommittedWord = ""
        safeEditorOperation("paste text") { currentInputConnection?.commitText(text, 1) == true }
        showNextWordSuggestions()
    }

    private fun handleToggleToZhuyin() {
        keyboardView?.setMode(ZhuyinKeyboardView.Mode.ZHUYIN)
        if (showingNextWordSuggestions) {
            showNextWordSuggestions()
        } else {
            syncKeyboardView()
        }
        vibrateLight()
    }

    private fun applyEditorKeyboardMode() {
        val view = keyboardView ?: return
        val allowsZhuyin = editorKeyboardMode == EditorKeyboardMode.ZHUYIN
        view.setZhuyinModeAllowed(allowsZhuyin)
        view.setMode(
            when (editorKeyboardMode) {
                EditorKeyboardMode.ZHUYIN -> ZhuyinKeyboardView.Mode.ZHUYIN
                EditorKeyboardMode.ENGLISH -> ZhuyinKeyboardView.Mode.ENGLISH
                EditorKeyboardMode.NUMBER -> ZhuyinKeyboardView.Mode.HALF_WIDTH_NUMBER
            }
        )
    }

    private fun commitRawComposition(provideFeedback: Boolean): Boolean {
        if (
            editorCompositionPending &&
            !syncEditorComposing(clearEmptyComposition = composingText.isEmpty())
        ) {
            return false
        }
        if (composingText.isEmpty()) return true
        val ic = currentInputConnection ?: return false
        val raw = composingText.toString()
        performingEditorEdit = true
        val committed = try {
            ic.commitText(raw, 1)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Editor raw composition commit failed", error)
            false
        } finally {
            performingEditorEdit = false
        }
        if (!committed) {
            Log.w(TAG, "Editor rejected raw composition commit")
            return false
        }
        resetToInitial()
        showNextWordSuggestions()
        if (provideFeedback) vibrateLight()
        return true
    }

    private fun drainComposing(recordLearning: Boolean): Boolean {
        if (
            editorCompositionPending &&
            !syncEditorComposing(clearEmptyComposition = composingText.isEmpty())
        ) {
            return false
        }
        while (composingText.isNotEmpty()) {
            if (editorCompositionPending && !syncEditorComposing()) return false
            val previousLength = composingText.length
            val selectedChoice = candidateChoices.getOrNull(selectedCandidateIndex)
            if (selectedChoice != null && !selectedChoice.isProvisional) {
                when (
                    commitSelectedCandidate(
                        provideFeedback = false,
                        recordLearning = recordLearning
                    )
                ) {
                    CandidateCommitResult.SUCCESS -> {
                        if (composingText.length >= previousLength) return false
                        continue
                    }
                    CandidateCommitResult.NO_CANDIDATE -> Unit
                    CandidateCommitResult.EDITOR_REJECTED,
                    CandidateCommitResult.PARTIAL -> return false
                }
            }

            if (!commitRawComposition(provideFeedback = false)) return false
        }
        return true
    }

    private fun finishComposingForLifecycle(): Boolean =
        drainComposing(recordLearning = false)

    private fun synchronizePendingComposition(): Boolean =
        !editorCompositionPending ||
            syncEditorComposing(clearEmptyComposition = composingText.isEmpty())

    private inline fun safeEditorOperation(
        operation: String,
        block: () -> Boolean
    ): Boolean = try {
        block()
    } catch (error: RuntimeException) {
        Log.w(TAG, "Editor rejected $operation", error)
        false
    }

    private fun resetToInitial() {
        correctingWordByWord = false
        composingText.clear()
        composingSelectionStart = -1
        composingSelectionEnd = -1
        nextWordCandidates = emptySet()
        editorCompositionPending = false
        clearExpectedCompositionUpdates()
        editorComposingStart = -1
        editorComposingEnd = -1
        allCandidates = emptyList()
        candidateChoices = emptyList()
        selectedCandidateIndex = -1
        candidatePage = 0
        candidatesExpanded = false
        showingNextWordSuggestions = false
        showFinalPage = false
        syncKeyboardView()
    }

    private fun vibrateLight(force: Boolean = false) {
        if (!force && keyboardView?.consumeCommittingHaptic() == true) return
        KeyHaptics.play(this, vibrator)
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        if (!restarting) TypingLog.forget()
        inputContainer?.closeClipboard()
        lastCommittedWord = ""
        nextWordCandidates = emptySet()
        keyboardView?.cancelCursorGesture()
        stopBackspaceRepeat()
        super.onStartInput(attribute, restarting)
        sortedCandidateCache.clear()
        learnedCountCache.clear()
        userCandidateCache.clear()
        if (!restarting && composingText.isNotEmpty()) {
            resetToInitial()
        }
        editorSelectionStart = attribute?.initialSelStart ?: -1
        editorSelectionEnd = attribute?.initialSelEnd ?: -1
        editorComposingStart = -1
        editorComposingEnd = -1
        personalizationAllowed = ImeBehavior.allowsPersonalizedLearning(
            inputType = attribute?.inputType,
            imeOptions = attribute?.imeOptions
        )
        clipboardCaptureAllowed = ImeBehavior.allowsClipboardCapture(attribute?.inputType, attribute?.imeOptions)
        editorKeyboardMode = ImeBehavior.keyboardMode(
            inputType = attribute?.inputType,
            imeOptions = attribute?.imeOptions
        )
        editorReturnKeyLabel = ImeBehavior.returnKeyLabel(
            actionLabel = attribute?.actionLabel,
            imeOptions = attribute?.imeOptions ?: EditorInfo.IME_ACTION_NONE
        )
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        if (::clipboardHistory.isInitialized) clipboardHistory.captureCurrent()
        stopBackspaceRepeat()
        super.onStartInputView(info, restarting)
        keyboardView?.customTypeface = KeyboardFont.load(this)
        applySystemTheme()
        keyboardView?.setReturnKeyLabel(editorReturnKeyLabel)
        keyboardView?.returnConfirmsComposition = !ReturnKeyOptions.confirmThenNewline(this)
        updateReranker()
        updateContextModel()
        keyPredictionEnabled = KeyPredictionOptions.enabled(this)
        keyboardView?.keyPreviewEnabled = KeyPreviewOptions.enabled(this)
        keyboardView?.touchLearning = if (TouchLearningStore.enabled(this)) TouchLearningStore.load(this) else null
        keyboardView?.recordTouches = personalizationAllowed
        if (composingText.isEmpty() && !editorCompositionPending) {
            resetToInitial()
        } else if (composingText.isEmpty()) {
            if (
                refreshCandidates(
                    resetSelection = false,
                    clearEmptyEditorComposition = true
                )
            ) {
                resetToInitial()
            }
        } else {
            recomputePageFromComposing()
            refreshCandidates(resetSelection = false)
        }
        applyEditorKeyboardMode()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd
        )
        val trackedSelectionEnd = editorSelectionEnd
        val expectedMatch = expectedCompositionUpdates.consume(
            selectionStart = newSelStart,
            selectionEnd = newSelEnd,
            candidatesStart = candidatesStart,
            candidatesEnd = candidatesEnd
        )
        if (expectedMatch?.kind == ExpectedCompositionMatchKind.STALE) {
            // A delayed callback from an older editor write must not overwrite
            // the composition state established by a newer write.
            if (candidatesEnd < 0) {
                editorCompositionPending = composingText.isNotEmpty()
            }
            return
        }
        val matchesExpectedComposition =
            expectedMatch?.kind == ExpectedCompositionMatchKind.CURRENT
        editorSelectionStart = newSelStart
        editorSelectionEnd = newSelEnd
        editorComposingStart = candidatesStart
        editorComposingEnd = candidatesEnd
        if (matchesExpectedComposition && candidatesEnd < 0) {
            val match = requireNotNull(expectedMatch)
            editorComposingStart = match.composingEnd - match.length
            editorComposingEnd = match.composingEnd
        }
        if (matchesExpectedComposition) {
            // Some custom editors omit composing bounds even after accepting
            // setComposingText(). Keep the buffer, but require one fresh sync
            // before a commit transaction instead of assuming an unreported
            // composing span still exists.
            editorCompositionPending = candidatesEnd < 0
            return
        }
        if (performingEditorEdit) return
        if (composingText.isEmpty()) {
            if (nextWordCandidates.isNotEmpty() && !isAtLastCommittedWord()) {
                lastCommittedWord = ""
                showNextWordSuggestions()
            }
            return
        }

        if (
            candidatesStart < 0 &&
            candidatesEnd < 0 &&
            newSelStart == newSelEnd &&
            newSelEnd == trackedSelectionEnd
        ) {
            // A boundsless callback at the same cursor is ambiguous: some
            // editors omit composing bounds, while others have just committed
            // the preedit. Reattach the exact text before the next mutation or
            // commit so it cannot be appended twice.
            editorCompositionPending = true
            return
        }

        if (candidatesStart >= 0 && candidatesEnd - candidatesStart == composingText.length &&
            newSelStart in candidatesStart..candidatesEnd &&
            newSelEnd in candidatesStart..candidatesEnd
        ) {
            composingSelectionStart = minOf(newSelStart, newSelEnd) - candidatesStart
            composingSelectionEnd = maxOf(newSelStart, newSelEnd) - candidatesStart
            editorCompositionPending = false
            // User navigation supersedes outstanding writes at the old caret.
            expectedCompositionUpdates.advance()
            recomputePageFromComposing()
            syncKeyboardView()
            return
        }

        performingEditorEdit = true
        try {
            currentInputConnection?.finishComposingText()
        } catch (error: RuntimeException) {
            Log.w(TAG, "Editor composition cleanup after selection change failed", error)
        } finally {
            performingEditorEdit = false
        }
        resetToInitial()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        keyboardView?.touchLearning?.let {
            it.confirm()
            TouchLearningStore.save(this, it)
        }
        inputContainer?.closeClipboard()
        lastCommittedWord = ""
        keyboardView?.cancelCursorGesture()
        stopBackspaceRepeat()
        val drained = finishComposingForLifecycle()
        if (drained || finishingInput) resetToInitial()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        inputContainer?.closeClipboard()
        lastCommittedWord = ""
        keyboardView?.cancelCursorGesture()
        stopBackspaceRepeat()
        finishComposingForLifecycle()
        resetToInitial()
        TypingLog.forget()
        personalizationAllowed = false
        clipboardCaptureAllowed = true
        super.onFinishInput()
    }

    override fun onWindowHidden() {
        inputContainer?.closeClipboard()
        keyboardView?.cancelCursorGesture()
        stopBackspaceRepeat()
        if (finishComposingForLifecycle()) resetToInitial()
        super.onWindowHidden()
    }

    private fun applySystemTheme() {
        keyboardView?.applySystemTheme()
        inputContainer?.refreshTheme()
        val imeWindow = window?.window ?: return
        val night = ThemePalette.isNightMode(this)
        @Suppress("DEPRECATION")
        imeWindow.navigationBarColor = ThemePalette.keyboard(this).background
        if (Build.VERSION.SDK_INT >= 30) {
            imeWindow.insetsController?.setSystemBarsAppearance(
                if (night) 0 else android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        } else if (Build.VERSION.SDK_INT >= 26) {
            @Suppress("DEPRECATION")
            imeWindow.decorView.systemUiVisibility = if (night) {
                imeWindow.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            } else {
                imeWindow.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BACK -> if (inputContainer?.showingClipboard == true) {
            inputContainer?.closeClipboard()
            clipboardBackHandled = true
            true
        } else super.onKeyDown(keyCode, event)
        KeyEvent.KEYCODE_DEL -> {
            handleBackspaceDown()
            true
        }
        KeyEvent.KEYCODE_ENTER -> {
            handleReturn()
            true
        }
        KeyEvent.KEYCODE_SPACE -> {
            handleSpace()
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BACK -> if (clipboardBackHandled) {
            clipboardBackHandled = false
            true
        } else super.onKeyUp(keyCode, event)
        KeyEvent.KEYCODE_DEL -> {
            handleBackspaceUp()
            true
        }
        else -> super.onKeyUp(keyCode, event)
    }

    private fun Int.floorMod(modulus: Int): Int =
        ((this % modulus) + modulus) % modulus

    private fun lookupVariants(raw: String): List<String> {
        val variants = linkedSetOf<String>()
        variants.add(raw)
        variants.add(markLastSegmentAsNeutralTone(raw))
        // Toneless lookup is for readings typed without tones. When every
        // syllable has a tone it would match words with other tones, such as
        // 泥污 for ㄋㄧˇㄨˋ, and let them outrank the words actually typed.
        if (splitSegments(raw).any { !it.hasTone }) variants.add(stripTones(raw))
        variants.add(markUntonedSegmentsAsFirstTone(raw))
        return variants.filter { it.isNotEmpty() }
    }

    private fun migrateLegacyLearning() {
        val prefs = getSharedPreferences(LegacyCandidateLearning.PREFS_NAME, MODE_PRIVATE)
        val raw = prefs.getString(LegacyCandidateLearning.FREQ_KEY, "").orEmpty()
        if (raw.isEmpty()) return

        runCatching {
            userDictionaryStore.mergeLegacyLearning(LegacyCandidateLearning.parse(raw))
            prefs.edit().remove(LegacyCandidateLearning.FREQ_KEY).apply()
        }.onFailure {
            Log.w(TAG, "Unable to migrate legacy candidate learning", it)
        }
    }

    private fun stripTones(raw: String): String =
        raw.filter { it !in TONE_CHARS }

    private fun markUntonedSegmentsAsFirstTone(raw: String): String {
        val segments = splitSegments(raw)
        if (segments.isEmpty()) return raw
        val builder = StringBuilder()
        var cursor = 0
        for (segment in segments) {
            if (cursor < segment.start) builder.append(raw.substring(cursor, segment.start))
            builder.append(segment.text)
            if (!segment.hasTone) builder.append(FIRST_TONE)
            cursor = segment.end
        }
        if (cursor < raw.length) builder.append(raw.substring(cursor))
        return builder.toString()
    }

    private fun markLastSegmentAsNeutralTone(raw: String): String {
        val segments = splitSegments(raw)
        val last = segments.lastOrNull() ?: return raw
        val builder = StringBuilder(raw)
        if (last.hasTone && last.end > last.start) {
            builder.deleteCharAt(last.end - 1)
            builder.insert(last.end - 1, NEUTRAL_TONE)
        } else {
            builder.insert(last.end, NEUTRAL_TONE)
        }
        return builder.toString()
    }

    companion object {
        private const val NEUTRAL_PARTICLES = 2
        private const val NEUTRAL_PARTICLE_SLOT = 2
        /**
         * Everyday particles and measure words, ahead of the dictionary's
         * neutral-tone order, plus 一 and 不, whose tone changes with the next
         * syllable (一個 ㄧˊ, 一天 ㄧˋ, 不是 ㄅㄨˊ).
         */
        private val COMMON_PARTICLES = mapOf(
            "ㄧ" to listOf("一"), "ㄅㄨ" to listOf("不"),
            "ㄇㄚ" to listOf("嗎"), "ㄍㄜ" to listOf("個"), "ㄉㄜ" to listOf("的"),
            "ㄌㄜ" to listOf("了"), "ㄅㄚ" to listOf("吧"), "ㄋㄜ" to listOf("呢"), "ㄌㄚ" to listOf("啦")
        )
        private const val TAG = "IOSZhuyinIME"
        private const val RERANK_CONTEXT = 64
        private const val RERANK_CANDIDATES = 8
        private const val MAX_BACKSPACE_CONTEXT = 64
        private const val PREFIX_CANDIDATE_LIMIT = 18
        private const val CANDIDATE_CACHE_CAPACITY = 128
        private const val FIRST_TONE = "ˉ"
        private const val NEUTRAL_TONE = "˙"
        private val TONE_CHARS = setOf('ˉ', '˙', 'ˊ', 'ˇ', 'ˋ')
        private val STANDALONE_FINALS = setOf(
            "ㄚ", "ㄛ", "ㄜ", "ㄝ", "ㄞ", "ㄟ", "ㄠ", "ㄡ",
            "ㄢ", "ㄣ", "ㄤ", "ㄥ", "ㄦ", "ㄧ", "ㄨ", "ㄩ"
        )
    }
}
