package jp.mako.kohelper

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Word(
    val ko: String,
    val reading: String,
    val meaning: String,
    val pos: String,
    val base: String,
    val note: String,
)

data class Explanation(
    val korean: String,
    val grammar: String,
    val words: List<Word>,
)

sealed class ExplainResult {
    data class Ok(val explanation: Explanation) : ExplainResult()
    data class Error(val message: String) : ExplainResult()
}

/** 添削で直したところ */
data class Correction(val wrong: String, val right: String, val reason: String)

sealed class SpellResult {
    data class Ok(val corrected: String, val japanese: String, val notes: List<Correction>) : SpellResult()
    data class Error(val message: String) : SpellResult()
}

sealed class TranslateResult {
    data class Ok(val korean: String) : TranslateResult()
    data class Error(val message: String) : TranslateResult()
}

/** Cloudflare Worker（Workers AI 無料枠）に訳文・単語解説を頼む */
object ExplainClient {

    /** 訳文だけを速く取る */
    suspend fun translate(ctx: Context, text: String, politeness: Politeness): TranslateResult {
        val body = toneBody(ctx, text, politeness)
        return when (val r = post(ctx, "/translate", body, readTimeoutMs = 20_000)) {
            is Raw.Ok -> {
                val ko = runCatching { JSONObject(r.body).optString("korean") }.getOrDefault("")
                if (ko.isBlank()) TranslateResult.Error("AIの返事がうまく読めませんでした。")
                else TranslateResult.Ok(ko)
            }
            is Raw.Error -> TranslateResult.Error(r.message)
        }
    }

    /**
     * 単語解説を取る。korean を渡すと、その訳を分解するだけなので速い。
     */
    suspend fun explain(ctx: Context, text: String, politeness: Politeness, korean: String? = null): ExplainResult {
        val body = toneBody(ctx, text, politeness)
        if (!korean.isNullOrBlank()) body.put("korean", korean)
        return when (val r = post(ctx, "/explain", body, readTimeoutMs = 45_000)) {
            is Raw.Ok -> parse(r.body)
            is Raw.Error -> ExplainResult.Error(r.message)
        }
    }

    /** 自分で書いた韓国語を添削する */
    suspend fun check(ctx: Context, text: String): SpellResult {
        val body = JSONObject().put("text", text)
        return when (val r = post(ctx, "/check", body, readTimeoutMs = 30_000)) {
            is Raw.Ok -> try {
                val o = JSONObject(r.body)
                val arr = o.optJSONArray("notes")
                val notes = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        val n = arr.optJSONObject(i) ?: continue
                        add(Correction(n.optString("wrong"), n.optString("right"), n.optString("reason")))
                    }
                }
                val corrected = o.optString("corrected")
                if (corrected.isBlank()) SpellResult.Error("AIの返事がうまく読めませんでした。")
                else SpellResult.Ok(corrected, o.optString("japanese"), notes)
            } catch (e: Exception) {
                SpellResult.Error("AIの返事がうまく読めませんでした。")
            }
            is Raw.Error -> SpellResult.Error(r.message)
        }
    }

    private fun toneBody(ctx: Context, text: String, politeness: Politeness): JSONObject {
        val body = JSONObject().put("text", text).put("politeness", politeness.key)
        if (politeness == Politeness.CUSTOM) body.put("toneText", Prefs.customTone(ctx))
        return body
    }

    private sealed class Raw {
        data class Ok(val body: String) : Raw()
        data class Error(val message: String) : Raw()
    }

    private suspend fun post(ctx: Context, path: String, body: JSONObject, readTimeoutMs: Int): Raw =
        withContext(Dispatchers.IO) {
            val base = Prefs.workerUrl(ctx).trimEnd('/')
            val token = Prefs.token(ctx)
            if (base.isBlank() || token.isBlank()) {
                return@withContext Raw.Error(
                    "AIはまだ使えません。アプリを開いて、WorkerのURLと合言葉を設定してください。"
                )
            }
            val conn = try {
                URL(base + path).openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return@withContext Raw.Error("WorkerのURLが正しくないようです。")
            }
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = readTimeoutMs
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                when (code) {
                    200 -> Raw.Ok(response)
                    401 -> Raw.Error("合言葉が違います。アプリの設定を確認してください。")
                    429 -> Raw.Error("今日のAI上限に達しました（朝9時にリセット）。それまではオフライン翻訳だけ表示します。")
                    else -> Raw.Error("AIの返事がありませんでした（エラー $code）。少し時間をおいて試してください。")
                }
            } catch (e: IOException) {
                Raw.Error("ネットにつながらないため、AIを使えませんでした。")
            } finally {
                conn.disconnect()
            }
        }

    private fun parse(json: String): ExplainResult {
        return try {
            val o = JSONObject(json)
            val arr = o.optJSONArray("words")
            val words = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val w = arr.optJSONObject(i) ?: continue
                        add(
                            Word(
                                ko = w.optString("ko"),
                                reading = w.optString("reading"),
                                meaning = w.optString("meaning"),
                                pos = w.optString("pos"),
                                base = w.optString("base"),
                                note = w.optString("note"),
                            )
                        )
                    }
                }
            }
            val korean = o.optString("korean")
            if (korean.isBlank()) {
                ExplainResult.Error("AIの返事がうまく読めませんでした。もう一度試してください。")
            } else {
                ExplainResult.Ok(Explanation(korean, o.optString("grammar"), words))
            }
        } catch (e: Exception) {
            ExplainResult.Error("AIの返事がうまく読めませんでした。もう一度試してください。")
        }
    }
}
