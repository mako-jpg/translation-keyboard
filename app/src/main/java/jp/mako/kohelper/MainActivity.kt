package jp.mako.kohelper

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 設定・お試し・履歴の画面 */
class MainActivity : AppCompatActivity() {

    private lateinit var modelStatus: TextView
    private lateinit var btnDownload: Button
    private lateinit var historyText: TextView
    private lateinit var overlayStatus: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateProgress: ProgressBar
    private lateinit var btnUpdate: Button
    private var pendingUpdate: UpdateInfo? = null
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelStatus = findViewById(R.id.modelStatus)
        btnDownload = findViewById(R.id.btnDownload)
        historyText = findViewById(R.id.historyText)
        overlayStatus = findViewById(R.id.overlayStatus)
        updateStatus = findViewById(R.id.updateStatus)
        updateProgress = findViewById(R.id.updateProgress)
        btnUpdate = findViewById(R.id.btnUpdate)
        findViewById<Button>(R.id.btnFavorites).setOnClickListener {
            startActivity(Intent(this, FavoritesActivity::class.java))
        }
        btnUpdate.setOnClickListener {
            val info = pendingUpdate
            if (info == null) checkUpdate() else downloadAndInstall(info)
        }

        val switchOverlay = findViewById<SwitchMaterial>(R.id.switchOverlay)
        switchOverlay.isChecked = Prefs.overlayEnabled(this)
        switchOverlay.setOnCheckedChangeListener { _, on -> Prefs.setOverlayEnabled(this, on) }

