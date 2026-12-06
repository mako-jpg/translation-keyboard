package jp.mako.kohelper

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * ほめログの設定画面と同じ形の部品（src/components/SettingsList.tsx を Android に移したもの）。
 * - group：白い角丸の枠。中の行は細い線で区切る
 * - 行：左にラベル、右に操作。押すと開く行は右に「›」
 * - オン／オフはスイッチ、2〜3択は横並びのボタン、実行は中央寄せの1行ボタン
 */
object Ui {

    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun color(ctx: Context, id: Int) = ContextCompat.getColor(ctx, id)

    /** activity_page を使う画面の共通準備。back=true なら左上に「‹」 */
    fun setupPage(activity: Activity, title: String, back: Boolean): LinearLayout {
        activity.setContentView(R.layout.activity_page)
        val toolbar = activity.findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.title = title
        if (back) {
            toolbar.setNavigationIcon(R.drawable.ic_back)
            toolbar.setNavigationContentDescription("もどる")
            toolbar.setNavigationOnClickListener { activity.finish() }
        }
        return activity.findViewById(R.id.content)
    }

    /** 白い角丸の枠。下にすき間をあけて置く */
    fun group(parent: LinearLayout): LinearLayout {
        val ctx = parent.context
        val g = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_group)
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = ContextCompat.getDrawable(ctx, R.drawable.divider_row)
            clipToOutline = true
            elevation = dp(ctx, 1).toFloat()
        }
        parent.addView(g, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(ctx, 20)
        })
        return g
    }

    private fun baseRow(ctx: Context, clickable: Boolean): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(ctx, 52)
        setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10))
        if (clickable) {
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            isClickable = true
            isFocusable = true
        }
    }

    private fun label(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(color(ctx, R.color.ink))
    }

    private fun value(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(color(ctx, R.color.muted))
        gravity = Gravity.END
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    /** 押すと別のページを開く行。右に今の値と「›」。値を後で変えられるように TextView を返す */
    fun link(group: LinearLayout, label: String, valueText: String = "", onClick: () -> Unit): TextView {
        val ctx = group.context
        val row = baseRow(ctx, clickable = true)
        row.addView(label(ctx, label))
        val v = value(ctx, valueText).apply { setPadding(dp(ctx, 12), 0, dp(ctx, 4), 0) }
        row.addView(v, weighted())
        row.addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_chevron) })
        row.setOnClickListener { onClick() }
        group.addView(row)
        return v
    }

    /** 左にラベル、右に値（見るだけ） */
    fun info(group: LinearLayout, label: String, valueText: String = ""): TextView {
        val ctx = group.context
        val row = baseRow(ctx, clickable = false)
        row.addView(label(ctx, label))
        val v = value(ctx, valueText).apply {
            setPadding(dp(ctx, 12), 0, 0, 0)
            maxLines = 3
        }
        row.addView(v, weighted())
        group.addView(row)
        return v
    }

    /** オン／オフのスイッチ */
    fun switch(group: LinearLayout, label: String, checked: Boolean, onChange: (Boolean) -> Unit): SwitchMaterial {
        val ctx = group.context
        val row = baseRow(ctx, clickable = false)
        row.addView(label(ctx, label), weighted())
        val sw = SwitchMaterial(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        row.addView(sw)
        group.addView(row)
        return sw
    }

    /** 2〜3択の横並びボタン（グレーの枠の中で、選んだものが白くなる） */
    fun segmented(group: LinearLayout, label: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        val ctx = group.context
        val row = baseRow(ctx, clickable = false)
        row.addView(label(ctx, label))
        val seg = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_segment)
            setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2))
        }
        val items = mutableListOf<TextView>()
        fun paint(sel: Int) {
            items.forEachIndexed { i, t ->
                val on = i == sel
                t.background = if (on) ContextCompat.getDrawable(ctx, R.drawable.bg_segment_on) else null
                t.setTextColor(color(ctx, if (on) R.color.ink else R.color.muted))
                t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            }
        }
        options.forEachIndexed { i, o ->
            val t = TextView(ctx).apply {
                text = o
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                minWidth = dp(ctx, 56)
                setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
                setOnClickListener {
                    paint(i)
                    onSelect(i)
                }
            }
            items += t
            seg.addView(t)
        }
        paint(selected)
        row.addView(View(ctx), weighted())
        row.addView(seg)
        group.addView(row)
    }

    /** 文字を入れる行（右寄せ） */
    fun input(group: LinearLayout, label: String, text: String, hint: String, password: Boolean = false): EditText {
        val ctx = group.context
        val row = baseRow(ctx, clickable = false)
        row.addView(label(ctx, label))
        val e = EditText(ctx).apply {
            setText(text)
            this.hint = hint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(color(ctx, R.color.ink))
            setHintTextColor(color(ctx, R.color.muted))
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            background = null
            setSingleLine(true)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            setPadding(dp(ctx, 12), 0, 0, 0)
        }
        row.addView(e, weighted())
        group.addView(row)
        return e
    }

    /** 複数行の入力（ためしに訳す） */
    fun textArea(group: LinearLayout, hint: String): EditText {
        val ctx = group.context
        val e = EditText(ctx).apply {
            this.hint = hint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(color(ctx, R.color.ink))
            setHintTextColor(color(ctx, R.color.muted))
            background = null
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14))
        }
        group.addView(e)
        return e
    }

    /** 中央寄せの1行ボタン（消す操作は danger=true で赤字） */
    fun button(group: LinearLayout, text: String, danger: Boolean = false, onClick: () -> Unit): TextView {
        val ctx = group.context
        val row = baseRow(ctx, clickable = true).apply { gravity = Gravity.CENTER }
        val t = TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(color(ctx, if (danger) R.color.warn else R.color.brand_dark))
        }
        row.addView(t)
        row.setOnClickListener { if (row.isEnabled) onClick() }
        group.addView(row)
        return t
    }

    /** 行の中に横長のバー（無料枠・ダウンロードの進み具合） */
    fun progress(group: LinearLayout): ProgressBar {
        val ctx = group.context
        val wrap = LinearLayout(ctx).apply { setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14)) }
        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ContextCompat.getColorStateList(ctx, R.color.brand)
            progressBackgroundTintList = ContextCompat.getColorStateList(ctx, R.color.line)
        }
        wrap.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 8)))
        group.addView(wrap)
        return bar
    }

    /** 枠の外の小さな見出し・注記（多用しない） */
    fun caption(parent: LinearLayout, text: String): TextView {
        val ctx = parent.context
        val t = TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(ctx, R.color.muted))
            setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 8))
        }
        parent.addView(t)
        return t
    }

    /** 枠の中に、そのまま View を1行として入れる */
    fun custom(group: LinearLayout, view: View) {
        group.addView(view)
    }
}
