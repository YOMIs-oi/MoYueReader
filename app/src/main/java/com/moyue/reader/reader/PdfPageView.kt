package com.moyue.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.AttributeSet
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * 继承 ImageZoomView，支持 PDF 双指缩放、拖动查看，同时内置页面 Bitmap LRU 缓存与下一页预渲染。
 */
class PdfPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ImageZoomView(context, attrs, defStyleAttr) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "moyue-pdf-render").apply { isDaemon = true }
    }
    private val generation = AtomicInteger(0)
    private val pageCache = object : LruCache<Int, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var file: File? = null
    private var pageIndex = 0
    private var lastRenderW = 0
    private var lastRenderH = 0
    var pageCount: Int = 0
        private set
    var onPageRendered: ((Int) -> Unit)? = null
    var onPageChanged: ((Int) -> Unit)? = null
    var pageBackground: Int = Color.WHITE
        set(value) {
            field = value
            canvasColor = value
            invalidate()
        }

    init {
        fitMode = FitMode.CENTER
        canvasColor = pageBackground
        // 单击留给九宫格翻页，缩放使用双指手势。
        doubleTapZoomEnabled = false
    }

    fun open(file: File, initialPage: Int = 0): Boolean {
        close()
        this.file = file
        return runCatching {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = PdfRenderer(descriptor)
            pfd = descriptor
            renderer = r
            pageCount = r.pageCount
            pageIndex = initialPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            requestRender()
            true
        }.getOrElse {
            close()
            false
        }
    }

    fun showPage(index: Int) {
        if (renderer == null) return
        pageIndex = index.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        onPageChanged?.invoke(pageIndex)
        requestRender()
    }

    fun currentPage(): Int = pageIndex

    fun snapshot(): Bitmap? {
        val bmp = currentBitmap() ?: return null
        if (bmp.isRecycled) return null
        return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    private fun renderBitmapLocked(index: Int, viewWidth: Int, viewHeight: Int): Bitmap? {
        val r = renderer ?: return null
        if (index !in 0 until r.pageCount) return null
        return r.openPage(index).use { page ->
            if (page.width <= 0 || page.height <= 0) return@use null
            val maxW = min((viewWidth * 1.8f).toInt(), 2000).coerceAtLeast(viewWidth)
            val maxH = min((viewHeight * 1.8f).toInt(), 2800).coerceAtLeast(viewHeight)
            var targetW = maxW
            var targetH = (targetW * page.height.toFloat() / page.width.toFloat()).toInt()
            if (targetH > maxH) {
                targetH = maxH
                targetW = (targetH * page.width.toFloat() / page.height.toFloat()).toInt()
            }
            targetW = targetW.coerceAtLeast(1)
            targetH = targetH.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        }
    }

    private fun requestRender() {
        if (renderer == null || width <= 0 || height <= 0) return
        val viewWidth = width
        val viewHeight = height
        if (viewWidth != lastRenderW || viewHeight != lastRenderH) {
            pageCache.evictAll()
            lastRenderW = viewWidth
            lastRenderH = viewHeight
        }
        val index = pageIndex
        val cached = pageCache.get(index)
        if (cached != null && !cached.isRecycled) {
            setImageBitmap(cached)
            canvasColor = pageBackground
            onPageRendered?.invoke(index)
            prefetchNext(index, viewWidth, viewHeight, generation.incrementAndGet())
            return
        }

        val generationAtRequest = generation.incrementAndGet()
        executor.execute {
            val result = runCatching {
                synchronized(this) {
                    if (generation.get() != generationAtRequest) return@runCatching null
                    renderBitmapLocked(index, viewWidth, viewHeight)
                }
            }.getOrNull()
            if (result != null) {
                pageCache.put(index, result)
            }
            post {
                if (generation.get() != generationAtRequest) return@post
                setImageBitmap(result)
                canvasColor = pageBackground
                if (result != null) onPageRendered?.invoke(index)
            }
            if (result != null && generation.get() == generationAtRequest) {
                prefetchNextSync(index + 1, viewWidth, viewHeight, generationAtRequest)
            }
        }
    }

    private fun prefetchNext(current: Int, viewWidth: Int, viewHeight: Int, gen: Int) {
        val next = current + 1
        if (next >= pageCount || pageCache.get(next) != null) return
        executor.execute {
            prefetchNextSync(next, viewWidth, viewHeight, gen)
        }
    }

    private fun prefetchNextSync(next: Int, viewWidth: Int, viewHeight: Int, gen: Int) {
        if (next !in 0 until pageCount || pageCache.get(next) != null) return
        runCatching {
            synchronized(this) {
                if (generation.get() != gen) return
                val bmp = renderBitmapLocked(next, viewWidth, viewHeight)
                if (bmp != null) pageCache.put(next, bmp)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (renderer != null && (w != lastRenderW || h != lastRenderH)) {
            requestRender()
        }
    }

    fun close() {
        generation.incrementAndGet()
        clearImage()
        pageCache.evictAll()
        synchronized(this) {
            runCatching { renderer?.close() }
            renderer = null
            runCatching { pfd?.close() }
            pfd = null
        }
        pageCount = 0
        file = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        close()
    }
}
