package jp.mako.kohelper

/**
 * ハングルをカタカナの読みに変える（スマホの中で計算・無料）。
 * 連音化（한국어→ハングゴ）や鼻音化（합니다→ハムニダ）などのよく出るルールだけ入れた目安の読み。
 */
object HangulKana {

    // 各行の [a, i, u, e, o, i段(拗音用), u段(合拗音用)]
    private val ROWS: Map<String, Array<String>> = mapOf(
        "" to arrayOf("ア", "イ", "ウ", "エ", "オ", "イ", "ウ"),
        "k" to arrayOf("カ", "キ", "ク", "ケ", "コ", "キ", "ク"),
        "g" to arrayOf("ガ", "ギ", "グ", "ゲ", "ゴ", "ギ", "グ"),
        "s" to arrayOf("サ", "シ", "ス", "セ", "ソ", "シ", "ス"),
        "j" to arrayOf("ジャ", "ジ", "ジュ", "ジェ", "ジョ", "ジ", "ジュ"),
        "ch" to arrayOf("チャ", "チ", "チュ", "チェ", "チョ", "チ", "チュ"),
        "t" to arrayOf("タ", "ティ", "トゥ", "テ", "ト", "ティ", "トゥ"),
        "d" to arrayOf("ダ", "ディ", "ドゥ", "デ", "ド", "ディ", "ドゥ"),
        "n" to arrayOf("ナ", "ニ", "ヌ", "ネ", "ノ", "ニ", "ヌ"),
        "r" to arrayOf("ラ", "リ", "ル", "レ", "ロ", "リ", "ル"),
        "m" to arrayOf("マ", "ミ", "ム", "メ", "モ", "ミ", "ム"),
        "h" to arrayOf("ハ", "ヒ", "フ", "ヘ", "ホ", "ヒ", "フ"),
        "p" to arrayOf("パ", "ピ", "プ", "ペ", "ポ", "ピ", "プ"),
        "b" to arrayOf("バ", "ビ", "ブ", "ベ", "ボ", "ビ", "ブ"),
    )

    // 母音（ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ）
    private val VOWELS = arrayOf(
        "a", "e", "ya", "ye", "o", "e", "yo", "ye", "o", "wa", "we",
        "we", "yo", "u", "wo", "we", "wi", "yu", "u", "ui", "i",
    )

    // パッチム → 次の音節（初声ㅇ）に移るときの初声
    private val FINAL_TO_INITIAL = mapOf(
        6 to 2, 15 to 5, // ㄶ→ㄴ, ㅀ→ㄹ（ㅎは発音しない）
        1 to 0, 2 to 1, 4 to 2, 7 to 3, 8 to 5, 16 to 6, 17 to 7,
        19 to 9, 20 to 10, 22 to 12, 23 to 14, 24 to 15, 25 to 16, 26 to 17,
    )

    private val FINAL_CLASS: Map<Int, String> = buildMap {
        listOf(1, 2, 3, 9, 24).forEach { put(it, "k") }
        listOf(4, 5, 6).forEach { put(it, "n") }
        listOf(7, 19, 20, 22, 23, 25, 27).forEach { put(it, "t") }
        listOf(8, 11, 12, 13, 15).forEach { put(it, "l") }
        listOf(16, 10).forEach { put(it, "m") }
        listOf(17, 18, 14, 26).forEach { put(it, "p") }
        put(21, "ng")
    }

    private val FINAL_KANA = mapOf(
        "k" to "ク", "n" to "ン", "t" to "ッ", "l" to "ル", "m" to "ム", "p" to "プ", "ng" to "ン",
    )

    /** 文の中にハングルがあるか */
    fun hasHangul(text: String): Boolean = text.any { it.code in 0xAC00..0xD7A3 }

    fun toKatakana(text: String): String {
        // 音節を [初声, 中声, 終声] に分解（ハングル以外は null）
        val chars = text.toList()
        val syl: List<IntArray?> = chars.map { ch ->
            val c = ch.code
            if (c in 0xAC00..0xD7A3) {
                val s = c - 0xAC00
                intArrayOf(s / 588, (s % 588) / 28, s % 28)
            } else null
        }

        // 連音化：パッチム＋初声ㅇ なら、パッチムを次に移す
        for (i in syl.indices) {
            val cur = syl[i] ?: continue
            val next = syl.getOrNull(i + 1) ?: continue
            if (cur[2] != 0 && next[0] == 11) {
                if (cur[2] == 27) {
                    cur[2] = 0
                } else {
                    FINAL_TO_INITIAL[cur[2]]?.let { init ->
                        next[0] = init
                        cur[2] = 0
                    }
                }
            }
        }

        val sb = StringBuilder()
        for (i in syl.indices) {
            val s = syl[i]
            if (s == null) {
                sb.append(chars[i])
                continue
            }
            val medial = i > 0 && syl[i - 1] != null
            sb.append(compose(initialRow(s[0], medial), VOWELS[s[1]]))
            if (s[2] != 0) {
                var cls = FINAL_CLASS[s[2]] ?: continue
                val next = syl.getOrNull(i + 1)
                // 鼻音化：次が ㄴ・ㅁ なら ㄱ→ン、ㄷ系→ン、ㅂ→ム
                if (next != null && (next[0] == 2 || next[0] == 6)) {
                    cls = when (cls) {
                        "k" -> "ng"
                        "t" -> "n"
                        "p" -> "m"
                        else -> cls
                    }
                }
                sb.append(FINAL_KANA[cls])
            }
        }
        return sb.toString()
    }

    // 初声（ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ）→ カナの行。語中のㄱㄷㅂㅈは濁る
    private fun initialRow(l: Int, medial: Boolean): String = when (l) {
        0 -> if (medial) "g" else "k"
        1 -> "k"
        2 -> "n"
        3 -> if (medial) "d" else "t"
        4 -> "t"
        5 -> "r"
        6 -> "m"
        7 -> if (medial) "b" else "p"
        8 -> "p"
        9, 10 -> "s"
        11 -> ""
        12 -> if (medial) "j" else "ch"
        13, 14 -> "ch"
        15 -> "k"
        16 -> "t"
        17 -> "p"
        else -> "h"
    }

    private fun compose(row: String, v: String): String {
        val r = ROWS.getValue(row)
        return when (v) {
            "a" -> r[0]
            "i" -> r[1]
            "u" -> r[2]
            "e" -> r[3]
            "o" -> r[4]
            "ya", "yu", "yo", "ye" -> when (row) {
                "" -> mapOf("ya" to "ヤ", "yu" to "ユ", "yo" to "ヨ", "ye" to "イェ").getValue(v)
                "j", "ch" -> r[mapOf("ya" to 0, "yu" to 2, "yo" to 4, "ye" to 3).getValue(v)]
                else -> r[5] + mapOf("ya" to "ャ", "yu" to "ュ", "yo" to "ョ", "ye" to "ェ").getValue(v)
            }
            "wa", "wi", "we", "wo" ->
                if (row == "") mapOf("wa" to "ワ", "wi" to "ウィ", "we" to "ウェ", "wo" to "ウォ").getValue(v)
                else r[6] + mapOf("wa" to "ァ", "wi" to "ィ", "we" to "ェ", "wo" to "ォ").getValue(v)
            "ui" -> if (row == "") "ウイ" else r[1]
            else -> ""
        }
    }
}