        findViewById<Button>(R.id.btnOverlaySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnAppInfo).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            )
        }

        val editUrl = findViewById<EditText>(R.id.editUrl)
        val editToken = findViewById<EditText>(R.id.editToken)
        editUrl.setText(Prefs.workerUrl(this))
        editToken.setText(Prefs.token(this))

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            val url = editUrl.text.toString().trim()
            if (url.isNotEmpty() && !url.startsWith("https://")) {
                Toast.makeText(this, "URLは https:// から入れてください", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Prefs.saveConnection(this, url, editToken.text.toString())
            Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
        }

        btnDownload.setOnClickListener { downloadModels() }

        val editTry = findViewById<EditText>(R.id.editTry)
        findViewById<Button>(R.id.btnTry).setOnClickListener {
            val text = editTry.text.toString().trim()
            if (text.isEmpty()) {
                Toast.makeText(this, "日本語を入れてください", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(
                    Intent(this, TranslateActivity::class.java)
                        .putExtra(TranslateActivity.EXTRA_TEXT, text)
                )
            }
        }

        findViewById<Button>(R.id.btnClearHistory).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("履歴をすべて消しますか？")
                .setPositiveButton("消す") { _, _ ->
                    History.clear(this)
                    showHistory()
                }
                .setNegativeButton("やめる", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshModelStatus()
        refreshOverlayStatus()
        refreshUsage()
        showHistory()
        findViewById<Button>(R.id.btnFavorites).text = "⭐ 保存した単語（${Favorites.count(this)}語）"
        if (!updating) checkUpdate()
    }

    // ───────────── 今日のAI無料枠 ─────────────

    private fun refreshUsage() {
        val bar = findViewById<ProgressBar>(R.id.usageBar)
        val text = findViewById<TextView>(R.id.usageText)
        val note = findViewById<TextView>(R.id.usageNote)
        lifecycleScope.launch {
            val u = UsageClient.fetch(this@MainActivity)
            if (u == null) {
                text.text = "取得できませんでした（WorkerのURL・合言葉を確認してね）"
                note.text = ""
                bar.progress = 0
                return@launch
            }
            // 1回（訳文＋単語解説）≒ 30ニューロンとして回数に直す
            val perUse = 30.0
            val totalTimes = (u.limit / perUse).toInt()
            val leftTimes = ((u.limit - u.used) / perUse).toInt().coerceAtLeast(0)
            val usedTimes = (totalTimes - leftTimes).coerceAtLeast(0)
            bar.progress = ((u.used / u.limit) * 1000).toInt().coerceIn(0, 1000)
            text.text = if (leftTimes == 0) {
                "⛔ 今日のAI翻訳は上限に達しました（${u.resetAtJst}にリセット）"
            } else {
                "今日のAI翻訳：あと約${leftTimes}回（${usedTimes}／約${totalTimes}回）"
            }
            note.text = "1回＝訳文＋単語解説。上限に達したら${u.resetAtJst}まではオフライン翻訳だけになって、課金はされないよ。"
        }
    }

    // ───────────── アップデート ─────────────

    private fun checkUpdate() {
        updateStatus.text = "アップデートを確認中…（今のバージョン ${Updater.currentVersionCode(this)}）"
        btnUpdate.isEnabled = false
        lifecycleScope.launch {
            when (val r = Updater.check(this@MainActivity)) {
                is CheckResult.Available -> {
                    pendingUpdate = r.info
                    val mb = r.info.size / 1024 / 1024
                    updateStatus.text = "🆕 新しい版があります（${r.info.title}・${mb}MB）"
                    btnUpdate.text = "ダウンロードしてインストール"
                }
                CheckResult.UpToDate -> {
                    pendingUpdate = null
                    updateStatus.text = "✅ 最新版です（バージョン ${Updater.currentVersionCode(this@MainActivity)}）"
                    btnUpdate.text = "更新を確認"
                }
                is CheckResult.Error -> {
                    pendingUpdate = null
                    updateStatus.text = r.message
                    btnUpdate.text = "更新を確認"
                }
            }
            btnUpdate.isEnabled = true
        }
    }

    private fun downloadAndInstall(info: UpdateInfo) {
        if (!Updater.canInstall(this)) {
            Toast.makeText(this, "「このアプリからのインストールを許可」をオンにして戻ってきてね", Toast.LENGTH_LONG).show()
            Updater.openInstallPermissionSettings(this)
            return
        }
        updating = true
        btnUpdate.isEnabled = false
        updateProgress.progress = 0
        updateProgress.visibility = View.VISIBLE
        updateStatus.text = "ダウンロード中…"
        lifecycleScope.launch {
            try {
                val apk = Updater.download(this@MainActivity, info.size) { pct ->
                    updateProgress.progress = pct
                    updateStatus.text = "ダウンロード中… $pct%"
                }
                updateStatus.text = "インストール画面で「更新」を押してね"
                Updater.install(this@MainActivity, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateStatus.text = "ダウンロードに失敗しました。もう一度試してね。"
            } finally {
                updating = false
                updateProgress.visibility = View.GONE
                btnUpdate.isEnabled = true
            }
        }
    }

    /** ユーザー補助（翻訳バー）がオンになっているか */
    private fun refreshOverlayStatus() {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')
            ?.mapNotNull { ComponentName.unflattenFromString(it) }
            ?.any { it.packageName == packageName && it.className == KoOverlayService::class.java.name }
            ?: false
        overlayStatus.text = if (enabled) "✅ オンになっています。どのアプリでも日本語を打つと、キーボードの上に訳が出ます。"
        else "まだオフです。下のボタンから設定でオンにしてね。"
    }

    private fun refreshModelStatus() {
        lifecycleScope.launch {
            val ready = try {
                Translators.modelsReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            modelStatus.text = if (ready) "✅ ダウンロード済み（オフラインで翻訳できます）"
            else "まだです。Wi-Fiのときにダウンロードしておくと、初回がスムーズです。"
            btnDownload.isEnabled = !ready
        }
    }

    private fun downloadModels() {
        btnDownload.isEnabled = false
        modelStatus.text = "ダウンロード中…（日本語・韓国語あわせて60MBほど）"
        lifecycleScope.launch {
            try {
                Translators.downloadModels()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "ダウンロードに失敗しました。ネット接続を確認してください。", Toast.LENGTH_LONG).show()
            }
            refreshModelStatus()
        }
    }

    private fun showHistory() {
        val items = History.list(this).take(30)
        historyText.text = if (items.isEmpty()) "まだありません"
        else items.joinToString("\n\n") { "${it.ja}\n→ ${it.ko}" }
    }
}
