package jp.mako.kohelper

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 🔖で保存した文。復習で「覚えた」にすると mastered になる */
data class SavedSentence(val ja: String, val ko: String, val at: Long, val mastered: Boolean)

object Sentences {
    private const val FILE = "sentences"
    private const val KEY = "items"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<SavedSentence> {
        val arr = try {
            JSONArray(sp(ctx).getString(KEY, "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(SavedSentence(o.optString("ja"), o.optString("ko"), o.optLong("at"), o.optBoolean("mastered")))
            }
        }
    }

    fun isSaved(ctx: Context, ko: String): Boolean = list(ctx).any { it.ko == ko }

    /** 保存／解除を切り替える。戻り値は切り替え後に保存されているか */
    fun toggle(ctx: Context, ja: String, ko: String): Boolean {
        val items = list(ctx)
        return if (items.any { it.ko == ko }) {
            save(ctx, items.filterNot { it.ko == ko })
            false
        } else {
            save(ctx, listOf(SavedSentence(ja, ko, System.currentTimeMillis(), false)) + items)
            true
        }
    }

    fun remove(ctx: Context, ko: String) = save(ctx, list(ctx).filterNot { it.ko == ko })

    fun setMastered(ctx: Context, ko: String, mastered: Boolean) =
        save(ctx, list(ctx).map { if (it.ko == ko) it.copy(mastered = mastered) else it })

    private fun save(ctx: Context, items: List<SavedSentence>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("ja", it.ja).put("ko", it.ko).put("at", it.at).put("mastered", it.mastered))
        }
        sp(ctx).edit().putString(KEY, arr.toString()).apply()
    }
}
