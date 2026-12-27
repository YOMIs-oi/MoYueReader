package com.moyue.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.AttributeSet
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class ComicPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ImageZoomView(context, attrs, defStyleAttr) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "moyue-comic-decode").apply { isDaemon = true }
    }
    private val sourceLock = Any()
    private val generation = AtomicInteger(0)
    @Volatile
    private var released = false
    private val pageCache = object : LruCache<Int, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    @Volatile
    private var source: ComicSource? = null
    private var pageIndex = 0
    var pageCount: Int = 0
        private set
    var onPageChanged: ((Int) -> Unit)? = null
    var onPageError: ((String) -> Unit)? = null
    var pageBackground: Int = Color.BLACK
        set(value) {
            field = value
            canvasColor = value
            invalidate()
        }

    init {
        fitMode = FitMode.WIDTH
        canvasColor = pageBackground
        // 漫画阅读中单击要交给九宫格翻页，双击缩放会与它冲突；缩放用双指。
        doubleTapZoomEnabled = false
    }

    fun openAsync(
        file: File,
        initialPage: Int = 0,
        onOpened: (Int) -> Unit,
        onError: (String) -> Unit
    ) {
        if (released) return
        close()
        val gen = generation.incrementAndGet()
        executor.execute {
            if (released || generation.get() != gen) return@execute
            val opened = runCatching { ComicSource(file) }
            opened.onSuccess { src ->
                if (released || generation.get() != gen) {
                    runCatching { src.close() }
                    return@onSuccess
                }
                val count = src.pageCount
                if (count <= 0) {
                    runCatching { src.close() }
                    post { onError("漫画压缩包里没有图片") }
                    return@onSuccess
                }
                val startPage = initialPage.coerceIn(0, count - 1)
                val firstBmp = decodePage(src, startPage, gen)
                if (firstBmp != null && !released && generation.get() == gen) {
                    pageCache.put(startPage, firstBmp)
                }
                post {
                    if (released || generation.get() != gen) {
                        runCatching { src.close() }
                        return@post
                    }
                    synchronized(sourceLock) { source = src }
                    pageCount = count
                    pageIndex = startPage
                    setImageBitmap(firstBmp)
                    canvasColor = pageBackground
                    onOpened(count)
                    onPageChanged?.invoke(startPage)
                }
                if (!released && generation.get() == gen) {
                    prefetchSync(src, startPage + 1, gen)
                    prefetchSync(src, startPage - 1, gen)
                }
            }.onFailure { err ->
                post {
                    if (!released && generation.get() == gen) {
                        onError(err.message ?: "漫画无法打开")
                    }
                }
            }
        }
    }

    fun showPage(index: Int) {
        val src = source ?: return
        pageIndex = index.coerceIn(0, (src.pageCount - 1).coerceAtLeast(0))
        onPageChanged?.invoke(pageIndex)
        loadPage(pageIndex)
    }

    fun currentPage(): Int = pageIndex

    private fun decodePage(src: ComicSource, index: Int, gen: Int): Bitmap? {
        return runCatching {
            val bytes = synchronized(sourceLock) {
                if (released || generation.get() != gen) return null
                src.open(index)?.use { it.readBytes() }
            } ?: return@runCatching null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
            var sample = 1
            while (opts.outWidth / sample > 2200 || opts.outHeight / sample > 3000) sample *= 2
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            )
        }.getOrElse {
            if (!released && generation.get() == gen) {
                onPageError?.invoke(it.message ?: "页面图片无法解码")
            }
            null
        }
    }

    private fun loadPage(index: Int) {
        val src = source ?: return
        val cached = pageCache.get(index)
        if (cached != null && !cached.isRecycled) {
            setImageBitmap(cached)
            canvasColor = pageBackground
            val gen = generation.incrementAndGet()
            executor.execute {
                prefetchSync(src, index + 1, gen)
                prefetchSync(src, index - 1, gen)
            }
            return
        }
        val generationAtRequest = generation.incrementAndGet()
        executor.execute {
            if (released || generation.get() != generationAtRequest) return@execute
            val bitmap = decodePage(src, index, generationAtRequest)
            if (bitmap != null && !released && generation.get() == generationAtRequest) {
                pageCache.put(index, bitmap)
            } else if (bitmap != null) {
                bitmap.recycle()
                return@execute
            }
            post {
                if (released || generation.get() != generationAtRequest) return@post
                setImageBitmap(bitmap)
                canvasColor = pageBackground
            }
            if (bitmap != null && !released && generation.get() == generationAtRequest) {
                prefetchSync(src, index + 1, generationAtRequest)
                prefetchSync(src, index - 1, generationAtRequest)
            }
        }
    }

    private fun prefetchSync(src: ComicSource, next: Int, gen: Int) {
        if (released || next !in 0 until src.pageCount || pageCache.get(next) != null) return
        if (generation.get() != gen) return
        val bmp = decodePage(src, next, gen)
        if (bmp != null) {
            if (!released && generation.get() == gen) pageCache.put(next, bmp)
            else bmp.recycle()
        }
    }

    fun snapshot(): Bitmap? {
        val bmp = currentBitmap() ?: return null
        if (bmp.isRecycled) return null
        return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    fun close() {
        generation.incrementAndGet()
        val old = synchronized(sourceLock) {
            val s = source
            source = null
            s
        }
        pageCount = 0
        clearImage()
        pageCache.evictAll()
        if (old != null) {
            if (!executor.isShutdown) {
                executor.execute {
                    synchronized(sourceLock) { runCatching { old.close() } }
                }
            } else {
                synchronized(sourceLock) { runCatching { old.close() } }
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        close()
        executor.shutdown()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
    }
}
