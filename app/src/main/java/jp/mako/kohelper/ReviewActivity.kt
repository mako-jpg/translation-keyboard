package jp.mako.kohelper

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * 保存した文の復習。日本語を見て韓国語を思い出す → 「答えを見る」→ 「まだ」か「覚えた」。
 * 覚えていない文から出す（ぜんぶ覚えていたら、ぜんぶから）。
 */
class ReviewActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout
    private var deck: List<SavedSentence> = emptyList()
    private var index = 0
    private var revealed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = Ui.setupPage(this, "復習", back = true)
        val all = Sentences.list(this)
        val left = all.filter { !it.mastered }
        deck = (left.ifEmpty { all }).shuffled()
        show()
    }

    private fun show() {
        content.removeAllViews()
        if (index >= deck.size) {
            finishedView()
            return
        }
        val s = deck[index]
        Ui.caption(content, "${index + 1} / ${deck.size}")

        val card = Ui.group(content)
        card.addView(text(s.ja.ifBlank { "（日本語なし）" }, 18f, R.color.ink, bold = true).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 28), Ui.dp(context, 20), Ui.dp(context, 28))
            gravity = Gravity.CENTER
        })
        if (revealed) {
            card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(Ui.dp(context, 20), Ui.dp(context, 20), Ui.dp(context, 20), Ui.dp(context, 24))
                setBackgroundColor(ContextCompat.getColor(context, R.color.brand_light))
                addView(text(s.ko, 20f, R.color.ink, bold = true).apply { gravity = Gravity.CENTER })
                Reading.of(context, s.ko)?.let { r ->
                    addView(text(r, 13f, R.color.muted, bold = false).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, Ui.dp(context, 4), 0, 0)
                    })
                }
                setOnClickListener { Speaker.speak(context, s.ko) }
            })
            Speaker.speak(this, s.ko)
        }

        val actions = Ui.group(content)
        if (!revealed) {
            Ui.button(actions, "答えを見る") {
                revealed = true
                show()
            }
        } else {
            Ui.button(actions, "🔊 もう一度聞く") { Speaker.speak(this, s.ko) }
            Ui.button(actions, "覚えた") {
                Sentences.setMastered(this, s.ko, true)
                next()
            }
            Ui.button(actions, "まだ") { next() }
        }
    }

    private fun next() {
        index++
        revealed = false
        show()
    }

    private fun finishedView() {
        val g = Ui.group(content)
        g.addView(text("おつかれさま！", 18f, R.color.ink, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 28), 0, Ui.dp(context, 28))
        })
        val b = Ui.group(content)
        Ui.button(b, "もう一度") {
            index = 0
            deck = deck.shuffled()
            show()
        }
        Ui.button(b, "おわる") { finish() }
    }

    private fun text(t: String, sp: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(ContextCompat.getColor(context, color))
        if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        visibility = View.VISIBLE
    }
}
