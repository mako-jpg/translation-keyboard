package jp.mako.kohelper

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 文字を選んで「韓国語に訳す」を押したときに開く画面。
 *  1. ML Kit（オフライン・無料）ですぐに翻訳を出す
 *  2. Workers AI（無料枠）で、選んだ丁寧さの訳文と単語解説を出す
 *  3. 表示中の韓国語を ML Kit で日本語に訳し戻して、意味のずれをチェックできるようにする
 */
class TranslateActivity : AppCompatActivity() {

    companion object {
        /** アプリ内のお試し欄から開くときに使う */
        const val EXTRA_TEXT = "jp.mako.kohelper.TEXT"
    }

    private lateinit var sourceText: TextView
    private lateinit var koreanLabel: TextView
    private lateinit var koreanText: TextView
    private lateinit var readingText: TextView
    private lateinit var backText: TextView
    private lateinit var compareBox: View
    private lateinit var mlkitText: TextView
    private lateinit var grammarText: TextView
    private lateinit var wordsLabel: TextView
    private lateinit var wordsContainer: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var btnReplace: Button

    private var source = ""
    private var canReplace = false
    private var politeness = Politeness.HAEYO

    private var mlkitKorean: String? = null
    private var aiKorean: String? = null
    private var aiJob: Job? = null
    private var backJob: Job? = null

