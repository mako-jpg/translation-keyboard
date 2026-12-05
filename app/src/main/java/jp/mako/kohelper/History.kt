package jp.mako.kohelper

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(val ja: String, val ko: String, val at: Long)

/** 訳した文の履歴（端末の中だけに最大200件） */
object History {
    private const val FILE = "history"
    private const val KEY = "items"
    private const val MAX = 200

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<HistoryItem> {
        val arr = try {
            JSONArray(sp(ctx).getString(KEY, "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(HistoryItem(o.optString("ja"), o.optString("ko"), o.optLong("at")))
            }
        }
    }

    fun add(ctx: Context, ja: String, ko: String) {
        if (ja.isBlank() || ko.isBlank()) return
        // 同じ文は最新の1件だけ残す
        val items = listOf(HistoryItem(ja, ko, System.currentTimeMillis())) +
            list(ctx).filterNot { it.ja == ja }
        val arr = JSONArray()
        items.take(MAX).forEach {
            arr.put(JSONObject().put("ja", it.ja).put("ko", it.ko).put("at", it.at))
        }
        sp(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    fun clear(ctx: Context) {
        sp(ctx).edit().remove(KEY).apply()
    }
}
