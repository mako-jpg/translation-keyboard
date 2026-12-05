package jp.mako.kohelper

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** 単語解説カードを並べる（☆で保存できる） */
object WordViews {

    /**
     * 解説の単語を並べる。
     * @param ja 元の日本語の文（保存時に「例文」として残す）
     * @param ko 韓国語の文
     */
    fun fill(container: LinearLayout, words: List<Word>, ja: String, ko: String) {
        container.removeAllViews()
        words.forEach { w -> container.addView(card(container, w, ja, ko, example = null)) }
    }

    /** 保存した単語の一覧用（例文つき） */
    fun fillFavorites(container: LinearLayout, items: List<FavWord>) {
        container.removeAllViews()
        items.forEach { f ->
            val ex = if (f.ko.isNotBlank()) "例：${f.ko}\n（${f.ja}）" else null
            container.addView(card(container, f.word, f.ja, f.ko, example = ex))
        }
    }

    private fun card(container: LinearLayout, w: Word, ja: String, ko: String, example: String?): View {
        val ctx = container.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_word, container, false)
        v.findViewById<TextView>(R.id.wordKo).text = w.ko
        v.findViewById<TextView>(R.id.wordReading).text = w.reading
        v.findViewById<TextView>(R.id.wordMeaning).text = w.meaning
        val meta = listOfNotNull(
            w.pos.takeIf { it.isNotBlank() },
            w.base.takeIf { it.isNotBlank() && it != w.ko }?.let { "原形 $it" },
        ).joinToString("・")
        v.findViewById<TextView>(R.id.wordMeta).apply {
            text = meta
            visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
        }
        v.findViewById<TextView>(R.id.wordNote).apply {
            text = w.note
            visibility = if (w.note.isBlank()) View.GONE else View.VISIBLE
        }
        v.findViewById<TextView>(R.id.wordExample).apply {
            text = example.orEmpty()
            visibility = if (example.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        val star = v.findViewById<TextView>(R.id.wordStar)
        fun paint(saved: Boolean) {
            star.text = if (saved) "★" else "☆"
            star.contentDescription = if (saved) "保存を解除" else "保存する"
        }
        paint(Favorites.isSaved(ctx, w))
        star.setOnClickListener {
            val saved = Favorites.toggle(ctx, w, ja, ko)
            paint(saved)
            Toast.makeText(
                ctx.applicationContext,
                if (saved) "「${w.ko}」を保存しました" else "保存を解除しました",
                Toast.LENGTH_SHORT,
            ).show()
        }
        return v
    }
}
