package com.moyue.reader.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Fmt {
    fun bytes(size: Long): String {
        if (size < 1024) return "$size B"
        val kb = size / 1024.0
        if (kb < 1024) return String.format(Locale.CHINA, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.CHINA, "%.1f MB", mb)
        return String.format(Locale.CHINA, "%.2f GB", mb / 1024.0)
    }

    fun number(n: Long): String = when {
        n >= 100_000_000 -> String.format(Locale.CHINA, "%.2f 亿", n / 100_000_000.0)
        n >= 10_000 -> String.format(Locale.CHINA, "%.1f 万", n / 10_000.0)
        else -> n.toString()
    }

    fun date(time: Long): String {
        if (time <= 0) return "—"
        return SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.CHINA).format(Date(time))
    }

    fun shortDate(time: Long): String {
        if (time <= 0) return ""
        return SimpleDateFormat("MM.dd", Locale.CHINA).format(Date(time))
    }

    fun displayName(context: Context, uri: Uri): String {
        var name = ""
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: ""
            }
        }
        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/') ?: "未命名"
        return name
    }

    fun sizeOf(context: Context, uri: Uri): Long {
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst()) size = c.getLong(idx)
            }
        }
        return size
    }

    fun cleanTitle(name: String): String {
        return name.substringBeforeLast('.')
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "未命名书籍" }
    }

    fun countText(text: String): Pair<Long, Long> {
        if (text.isEmpty()) return 0L to 0L
        val chars = text.length.toLong()
        var cjk = 0
        for (ch in text) {
            if (ch.code in 0x3400..0x9FFF || ch.code in 0xF900..0xFAFF) cjk++
        }
        val latinWords = Regex("[A-Za-z0-9]+(?:['’-][A-Za-z0-9]+)*").findAll(text).count()
        val hangul = text.count { it.code in 0xAC00..0xD7AF }
        return chars to (cjk + hangul + latinWords).toLong()
    }

    fun hexColor(value: String?, fallback: Int): Int {
        return runCatching { android.graphics.Color.parseColor(value) }.getOrDefault(fallback)
    }
}
