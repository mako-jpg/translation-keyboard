package jp.mako.kohelper

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** ☆で保存した単語。どの文で出てきたか（日本語・韓国語）も一緒に残す */
data class FavWord(val word: Word, val ja: String, val ko: String, val at: Long)

object Favorites {
    private const val FILE = "favorites"
    private const val KEY = "items"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun keyOf(w: Word) = "${w.ko}|${w.meaning}"

    fun list(ctx: Context): List<FavWord> {
        val arr = try {
            JSONArray(sp(ctx).getString(KEY, "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    FavWord(
                        word = Word(
                            ko = o.optString("ko"),
                            reading = o.optString("reading"),
                            meaning = o.optString("meaning"),
                            pos = o.optString("pos"),
                            base = o.optString("base"),
                            note = o.optString("note"),
                        ),
                        ja = o.optString("exJa"),
                        ko = o.optString("exKo"),
                        at = o.optLong("at"),
                    )
                )
            }
        }
    }

    fun count(ctx: Context): Int = list(ctx).size

    fun isSaved(ctx: Context, w: Word): Boolean = list(ctx).any { keyOf(it.word) == keyOf(w) }

    /** 保存／解除を切り替える。戻り値は切り替え後に保存されているかどうか */
    fun toggle(ctx: Context, w: Word, ja: String, ko: String): Boolean {
        val items = list(ctx)
        return if (items.any { keyOf(it.word) == keyOf(w) }) {
            save(ctx, items.filterNot { keyOf(it.word) == keyOf(w) })
            false
        } else {
            save(ctx, listOf(FavWord(w, ja, ko, System.currentTimeMillis())) + items)
            true
        }
    }

    private fun save(ctx: Context, items: List<FavWord>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("ko", it.word.ko)
                    .put("reading", it.word.reading)
                    .put("meaning", it.word.meaning)
                    .put("pos", it.word.pos)
                    .put("base", it.word.base)
                    .put("note", it.word.note)
                    .put("exJa", it.ja)
                    .put("exKo", it.ko)
                    .put("at", it.at)
            )
        }
        sp(ctx).edit().putString(KEY, arr.toString()).apply()
    }
}
