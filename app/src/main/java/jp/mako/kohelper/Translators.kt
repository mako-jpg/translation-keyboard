package jp.mako.kohelper

import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

/**
 * ML Kit のオフライン翻訳（無料）。
 * 初回だけ日本語・韓国語の翻訳データ（各30MBほど）をダウンロードする。
 */
object Translators {
    private val jaToKo: Translator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.JAPANESE)
                .setTargetLanguage(TranslateLanguage.KOREAN)
                .build()
        )
    }

    private val koToJa: Translator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.KOREAN)
                .setTargetLanguage(TranslateLanguage.JAPANESE)
                .build()
        )
    }

    /** 日本語・韓国語の翻訳データがもう端末に入っているか */
    suspend fun modelsReady(): Boolean {
        val downloaded = RemoteModelManager.getInstance()
            .getDownloadedModels(TranslateRemoteModel::class.java)
            .await()
            .map { it.language }
            .toSet()
        return TranslateLanguage.JAPANESE in downloaded && TranslateLanguage.KOREAN in downloaded
    }

    suspend fun downloadModels() {
        jaToKo.downloadModelIfNeeded().await()
        koToJa.downloadModelIfNeeded().await()
    }

    suspend fun toKorean(text: String): String {
        jaToKo.downloadModelIfNeeded().await()
        return jaToKo.translate(text).await()
    }

    suspend fun toJapanese(text: String): String {
        koToJa.downloadModelIfNeeded().await()
        return koToJa.translate(text).await()
    }
}
