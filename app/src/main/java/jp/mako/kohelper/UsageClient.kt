package jp.mako.kohelper

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 今日のAI使用量（ニューロン） */
data class Usage(val used: Double, val limit: Int, val freeLimit: Int, val resetAtJst: String)

object UsageClient {

    /** 1回（訳文＋単語解説）≒ 30ニューロンとして回数に直す */
    private const val PER_USE = 30.0

    fun leftTimes(u: Usage): Int = ((u.limit - u.used) / PER_USE).toInt().coerceAtLeast(0)
    fun totalTimes(u: Usage): Int = (u.limit / PER_USE).toInt()

    /** 失敗したら null */
    suspend fun fetch(ctx: Context): Usage? = withContext(Dispatchers.IO) {
        val base = Prefs.workerUrl(ctx).trimEnd('/')
        val token = Prefs.token(ctx)
        if (base.isBlank() || token.isBlank()) return@withContext null
        val conn = try {
            URL("$base/usage").openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return@withContext null
        }
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (conn.responseCode != 200) return@withContext null
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val reset = runCatching {
                DateTimeFormatter.ofPattern("M/d H:mm")
                    .withZone(ZoneId.of("Asia/Tokyo"))
                    .format(Instant.parse(o.getString("resetAt")))
            }.getOrDefault("朝9:00")
            Usage(o.optDouble("used"), o.optInt("limit"), o.optInt("freeLimit"), reset)
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
