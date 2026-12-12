package jp.mako.kohelper

/**
 * ハングルをローマ字（国語のローマ字表記法に近い形）にする。スマホの中で計算・無料。
 * 連音化（한국어→hangugeo）と、よく出る鼻音化（합니다→hamnida）だけ入れた目安。
 */
object HangulRoman {

    // 初声（ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ）
    private val INITIAL = arrayOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")

    // 中声（ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ）
    private val MEDIAL = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae",
        "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i",
    )

    // 終声の音（なし ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ）
    private val FINAL = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "p", "l",
        "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t",
    )

    // パッチム → 次の音節（初声ㅇ）に移るときの初声
    private val FINAL_TO_INITIAL = mapOf(
        6 to 2, 15 to 5, // ㄶ→ㄴ, ㅀ→ㄹ（ㅎは発音しない）
        1 to 0, 2 to 1, 4 to 2, 7 to 3, 8 to 5, 16 to 6, 17 to 7,
        19 to 9, 20 to 10, 22 to 12, 23 to 14, 24 to 15, 25 to 16, 26 to 17,
    )

    fun toRoman(text: String): String {
        val chars = text.toList()
        val syl: List<IntArray?> = chars.map { ch ->
            val c = ch.code
            if (c in 0xAC00..0xD7A3) {
                val s = c - 0xAC00
                intArrayOf(s / 588, (s % 588) / 28, s % 28)
            } else null
        }

        // 連音化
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
            // 語の頭のㄹは r ではなく（外来語以外ほぼないので）そのまま r
            sb.append(INITIAL[s[0]]).append(MEDIAL[s[1]])
            if (s[2] != 0) {
                var f = FINAL[s[2]]
                val next = syl.getOrNull(i + 1)
                // 鼻音化：次が ㄴ・ㅁ なら k→ng、t→n、p→m
                if (next != null && (next[0] == 2 || next[0] == 6)) {
                    f = when (f) {
                        "k" -> "ng"
                        "t" -> "n"
                        "p" -> "m"
                        else -> f
                    }
                }
                sb.append(f)
            }
        }
        return sb.toString()
    }
}
