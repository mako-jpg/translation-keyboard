package jp.mako.kohelper

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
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
 * キーボードの上に翻訳バーを出すユーザー補助サービス（見た目は 킹보드 を参考）。
 *
 * 日本語を打ったとき（訳すモード）：
 *  1. 短い文はオフライン訳を薄い色で仮表示
 *  2. AI訳を取って置き換え（読みはカタカナ／ローマ字）
 *  3. 裏で単語解説も先に作っておく（📖ですぐ見られる）
 * 韓国語を打ったとき（添削モード）：
 *  手が止まったらAIが直して、直したところを赤（分かち書きは赤い「|」）で見せる。📖で理由。
 *
 * 結果をタップすると入力欄に入る。🔊読み上げ、🔖文を保存、💬言い方、✕今の文だけ隠す。
 * パスワード欄と、このアプリ自身の画面は読み取らない。
 */
class KoOverlayService : AccessibilityService() {

    companion object {
        /** 端末の設定で、このユーザー補助がオンになっているか */
        fun isEnabled(ctx: Context): Boolean =
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')
                ?.mapNotNull { ComponentName.unflattenFromString(it) }
                ?.any { it.packageName == ctx.packageName && it.className == KoOverlayService::class.java.name }
                ?: false

        /** これより長い文では、オフライン訳を仮表示しない（長いと崩れやすい） */
        private const val SHORT_TEXT = 20

        /**
         * 読み取らないアプリ（お金・銀行・パスワード・認証まわり）。
         * 名前の一部が入っていれば対象（例：「bank」「pay」）。
         */
        private val SENSITIVE_PACKAGES = listOf(
            "bank", "pay", "wallet", "card", "securities", "shoken", "credit", "finance", "money", "felica",
            "password", "passwd", "bitwarden", "1password", "onepassword", "lastpass", "keepass", "dashlane",
            "authenticator", "authy", "otp",
            "com.android.settings", "com.samsung.android.samsungpass", "com.google.android.gms",
        )

        fun isSensitiveApp(pkg: String): Boolean {
            val p = pkg.lowercase()
            return SENSITIVE_PACKAGES.any { p.contains(it) }
        }

        /** 数字・電話・メール・パスワード系の入力欄（カード番号や暗証番号など）は読まない */
        fun isSensitiveField(node: AccessibilityNodeInfo): Boolean {
            if (node.isPassword) return true
            val t = node.inputType
            val cls = t and InputType.TYPE_MASK_CLASS
            val variation = t and InputType.TYPE_MASK_VARIATION
            if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME) return true
            if (cls == InputType.TYPE_CLASS_TEXT) {
                return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_URI
            }
            return false
        }
    }

    private enum class Mode { TRANSLATE, CHECK }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager
    private lateinit var themed: Context

    private var root: View? = null
    private var params: WindowManager.LayoutParams? = null

    private lateinit var barKorean: TextView
    private lateinit var barReading: TextView
    private lateinit var btnInsert: TextView
    private lateinit var btnSave: TextView
    private lateinit var btnTone: TextView
    private lateinit var btnExplain: TextView
    private lateinit var toneRow: HorizontalScrollView
    private lateinit var toneChips: LinearLayout
    private lateinit var panelScroll: ScrollView
    private lateinit var panelSource: TextView
    private lateinit var panelResult: TextView
    private lateinit var panelReading: TextView
    private lateinit var panelBackLabel: TextView
    private lateinit var panelBack: TextView
    private lateinit var panelNotes: LinearLayout
    private lateinit var panelGrammar: TextView
    private lateinit var panelWords: LinearLayout
    private lateinit var panelStatus: TextView

    private var inkColor = 0
    private var weakColor = 0
    private var redColor = 0

    private var targetNode: AccessibilityNodeInfo? = null
    private var currentPackage = ""
    private var currentText = ""
    private var mode = Mode.TRANSLATE
    private var dismissedText: String? = null
    private var expanded = false

    // 訳すモード
    private var mlKorean: String? = null
    private var aiKorean: String? = null
    private var lastAiKorean: String? = null
    private var aiError: String? = null

    // 添削モード
    private var check: SpellResult.Ok? = null

    private var imeTop = -1
    private val fieldRect = Rect()

    private var mlJob: Job? = null
    private var aiJob: Job? = null
    private var backJob: Job? = null

    /** 先読みした解説（文と言い方が同じなら使い回す） */
    private var explainKey: String? = null
    private var explainResult: CompletableDeferred<ExplainResult>? = null

    private val japanese = Regex("[\\u3040-\\u30ff\\u3400-\\u9fff]")
    private val hangul = Regex("[\\uAC00-\\uD7A3]")

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        themed = ContextThemeWrapper(this, R.style.Theme_KoHelper)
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
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        // お金・パスワードまわりのアプリと、自分で外したアプリでは何も読まない
        if (isSensitiveApp(pkg) || pkg in Prefs.excludedApps(this)) {
            hideOverlay()
            return
        }
        val node = event.source ?: return
        if (!node.isEditable || isSensitiveField(node)) {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) hideOverlay()
            return
        }
        currentPackage = pkg
        val text = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        targetNode = node
        updateFieldRect(node)
        onTextChanged(text.trim())
    }

    /** バーの幅の基準：入力欄（😊ボタンなどを含む枠が同じくらいの高さなら、そちら） */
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
        check = null
        aiJob?.cancel()

        val newMode = when {
            japanese.containsMatchIn(text) -> Mode.TRANSLATE
            hangul.containsMatchIn(text) -> Mode.CHECK
            else -> null
        }
        if (text.isEmpty() || newMode == null) {
            hideOverlay()
            return
        }
        if (text == dismissedText) return
        dismissedText = null
        if (newMode != mode) {
            mode = newMode
            mlKorean = null
            lastAiKorean = null
        }

        refreshKeyboardPosition()
        if (imeTop < 0) return
        showOverlay()
        render()

        if (mode == Mode.TRANSLATE) {
            // ① オフライン訳（短い文だけ仮表示に使う）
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
            // ② AI訳 → ③ 解説の先読み
            aiJob = scope.launch {
                delay(600)
                fetchAi(text)
            }
        } else {
            // 添削は打ち終わりを待ってから
            aiJob = scope.launch {
                delay(900)
                fetchCheck(text)
            }
        }
    }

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

    private suspend fun fetchCheck(text: String) {
        when (val r = ExplainClient.check(this, text)) {
            is SpellResult.Ok -> {
                if (text != currentText) return
                check = r
                aiError = null
                render()
            }
            is SpellResult.Error -> {
                if (text != currentText) return
                aiError = r.message
                render()
            }
        }
    }

    private fun keyOf(text: String, p: Politeness) = "${p.key}|${Prefs.customTone(this)}|$text"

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
     * バーの位置と幅（画面座標）。幅は入力欄にそろえる。
     * 高さは入力欄のすぐ上（スペースがなければキーボードのすぐ上）。「画面の上」設定ならステータスバーの下。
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
        val view = LayoutInflater.from(themed).inflate(R.layout.overlay_bar, null)

        barKorean = view.findViewById(R.id.barKorean)
        barReading = view.findViewById(R.id.barReading)
        btnInsert = view.findViewById(R.id.btnInsert)
        btnSave = view.findViewById(R.id.btnSave)
        btnTone = view.findViewById(R.id.btnTone)
        btnExplain = view.findViewById(R.id.btnExplain)
        toneRow = view.findViewById(R.id.toneRow)
        toneChips = view.findViewById(R.id.toneChips)
        panelScroll = view.findViewById(R.id.panelScroll)
        panelSource = view.findViewById(R.id.panelSource)
        panelResult = view.findViewById(R.id.panelResult)
        panelReading = view.findViewById(R.id.panelReading)
        panelBackLabel = view.findViewById(R.id.panelBackLabel)
        panelBack = view.findViewById(R.id.panelBack)
        panelNotes = view.findViewById(R.id.panelNotes)
        panelGrammar = view.findViewById(R.id.panelGrammar)
        panelWords = view.findViewById(R.id.panelWords)
        panelStatus = view.findViewById(R.id.panelStatus)
        inkColor = ContextCompat.getColor(this, R.color.ink)
        weakColor = ContextCompat.getColor(this, R.color.muted)
        redColor = ContextCompat.getColor(this, R.color.warn)

        view.findViewById<View>(R.id.barTextBox).setOnClickListener { insertResult() }
        btnInsert.setOnClickListener { insertResult() }
        view.findViewById<View>(R.id.panelResultBox).setOnClickListener { insertResult() }
        view.findViewById<View>(R.id.btnSpeak).setOnClickListener {
            val ko = resultKorean()
            if (ko == null) toast("訳ができるまで少し待ってね") else Speaker.speak(this, ko)
        }
        btnSave.setOnClickListener { toggleSave() }
        btnTone.setOnClickListener { toggleToneRow() }
        btnExplain.setOnClickListener { toggleExpanded() }
        view.findViewById<View>(R.id.btnClose).apply {
            setOnClickListener {
                dismissedText = currentText
                hideOverlay()
            }
            // 長押し：このアプリでは翻訳バーを出さない
            setOnLongClickListener {
                if (currentPackage.isNotEmpty()) {
                    Prefs.excludeApp(this@KoOverlayService, currentPackage)
                    toast("このアプリでは翻訳バーを出しません（アプリの「翻訳バー」で戻せます）")
                    hideOverlay()
                }
                true
            }
        }
        buildToneChips()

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
        if (root != null) {
            toneRow.visibility = View.GONE
            paintChip(btnTone, false, R.drawable.ic_tone_s, R.drawable.ic_tone_s)
        }
        mlKorean = null
        aiKorean = null
        aiError = null
        lastAiKorean = null
        check = null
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

    // ───────────── 💬 言い方 ─────────────

    private fun buildToneChips() {
        toneChips.removeAllViews()
        val now = Prefs.politeness(this)
        val custom = Prefs.customTone(this)
        Politeness.entries.forEach { p ->
            val label = if (p == Politeness.CUSTOM && custom.isNotBlank()) "✎ $custom" else p.label
            val on = p == now
            val chip = TextView(themed).apply {
                text = label
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(if (on) ContextCompat.getColor(context, R.color.brand_dark) else inkColor)
                background = ContextCompat.getDrawable(context, if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { selectTone(p) }
                setOnLongClickListener {
                    if (p == Politeness.CUSTOM) editCustomTone()
                    true
                }
            }
            toneChips.addView(
                chip,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = dp(6) },
            )
        }
    }

    private fun selectTone(p: Politeness) {
        if (p == Politeness.CUSTOM && Prefs.customTone(this).isBlank()) {
            editCustomTone()
            return
        }
        Prefs.savePoliteness(this, p)
        buildToneChips()
        retranslate()
    }

    /** 自分の言い方を書く（バーは文字入力を受け取れないので、小さな入力ダイアログを出す） */
    private fun editCustomTone() {
        val input = EditText(themed).apply {
            setText(Prefs.customTone(this@KoOverlayService))
            hint = "例：年上の友達に、少しくだけた感じで"
            setSingleLine(true)
        }
        val box = LinearLayout(themed).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(themed)
            .setTitle("自分の言い方")
            .setView(box)
            .setPositiveButton("使う") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) {
                    Prefs.saveCustomTone(this, t)
                    Prefs.savePoliteness(this, Politeness.CUSTOM)
                    buildToneChips()
                    retranslate()
                }
            }
            .setNegativeButton("やめる", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        try {
            dialog.show()
        } catch (e: Exception) {
            toast("アプリの「翻訳バー」→「言い方」から設定してね")
        }
    }

    private fun toggleToneRow() {
        if (mode == Mode.CHECK) {
            toast("言い方は日本語から訳すときに使えます")
            return
        }
        val open = toneRow.visibility != View.VISIBLE
        toneRow.visibility = if (open) View.VISIBLE else View.GONE
        paintChip(btnTone, open, R.drawable.ic_tone_s, R.drawable.ic_tone_s)
        if (open) buildToneChips()
    }

    private fun retranslate() {
        if (mode != Mode.TRANSLATE || currentText.isEmpty()) return
        aiKorean = null
        aiError = null
        clearPanel()
        if (expanded) panelStatus.text = "${Prefs.toneLabel(this)}で訳し直し中…"
        render()
        aiJob?.cancel()
        val text = currentText
        aiJob = scope.launch { fetchAi(text) }
    }

    // ───────────── 📖 くわしく ─────────────

    private fun toggleExpanded() {
        setExpanded(!expanded)
        if (!expanded) return
        if (mode == Mode.TRANSLATE) {
            val text = currentText
            val politeness = Prefs.politeness(this)
            val key = keyOf(text, politeness)
            val pending = explainResult
            val ai = aiKorean
            when {
                explainKey == key && pending != null -> {
                    if (!pending.isCompleted) panelStatus.text = "単語解説を作成中…（もうすぐ）"
                    scope.launch {
                        val r = pending.await()
                        if (expanded && explainKey == key) showExplanation(r)
                    }
                }
                ai != null -> {
                    panelStatus.text = "単語解説を作成中…"
                    prefetchExplanation(text, politeness, ai)
                }
                else -> panelStatus.text = aiError ?: "訳を作成中…"
            }
        }
        render()
    }

    private fun setExpanded(open: Boolean) {
        if (root == null) return
        expanded = open
        paintChip(btnExplain, open, R.drawable.ic_explain_on_s, R.drawable.ic_explain_s)
        panelScroll.visibility = if (open) View.VISIBLE else View.GONE
        if (open) {
            panelScroll.layoutParams = panelScroll.layoutParams.apply {
                height = (screenHeight() * 0.38).toInt()
            }
        } else {
            clearPanel()
        }
    }

    private fun clearPanel() {
        if (root == null) return
        panelGrammar.visibility = View.GONE
        panelWords.removeAllViews()
        panelNotes.removeAllViews()
        panelStatus.text = ""
        panelBack.text = "…"
    }

    private fun showExplanation(r: ExplainResult) {
        if (root == null || mode != Mode.TRANSLATE) return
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

    /** 今の結果（入力欄に入れる・読み上げる・保存する韓国語） */
    private fun resultKorean(): String? = when (mode) {
        Mode.TRANSLATE -> aiKorean ?: if (aiError != null) mlKorean else null
        Mode.CHECK -> check?.corrected
    }

    /** バーと（開いていれば）くわしくを今の状態で描き直す */
    private fun render() {
        if (root == null) return
        if (mode == Mode.TRANSLATE) renderTranslate() else renderCheck()
        val ko = resultKorean()
        val saved = ko != null && Sentences.isSaved(this, ko)
        btnSave.text = if (saved) "保存済み" else "保存"
        btnSave.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (saved) R.drawable.ic_bookmark_on_s else R.drawable.ic_bookmark_s, 0, 0, 0,
        )
        // 置き換えは、結果ができるまで薄く
        btnInsert.text = if (mode == Mode.CHECK) "直した文にする" else "置き換え"
        btnInsert.alpha = if (ko != null) 1f else 0.4f
        btnTone.visibility = if (mode == Mode.TRANSLATE) View.VISIBLE else View.GONE
    }

    private fun renderTranslate() {
        val ai = aiKorean
        val ml = mlKorean
        val last = lastAiKorean
        val showMl = ml != null && (aiError != null || (last == null && currentText.length <= SHORT_TEXT))
        val shown: String? = ai
        when {
            ai != null -> {
                barKorean.text = ai
                barKorean.setTextColor(inkColor)
            }
            showMl -> {
                barKorean.text = ml
                barKorean.setTextColor(weakColor)
            }
            last != null -> {
                barKorean.text = last
                barKorean.setTextColor(weakColor)
            }
            else -> {
                barKorean.text = "…"
                barKorean.setTextColor(weakColor)
            }
        }
        val reading = shown?.let { Reading.of(this, it) }
        barReading.text = when {
            reading != null -> reading
            aiError != null -> aiError
            shown == null -> "AIで訳しています…"
            else -> ""
        }
        barReading.visibility = if (barReading.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (!expanded) return

        panelSource.text = currentText
        panelResult.text = shown ?: barKorean.text
        panelResult.setTextColor(if (shown != null) inkColor else weakColor)
        panelReading.text = reading.orEmpty()
        panelReading.visibility = if (reading.isNullOrEmpty()) View.GONE else View.VISIBLE
        panelBackLabel.visibility = View.VISIBLE
        panelBack.visibility = View.VISIBLE
        val ko = resultKorean()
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

    private fun renderCheck() {
        val c = check
        if (c == null) {
            barKorean.text = currentText
            barKorean.setTextColor(weakColor)
            barReading.text = aiError ?: "AIが添削しています…"
            barReading.visibility = View.VISIBLE
        } else {
            val same = c.notes.isEmpty() && c.corrected == currentText
            if (same) {
                barKorean.text = "✓ ${c.corrected}"
                barKorean.setTextColor(ContextCompat.getColor(this, R.color.brand_dark))
            } else {
                barKorean.text = Diff.highlight(currentText, c.corrected, redColor)
                barKorean.setTextColor(inkColor)
            }
            barReading.text = if (same) "正しく書けています　${c.japanese}" else c.japanese
            barReading.visibility = if (barReading.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        if (!expanded) return

        panelSource.text = currentText
        panelBackLabel.visibility = View.GONE
        panelBack.visibility = View.GONE
        panelGrammar.visibility = View.GONE
        panelWords.removeAllViews()
        panelNotes.removeAllViews()
        if (c == null) {
            panelResult.text = "…"
            panelReading.visibility = View.GONE
            panelStatus.text = aiError ?: "AIが添削しています…"
            return
        }
        panelResult.text = Diff.highlight(currentText, c.corrected, redColor)
        panelResult.setTextColor(inkColor)
        val reading = Reading.of(this, c.corrected)
        panelReading.text = listOfNotNull(reading, c.japanese.ifBlank { null }).joinToString("\n")
        panelReading.visibility = if (panelReading.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (c.notes.isEmpty()) {
            panelStatus.text = "直すところはありませんでした"
        } else {
            c.notes.forEach { n -> panelNotes.addView(noteRow(n)) }
            panelStatus.text = "※AIの添削は目安です"
        }
    }

    private fun noteRow(n: Correction): View = LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.bg_card)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
        addView(TextView(context).apply {
            text = if (n.wrong.isNotBlank()) "${n.wrong} → ${n.right}" else n.right
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(inkColor)
            setTypeface(null, Typeface.BOLD)
        })
        if (n.reason.isNotBlank()) {
            addView(TextView(context).apply {
                text = n.reason
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(weakColor)
                setPadding(0, dp(2), 0, 0)
            })
        }
    }

    // ───────────── 🔖 保存・入力欄に入れる ─────────────

    private fun toggleSave() {
        val ko = resultKorean() ?: run {
            toast("訳ができるまで少し待ってね")
            return
        }
        val ja = if (mode == Mode.CHECK) check?.japanese.orEmpty() else currentText
        val saved = Sentences.toggle(this, ja, ko)
        toast(if (saved) "文を保存しました（学習で復習できます）" else "保存を解除しました")
        render()
    }

    private fun insertResult() {
        val node = targetNode ?: return
        val ko = resultKorean() ?: run {
            toast(if (mode == Mode.CHECK) "添削が終わるまで少し待ってね" else "AIが訳し終わるまで少し待ってね")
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
            if (mode == Mode.TRANSLATE) History.add(this, currentText, ko)
            dismissedText = ko
            hideOverlay()
        } else {
            toast("この入力欄には入れられませんでした。長押しで選んで「韓国語に訳す」を使ってね")
        }
    }

    /** 文字つきボタンの「押されている」見た目 */
    private fun paintChip(chip: TextView, on: Boolean, iconOn: Int, iconOff: Int) {
        chip.background = ContextCompat.getDrawable(this, if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
        chip.setTextColor(ContextCompat.getColor(this, if (on) R.color.brand_dark else R.color.ink))
        chip.setCompoundDrawablesRelativeWithIntrinsicBounds(if (on) iconOn else iconOff, 0, 0, 0)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
