package com.moyue.reader.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors

object CoverLoader {
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val missing = Collections.synchronizedSet(HashSet<String>())
    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "moyue-cover").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    fun load(path: String?, view: ImageView, placeholder: View? = null) {
        if (path.isNullOrBlank() || missing.contains(path)) {
            view.setImageDrawable(null)
            view.tag = null
            placeholder?.visibility = View.VISIBLE
            return
        }
        val cached = cache.get(path)
        if (cached != null && !cached.isRecycled) {
            view.tag = path
            view.setImageBitmap(cached)
            placeholder?.visibility = View.GONE
            return
        }
        view.tag = path
        view.setImageDrawable(null)
        placeholder?.visibility = View.VISIBLE
        executor.execute {
            val file = File(path)
            if (!file.isFile) {
                missing.add(path)
                return@execute
            }
            val bitmap = decode(path)
            if (bitmap != null) {
                cache.put(path, bitmap)
                main.post {
                    if (view.tag == path) {
                        view.setImageBitmap(bitmap)
                        placeholder?.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun decode(path: String): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > 480 || opts.outHeight / sample > 720) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }
}
