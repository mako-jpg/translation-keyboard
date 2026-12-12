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
        const val STUDY = "study"
        const val SENTENCES = "sentences"

        private val TITLES = mapOf(
            BAR to "翻訳バー",
            USAGE to "今日のAI翻訳",
            HISTORY to "最近訳した文",
            TRY to "ためしに訳す",
            CONNECTION to "接続先",
            OFFLINE to "オフライン翻訳",
            UPDATE to "アップデート",
            STUDY to "学習",
            SENTENCES to "保存した文",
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
            STUDY -> buildStudy()
            SENTENCES -> buildSentences()
        }
    }

    // ───────────── 翻訳バー ─────────────

    private fun buildBar() {
        val enabled = KoOverlayService.isEnabled(this)
        Ui.group(content).also { g ->
            Ui.switch(g, "表示する", enabled && Prefs.overlayEnabled(this)) { on ->
                Prefs.setOverlayEnabled(this, on)
                if (on && !KoOverlayService.isEnabled(this)) showDisclosure()
            }
            Ui.segmented(g, "位置", listOf("入力欄の上", "画面の上"), if (Prefs.overlayAtTop(this)) 1 else 0) {
                Prefs.setOverlayAtTop(this, it == 1)
            }
            Ui.link(g, "言い方", Prefs.toneLabel(this)) { chooseTone() }
            Ui.segmented(g, "読み", ReadingStyle.entries.map { it.label }, Prefs.readingStyle(this).ordinal) {
                Prefs.saveReadingStyle(this, ReadingStyle.entries[it])
            }
        }
        Ui.group(content).also { g ->
            val excluded = Prefs.excludedApps(this)
            Ui.link(g, "出さないアプリ", "${excluded.size}個") {
                if (excluded.isEmpty()) {
                    Toast.makeText(this, "翻訳バーの✕を長押しすると、そのアプリでは出さないようにできるよ", Toast.LENGTH_LONG).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("出さないアプリ")
                        .setItems(excluded.map { appName(it) }.toTypedArray(), null)
                        .setPositiveButton("すべて戻す") { _, _ ->
                            Prefs.clearExcludedApps(this)
                            onResume()
                        }
                        .setNegativeButton("閉じる", null)
                        .show()
                }
            }
        }
        Ui.group(content).also { g ->
            Ui.link(g, "ユーザー補助", if (enabled) "オン" else "オフ") {
                if (enabled) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else showDisclosure()
            }
            if (!enabled) {
                Ui.link(g, "制限付き設定を許可") {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }
        }
    }

    /** オンにする前に、何を読んでどこに送るかを見せる */
    private fun showDisclosure() {
        AlertDialog.Builder(this)
            .setTitle("翻訳バーについて")
            .setMessage(R.string.overlay_disclosure)
            .setPositiveButton("設定を開く") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("やめる") { _, _ ->
                Prefs.setOverlayEnabled(this, false)
                onResume()
            }
            .show()
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    /** 言い方を選ぶ（自分の言い方は文字で書く） */
    private fun chooseTone() {
        val items = Politeness.entries.map {
            if (it == Politeness.CUSTOM && Prefs.customTone(this).isNotBlank()) "自分の言い方：${Prefs.customTone(this)}" else it.label
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("言い方")
            .setSingleChoiceItems(items, Prefs.politeness(this).ordinal) { d, which ->
                d.dismiss()
                val p = Politeness.entries[which]
                if (p == Politeness.CUSTOM) editCustomTone() else {
                    Prefs.savePoliteness(this, p)
                    onResume()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun editCustomTone() {
        val input = android.widget.EditText(this).apply {
            setText(Prefs.customTone(this@PageActivity))
            hint = "例：年上の友達に、少しくだけた感じで"
            setSingleLine(true)
        }
        val box = LinearLayout(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
            addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("自分の言い方")
            .setView(box)
            .setPositiveButton("使う") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) {
                    Prefs.saveCustomTone(this, t)
                    Prefs.savePoliteness(this, Politeness.CUSTOM)
                }
                onResume()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ───────────── 学習 ─────────────

    private fun buildStudy() {
        val sentences = Sentences.list(this)
        val days = StudyDays.thisWeek(this)

        Ui.group(content).also { g ->
            Ui.info(g, "今週", "${days.count { it }}日")
            Ui.custom(g, weekRow(days))
        }
        Ui.group(content).also { g ->
            val left = sentences.count { !it.mastered }
            val btn = Ui.button(g, if (sentences.isEmpty()) "復習する" else "復習する（${if (left > 0) left else sentences.size}文）") {}
            (btn.parent as View).setOnClickListener {
                if (sentences.isEmpty()) {
                    Toast.makeText(this, "翻訳バーの🔖で文を保存すると、ここで復習できるよ", Toast.LENGTH_LONG).show()
                } else {
                    startActivity(Intent(this, ReviewActivity::class.java))
                }
            }
        }
        Ui.group(content).also { g ->
            Ui.link(g, "保存した文", "${sentences.size}文") {
                startActivity(Intent(this, PageActivity::class.java).putExtra(EXTRA_PAGE, SENTENCES))
            }
            Ui.link(g, "覚えた文", "${sentences.count { it.mastered }}文") {
                startActivity(Intent(this, PageActivity::class.java).putExtra(EXTRA_PAGE, SENTENCES))
            }
            Ui.link(g, "保存した単語", "${Favorites.count(this)}語") {
                startActivity(Intent(this, FavoritesActivity::class.java))
            }
        }
    }

    /** 月〜日の7つの丸。訳した・保存した日は青緑 */
    private fun weekRow(days: List<Boolean>): View {
        val ctx = this
        val labels = listOf("月", "火", "水", "木", "金", "土", "日")
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 14))
            labels.forEachIndexed { i, l ->
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    addView(TextView(ctx).apply {
                        text = l
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(ContextCompat.getColor(ctx, R.color.muted))
                        gravity = android.view.Gravity.CENTER
                    })
                    addView(View(ctx).apply {
                        background = ContextCompat.getDrawable(ctx, if (days[i]) R.drawable.dot_on else R.drawable.dot_off)
                    }, LinearLayout.LayoutParams(Ui.dp(ctx, 26), Ui.dp(ctx, 26)).apply { topMargin = Ui.dp(ctx, 6) })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
    }

    // ───────────── 保存した文 ─────────────

    private fun buildSentences() {
        val items = Sentences.list(this)
        val g = Ui.group(content)
        if (items.isEmpty()) {
            Ui.info(g, "まだありません")
            return
        }
        items.forEach { s -> Ui.custom(g, sentenceRow(s)) }
    }

    private fun sentenceRow(s: SavedSentence): View {
        val ctx = this
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12))
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            addView(TextView(ctx).apply {
                text = if (s.mastered) "✓ ${s.ko}" else s.ko
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(ctx, if (s.mastered) R.color.brand_dark else R.color.ink))
            })
            Reading.of(ctx, s.ko)?.let { r ->
                addView(TextView(ctx).apply {
                    text = r
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.muted))
                })
            }
            if (s.ja.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = s.ja
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.muted))
                    setPadding(0, Ui.dp(ctx, 4), 0, 0)
                })
            }
            // タップで読み上げ、長押しで「覚えた」切り替え・消す
            setOnClickListener { Speaker.speak(ctx, s.ko) }
            setOnLongClickListener {
                AlertDialog.Builder(ctx)
                    .setItems(arrayOf(if (s.mastered) "まだ覚えていないにする" else "覚えたにする", "この文を消す")) { _, which ->
                        if (which == 0) Sentences.setMastered(ctx, s.ko, !s.mastered) else Sentences.remove(ctx, s.ko)
                        onResume()
                    }
                    .show()
                true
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
            Reading.of(ctx, h.ko)?.let { r ->
                addView(TextView(ctx).apply {
                    text = r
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
            busy = true
            barRow.visibility = View.VISIBLE
            bar.progress = 0
            btn.text = "ダウンロード中…"
            lifecycleScope.launch {
                try {
                    val name = Updater.download(this@PageActivity, info) { pct ->
                        bar.progress = pct * 10
                        btn.text = "ダウンロード中… $pct%"
                    }
                    btn.text = "「$name」を押してインストールしてね"
                    AlertDialog.Builder(this@PageActivity)
                        .setTitle("ダウンロードしました")
                        .setMessage("「ダウンロード」の中の\n$name\nを押して、インストールしてね。")
                        .setPositiveButton("ダウンロードを開く") { _, _ -> Updater.openDownloads(this@PageActivity) }
                        .setNegativeButton("あとで", null)
                        .show()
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
