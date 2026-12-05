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

sealed class TranslateResult {
    data class Ok(val korean: String) : TranslateResult()
    data class Error(val message: String) : TranslateResult()
}

/** Cloudflare Worker（Workers AI 無料枠）に訳文・単語解説を頼む */
object ExplainClient {

    /** 訳文だけを速く取る */
    suspend fun translate(ctx: Context, text: String, politeness: Politeness): TranslateResult {
        val body = JSONObject().put("text", text).put("politeness", politeness.key)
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
        val body = JSONObject().put("text", text).put("politeness", politeness.key)
        if (!korean.isNullOrBlank()) body.put("korean", korean)
        return when (val r = post(ctx, "/explain", body, readTimeoutMs = 45_000)) {
            is Raw.Ok -> parse(r.body)
            is Raw.Error -> ExplainResult.Error(r.message)
        }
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
                    429 -> Raw.Error("今日の無料枠を使い切りました（毎朝9時にリセット）。今日はオフライン翻訳だけ表示しています。")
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
