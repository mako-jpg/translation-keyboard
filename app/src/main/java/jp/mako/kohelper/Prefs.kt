package jp.mako.kohelper

import android.content.Context

/** 設定（WorkerのURL・合言葉・前回選んだ丁寧さ）を保存する */
object Prefs {
    private const val FILE = "settings"
    private const val KEY_URL = "worker_url"
    private const val KEY_TOKEN = "token"
    private const val KEY_POLITENESS = "politeness"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun workerUrl(ctx: Context): String = sp(ctx).getString(KEY_URL, "") ?: ""
    fun token(ctx: Context): String = sp(ctx).getString(KEY_TOKEN, "") ?: ""
    fun politeness(ctx: Context): Politeness =
        Politeness.fromKey(sp(ctx).getString(KEY_POLITENESS, null))

    fun saveConnection(ctx: Context, url: String, token: String) {
        sp(ctx).edit().putString(KEY_URL, url.trim()).putString(KEY_TOKEN, token.trim()).apply()
    }

    fun savePoliteness(ctx: Context, p: Politeness) {
        sp(ctx).edit().putString(KEY_POLITENESS, p.key).apply()
    }
}

enum class Politeness(val key: String, val label: String) {
    HAEYO("haeyo", "해요体"),
    HAMNIDA("hamnida", "합니다体"),
    BANMAL("banmal", "반말");

    companion object {
        fun fromKey(key: String?): Politeness = entries.firstOrNull { it.key == key } ?: HAEYO
    }
}
