package jp.mako.kohelper

import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 今週（月〜日・日本時間）のうち、訳した・文を保存した日 */
object StudyDays {
    private val JST: ZoneId = ZoneId.of("Asia/Tokyo")

    fun thisWeek(ctx: Context): List<Boolean> {
        val today = LocalDate.now(JST)
        val monday = today.with(DayOfWeek.MONDAY)
        val stamps = History.list(ctx).map { it.at } + Sentences.list(ctx).map { it.at }
        val days = stamps.filter { it > 0 }.map { Instant.ofEpochMilli(it).atZone(JST).toLocalDate() }.toSet()
        return (0..6).map { days.contains(monday.plusDays(it.toLong())) }
    }
}
