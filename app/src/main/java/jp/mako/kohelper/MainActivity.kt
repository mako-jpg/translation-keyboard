package jp.mako.kohelper

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 設定・お試し・履歴の画面 */
class MainActivity : AppCompatActivity() {

    private lateinit var modelStatus: TextView
    private lateinit var btnDownload: Button
    private lateinit var historyText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelStatus = findViewById(R.id.modelStatus)
        btnDownload = findViewById(R.id.btnDownload)
        historyText = findViewById(R.id.historyText)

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
        showHistory()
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
