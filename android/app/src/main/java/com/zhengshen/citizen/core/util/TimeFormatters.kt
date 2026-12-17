package com.zhengshen.citizen.core.util

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

object TimeFormatters {
    private val SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    private val SHANGHAI_OFFSET: ZoneOffset = ZoneOffset.ofHours(8)
    private val ISO_OFFSET_FMT: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME
    private val EXIF_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val SHORT_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
    private val MONTH_DAY_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)
    private val FULL_DATE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun nowIsoShanghai(): String = OffsetDateTime.now(SHANGHAI_ZONE).format(ISO_OFFSET_FMT)

    fun epochMillisToIsoShanghai(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(SHANGHAI_ZONE).toOffsetDateTime().format(ISO_OFFSET_FMT)

    fun parseExifDateTimeToIso(exifDate: String?, subSec: String? = null): String? {
        val cleaned = exifDate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val ldt = LocalDateTime.parse(cleaned, EXIF_FMT)
            val nanos = subSec?.trim()?.filter { it.isDigit() }?.take(9)?.padEnd(9, '0')?.toIntOrNull() ?: 0
            ldt.withNano(nanos).atOffset(SHANGHAI_OFFSET).format(ISO_OFFSET_FMT)
        }.getOrNull()
    }

    fun parseServerDateTime(raw: String?): Instant? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse(text) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(text).atZone(SHANGHAI_ZONE).toInstant() }.getOrNull()
    }

    fun formatShortClock(iso: String?): String {
        val instant = parseServerDateTime(iso) ?: return "--:--:--"
        return instant.atZone(SHANGHAI_ZONE).format(SHORT_TIME_FMT)
    }

    fun formatFullDateTime(iso: String?): String {
        val instant = parseServerDateTime(iso) ?: return "--"
        return instant.atZone(SHANGHAI_ZONE).format(FULL_DATE_TIME_FMT)
    }

    fun formatRelativeTime(iso: String?, now: Instant = Instant.now()): String {
        val instant = parseServerDateTime(iso) ?: return "刚刚"
        val diff = Duration.between(instant, now)
        val mins = diff.toMinutes()
        return when {
            mins < 1 -> "刚刚"
            mins < 60 -> "$mins 分钟前"
            mins < 24 * 60 -> "${diff.toHours()} 小时前"
            mins < 48 * 60 -> "昨天 ${instant.atZone(SHANGHAI_ZONE).format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))}"
            else -> instant.atZone(SHANGHAI_ZONE).format(MONTH_DAY_TIME_FMT)
        }
    }

    fun formatDurationLabel(seconds: Double?): String {
        if (seconds == null || seconds <= 0.0) return "0.0s"
        return String.format(Locale.US, "%.1fs", seconds)
    }

    fun formatKeyframeTimestamp(seconds: Double): String {
        val total = seconds.coerceAtLeast(0.0)
        val mins = (total / 60.0).toInt()
        val secs = total - mins * 60.0
        return String.format(Locale.US, "%02d:%04.1f", mins, secs)
    }
}
