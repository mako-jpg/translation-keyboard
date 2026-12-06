package jp.mako.kohelper

import android.accessibilityservice.AccessibilityService
import android.content.res.ColorStateList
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
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
 * 流れ（手が止まるたび）：
 *  1. ML Kit（オフライン）の訳を薄い色で仮表示 … すぐ出るけど精度は低め
 *  2. AI（Workers AI）の訳文を取って、濃い色で置き換え … これがメイン
 *  3. そのまま裏で単語解説も先に作っておく … 「解説▼」を押したらすぐ見られる
 *
 * パスワード欄と、このアプリ自身の画面は読み取らない。
 */
class KoOverlayService : AccessibilityService() {

    companion object {
        /** 端末の設定で、このユーザー補助がオンになっているか */
        fun isEnabled(ctx: android.content.Context): Boolean =
            android.provider.Settings.Secure.getString(
                ctx.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )?.split(':')
                ?.mapNotNull { android.content.ComponentName.unflattenFromString(it) }
                ?.any { it.packageName == ctx.packageName && it.className == KoOverlayService::class.java.name }
                ?: false
    }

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
    private var strongColor: ColorStateList? = null
    private var weakColor = 0

    private var targetNode: AccessibilityNodeInfo? = null
    private var currentText = ""
    private var dismissedText: String? = null
    private var mlKorean: String? = null
    private var aiKorean: String? = null
    private var aiError: String? = null
    /** ひとつ前のAI訳。訳し直している間はこれを薄い色で出しておく（精度の低いオフライン訳より正確なので） */
    private var lastAiKorean: String? = null
    private var expanded = false

    private var imeTop = -1
    /** 入力欄の位置（画面座標）。わからないときは空 */
    private val fieldRect = Rect()

    private var mlJob: Job? = null
    private var aiJob: Job? = null
    private var backJob: Job? = null

    /** 先読みした解説（文と丁寧さが同じなら使い回す） */
    private var explainKey: String? = null
    private var explainResult: CompletableDeferred<ExplainResult>? = null

