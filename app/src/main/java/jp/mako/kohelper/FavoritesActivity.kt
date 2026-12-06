package jp.mako.kohelper

import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** ☆で保存した単語の一覧（新しい順。★を押すと解除） */
class FavoritesActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = Ui.setupPage(this, "保存した単語", back = true)
    }

    override fun onResume() {
        super.onResume()
        content.removeAllViews()
        val items = Favorites.list(this)
        if (items.isEmpty()) {
            Ui.info(Ui.group(content), "まだありません")
            return
        }
        Ui.caption(content, "${items.size}語")
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)
        WordViews.fillFavorites(list, items)
    }
}
