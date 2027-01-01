package com.ioszhuyin.keyboard

/**
 * Interjections typed the way they are said in Taiwan. The dictionaries list
 * 噢 only under ㄛ, for example, while people type ㄡˋ. Each entry is inserted
 * at the given place, so everyday words such as 後 or 夜 stay in front. 喔 is left
 * out of ㄡ because the sentence model would then replace the rarer 噢 with it.
 */
internal object SpokenReadings {
    private val EXTRA: Map<String, Pair<Int, List<String>>> = mapOf(
        "ㄡ" to (0 to listOf("噢")), "ㄡˉ" to (2 to listOf("噢")),
        "ㄡˊ" to (0 to listOf("噢")), "ㄡˇ" to (2 to listOf("噢")),
        "ㄡˋ" to (0 to listOf("噢")), "ㄡ˙" to (0 to listOf("噢")),
        "ㄛˊ" to (1 to listOf("喔", "噢")), "ㄛˇ" to (0 to listOf("喔", "噢", "哦")),
        "ㄛˋ" to (0 to listOf("喔", "噢")), "ㄛ˙" to (2 to listOf("噢")),
        "ㄏㄡˊ" to (3 to listOf("齁")), "ㄏㄡˋ" to (3 to listOf("吼", "齁")),
        "ㄏㄡ˙" to (0 to listOf("吼", "齁")),
        "ㄏㄚˊ" to (2 to listOf("哈")), "ㄏㄚˋ" to (0 to listOf("哈")), "ㄏㄚ˙" to (0 to listOf("哈")),
        "ㄟ˙" to (0 to listOf("欸", "誒")),
        "ㄣˊ" to (0 to listOf("嗯")), "ㄣˇ" to (0 to listOf("嗯")),
        "ㄜ˙" to (0 to listOf("呃")), "ㄞˋ" to (4 to listOf("哎", "欸")),
        "ㄧㄝˋ" to (4 to listOf("耶")),
        "ㄧㄛˊ" to (0 to listOf("唷", "喲")), "ㄧㄛˋ" to (0 to listOf("唷", "喲")),
        "ㄏㄟˊ" to (0 to listOf("嘿")), "ㄏㄟˋ" to (0 to listOf("嘿")),
        // 不 before a fourth tone; the dictionary has only 醭 here.
        "ㄅㄨˊ" to (0 to listOf("不"))
    )

    private val NOT_GUESSED = listOf("陰莖", "陰道", "陰囊", "陰戶", "陰蒂", "陰唇", "龜頭", "睪丸", "雞巴", "懶叫",
        "精液", "射精", "性交", "肛交", "口交", "手淫", "自慰", "做愛", "強姦", "輪姦", "肛門", "屁眼", "妓女", "婊子", "賤人")

    /** False for words that should not be guessed from a half-typed reading; typed in full they still appear. */
    fun guessable(word: String): Boolean = NOT_GUESSED.none { it in word }

    /** Readings a common character hardly ever has (會 is ㄎㄨㄞˋ only in 會計, 區 is ㄡ only as a name). */
    private val RARE = mapOf("ㄡ" to "區", "ㄡˉ" to "區", "ㄎㄨㄞˋ" to "會", "ㄍㄨㄢˋ" to "觀", "ㄇㄛˊ" to "麼無",
        "ㄅㄧㄥˇ" to "屏", "ㄜˋ" to "俄")

    /** [found] with the spoken words for [key] added; words already listed keep their place. */
    fun merge(key: String, found: List<String>?): List<String>? {
        val rare = RARE[key].orEmpty()
        val listed = if (rare.isEmpty()) found.orEmpty() else found.orEmpty().sortedBy { it in rare && it.length == 1 }
        val (place, words) = EXTRA[key] ?: return if (rare.isEmpty()) found else listed
        val at = place.coerceAtMost(listed.size)
        return listed.take(at) + words.filter { it !in listed } + listed.drop(at)
    }
}
