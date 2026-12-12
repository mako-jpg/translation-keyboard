package jp.mako.kohelper

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * トップ画面。ほめログの設定画面と同じく、項目名を1行ずつ（右に今の値と「›」）。
 * 押すと PageActivity の各ページが開く。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var vBar: TextView
    private lateinit var vUsage: TextView
    private lateinit var vStudy: TextView
    private lateinit var vFav: TextView
    private lateinit var vConn: TextView
    private lateinit var vOffline: TextView
    private lateinit var vUpdate: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = Ui.setupPage(this, getString(R.string.app_name), back = false)

        Ui.group(content).also { g ->
            vBar = Ui.link(g, "翻訳バー") { open(PageActivity.BAR) }
            vUsage = Ui.link(g, "今日のAI翻訳") { open(PageActivity.USAGE) }
        }
        Ui.group(content).also { g ->
            vStudy = Ui.link(g, "学習") { open(PageActivity.STUDY) }
            vFav = Ui.link(g, "保存した単語") { startActivity(Intent(this, FavoritesActivity::class.java)) }
            Ui.link(g, "最近訳した文") { open(PageActivity.HISTORY) }
            Ui.link(g, "ためしに訳す") { open(PageActivity.TRY) }
        }
        Ui.group(content).also { g ->
            vConn = Ui.link(g, "接続先") { open(PageActivity.CONNECTION) }
            vOffline = Ui.link(g, "オフライン翻訳") { open(PageActivity.OFFLINE) }
            vUpdate = Ui.link(g, "アップデート") { open(PageActivity.UPDATE) }
        }
    }

    override fun onResume() {
        super.onResume()
        vBar.text = when {
            !KoOverlayService.isEnabled(this) -> "オフ"
            Prefs.overlayEnabled(this) -> "オン"
            else -> "表示しない"
        }
        vStudy.text = "今週${StudyDays.thisWeek(this).count { it }}日・${Sentences.list(this).size}文"
        vFav.text = "${Favorites.count(this)}語"
        vConn.text = if (Prefs.workerUrl(this).isNotBlank() && Prefs.token(this).isNotBlank()) "設定済み" else "未設定"

        lifecycleScope.launch {
            val ready = try {
                Translators.modelsReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            vOffline.text = if (ready) "ダウンロード済み" else "未ダウンロード"
        }
        lifecycleScope.launch {
            val u = UsageClient.fetch(this@MainActivity)
            vUsage.text = when {
                u == null -> "—"
                UsageClient.leftTimes(u) == 0 -> "上限に達しました"
                else -> "あと約${UsageClient.leftTimes(u)}回"
            }
        }
        lifecycleScope.launch {
            vUpdate.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
            vUpdate.text = when (Updater.check(this@MainActivity)) {
                is CheckResult.Available -> {
                    vUpdate.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.brand_dark))
                    "新しい版があります"
                }
                CheckResult.UpToDate -> "最新（${Updater.currentVersionCode(this@MainActivity)}）"
                is CheckResult.Error -> "—"
            }
        }
    }

    private fun open(page: String) {
        startActivity(Intent(this, PageActivity::class.java).putExtra(PageActivity.EXTRA_PAGE, page))
    }
}
