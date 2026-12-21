package com.moyue.reader.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.moyue.reader.data.Store
import java.io.ByteArrayOutputStream
import java.io.File

object CoverUtil {
    fun saveCover(context: Context, bytes: ByteArray, bookId: String): File? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > 900 || opts.outHeight / sample > 1200) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        return try {
            saveBitmap(bitmap, bookId)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun saveBitmap(bitmap: Bitmap, bookId: String): File? {
        return runCatching {
            val file = File(Store.coversDir, "$bookId.jpg")
            val scaled = if (bitmap.width > 720) {
                val h = (bitmap.height * (720f / bitmap.width)).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, 720, h, true)
            } else bitmap
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                file.writeBytes(out.toByteArray())
            }
            if (scaled !== bitmap) scaled.recycle()
            file
        }.getOrNull()
    }

    fun placeholderColor(seed: String): Int {
        val colors = intArrayOf(
            0xFF8C6A4A.toInt(), 0xFF5E7A6B.toInt(), 0xFF7A6478.toInt(),
            0xFF8A7B55.toInt(), 0xFF5C6E86.toInt(), 0xFF8A5A4A.toInt()
        )
        return colors[(seed.hashCode() and Int.MAX_VALUE) % colors.size]
    }
}
