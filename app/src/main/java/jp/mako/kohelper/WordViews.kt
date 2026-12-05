package jp.mako.kohelper

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** 単語解説カードを並べる（翻訳バーで使う） */
object WordViews {
    fun fill(container: LinearLayout, words: List<Word>) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)
        words.forEach { w ->
            val v = inflater.inflate(R.layout.item_word, container, false)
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
            container.addView(v)
        }
    }
}
