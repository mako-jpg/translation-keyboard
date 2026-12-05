package jp.mako.kohelper

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val versionCode: Int, val title: String, val size: Long)

sealed class CheckResult {
    data class Available(val info: UpdateInfo) : CheckResult()
    data object UpToDate : CheckResult()
    data class Error(val message: String) : CheckResult()
}

/**
 * アプリの自動更新。Cloudflare Worker 経由で GitHub の「latest」リリースを確認・ダウンロードし、
 * Android のインストーラーを開く（最後の「インストール」だけは自分で押す）。
 */
object Updater {

    @Suppress("DEPRECATION")
    fun currentVersionCode(ctx: Context): Long {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else info.versionCode.toLong()
    }

    suspend fun check(ctx: Context): CheckResult = withContext(Dispatchers.IO) {
        val conn = open(ctx, "/app/latest") ?: return@withContext CheckResult.Error(
            "WorkerのURLと合言葉を先に設定してね。"
        )
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code != 200) {
                val err = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
                return@withContext CheckResult.Error(
                    when {
                        code == 401 -> "合言葉が違います。"
                        err == "no_github_token" -> "Cloudflareに GITHUB_TOKEN がまだ登録されていません。"
                        err == "github_auth" -> "GITHUB_TOKEN が正しくないか、期限切れです。"
                        else -> "更新を確認できませんでした（$code ${err}）"
                    }
                )
            }
            val o = JSONObject(body)
            val info = UpdateInfo(o.getInt("versionCode"), o.optString("title"), o.optLong("size"))
            if (info.versionCode > currentVersionCode(ctx)) CheckResult.Available(info) else CheckResult.UpToDate
        } catch (e: IOException) {
            CheckResult.Error("ネットにつながらないため、更新を確認できませんでした。")
        } catch (e: Exception) {
            CheckResult.Error("更新を確認できませんでした。")
        } finally {
            conn.disconnect()
        }
    }

    /** APKをダウンロードしてファイルを返す。onProgress は 0〜100 */
    suspend fun download(ctx: Context, expectedSize: Long, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val conn = open(ctx, "/app/apk") ?: throw IOException("not configured")
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 60_000
                if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedSize
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, "ko-helper.apk")
                var done = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
                out
            } finally {
                conn.disconnect()
            }
        }

    /** このアプリから他のAPKを入れてよいか（「提供元不明のアプリ」の許可） */
    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Android のインストーラー画面を開く */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun open(ctx: Context, path: String): HttpURLConnection? {
        val base = Prefs.workerUrl(ctx).trimEnd('/')
        val token = Prefs.token(ctx)
        if (base.isBlank() || token.isBlank()) return null
        return try {
            (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $token")
            }
        } catch (e: Exception) {
            null
        }
    }
}
