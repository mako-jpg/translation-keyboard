package jp.mako.kohelper

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** ☆で保存した単語の一覧 */
class FavoritesActivity : AppCompatActivity() {

    private lateinit var summary: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_favorites)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        summary = findViewById(R.id.favSummary)
        list = findViewById(R.id.favList)
    }

    override fun onResume() {
        super.onResume()
        val items = Favorites.list(this)
        summary.text = if (items.isEmpty()) {
            "まだありません。\n解説の単語カードの☆を押すと、ここに貯まっていきます。"
        } else {
            "${items.size}語（新しい順）。★を押すと保存を解除できます。"
        }
        list.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        WordViews.fillFavorites(list, items)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
