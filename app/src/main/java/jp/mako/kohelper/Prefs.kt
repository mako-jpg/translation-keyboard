package jp.mako.kohelper

import android.content.Context

/** 設定（WorkerのURL・合言葉・言い方・読みの表示など）を保存する */
object Prefs {
    private const val FILE = "settings"
    private const val KEY_URL = "worker_url"
    private const val KEY_TOKEN = "token"
    private const val KEY_POLITENESS = "politeness"
    private const val KEY_CUSTOM_TONE = "custom_tone"
    private const val KEY_READING = "reading_style"
    private const val KEY_OVERLAY = "overlay_enabled"
    private const val KEY_OVERLAY_TOP = "overlay_at_top_v2"
    private const val KEY_EXCLUDED = "excluded_apps"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun workerUrl(ctx: Context): String = sp(ctx).getString(KEY_URL, "") ?: ""
    fun token(ctx: Context): String = sp(ctx).getString(KEY_TOKEN, "") ?: ""

    fun saveConnection(ctx: Context, url: String, token: String) {
        sp(ctx).edit().putString(KEY_URL, url.trim()).putString(KEY_TOKEN, token.trim()).apply()
    }

    /** 言い方（해요体・ビジネス・自分の言い方 など） */
    fun politeness(ctx: Context): Politeness = Politeness.fromKey(sp(ctx).getString(KEY_POLITENESS, null))
    fun savePoliteness(ctx: Context, p: Politeness) {
        sp(ctx).edit().putString(KEY_POLITENESS, p.key).apply()
    }

    /** 「自分の言い方」の中身（例：「年上の友達に、少しくだけた感じで」） */
    fun customTone(ctx: Context): String = sp(ctx).getString(KEY_CUSTOM_TONE, "") ?: ""
    fun saveCustomTone(ctx: Context, text: String) {
        sp(ctx).edit().putString(KEY_CUSTOM_TONE, text.trim().take(80)).apply()
    }

    /** 今の言い方の名前（自分の言い方なら中身） */
    fun toneLabel(ctx: Context): String {
        val p = politeness(ctx)
        return if (p == Politeness.CUSTOM) customTone(ctx).ifBlank { p.label } else p.label
    }

    /** 読みの表示：カタカナ／ローマ字／なし */
    fun readingStyle(ctx: Context): ReadingStyle = ReadingStyle.fromKey(sp(ctx).getString(KEY_READING, null))
    fun saveReadingStyle(ctx: Context, r: ReadingStyle) {
        sp(ctx).edit().putString(KEY_READING, r.key).apply()
    }

    /** キーボードの上に翻訳バーを出すかどうか */
    fun overlayEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_OVERLAY, true)
    fun setOverlayEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(KEY_OVERLAY, on).apply()
    }

    /** 翻訳バーを出さないアプリ（✕を長押しで追加） */
    fun excludedApps(ctx: Context): Set<String> = sp(ctx).getStringSet(KEY_EXCLUDED, emptySet())?.toSet() ?: emptySet()
    fun excludeApp(ctx: Context, pkg: String) {
        sp(ctx).edit().putStringSet(KEY_EXCLUDED, excludedApps(ctx) + pkg).apply()
    }
    fun clearExcludedApps(ctx: Context) {
        sp(ctx).edit().remove(KEY_EXCLUDED).apply()
    }

    /** 翻訳バーを画面の上に出すか（false ならキーボードのすぐ上） */
    fun overlayAtTop(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_OVERLAY_TOP, false)
    fun setOverlayAtTop(ctx: Context, top: Boolean) {
        sp(ctx).edit().putBoolean(KEY_OVERLAY_TOP, top).apply()
    }
}

/** 言い方。先頭3つは文体、あとは場面に合わせた言い方と、自分で書いた言い方 */
enum class Politeness(val key: String, val label: String) {
    HAEYO("haeyo", "해요体"),
    HAMNIDA("hamnida", "합니다体"),
    BANMAL("banmal", "반말"),
    BUSINESS("business", "ビジネス"),
    CUTE("cute", "かわいく"),
    CUSTOM("custom", "自分の言い方");

    companion object {
        fun fromKey(key: String?): Politeness = entries.firstOrNull { it.key == key } ?: HAEYO
    }
}

enum class ReadingStyle(val key: String, val label: String) {
    KANA("kana", "カタカナ"),
    ROMAN("roman", "ローマ字"),
    OFF("off", "なし");

    companion object {
        fun fromKey(key: String?): ReadingStyle = entries.firstOrNull { it.key == key } ?: KANA
    }
}

/** 設定に合わせた読み（なしのときや、ハングルがないときは null） */
object Reading {
    fun of(ctx: Context, korean: String): String? {
        if (!HangulKana.hasHangul(korean)) return null
        return when (Prefs.readingStyle(ctx)) {
            ReadingStyle.KANA -> HangulKana.toKatakana(korean)
            ReadingStyle.ROMAN -> HangulRoman.toRoman(korean)
            ReadingStyle.OFF -> null
        }
    }
}
