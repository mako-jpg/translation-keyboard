package jp.mako.kohelper

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelStatus = findViewById(R.id.modelStatus)
        btnDownload = findViewById(R.id.btnDownload)
        historyText = findViewById(R.id.historyText)
        overlayStatus = findViewById(R.id.overlayStatus)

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
        showHistory()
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
