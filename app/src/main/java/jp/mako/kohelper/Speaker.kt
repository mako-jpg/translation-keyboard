package jp.mako.kohelper

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.widget.Toast
import java.util.Locale

/**
 * 韓国語の読み上げ。スマホに入っている音声（Samsung / Google の読み上げ）を使うので無料・オフライン。
 */
object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null

    fun speak(ctx: Context, text: String) {
        if (text.isBlank()) return
        val app = ctx.applicationContext
        val t = tts
        if (t != null && ready) {
            say(app, t, text)
            return
        }
        pending = text
        if (t != null) return // 準備中
        tts = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            val engine = tts ?: return@TextToSpeech
            if (!ready) {
                Toast.makeText(app, "読み上げを使えませんでした", Toast.LENGTH_SHORT).show()
                return@TextToSpeech
            }
            pending?.let { say(app, engine, it) }
            pending = null
        }
    }

    private fun say(app: Context, t: TextToSpeech, text: String) {
        val r = t.setLanguage(Locale.KOREAN)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            Toast.makeText(app, "韓国語の音声データを入れてね（読み上げの設定が開きます）", Toast.LENGTH_LONG).show()
            try {
                app.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                // 設定画面を開けない端末は何もしない
            }
            return
        }
        t.setSpeechRate(0.9f)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ko-helper")
    }
}