    /** これより長い文では、オフライン訳を仮表示しない */
    private val SHORT_TEXT = 20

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
        updateFieldRect(node)
        onTextChanged(text.trim())
    }

    /**
     * バーの幅の基準にする「入力欄の枠」を決める。
     * 文字が入る部分だけでなく、😊ボタンなどを含む枠（すぐ外側の親）が同じくらいの高さなら、そちらに合わせる。
     */
    private fun updateFieldRect(node: AccessibilityNodeInfo) {
        val r = Rect()
        node.getBoundsInScreen(r)
        fieldRect.set(r)
        val parent = try {
            node.parent
        } catch (e: Exception) {
            null
        } ?: return
        val pr = Rect()
        parent.getBoundsInScreen(pr)
        if (pr.contains(r) && pr.width() > r.width() && pr.height() <= r.height() + dp(40)) {
            fieldRect.set(pr)
        }
    }

    private fun onTextChanged(text: String) {
        if (text == currentText && root?.visibility == View.VISIBLE) {
            applyPosition()
            return
        }
        currentText = text
        aiKorean = null
        aiError = null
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
        render()

        // ① オフライン訳（仮表示）
        mlJob?.cancel()
        mlJob = scope.launch {
            delay(250)
            try {
                val ko = Translators.toKorean(text)
                if (text == currentText) {
                    mlKorean = ko
                    render()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // オフライン訳がなくてもAI訳で表示できる
            }
        }

        // ② AI訳 → ③ 解説の先読み。手が止まってから始める
        aiJob = scope.launch {
            delay(600)
            fetchAi(text)
        }
    }

    /** AI訳を取り、そのまま解説も先読みする */
    private suspend fun fetchAi(text: String) {
        val politeness = Prefs.politeness(this)
        when (val t = ExplainClient.translate(this, text, politeness)) {
            is TranslateResult.Ok -> {
                if (text != currentText) return
                aiKorean = t.korean
                lastAiKorean = t.korean
                aiError = null
                render()
                prefetchExplanation(text, politeness, t.korean)
            }
            is TranslateResult.Error -> {
                if (text != currentText) return
                aiError = t.message
                render()
            }
        }
    }

    private fun keyOf(text: String, p: Politeness) = "${p.key}|$text"

    /** 解説を裏で作っておく。もう作っている／作ったものがあれば何もしない */
    private fun prefetchExplanation(text: String, politeness: Politeness, korean: String) {
        val key = keyOf(text, politeness)
        if (explainKey == key && explainResult != null) return
        val deferred = CompletableDeferred<ExplainResult>()
        explainKey = key
        explainResult = deferred
        scope.launch {
            val r = ExplainClient.explain(this@KoOverlayService, text, politeness, korean)
            deferred.complete(r)
            if (expanded && explainKey == key) showExplanation(r)
        }
        if (expanded) panelStatus.text = "単語解説を作成中…"
    }

    // ───────────── キーボードと入力欄の位置 ─────────────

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
     * バーの位置と幅を決める（画面座標）。
     * - 幅：入力欄と同じ左右の端にそろえる（狭すぎる欄なら画面幅）
     * - 高さ：入力欄の上にスペースがあれば入力欄のすぐ上、なければキーボードのすぐ上
     * - ⇅ で「画面の上」モードにしているときは、ステータスバーの下
     */
    private fun applyPosition() {
        val view = root ?: return
        val p = params ?: return
        val minTop = statusBarHeight()
        val barH = if (view.height > 0) view.height else dp(64)

        p.gravity = Gravity.TOP or Gravity.START
        if (fieldRect.width() >= dp(160)) {
            p.x = fieldRect.left
            p.width = fieldRect.width()
        } else {
            p.x = 0
            p.width = WindowManager.LayoutParams.MATCH_PARENT
        }

        val fieldTop = fieldRect.top
        p.y = if (Prefs.overlayAtTop(this)) {
            minTop
        } else {
            val anchor = if (fieldRect.height() > 0 && (imeTop < 0 || fieldTop < imeTop) && fieldTop - barH >= minTop) {
                fieldTop
            } else {
                imeTop
            }
            (anchor - barH - dp(2)).coerceAtLeast(minTop)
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
        strongColor = barKorean.textColors
        weakColor = ContextCompat.getColor(this, R.color.muted)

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
                // 丁寧さを変えたら訳し直す（解説も作り直し）
                aiKorean = null
                clearPanel()
                if (expanded) panelStatus.text = "${p.label}で訳し直し中…"
                render()
                aiJob?.cancel()
                val text = currentText
                aiJob = scope.launch { fetchAi(text) }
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
        aiError = null
        lastAiKorean = null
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
        if (!expanded) return
        val text = currentText
        val politeness = Prefs.politeness(this)
        val key = keyOf(text, politeness)
        val pending = explainResult
        when {
            // 先読み済み or 作成中 → それを待つだけ
            explainKey == key && pending != null -> {
                if (!pending.isCompleted) panelStatus.text = "単語解説を作成中…（もうすぐ）"
                scope.launch {
                    val r = pending.await()
                    if (expanded && explainKey == key) showExplanation(r)
                }
            }
            // AI訳はあるのに解説がまだ → 今から作る
            aiKorean != null -> prefetchExplanation(text, politeness, aiKorean!!)
            // AI訳もまだ → 訳が来たら自動で先読みされる
            else -> panelStatus.text = aiError ?: "訳を作成中…"
        }
        render()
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
        if (root == null) return
        panelGrammar.visibility = View.GONE
        panelCompare.visibility = View.GONE
        panelWords.removeAllViews()
        panelStatus.text = ""
        panelBack.text = "…"
    }

    private fun showExplanation(r: ExplainResult) {
        if (root == null) return
        when (r) {
            is ExplainResult.Ok -> {
                WordViews.fill(panelWords, r.explanation.words, currentText, r.explanation.korean)
                val g = r.explanation.grammar
                panelGrammar.text = "💡 $g"
                panelGrammar.visibility = if (g.isBlank()) View.GONE else View.VISIBLE
                panelStatus.text = "※AI翻訳は目安です。☆で単語を保存できます"
            }
            is ExplainResult.Error -> panelStatus.text = r.message
        }
    }

    /** バーと（開いていれば）解説パネルを今の状態で描き直す */
    private fun render() {
        if (root == null) return
        val ai = aiKorean
        val ml = mlKorean
        val last = lastAiKorean
        // オフライン訳は短い文のときだけ仮に出す（長い文だと崩れやすい）。AIが使えないときは長くても出す
        val showMl = ml != null && (aiError != null || (last == null && currentText.length <= SHORT_TEXT))
        when {
            ai != null -> {
                barKorean.text = ai
                strongColor?.let { barKorean.setTextColor(it) }
            }
            showMl -> {
                barKorean.text = ml
                barKorean.setTextColor(weakColor)
            }
            last != null -> {
                // 訳し直している間は、ひとつ前のAI訳を薄い色で
                barKorean.text = last
                barKorean.setTextColor(weakColor)
            }
            else -> {
                barKorean.text = "…"
                barKorean.setTextColor(weakColor)
            }
        }
        // 置き換えに使うのは、今の文のAI訳か、AIが使えないときのオフライン訳だけ
        val ko = ai ?: if (aiError != null) ml else null
        when {
            ai != null && HangulKana.hasHangul(ai) -> {
                barReading.text = HangulKana.toKatakana(ai)
                barReading.visibility = View.VISIBLE
            }
            aiError != null -> {
                barReading.text = aiError
                barReading.visibility = View.VISIBLE
            }
            else -> {
                barReading.text = "AIで訳しています…"
                barReading.visibility = View.VISIBLE
            }
        }
        btnReplace.isEnabled = ko != null && targetNode != null
        if (!expanded) return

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

    // ───────────── 置き換え ─────────────

    private fun replaceText() {
        val node = targetNode ?: return
        val ko = aiKorean ?: (if (aiError != null) mlKorean else null) ?: run {
            Toast.makeText(this, "AIが訳し終わるまで少し待ってね", Toast.LENGTH_SHORT).show()
            return
        }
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
