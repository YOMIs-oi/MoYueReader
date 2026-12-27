package com.moyue.reader.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import com.moyue.reader.data.Store
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * 独立的阅读页秒开快照管理器：
 * 使用换行符分隔元数据（page\nsignature\n0），避免与 layoutKey 中的 `|` 冲突导致快照永不命中。
 */
internal object ReaderSnapshotHelper {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "moyue-snapshot").apply { isDaemon = true }
    }

    private fun imageFile(bookId: String): File = File(Store.cacheDir, "preview_$bookId.webp")
    private fun metaFile(bookId: String): File = File(Store.cacheDir, "preview_$bookId.meta")

    fun loadMatching(bookId: String, expectedPage: Int, expectedSignature: String): Bitmap? {
        val meta = runCatching { metaFile(bookId).readText() }.getOrNull() ?: return null
        val lines = meta.split('\n')
        if (lines.size < 2) return null
        val savedPage = lines[0].trim().toIntOrNull() ?: return null
        val savedSig = lines[1].trim()
        if (savedPage != expectedPage || savedSig != expectedSignature) return null
        val img = imageFile(bookId)
        if (!img.isFile || img.length() == 0L) return null
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        return runCatching { BitmapFactory.decodeFile(img.absolutePath, opts) }.getOrNull()
    }

    fun captureAndSaveAsync(
        bookId: String,
        source: View,
        page: Int,
        signature: String
    ) {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return
        val bitmap = runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).also {
                source.draw(Canvas(it))
            }
        }.getOrNull() ?: return
        val img = imageFile(bookId)
        val meta = metaFile(bookId)
        executor.execute {
            try {
                img.parentFile?.mkdirs()
                val tmpImg = File(img.parentFile, "${img.name}.tmp")
                FileOutputStream(tmpImg).use { fos ->
                    @Suppress("DEPRECATION")
                    bitmap.compress(Bitmap.CompressFormat.WEBP, 75, fos)
                    fos.flush()
                }
                if (!tmpImg.renameTo(img)) {
                    tmpImg.copyTo(img, overwrite = true)
                    tmpImg.delete()
                }
                Store.writeTextAtomic(meta, "$page\n$signature\n0")
            } catch (_: Exception) {
                // Best-effort cache
            } finally {
                bitmap.recycle()
            }
        }
    }
}