    /** 今いちばん上に表示している韓国語（置き換え・コピーに使う） */
    private val currentKorean: String? get() = aiKorean ?: mlkitKorean

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_translate)

        sourceText = findViewById(R.id.sourceText)
        koreanLabel = findViewById(R.id.koreanLabel)
        koreanText = findViewById(R.id.koreanText)
        readingText = findViewById(R.id.readingText)
        backText = findViewById(R.id.backText)
        compareBox = findViewById(R.id.compareBox)
        mlkitText = findViewById(R.id.mlkitText)
        grammarText = findViewById(R.id.grammarText)
        wordsLabel = findViewById(R.id.wordsLabel)
        wordsContainer = findViewById(R.id.wordsContainer)
        progress = findViewById(R.id.progress)
        statusText = findViewById(R.id.statusText)
        btnReplace = findViewById(R.id.btnReplace)

        val fromMenu = intent.action == Intent.ACTION_PROCESS_TEXT
        source = (
            if (fromMenu) intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else intent.getStringExtra(EXTRA_TEXT)
        )?.trim().orEmpty()
        // 入力欄で選んだ文字なら置き換えできる（読むだけの文章ならコピーのみ）
        canReplace = fromMenu && !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)

        if (source.isEmpty()) {
            Toast.makeText(this, "訳す文字が選ばれていません", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        sourceText.text = source
        btnReplace.visibility = if (canReplace) View.VISIBLE else View.GONE
        btnReplace.isEnabled = false

        findViewById<Button>(R.id.btnClose).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyKorean() }
        // 韓国語をタップで読み上げ、長押しで文を保存
        koreanText.setTextIsSelectable(false)
        koreanText.setOnClickListener { currentKorean?.let { Speaker.speak(this, it) } }
        koreanText.setOnLongClickListener {
            currentKorean?.let {
                val saved = Sentences.toggle(this, source, it)
                Toast.makeText(this, if (saved) "文を保存しました" else "保存を解除しました", Toast.LENGTH_SHORT).show()
            }
            true
        }
        btnReplace.setOnClickListener { replaceWithKorean() }

        setupPoliteness()
        runMlKit()
        runAi()
    }

    private fun setupPoliteness() {
        val group = findViewById<MaterialButtonToggleGroup>(R.id.politenessGroup)
        politeness = Prefs.politeness(this)
        buttonIdFor(politeness).takeIf { it != View.NO_ID }?.let { group.check(it) }
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val selected = when (checkedId) {
                R.id.btnHamnida -> Politeness.HAMNIDA
                R.id.btnBanmal -> Politeness.BANMAL
                else -> Politeness.HAEYO
            }
            if (selected != politeness) {
                politeness = selected
                Prefs.savePoliteness(this, selected)
                runAi()
            }
        }
    }

    // ここのボタンは3つの文体だけ。ビジネス・かわいく・自分の言い方のときはどれも押されていない状態
    private fun buttonIdFor(p: Politeness) = when (p) {
        Politeness.HAEYO -> R.id.btnHaeyo
        Politeness.HAMNIDA -> R.id.btnHamnida
        Politeness.BANMAL -> R.id.btnBanmal
        else -> View.NO_ID
    }

    /** ML Kit でまず翻訳（オフライン・無料） */
    private fun runMlKit() {
        lifecycleScope.launch {
            try {
                if (!Translators.modelsReady()) {
                    setStatus("翻訳データをダウンロード中…（初回だけ・各30MBほど）", busy = true)
                }
                val ko = Translators.toKorean(source)
                mlkitKorean = ko
                render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (aiKorean == null) {
                    setStatus("オフライン翻訳に失敗しました。初回はネットにつながった状態で開いてください。", busy = false)
                }
            }
        }
    }

    /** Workers AI で丁寧さを指定した訳文と単語解説を取る */
    private fun runAi() {
        aiJob?.cancel()
        aiKorean = null
        clearExplanation()
        render()
        setStatus("${Prefs.toneLabel(this)}でAI翻訳中…", busy = true)

        aiJob = lifecycleScope.launch {
            // ① 訳文だけ先に（速い）
            val korean = when (val t = ExplainClient.translate(this@TranslateActivity, source, politeness)) {
                is TranslateResult.Ok -> t.korean
                is TranslateResult.Error -> {
                    render()
                    setStatus(t.message, busy = false)
                    return@launch
                }
            }
            aiKorean = korean
            render()
            setStatus("単語解説を作成中…", busy = true)

            // ② その訳を単語に分けて解説
            when (val result = ExplainClient.explain(this@TranslateActivity, source, politeness, korean)) {
                is ExplainResult.Ok -> {
                    showExplanation(result.explanation)
                    setStatus("", busy = false)
                }
                is ExplainResult.Error -> setStatus(result.message, busy = false)
            }
        }
    }

    /** 表示中の韓国語にあわせて、見出し・比較欄・訳し戻しを更新する */
    private fun render() {
        val ko = currentKorean
        koreanLabel.text = when {
            aiKorean != null -> "韓国語（AI・${Prefs.toneLabel(this)}）　🔊タップ・🔖長押し"
            mlkitKorean != null -> "韓国語（ML Kit）"
            else -> "韓国語"
        }
        koreanText.text = ko ?: "…"
        val reading = ko?.let { Reading.of(this, it) }
        if (reading != null) {
            readingText.text = "読み：$reading"
            readingText.visibility = View.VISIBLE
        } else {
            readingText.visibility = View.GONE
        }
        btnReplace.isEnabled = ko != null

        // AIの訳とML Kitの訳が違うときだけ、比較用に並べる
        val ml = mlkitKorean
        val showCompare = aiKorean != null && ml != null && normalize(ml) != normalize(aiKorean!!)
        compareBox.visibility = if (showCompare) View.VISIBLE else View.GONE
        if (showCompare) mlkitText.text = ml

        updateBackTranslation(ko)
        if (ko != null) History.add(this, source, ko)
    }

    private var lastBackSource: String? = null

    private fun updateBackTranslation(ko: String?) {
        if (ko == null) {
            backText.text = "…"
            lastBackSource = null
            return
        }
        if (ko == lastBackSource) return
        lastBackSource = ko
        backText.text = "…"
        backJob?.cancel()
        backJob = lifecycleScope.launch {
            backText.text = try {
                Translators.toJapanese(ko)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "（訳し戻しできませんでした）"
            }
        }
    }

    private fun showExplanation(ex: Explanation) {
        if (ex.grammar.isNotBlank()) {
            grammarText.text = "💡 ${ex.grammar}"
            grammarText.visibility = View.VISIBLE
        }
        if (ex.words.isNotEmpty()) {
            wordsLabel.text = "単語の解説（☆で保存）"
            wordsLabel.visibility = View.VISIBLE
            WordViews.fill(wordsContainer, ex.words, source, ex.korean)
        }
    }

    private fun clearExplanation() {
        grammarText.visibility = View.GONE
        wordsLabel.visibility = View.GONE
        wordsContainer.removeAllViews()
    }

    private fun setStatus(message: String, busy: Boolean) {
        statusText.text = message
        statusText.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        progress.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun copyKorean() {
        val ko = currentKorean ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("韓国語", ko))
        Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show()
    }

    private fun replaceWithKorean() {
        val ko = currentKorean ?: return
        setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, ko))
        finish()
    }

    private fun normalize(s: String) = s.replace(Regex("[\\s.,!?。、！？]"), "")
}
