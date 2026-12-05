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

/** Cloudflare Worker（Workers AI 無料枠）に訳文と単語解説を頼む */
object ExplainClient {

    suspend fun explain(ctx: Context, text: String, politeness: Politeness): ExplainResult =
        withContext(Dispatchers.IO) {
            val base = Prefs.workerUrl(ctx).trimEnd('/')
            val token = Prefs.token(ctx)
            if (base.isBlank() || token.isBlank()) {
                return@withContext ExplainResult.Error(
                    "単語解説はまだ使えません。アプリを開いて、WorkerのURLと合言葉を設定してください。"
                )
            }

            val conn = try {
                URL("$base/explain").openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return@withContext ExplainResult.Error("WorkerのURLが正しくないようです。")
            }

            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 15_000
                conn.readTimeout = 45_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("Authorization", "Bearer $token")

                val body = JSONObject()
                    .put("text", text)
                    .put("politeness", politeness.key)
                    .toString()
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

                when (code) {
                    200 -> parse(response)
                    401 -> ExplainResult.Error("合言葉が違います。アプリの設定を確認してください。")
                    429 -> ExplainResult.Error("今日の無料枠を使い切りました（毎朝9時にリセット）。今日は翻訳だけ表示しています。")
                    else -> ExplainResult.Error("単語解説を作れませんでした（エラー $code）。少し時間をおいて試してください。")
                }
            } catch (e: IOException) {
                ExplainResult.Error("ネットにつながらないため、単語解説を出せませんでした。")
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
