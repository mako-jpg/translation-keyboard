package jp.mako.kohelper

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface

/**
 * 添削の結果を、直したところだけ赤くして見せる。
 * 足された・変わった文字は赤、足されたスペース（分かち書き）は赤い「|」で示す。
 */
object Diff {

    fun highlight(original: String, corrected: String, red: Int): CharSequence {
        val a = original
        val b = corrected
        // 文字ごとの最長共通部分（短い文なので単純な表で十分）
        val n = a.length
        val m = b.length
        if (n * m > 400_000) return b
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val out = SpannableStringBuilder()
        var i = 0
        var j = 0
        while (j < m) {
            if (i < n && a[i] == b[j]) {
                out.append(b[j])
                i++
                j++
            } else if (i < n && dp[i + 1][j] >= dp[i][j + 1]) {
                i++ // 元の文から消えた文字は出さない
            } else {
                // 正しい文で足された文字
                val start = out.length
                out.append(if (b[j] == ' ') "|" else b[j].toString())
                out.setSpan(ForegroundColorSpan(red), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                j++
            }
        }
        return out
    }
}
