package com.ioszhuyin.keyboard

/** Small offline starter set plus a bundled corpus table; personal continuations use the learning store. */
internal object NextWordSuggestions {
    /** Shown after a committed word when nothing else can be predicted. */
    val PUNCTUATION_FALLBACK = listOf("，", "。", "！", "？")

    private val QUESTION_ENDINGS = setOf('嗎', '呢')

    /** The same marks, the question mark first after a question particle. */
    fun punctuationAfter(previous: String): List<String> =
        if (previous.lastOrNull() in QUESTION_ENDINGS) listOf("？") + (PUNCTUATION_FALLBACK - "？")
        else PUNCTUATION_FALLBACK

    private val COMMON_MARKS = PUNCTUATION_FALLBACK + listOf("、", "～", "…", "：")

    /** After Backspace removed [mark]: the marks likely wanted instead, that one last. */
    fun marksInsteadOf(mark: String, previous: String): List<String> =
        (punctuationAfter(previous) + COMMON_MARKS).distinct() - mark + mark

    fun isMark(text: String): Boolean = text.length == 1 && when (Character.getType(text[0]).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL -> true
        else -> false
    }

    /** The end of [text] that suggestions attach to: up to four Chinese characters, else the last character. */
    fun tail(text: String): String = text.takeLast(4).takeLastWhile { eligible(it.toString()) }
        .ifEmpty { if (text.isEmpty()) "" else text.substring(text.offsetByCodePoints(text.length, -1)) }

    fun learningKey(word: String) = "@next:$word"
    fun eligible(word: String): Boolean = word.length in 1..64 && word.all {
        it in '㐀'..'鿿'
    }
    private val common = mapOf(
        "你好" to listOf("嗎", "世界"), "謝謝" to listOf("你", "大家", "幫忙"),
        "早安" to listOf("你好", "大家"), "晚安" to listOf("好夢"),
        "今天" to listOf("晚上", "下午", "天氣"), "明天" to listOf("早上", "見"),
        "我" to listOf("想", "是", "要", "的"), "你" to listOf("好", "是", "的"),
        "我們" to listOf("一起", "可以"), "可以" to listOf("嗎", "幫忙"),
        "生日" to listOf("快樂"), "新年" to listOf("快樂"), "台灣" to listOf("人", "美食")
    )

    /** [restored] is the character Backspace just removed; it leads so one tap brings it back. */
    fun withRestored(restored: String, words: List<String>): List<String> =
        if (restored.isEmpty()) words else (listOf(restored) + words).distinct().take(8)

    /** Order: learned first, curated starter phrases, then the bundled corpus table. */
    fun suggest(previous: String, learned: List<String>, bundled: List<String> = emptyList()): List<String> =
        if (!eligible(previous)) emptyList() else
            (learned.filter(::eligible) + common[previous].orEmpty() + bundled.filter(::eligible))
                .distinct().take(8)
}
