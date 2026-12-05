package jp.mako.kohelper

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * キーボードの上に翻訳バーを出すユーザー補助サービス。
 *
 * - いつものキーボード（Samsungキーボードなど）で日本語を打つと、入力欄の文字を読み取って
 *   ML Kit（オフライン・無料）で韓国語にし、キーボードのすぐ上に表示する
 * - 「解説▼」を押すと、Workers AI で丁寧さ指定の訳文・単語解説を出す（押したときだけ通信）
 * - 「置換」で入力欄の文を韓国語に置き換える
 * - パスワード欄と、このアプリ自身の画面は読み取らない
 */
class KoOverlayService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager

    private var root: View? = null
    private var params: WindowManager.LayoutParams? = null

    private lateinit var barKorean: TextView
    private lateinit var barReading: TextView
    private lateinit var btnExplain: Button
    private lateinit var btnReplace: Button
    private lateinit var panelScroll: ScrollView
    private lateinit var panelBack: TextView
    private lateinit var panelCompare: View
    private lateinit var panelMlkit: TextView
    private lateinit var panelGrammar: TextView
    private lateinit var panelWords: LinearLayout
    private lateinit var panelStatus: TextView
    private lateinit var politenessGroup: MaterialButtonToggleGroup

    private var targetNode: AccessibilityNodeInfo? = null
    private var currentText = ""
    private var dismissedText: String? = null
    private var mlKorean: String? = null
    private var aiKorean: String? = null
    private var expanded = false
    private var imeTop = -1
    /** 入力欄の上端（画面座標）。わからないときは -1 */
    private var fieldTop = -1

    private var mlJob: Job? = null
    private var aiJob: Job? = null
    private var backJob: Job? = null

    private val japanese = Regex("[\\u3040-\\u30ff\\u3400-\\u9fff]")

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        scope.cancel()
        removeOverlay()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (!Prefs.overlayEnabled(this)) {
            removeOverlay()
            return
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> handleInput(event)

            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> refreshKeyboardPosition()
        }
    }

    // ───────────── 入力の読み取り ─────────────

    private fun handleInput(event: AccessibilityEvent) {
        if (event.packageName?.toString() == packageName) return
        val node = event.source ?: return
        if (!node.isEditable || node.isPassword) {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) hideOverlay()
            return
        }
        val text = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        targetNode = node
        val r = Rect()
        node.getBoundsInScreen(r)
        fieldTop = if (r.height() > 0) r.top else -1
        onTextChanged(text.trim())
    }

    private fun onTextChanged(text: String) {
        if (text == currentText && root?.visibility == View.VISIBLE) return
        currentText = text
        aiKorean = null
        aiJob?.cancel()

        if (text.isEmpty() || !japanese.containsMatchIn(text)) {
            hideOverlay()
            return
        }
        if (text == dismissedText) return
        dismissedText = null

        refreshKeyboardPosition()
        if (imeTop < 0) return
        showOverlay()
        if (mlKorean == null) barKorean.text = "…"

        // 打つたびに訳すと重いので、手が止まって少ししてから訳す
        mlJob?.cancel()
        mlJob = scope.launch {
            delay(350)
            try {
                val ko = Translators.toKorean(text)
                if (text == currentText) {
                    mlKorean = ko
                    render()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                barKorean.text = "（翻訳データを準備中…アプリを開いてダウンロードしてね）"
            }
        }

        // 解説を開いているときは、手が止まったら解説も更新する
        if (expanded) {
            panelStatus.text = "入力が止まったら解説を更新します…"
            aiJob = scope.launch {
                delay(1500)
                requestAi()
            }
        }
    }

    // ───────────── キーボードの位置 ─────────────

    private fun refreshKeyboardPosition() {
        val ime = try {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (e: Exception) {
            null
        }
        if (ime == null) {
            imeTop = -1
            hideOverlay()
            return
        }
        val r = Rect()
        ime.getBoundsInScreen(r)
        imeTop = r.top
        applyPosition()
    }

    private fun screenHeight(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.heightPixels
        }
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * バーの位置を決める（画面の上からの絶対位置）。
     * - 入力欄の上にスペースがあれば、入力欄のすぐ上
     * - なければ、キーボードのすぐ上
     * - ⇅ で「画面の上」モードにしているときは、ステータスバーの下
     */
    private fun applyPosition() {
        val view = root ?: return
        val p = params ?: return
        val minTop = statusBarHeight()
        val barH = if (view.height > 0) view.height else dp(60)
        p.gravity = Gravity.TOP or Gravity.START
        p.y = if (Prefs.overlayAtTop(this)) {
            minTop
        } else {
            val anchor = if (fieldTop > 0 && (imeTop < 0 || fieldTop < imeTop) && fieldTop - barH >= minTop) {
                fieldTop
            } else {
                imeTop
            }
            (anchor - barH).coerceAtLeast(minTop)
        }
        try {
            wm.updateViewLayout(view, p)
        } catch (e: Exception) {
            // 表示されていないときは無視
        }
    }

    // ───────────── バーの表示 ─────────────

    private fun ensureOverlay() {
        if (root != null) return
        val ctx = ContextThemeWrapper(this, R.style.Theme_KoHelper)
        val view = LayoutInflater.from(ctx).inflate(R.layout.overlay_bar, null)

        barKorean = view.findViewById(R.id.barKorean)
        barReading = view.findViewById(R.id.barReading)
        btnExplain = view.findViewById(R.id.btnExplain)
        btnReplace = view.findViewById(R.id.btnReplace)
        panelScroll = view.findViewById(R.id.panelScroll)
        panelBack = view.findViewById(R.id.panelBack)
        panelCompare = view.findViewById(R.id.panelCompare)
        panelMlkit = view.findViewById(R.id.panelMlkit)
        panelGrammar = view.findViewById(R.id.panelGrammar)
        panelWords = view.findViewById(R.id.panelWords)
        panelStatus = view.findViewById(R.id.panelStatus)
        politenessGroup = view.findViewById(R.id.politenessGroup)

        btnExplain.setOnClickListener { toggleExpanded() }
        btnReplace.setOnClickListener { replaceText() }
        view.findViewById<Button>(R.id.btnMove).setOnClickListener {
            Prefs.setOverlayAtTop(this, !Prefs.overlayAtTop(this))
            applyPosition()
        }
        view.findViewById<Button>(R.id.btnClose).setOnClickListener {
            // 今の文が変わるまで隠す
            dismissedText = currentText
            hideOverlay()
        }

        politenessGroup.check(
            when (Prefs.politeness(this)) {
                Politeness.HAEYO -> R.id.btnHaeyo
                Politeness.HAMNIDA -> R.id.btnHamnida
                Politeness.BANMAL -> R.id.btnBanmal
            }
        )
        politenessGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val p = when (checkedId) {
                R.id.btnHamnida -> Politeness.HAMNIDA
                R.id.btnBanmal -> Politeness.BANMAL
                else -> Politeness.HAEYO
            }
            if (p != Prefs.politeness(this)) {
                Prefs.savePoliteness(this, p)
                aiKorean = null
                if (expanded) {
                    aiJob?.cancel()
                    aiJob = scope.launch { requestAi() }
                }
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // フォーカスを取らない：文字入力はそのまま元のアプリとキーボードに届く
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        view.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) applyPosition()
        }
        try {
            wm.addView(view, lp)
            root = view
            params = lp
            applyPosition()
        } catch (e: Exception) {
            root = null
            params = null
        }
    }

    private fun showOverlay() {
        ensureOverlay()
        root?.visibility = View.VISIBLE
    }

    private fun hideOverlay() {
        root?.visibility = View.GONE
        if (expanded) setExpanded(false)
        mlKorean = null
        aiKorean = null
    }

    private fun removeOverlay() {
        val view = root ?: return
        try {
            wm.removeView(view)
        } catch (e: Exception) {
            // すでに消えている
        }
        root = null
        params = null
        expanded = false
    }

    private fun toggleExpanded() {
        setExpanded(!expanded)
        if (expanded) {
            aiJob?.cancel()
            aiJob = scope.launch { requestAi() }
        }
    }

    private fun setExpanded(open: Boolean) {
        if (root == null) return
        expanded = open
        btnExplain.text = if (open) "閉じる▲" else "解説▼"
        panelScroll.visibility = if (open) View.VISIBLE else View.GONE
        if (open) {
            panelScroll.layoutParams = panelScroll.layoutParams.apply {
                height = (screenHeight() * 0.36).toInt()
            }
        } else {
            clearPanel()
        }
    }

    private fun clearPanel() {
        panelGrammar.visibility = View.GONE
        panelCompare.visibility = View.GONE
        panelWords.removeAllViews()
        panelStatus.text = ""
        panelBack.text = "…"
    }

    /** バーと（開いていれば）解説パネルを今の状態で描き直す */
    private fun render() {
        if (root == null) return
        val ko = aiKorean ?: mlKorean
        barKorean.text = ko ?: "…"
        if (ko != null && HangulKana.hasHangul(ko)) {
            barReading.text = HangulKana.toKatakana(ko)
            barReading.visibility = View.VISIBLE
        } else {
            barReading.visibility = View.GONE
        }
        btnReplace.isEnabled = ko != null && targetNode != null
        if (!expanded) return

        val ml = mlKorean
        val ai = aiKorean
        val showCompare = ai != null && ml != null && normalize(ml) != normalize(ai)
        panelCompare.visibility = if (showCompare) View.VISIBLE else View.GONE
        if (showCompare) panelMlkit.text = ml

        if (ko != null) {
            backJob?.cancel()
            backJob = scope.launch {
                panelBack.text = try {
                    Translators.toJapanese(ko)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "（訳し戻しできませんでした）"
                }
            }
        }
    }

    // ───────────── AIの解説 ─────────────

    private suspend fun requestAi() {
        val text = currentText
        if (text.isEmpty() || root == null) return
        val politeness = Prefs.politeness(this)
        panelStatus.text = "${politeness.label}で単語解説を作成中…"
        panelWords.removeAllViews()
        panelGrammar.visibility = View.GONE

        when (val result = ExplainClient.explain(this, text, politeness)) {
            is ExplainResult.Ok -> {
                if (text != currentText) return
                aiKorean = result.explanation.korean
                WordViews.fill(panelWords, result.explanation.words, text, result.explanation.korean)
                val g = result.explanation.grammar
                panelGrammar.text = "💡 $g"
                panelGrammar.visibility = if (g.isBlank()) View.GONE else View.VISIBLE
                panelStatus.text = "※AI翻訳は目安です"
                render()
            }
            is ExplainResult.Error -> {
                panelStatus.text = result.message
                render()
            }
        }
    }

    // ───────────── 置き換え ─────────────

    private fun replaceText() {
        val node = targetNode ?: return
        val ko = aiKorean ?: mlKorean ?: return
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, ko)
        }
        val ok = try {
            node.refresh()
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (e: Exception) {
            false
        }
        if (ok) {
            History.add(this, currentText, ko)
            hideOverlay()
        } else {
            Toast.makeText(this, "この入力欄は置き換えできませんでした。長押しで選んで「韓国語に訳す」を使ってね", Toast.LENGTH_LONG).show()
        }
    }

    private fun normalize(s: String) = s.replace(Regex("[\\s.,!?。、！？]"), "")
}
