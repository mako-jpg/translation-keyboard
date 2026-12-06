package jp.mako.kohelper

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * トップから開く詳しいページ。スマホの設定アプリ風：白い角丸の枠に1行ずつ、左にラベル・右に操作。
 * 説明文・見本は置かない（ほめログと同じ方針）。
 */
class PageActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE = "page"
        const val BAR = "bar"
        const val USAGE = "usage"
        const val HISTORY = "history"
        const val TRY = "try"
        const val CONNECTION = "connection"
        const val OFFLINE = "offline"
        const val UPDATE = "update"

        private val TITLES = mapOf(
            BAR to "翻訳バー",
            USAGE to "今日のAI翻訳",
            HISTORY to "最近訳した文",
            TRY to "ためしに訳す",
            CONNECTION to "接続先",
            OFFLINE to "オフライン翻訳",
            UPDATE to "アップデート",
        )
    }

    private lateinit var page: String
    private lateinit var content: LinearLayout
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent.getStringExtra(EXTRA_PAGE) ?: BAR
        content = Ui.setupPage(this, TITLES[page] ?: getString(R.string.app_name), back = true)
    }

    override fun onResume() {
        super.onResume()
        // 設定アプリから戻ってきたときなどに、今の状態で描き直す
        if (busy) return
        content.removeAllViews()
        when (page) {
            BAR -> buildBar()
            USAGE -> buildUsage()
            HISTORY -> buildHistory()
            TRY -> buildTry()
            CONNECTION -> buildConnection()
            OFFLINE -> buildOffline()
            UPDATE -> buildUpdate()
        }
    }

    // ───────────── 翻訳バー ─────────────

    private fun buildBar() {
        val enabled = KoOverlayService.isEnabled(this)
        Ui.group(content).also { g ->
            Ui.switch(g, "表示する", enabled && Prefs.overlayEnabled(this)) { on ->
                Prefs.setOverlayEnabled(this, on)
                if (on && !KoOverlayService.isEnabled(this)) {
                    Toast.makeText(this, "「韓国語ヘルパー（キーボードの上に翻訳）」をオンにしてね", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            Ui.segmented(g, "位置", listOf("入力欄の上", "画面の上"), if (Prefs.overlayAtTop(this)) 1 else 0) {
                Prefs.setOverlayAtTop(this, it == 1)
            }
            Ui.segmented(g, "訳し方", Politeness.entries.map { it.label }, Prefs.politeness(this).ordinal) {
                Prefs.savePoliteness(this, Politeness.entries[it])
            }
        }
        Ui.group(content).also { g ->
            Ui.link(g, "ユーザー補助", if (enabled) "オン" else "オフ") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            if (!enabled) {
                Ui.link(g, "制限付き設定を許可") {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }
        }
    }

    // ───────────── 今日のAI翻訳（無料枠） ─────────────

    private fun buildUsage() {
        val g = Ui.group(content)
        val bar = Ui.progress(g)
        val left = Ui.info(g, "残り", "確認中…")
        val used = Ui.info(g, "使った", "")
        val limit = Ui.info(g, "1日の上限", "")
        val reset = Ui.info(g, "リセット", "")
        Ui.info(Ui.group(content), "上限をこえたら", "オフライン翻訳だけ（課金なし）")

        lifecycleScope.launch {
            val u = UsageClient.fetch(this@PageActivity)
            if (u == null) {
                left.text = "取得できませんでした"
                return@launch
            }
            val l = UsageClient.leftTimes(u)
            val total = UsageClient.totalTimes(u)
            bar.progress = ((u.used / u.limit) * 1000).toInt().coerceIn(0, 1000)
            left.text = if (l == 0) "上限に達しました" else "約${l}回"
            used.text = "約${(total - l).coerceAtLeast(0)}回"
            limit.text = "約${total}回"
            reset.text = u.resetAtJst
        }
    }

    // ───────────── 最近訳した文 ─────────────

    private fun buildHistory() {
        val items = History.list(this).take(50)
        val g = Ui.group(content)
        if (items.isEmpty()) {
            Ui.info(g, "まだありません")
            return
        }
        items.forEach { h -> Ui.custom(g, historyRow(h)) }
        Ui.group(content).also { b ->
            Ui.button(b, "履歴を消す", danger = true) {
                AlertDialog.Builder(this)
                    .setMessage("履歴をすべて消しますか？")
                    .setPositiveButton("消す") { _, _ ->
                        History.clear(this)
                        onResume()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
        }
    }

    private fun historyRow(h: HistoryItem): View {
        val ctx = this
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12))
            addView(TextView(ctx).apply {
                text = h.ko
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(ctx, R.color.ink))
                setTextIsSelectable(true)
            })
            if (HangulKana.hasHangul(h.ko)) {
                addView(TextView(ctx).apply {
                    text = HangulKana.toKatakana(h.ko)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.muted))
                })
            }
            addView(TextView(ctx).apply {
                text = h.ja
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(ctx, R.color.muted))
                setPadding(0, Ui.dp(ctx, 4), 0, 0)
            })
        }
    }

    // ───────────── ためしに訳す ─────────────

    private fun buildTry() {
        val input = Ui.textArea(Ui.group(content), "日本語を入れてね")
        Ui.group(content).also { g ->
            Ui.button(g, "韓国語に訳す") {
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    Toast.makeText(this, "日本語を入れてね", Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(Intent(this, TranslateActivity::class.java).putExtra(TranslateActivity.EXTRA_TEXT, text))
                }
            }
        }
    }

    // ───────────── 接続先 ─────────────

    private fun buildConnection() {
        val g = Ui.group(content)
        val url = Ui.input(g, "URL", Prefs.workerUrl(this), "https://…workers.dev")
        val token = Ui.input(g, "合言葉", Prefs.token(this), "APP_TOKEN", password = true)
        Ui.group(content).also { b ->
            Ui.button(b, "保存") {
                val u = url.text.toString().trim()
                if (u.isNotEmpty() && !u.startsWith("https://")) {
                    Toast.makeText(this, "URLは https:// から入れてね", Toast.LENGTH_SHORT).show()
                    return@button
                }
                Prefs.saveConnection(this, u, token.text.toString())
                Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    // ───────────── オフライン翻訳 ─────────────

    private fun buildOffline() {
        val g = Ui.group(content)
        val state = Ui.info(g, "日本語・韓国語", "確認中…")
        val bg = Ui.group(content)
        val btn = Ui.button(bg, "ダウンロード（約60MB）") {}
        bg.visibility = View.GONE

        fun refresh() {
            lifecycleScope.launch {
                val ready = try {
                    Translators.modelsReady()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                state.text = if (ready) "ダウンロード済み" else "未ダウンロード"
                bg.visibility = if (ready) View.GONE else View.VISIBLE
            }
        }
        (btn.parent as View).setOnClickListener {
            if (busy) return@setOnClickListener
            busy = true
            state.text = "ダウンロード中…"
            lifecycleScope.launch {
                try {
                    Translators.downloadModels()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(this@PageActivity, "ダウンロードできませんでした。ネット接続を確認してね", Toast.LENGTH_LONG).show()
                }
                busy = false
                refresh()
            }
        }
        refresh()
    }

    // ───────────── アップデート ─────────────

    private fun buildUpdate() {
        val g = Ui.group(content)
        Ui.info(g, "今のバージョン", Updater.currentVersionCode(this).toString())
        val latest = Ui.info(g, "最新", "確認中…")
        val bar = Ui.progress(g)
        val barRow = bar.parent as View
        barRow.visibility = View.GONE

        val bg = Ui.group(content)
        val btn = Ui.button(bg, "更新を確認") {}
        var pending: UpdateInfo? = null

        fun check() {
            latest.text = "確認中…"
            lifecycleScope.launch {
                when (val r = Updater.check(this@PageActivity)) {
                    is CheckResult.Available -> {
                        pending = r.info
                        latest.text = "${r.info.versionCode}（${r.info.size / 1024 / 1024}MB）"
                        btn.text = "ダウンロードしてインストール"
                    }
                    CheckResult.UpToDate -> {
                        pending = null
                        latest.text = "いまが最新です"
                        btn.text = "更新を確認"
                    }
                    is CheckResult.Error -> {
                        pending = null
                        latest.text = r.message
                        btn.text = "更新を確認"
                    }
                }
            }
        }

        (btn.parent as View).setOnClickListener {
            if (busy) return@setOnClickListener
            val info = pending
            if (info == null) {
                check()
                return@setOnClickListener
            }
            if (!Updater.canInstall(this)) {
                Toast.makeText(this, "「このアプリからのインストールを許可」をオンにして戻ってきてね", Toast.LENGTH_LONG).show()
                Updater.openInstallPermissionSettings(this)
                return@setOnClickListener
            }
            busy = true
            barRow.visibility = View.VISIBLE
            bar.progress = 0
            btn.text = "ダウンロード中…"
            lifecycleScope.launch {
                try {
                    val apk = Updater.download(this@PageActivity, info.size) { pct ->
                        bar.progress = pct * 10
                        btn.text = "ダウンロード中… $pct%"
                    }
                    btn.text = "インストール画面で「更新」を押してね"
                    Updater.install(this@PageActivity, apk)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    btn.text = "もう一度ダウンロード"
                    Toast.makeText(this@PageActivity, "ダウンロードできませんでした", Toast.LENGTH_SHORT).show()
                } finally {
                    busy = false
                    barRow.visibility = View.GONE
                }
            }
        }
        check()
    }
}
