package com.moyue.reader.reader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.moyue.reader.data.Note
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.util.Fmt
import java.io.File
import kotlin.math.abs

/**
 * 纯 TXT 原生 Canvas + StaticLayout 极速排版引擎（可选开关）：
 * - 零 Chromium WebView 内存占用，章节分页耗时通常 < 15 ms；
 * - 支持字号、行距、字间距、段间距、首行缩进、自定义字体与 5 套护眼主题；
 * - 支持 4 色笔记高亮绘制、点按高亮打开笔记详情、长按选段/选句弹出「复制/笔记/问DeepSeek/全选本页」；
 * - 维护 formatted ↔ chapter.text 精确字符偏移映射，与 WebView 模式无缝互通。
 */
class NativeTxtPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class PageSlice(
        val formattedStart: Int,
        val formattedEnd: Int,
        val rawStart: Int,
        val rawEnd: Int,
        val layout: StaticLayout
    )

    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x52B08A48
    }
    private val tempPath = Path()
    private val pages = mutableListOf<PageSlice>()

    private var chapterIndex = 0
    private var chapterTitle = ""
    private var chapterText = ""
    private var formattedText = ""
    // Maps each index in formattedText -> corresponding index in chapterText (-1 for synthetic title/indent)
    private var formattedToRaw = IntArray(0)
    private var chapterNotes: List<Note> = emptyList()
    private var cachedNoteRanges: List<Pair<Note, IntRange>> = emptyList()
    private var selectedFormattedRange: IntRange? = null

    private var settings = ReaderSettings()
    private var bgColor = Color.parseColor("#F4EAD6")
    private var fgColor = Color.parseColor("#332D25")
    private var currentPage = 0
    private var dragOffsetX = 0f
    private var snapAnimator: ValueAnimator? = null
    private var cachedCustomFontPath = ""
    private var cachedCustomTypeface: Typeface? = null

    private var pendingTargetPage: Int? = null
    private var pendingTargetOffset: Int? = null

    var onChapterReady: ((chapterIndex: Int, page1Based: Int, totalPages: Int, offset: Int) -> Unit)? = null
    var onPageChanged: ((chapterIndex: Int, page1Based: Int, totalPages: Int, offset: Int) -> Unit)? = null
    var onChapterBoundary: ((delta: Int) -> Unit)? = null
    var onNoteTap: ((noteId: String) -> Unit)? = null
    var onTextLongPress: ((ReaderWebView.SelectionInfo) -> Unit)? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(380L, 650L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var longPressRunnable: Runnable? = null
    private var longPressTriggered = false
    private var downX = 0f
    private var downY = 0f
    private var draggingHorizontal = false
    private var dragDecided = false
    private var dragStartAt = 0L

    fun loadChapter(
        index: Int,
        title: String,
        text: String,
        readerSettings: ReaderSettings,
        notes: List<Note> = emptyList(),
        targetPage: Int? = null,
        targetOffset: Int? = null
    ) {
        snapAnimator?.cancel()
        cancelLongPress()
        selectedFormattedRange = null
        dragOffsetX = 0f
        chapterIndex = index
        chapterTitle = title
        chapterText = text
        chapterNotes = notes.filter { it.chapterIndex == index }
        settings = readerSettings
        pendingTargetPage = targetPage
        pendingTargetOffset = targetOffset
        applyPaintStyle()
        if (width > 0 && height > 0) {
            paginateAndPosition(notifyReady = true)
        } else {
            invalidate()
        }
    }

    fun setNotes(notes: List<Note>) {
        chapterNotes = notes.filter { it.chapterIndex == chapterIndex }
        rebuildNoteRanges()
        invalidate()
    }

    private fun rebuildNoteRanges() {
        cachedNoteRanges = chapterNotes.mapNotNull { n ->
            val r = rawToFormattedRange(n.startOffset, n.endOffset) ?: return@mapNotNull null
            n to r
        }
    }

    fun clearSelection() {
        if (selectedFormattedRange != null) {
            selectedFormattedRange = null
            invalidate()
        }
    }

    fun currentPageSelectionInfo(): ReaderWebView.SelectionInfo? {
        val slice = pages.getOrNull(currentPage) ?: return null
        val rawStart = slice.rawStart.coerceIn(0, chapterText.length)
        val rawEnd = slice.rawEnd.coerceIn(rawStart, chapterText.length)
        val txt = if (rawEnd > rawStart) {
            chapterText.substring(rawStart, rawEnd).replace(Regex("\\s+"), " ").trim()
        } else {
            formattedText.substring(slice.formattedStart, slice.formattedEnd).replace(Regex("\\s+"), " ").trim()
        }
        if (txt.isBlank()) return null
        return ReaderWebView.SelectionInfo(
            chapterIndex = chapterIndex,
            start = rawStart,
            end = rawEnd,
            text = txt,
            page = currentPage + 1,
            chapterTitle = chapterTitle
        )
    }

    fun applyStyle(readerSettings: ReaderSettings) {
        val currentOffset = currentCharOffset()
        settings = readerSettings
        applyPaintStyle()
        if (width > 0 && height > 0 && chapterText.isNotEmpty()) {
            pendingTargetPage = null
            pendingTargetOffset = currentOffset
            paginateAndPosition(notifyReady = false)
            notifyPageChanged()
        } else {
            invalidate()
        }
    }

    fun nextPage() {
        if (pages.isEmpty()) return
        clearSelection()
        if (currentPage < pages.lastIndex) {
            animateToPage(currentPage + 1)
        } else {
            onChapterBoundary?.invoke(1)
        }
    }

    fun prevPage() {
        if (pages.isEmpty()) return
        clearSelection()
        if (currentPage > 0) {
            animateToPage(currentPage - 1)
        } else {
            onChapterBoundary?.invoke(-1)
        }
    }

    fun goToLocalPage(page0Based: Int) {
        if (pages.isEmpty()) return
        snapAnimator?.cancel()
        clearSelection()
        dragOffsetX = 0f
        currentPage = page0Based.coerceIn(0, pages.lastIndex)
        invalidate()
        notifyPageChanged()
    }

    fun goToLocalOffset(rawOffset: Int) {
        if (pages.isEmpty()) return
        val idx = pageIndexForRawOffset(rawOffset)
        goToLocalPage(idx)
    }

    fun currentCharOffset(): Int = pages.getOrNull(currentPage)?.rawStart ?: 0

    fun currentPageCount(): Int = pages.size.coerceAtLeast(1)

    /**
     * 检查点击坐标是否命中本页的某条笔记高亮，若命中则回调打开笔记详情并返回 true（阻止触发翻页）。
     */
    fun hitTestNoteAt(x: Float, y: Float): String? {
        if (cachedNoteRanges.isEmpty()) return null
        val slice = pages.getOrNull(currentPage) ?: return null
        val formattedPos = formattedOffsetAtPoint(slice, x, y) ?: return null
        val rawPos = formattedToRaw.getOrNull(formattedPos) ?: return null
        if (rawPos < 0) return null
        return chapterNotes.firstOrNull { rawPos in it.startOffset until it.endOffset }?.id
    }

    private fun applyPaintStyle() {
        val density = resources.displayMetrics.density
        bgColor = Fmt.hexColor(settings.backgroundColor, Color.parseColor("#F4EAD6"))
        fgColor = Fmt.hexColor(settings.textColor, Color.parseColor("#332D25"))
        val tf = resolveTypeface()
        bodyPaint.apply {
            color = fgColor
            textSize = settings.fontSize * density
            letterSpacing = (settings.letterSpacing / settings.fontSize.coerceAtLeast(12f)).coerceIn(-0.05f, 0.4f)
            typeface = tf
        }
        underlinePaint.strokeWidth = 1.5f * density
    }

    private fun resolveTypeface(): Typeface {
        return when (settings.fontFamily) {
            "sans" -> Typeface.SANS_SERIF
            "custom" -> {
                val path = settings.customFontPath
                if (path.isNotBlank()) {
                    if (path == cachedCustomFontPath && cachedCustomTypeface != null) {
                        return cachedCustomTypeface!!
                    }
                    val f = File(path)
                    if (f.isFile) {
                        val loaded = runCatching { Typeface.createFromFile(f) }.getOrNull()
                        if (loaded != null) {
                            cachedCustomFontPath = path
                            cachedCustomTypeface = loaded
                            return loaded
                        }
                    }
                }
                Typeface.SERIF
            }
            else -> Typeface.SERIF
        }
    }

    private fun paginateAndPosition(notifyReady: Boolean) {
        pages.clear()
        val density = resources.displayMetrics.density
        val mh = (settings.marginH.coerceAtLeast(8) * density).toInt()
        val mv = (settings.marginV.coerceAtLeast(8) * density).toInt()
        val contentW = (width - mh * 2).coerceAtLeast(80)
        val contentH = (height - mv * 2).coerceAtLeast(80)

        buildFormattedTextWithMapping()
        rebuildNoteRanges()
        val fullLayout = StaticLayout.Builder.obtain(formattedText, 0, formattedText.length, bodyPaint, contentW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, settings.lineHeight.coerceIn(1.1f, 3.0f))
            .setIncludePad(false)
            .build()

        val lineCount = fullLayout.lineCount
        if (lineCount == 0) {
            pages.add(PageSlice(0, 0, 0, 0, fullLayout))
        } else {
            var startLine = 0
            while (startLine < lineCount) {
                val startTop = fullLayout.getLineTop(startLine)
                var endLine = startLine
                while (endLine + 1 < lineCount && fullLayout.getLineBottom(endLine + 1) - startTop <= contentH) {
                    endLine++
                }
                val startChar = fullLayout.getLineStart(startLine)
                val endChar = fullLayout.getLineEnd(endLine)
                val sliceLayout = StaticLayout.Builder.obtain(formattedText, startChar, endChar, bodyPaint, contentW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0f, settings.lineHeight.coerceIn(1.1f, 3.0f))
                    .setIncludePad(false)
                    .build()
                val rawStart = firstRawOffsetIn(startChar, endChar)
                val rawEnd = lastRawOffsetIn(startChar, endChar).coerceAtLeast(rawStart)
                pages.add(PageSlice(startChar, endChar, rawStart, rawEnd, sliceLayout))
                startLine = endLine + 1
            }
        }

        val target = when {
            pendingTargetPage == -1 -> pages.lastIndex
            pendingTargetPage != null -> pendingTargetPage!!.coerceIn(0, pages.lastIndex)
            pendingTargetOffset != null -> pageIndexForRawOffset(pendingTargetOffset!!)
            else -> currentPage.coerceIn(0, pages.lastIndex)
        }
        pendingTargetPage = null
        pendingTargetOffset = null
        currentPage = target.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        invalidate()
        val off = currentCharOffset()
        if (notifyReady) {
            onChapterReady?.invoke(chapterIndex, currentPage + 1, pages.size.coerceAtLeast(1), off)
        }
    }

    /**
     * 构造带缩进/段距的显示文本，同时逐字符记录 formattedIndex -> chapterText 原始索引映射。
     */
    private fun buildFormattedTextWithMapping() {
        val indent = if (settings.textIndent) "\u3000\u3000" else ""
        val extraBreak = if (settings.paragraphSpacing >= 0.9f) "\n\n" else "\n"
        val sb = StringBuilder(chapterText.length + 256)
        val mapList = ArrayList<Int>(chapterText.length + 256)

        fun appendSynthetic(str: String) {
            for (ch in str) {
                sb.append(ch)
                mapList.add(-1)
            }
        }

        if (chapterTitle.isNotBlank()) {
            appendSynthetic(chapterTitle.trim())
            appendSynthetic("\n\n")
        }

        val raw = chapterText
        var i = 0
        var firstParagraph = true
        while (i < raw.length) {
            var nl = raw.indexOf('\n', i)
            if (nl < 0) nl = raw.length
            var start = i
            var end = nl
            while (start < end && raw[start].isWhitespace()) start++
            while (end > start && raw[end - 1].isWhitespace()) end--
            if (end > start) {
                if (!firstParagraph) appendSynthetic(extraBreak)
                firstParagraph = false
                if (indent.isNotEmpty()) appendSynthetic(indent)
                for (pos in start until end) {
                    sb.append(raw[pos])
                    mapList.add(pos)
                }
            }
            i = nl + 1
        }
        formattedText = sb.toString()
        formattedToRaw = IntArray(mapList.size) { mapList[it] }
    }

    private fun firstRawOffsetIn(fStart: Int, fEnd: Int): Int {
        for (i in fStart.coerceAtLeast(0) until fEnd.coerceAtMost(formattedToRaw.size)) {
            val r = formattedToRaw[i]
            if (r >= 0) return r
        }
        return nearestRawOffset(fStart)
    }

    private fun lastRawOffsetIn(fStart: Int, fEnd: Int): Int {
        for (i in (fEnd - 1).coerceAtMost(formattedToRaw.lastIndex) downTo fStart.coerceAtLeast(0)) {
            val r = formattedToRaw[i]
            if (r >= 0) return (r + 1).coerceAtMost(chapterText.length)
        }
        return firstRawOffsetIn(fStart, fEnd)
    }

    private fun nearestRawOffset(fIndex: Int): Int {
        if (formattedToRaw.isEmpty()) return 0
        val clamped = fIndex.coerceIn(0, formattedToRaw.lastIndex)
        if (formattedToRaw[clamped] >= 0) return formattedToRaw[clamped]
        for (delta in 1..64) {
            if (clamped + delta < formattedToRaw.size && formattedToRaw[clamped + delta] >= 0) {
                return formattedToRaw[clamped + delta]
            }
            if (clamped - delta >= 0 && formattedToRaw[clamped - delta] >= 0) {
                return formattedToRaw[clamped - delta]
            }
        }
        return 0
    }

    private fun rawToFormattedRange(rawStart: Int, rawEnd: Int): IntRange? {
        if (formattedToRaw.isEmpty() || rawEnd <= rawStart) return null
        var fStart = -1
        var fEnd = -1
        for (i in formattedToRaw.indices) {
            val r = formattedToRaw[i]
            if (r in rawStart until rawEnd) {
                if (fStart < 0) fStart = i
                fEnd = i + 1
            } else if (fStart >= 0 && r >= rawEnd) {
                break
            }
        }
        return if (fStart >= 0 && fEnd > fStart) fStart until fEnd else null
    }

    private fun pageIndexForRawOffset(rawOffset: Int): Int {
        if (pages.isEmpty()) return 0
        val idx = pages.indexOfLast { it.rawStart <= rawOffset }
        return if (idx >= 0) idx else 0
    }

    private fun formattedOffsetAtPoint(slice: PageSlice, x: Float, y: Float): Int? {
        val density = resources.displayMetrics.density
        val mh = settings.marginH.coerceAtLeast(8) * density
        val mv = settings.marginV.coerceAtLeast(8) * density
        val localX = x - mh
        val localY = y - mv
        if (localX < 0f || localY < 0f || localY > slice.layout.height) return null
        val line = slice.layout.getLineForVertical(localY.toInt().coerceIn(0, slice.layout.height))
        if (localX < slice.layout.getLineLeft(line) - 12f || localX > slice.layout.getLineRight(line) + 12f) {
            return null
        }
        val offsetInSlice = slice.layout.getOffsetForHorizontal(line, localX)
        return (slice.formattedStart + offsetInSlice).coerceIn(slice.formattedStart, slice.formattedEnd)
    }

    private fun triggerLongPressSelection(x: Float, y: Float) {
        val slice = pages.getOrNull(currentPage) ?: return
        val formattedPos = formattedOffsetAtPoint(slice, x, y) ?: return
        if (formattedText.isEmpty()) return
        // Expand to the touched sentence (bounded by punctuation/newline within this page)
        val sentenceBreaks = charArrayOf('。', '！', '？', '.', '!', '?', '\n', '；', ';')
        var start = formattedPos.coerceIn(slice.formattedStart, (slice.formattedEnd - 1).coerceAtLeast(slice.formattedStart))
        var end = (start + 1).coerceAtMost(slice.formattedEnd)
        while (start > slice.formattedStart && formattedText[start - 1] !in sentenceBreaks) {
            start--
        }
        while (start < slice.formattedEnd && (formattedText[start].isWhitespace() || formattedText[start] == '\u3000')) {
            start++
        }
        while (end < slice.formattedEnd && formattedText[end - 1] !in sentenceBreaks) {
            end++
        }
        while (end > start && formattedText[end - 1].isWhitespace()) {
            end--
        }
        if (end <= start) return
        val rawStart = firstRawOffsetIn(start, end)
        val rawEnd = lastRawOffsetIn(start, end)
        val selected = formattedText.substring(start, end).replace(Regex("\\s+"), " ").trim()
        if (selected.isBlank()) return

        selectedFormattedRange = start until end
        invalidate()
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onTextLongPress?.invoke(
            ReaderWebView.SelectionInfo(
                chapterIndex = chapterIndex,
                start = rawStart,
                end = rawEnd.coerceIn(rawStart, chapterText.length),
                text = selected,
                page = currentPage + 1,
                chapterTitle = chapterTitle
            )
        )
    }

    fun cancelPendingLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    override fun cancelLongPress() {
        super.cancelLongPress()
        cancelPendingLongPress()
    }

    private fun animateToPage(target: Int) {
        val next = target.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        if (!settings.pageAnimation) {
            currentPage = next
            dragOffsetX = 0f
            invalidate()
            notifyPageChanged()
            return
        }
        val startDx = dragOffsetX
        val endDx = if (next > currentPage) -width.toFloat() else width.toFloat()
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofFloat(startDx, endDx).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                dragOffsetX = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    currentPage = next
                    dragOffsetX = 0f
                    invalidate()
                    notifyPageChanged()
                }
            })
            start()
        }
    }

    private fun snapBack() {
        if (dragOffsetX == 0f) return
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofFloat(dragOffsetX, 0f).apply {
            duration = 160L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                dragOffsetX = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun notifyPageChanged() {
        onPageChanged?.invoke(chapterIndex, currentPage + 1, pages.size.coerceAtLeast(1), currentCharOffset())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && chapterText.isNotEmpty()) {
            paginateAndPosition(notifyReady = pages.isEmpty())
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(bgColor)
        if (pages.isEmpty()) return
        val density = resources.displayMetrics.density
        val mh = settings.marginH.coerceAtLeast(8) * density
        val mv = settings.marginV.coerceAtLeast(8) * density

        fun drawHighlightsForSlice(slice: PageSlice) {
            val sliceLen = slice.formattedEnd - slice.formattedStart
            if (sliceLen <= 0) return
            // Draw persisted multi-color notes (using precomputed ranges for zero-scan 120Hz draw)
            for ((note, range) in cachedNoteRanges) {
                val localStart = (range.first - slice.formattedStart).coerceIn(0, sliceLen)
                val localEnd = (range.last + 1 - slice.formattedStart).coerceIn(0, sliceLen)
                if (localEnd <= localStart) continue
                val (fillColor, strokeColor) = highlightColorsFor(note.color)
                highlightPaint.color = fillColor
                underlinePaint.color = strokeColor
                tempPath.reset()
                slice.layout.getSelectionPath(localStart, localEnd, tempPath)
                canvas.drawPath(tempPath, highlightPaint)
                // Subtle bottom underline on each covered line
                val startLine = slice.layout.getLineForOffset(localStart)
                val endLine = slice.layout.getLineForOffset((localEnd - 1).coerceAtLeast(localStart))
                for (line in startLine..endLine) {
                    val left = if (line == startLine) slice.layout.getPrimaryHorizontal(localStart) else slice.layout.getLineLeft(line)
                    val right = if (line == endLine) slice.layout.getPrimaryHorizontal(localEnd) else slice.layout.getLineRight(line)
                    val bottom = slice.layout.getLineBottom(line).toFloat() - 2f
                    canvas.drawLine(minOf(left, right), bottom, maxOf(left, right), bottom, underlinePaint)
                }
            }
            // Draw active long-press selection overlay
            val sel = selectedFormattedRange
            if (sel != null) {
                val localStart = (sel.first - slice.formattedStart).coerceIn(0, sliceLen)
                val localEnd = (sel.last + 1 - slice.formattedStart).coerceIn(0, sliceLen)
                if (localEnd > localStart) {
                    tempPath.reset()
                    slice.layout.getSelectionPath(localStart, localEnd, tempPath)
                    canvas.drawPath(tempPath, selectionPaint)
                }
            }
        }

        fun drawPageAt(index: Int, offsetX: Float) {
            val slice = pages.getOrNull(index) ?: return
            canvas.save()
            canvas.translate(offsetX + mh, mv)
            drawHighlightsForSlice(slice)
            slice.layout.draw(canvas)
            canvas.restore()
        }

        drawPageAt(currentPage, dragOffsetX)
        if (dragOffsetX < -1f && currentPage + 1 < pages.size) {
            drawPageAt(currentPage + 1, dragOffsetX + width)
        } else if (dragOffsetX > 1f && currentPage - 1 >= 0) {
            drawPageAt(currentPage - 1, dragOffsetX - width)
        }
    }

    private fun highlightColorsFor(colorName: String): Pair<Int, Int> = when (colorName) {
        "green" -> 0x475CB876 to 0xB8388E52.toInt()
        "blue" -> 0x425898E0 to 0xB83470B6.toInt()
        "pink" -> 0x42E27280 to 0xB8BA4858.toInt()
        else -> 0x57EBC248 to 0xB8BA8C20.toInt()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            snapAnimator?.cancel()
            cancelLongPress()
            downX = event.x
            downY = event.y
            dragStartAt = System.currentTimeMillis()
            draggingHorizontal = false
            dragDecided = false
            longPressTriggered = false
            val r = Runnable {
                if (!draggingHorizontal && !dragDecided && pages.isNotEmpty()) {
                    longPressTriggered = true
                    triggerLongPressSelection(downX, downY)
                }
            }
            longPressRunnable = r
            mainHandler.postDelayed(r, longPressTimeout)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelLongPress()
                if (draggingHorizontal) snapBack()
                draggingHorizontal = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) {
                    cancelLongPress()
                    if (draggingHorizontal) snapBack()
                    draggingHorizontal = false
                    return true
                }
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > slop || abs(dy) > slop) {
                    cancelLongPress()
                }
                if (!settings.swipePageTurn || pages.isEmpty() || longPressTriggered) return true
                if (!dragDecided && (abs(dx) > slop || abs(dy) > slop)) {
                    dragDecided = true
                    draggingHorizontal = abs(dx) > abs(dy) * 1.25f
                }
                if (draggingHorizontal) {
                    val atEdge = (currentPage == 0 && dx > 0) || (currentPage == pages.lastIndex && dx < 0)
                    dragOffsetX = if (atEdge) dx * 0.25f else dx
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelLongPress()
                if (longPressTriggered) {
                    longPressTriggered = false
                    return true
                }
                if (draggingHorizontal) {
                    draggingHorizontal = false
                    val dx = event.x - downX
                    val elapsed = (System.currentTimeMillis() - dragStartAt).coerceAtLeast(1L)
                    val velocity = abs(dx) / elapsed
                    val threshold = minOf(width * 0.22f, 90f * resources.displayMetrics.density)
                    if (abs(dx) > threshold || (abs(dx) > 36f * resources.displayMetrics.density && velocity > 0.45f)) {
                        if (dx < 0) {
                            if (currentPage < pages.lastIndex) animateToPage(currentPage + 1)
                            else {
                                dragOffsetX = 0f
                                invalidate()
                                onChapterBoundary?.invoke(1)
                            }
                        } else {
                            if (currentPage > 0) animateToPage(currentPage - 1)
                            else {
                                dragOffsetX = 0f
                                invalidate()
                                onChapterBoundary?.invoke(-1)
                            }
                        }
                    } else {
                        snapBack()
                    }
                    return true
                }
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelLongPress()
        snapAnimator?.cancel()
    }
}
