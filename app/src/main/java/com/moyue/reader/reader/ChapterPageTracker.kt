package com.moyue.reader.reader

import com.moyue.reader.data.BookCache
import kotlin.math.ceil
import kotlin.math.max

/**
 * 轻量全书页码追踪器：
 * 首次打开时根据当前章的实测页数与各章字数即时估算全书总页数；
 * 随着阅读与翻章，逐步用实测值替换估算值并持久化到 layout_<id>.json。
 */
class ChapterPageTracker(
    private val textLengths: IntArray
) {
    val chapterCount: Int = textLengths.size
    private val counts = IntArray(chapterCount) { 1 }
    private val exact = BooleanArray(chapterCount) { false }
    private val starts = IntArray(chapterCount) { it }
    var totalPages: Int = max(1, chapterCount)
        private set

    init {
        if (chapterCount > 0) {
            estimateWithCharsPerPage(650f)
        }
    }

    fun restore(layout: BookCache.ChapterLayout?) {
        if (layout == null || chapterCount == 0) return
        if (layout.counts.size == chapterCount) {
            for (i in 0 until chapterCount) {
                counts[i] = layout.counts[i].coerceAtLeast(1)
                exact[i] = layout.exact.getOrNull(i) ?: false
            }
            recomputeStarts()
            return
        }
        if (layout.starts.size == chapterCount && layout.total > 0) {
            for (i in 0 until chapterCount) {
                val end = if (i + 1 < chapterCount) layout.starts[i + 1] else layout.total
                counts[i] = (end - layout.starts[i]).coerceAtLeast(1)
                exact[i] = true
            }
            recomputeStarts()
        }
    }

    fun resetForStyleChange() {
        for (i in 0 until chapterCount) exact[i] = false
    }

    fun updateChapter(chapterIndex: Int, measuredPages: Int): Boolean {
        if (chapterIndex !in 0 until chapterCount) return false
        val safePages = measuredPages.coerceAtLeast(1)
        val changed = counts[chapterIndex] != safePages || !exact[chapterIndex]
        counts[chapterIndex] = safePages
        exact[chapterIndex] = true

        val len = textLengths[chapterIndex]
        // Only recalibrate global chars-per-page from substantial chapters so a short preface doesn't skew estimates.
        if (len >= 1200 || safePages >= 2) {
            val cpp = (len.toFloat() / safePages).coerceIn(220f, 3500f)
            estimateNonExact(cpp)
        }
        recomputeStarts()
        return changed
    }

    fun chapterStart(chapterIndex: Int): Int =
        if (chapterIndex in 0 until chapterCount) starts[chapterIndex] else 0

    fun chapterPages(chapterIndex: Int): Int =
        if (chapterIndex in 0 until chapterCount) counts[chapterIndex] else 1

    fun globalPage0(chapterIndex: Int, chapterPage1Based: Int): Int {
        val start = chapterStart(chapterIndex)
        val local = (chapterPage1Based - 1).coerceAtLeast(0)
        return (start + local).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    }

    fun locateGlobalPage(globalPage0Based: Int): Pair<Int, Int> {
        if (chapterCount == 0) return 0 to 0
        val target = globalPage0Based.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        var lo = 0
        var hi = chapterCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= target) lo = mid + 1 else hi = mid - 1
        }
        val ch = hi.coerceIn(0, chapterCount - 1)
        val local = (target - starts[ch]).coerceIn(0, (counts[ch] - 1).coerceAtLeast(0))
        return ch to local
    }

    fun snapshotStarts(): List<Int> = starts.toList()
    fun snapshotCounts(): List<Int> = counts.toList()
    fun snapshotExact(): List<Boolean> = exact.toList()

    private fun estimateWithCharsPerPage(cpp: Float) {
        for (i in 0 until chapterCount) {
            counts[i] = ceil(textLengths[i].coerceAtLeast(1) / cpp).toInt().coerceAtLeast(1)
        }
        recomputeStarts()
    }

    private fun estimateNonExact(cpp: Float) {
        for (i in 0 until chapterCount) {
            if (!exact[i]) {
                counts[i] = ceil(textLengths[i].coerceAtLeast(1) / cpp).toInt().coerceAtLeast(1)
            }
        }
    }

    private fun recomputeStarts() {
        var running = 0
        for (i in 0 until chapterCount) {
            starts[i] = running
            running += counts[i].coerceAtLeast(1)
        }
        totalPages = max(1, running)
    }
}
