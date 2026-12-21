package com.moyue.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.AttributeSet
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * 继承 ImageZoomView：
 * 1. 支持 PDF 双指缩放与拖动查看；
 * 2. 默认按 1.15x 屏幕尺寸快速渲染（单页约 5-6MB，24MB LRU 可稳存 3-4 页），放大 > 1.6x 时自动按需重绘高清大图；
 * 3. 前后双向预渲染（index + 1 与 index - 1），正反翻页均零等待；
 * 4. 支持柔和夜间反色护眼滤镜。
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
    private var hiResRenderedPage = -1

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
    var nightInvert: Boolean = false
        set(value) {
            field = value
            setBitmapColorFilter(if (value) SOFT_INVERT_FILTER else null)
        }

    init {
        fitMode = FitMode.CENTER
        canvasColor = pageBackground
        doubleTapZoomEnabled = false
        onZoomChanged = { ratio ->
            if (ratio >= 1.6f && hiResRenderedPage != pageIndex && renderer != null && width > 0 && height > 0) {
                requestHiResUpgrade(pageIndex, width, height)
            }
        }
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
        hiResRenderedPage = -1
        onPageChanged?.invoke(pageIndex)
        requestRender()
    }

    fun currentPage(): Int = pageIndex

    fun snapshot(): Bitmap? {
        val bmp = currentBitmap() ?: return null
        if (bmp.isRecycled) return null
        return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    private fun renderBitmapLocked(index: Int, viewWidth: Int, viewHeight: Int, scaleFactor: Float): Bitmap? {
        val r = renderer ?: return null
        if (index !in 0 until r.pageCount) return null
        return r.openPage(index).use { page ->
            if (page.width <= 0 || page.height <= 0) return@use null
            val capW = if (scaleFactor > 1.5f) 2200 else 1440
            val capH = if (scaleFactor > 1.5f) 3000 else 2048
            val maxW = min((viewWidth * scaleFactor).toInt(), capW).coerceAtLeast(viewWidth)
            val maxH = min((viewHeight * scaleFactor).toInt(), capH).coerceAtLeast(viewHeight)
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

    private fun requestHiResUpgrade(index: Int, viewWidth: Int, viewHeight: Int) {
        hiResRenderedPage = index
        val gen = generation.get()
        executor.execute {
            val hi = runCatching {
                synchronized(this) {
                    if (generation.get() != gen || pageIndex != index) return@runCatching null
                    renderBitmapLocked(index, viewWidth, viewHeight, 2.0f)
                }
            }.getOrNull() ?: return@execute
            post {
                if (generation.get() == gen && pageIndex == index) {
                    pageCache.put(index, hi)
                    swapBitmapPreservingTransform(hi)
                    canvasColor = pageBackground
                }
            }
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
            val gen = generation.incrementAndGet()
            executor.execute {
                prefetchSync(index + 1, viewWidth, viewHeight, gen)
                prefetchSync(index - 1, viewWidth, viewHeight, gen)
            }
            return
        }

        val generationAtRequest = generation.incrementAndGet()
        executor.execute {
            val result = runCatching {
                synchronized(this) {
                    if (generation.get() != generationAtRequest) return@runCatching null
                    renderBitmapLocked(index, viewWidth, viewHeight, 1.15f)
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
                prefetchSync(index + 1, viewWidth, viewHeight, generationAtRequest)
                prefetchSync(index - 1, viewWidth, viewHeight, generationAtRequest)
            }
        }
    }

    private fun prefetchSync(target: Int, viewWidth: Int, viewHeight: Int, gen: Int) {
        if (target !in 0 until pageCount || pageCache.get(target) != null) return
        runCatching {
            synchronized(this) {
                if (generation.get() != gen) return
                val bmp = renderBitmapLocked(target, viewWidth, viewHeight, 1.15f)
                if (bmp != null) pageCache.put(target, bmp)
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
        hiResRenderedPage = -1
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

    companion object {
        // 柔和夜间反色矩阵：将纯白底映射为深灰炭黑，纯黑字映射为柔和暖灰白，减少刺眼眩光。
        private val SOFT_INVERT_FILTER = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    -0.82f, 0f, 0f, 0f, 224f,
                    0f, -0.82f, 0f, 0f, 220f,
                    0f, 0f, -0.80f, 0f, 212f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
}
