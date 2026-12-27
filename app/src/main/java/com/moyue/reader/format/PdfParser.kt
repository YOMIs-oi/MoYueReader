package com.moyue.reader.format

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.moyue.reader.data.Book
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.TocItem
import com.moyue.reader.util.CoverUtil
import com.moyue.reader.util.Fmt
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

class PdfParser(private val context: Context, private val book: Book) {
    fun parse(): ParsedBook {
        com.moyue.reader.App.ensurePdfBox()
        val file = File(book.filePath)
        var doc: PDDocument? = null
        try {
            doc = PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly())
            val pages = doc.numberOfPages
            if (pages <= 0) throw BookParseException("PDF 文件没有页面。")
            val info = doc.documentInformation
            val title = info.title?.trim().takeUnless { it.isNullOrBlank() }
                ?: book.title.ifBlank { Fmt.cleanTitle(file.name) }
            val author = info.author?.trim().takeUnless { it.isNullOrBlank() } ?: "未知作者"

            val toc = mutableListOf<TocItem>()
            val outlines = doc.documentCatalog.documentOutline
            if (outlines != null) {
                walkOutline(doc, outlines.firstChild, 0, toc)
            }
            var generated = false
            val sampleStats = StringBuilder()
            var sampledPages = 0
            if (toc.size < 2) {
                generated = true
                toc.clear()
                toc.addAll(generateToc(doc, pages, sampleStats).also { sampledPages = minOf(pages, MAX_SCAN_PAGES) })
            } else {
                // Sample up to 24 pages evenly for fast char/word estimation instead of stripping all 500+ pages.
                val stripper = PDFTextStripper().apply { sortByPosition = true }
                val step = maxOf(1, pages / 24)
                var p = 1
                while (p <= pages && sampledPages < 24) {
                    stripper.startPage = p
                    stripper.endPage = p
                    val pageText = runCatching { stripper.getText(doc) }.getOrDefault("")
                    sampleStats.append(pageText).append('\n')
                    sampledPages++
                    p += step
                }
            }

            val rawStats = HtmlUtil.stats(sampleStats.toString())
            val scale = if (sampledPages in 1 until pages) pages.toDouble() / sampledPages else 1.0
            val estChars = (rawStats.chars * scale).toLong()
            val estWords = (rawStats.words * scale).toLong()
            val cover = renderCover(file)
            return ParsedBook(
                title = title,
                author = author,
                chapters = emptyList(),
                toc = toc.distinctBy { "${it.page}-${it.title}" },
                charCount = estChars,
                wordCount = estWords,
                pageCount = pages,
                coverFile = cover,
                tocGenerated = generated
            )
        } catch (e: BookParseException) {
            throw e
        } catch (e: Exception) {
            throw BookParseException("PDF 文件无法解析。", e)
        } finally {
            runCatching { doc?.close() }
        }
    }

    private fun walkOutline(
        doc: PDDocument,
        first: PDOutlineItem?,
        level: Int,
        out: MutableList<TocItem>
    ) {
        var item = first
        var guard = 0
        while (item != null && guard < 2000) {
            guard++
            val current = item
            val title = current.title?.trim().orEmpty()
            if (title.isNotBlank()) {
                val page = runCatching {
                    val found = current.findDestinationPage(doc)
                    if (found != null) {
                        doc.pages.indexOf(found)
                    } else {
                        val pageDest = current.destination as? PDPageDestination
                        when {
                            pageDest?.page != null -> doc.pages.indexOf(pageDest.page)
                            pageDest?.pageNumber != null && pageDest.pageNumber >= 0 -> pageDest.pageNumber
                            else -> -1
                        }
                    }
                }.getOrDefault(-1)
                if (page in 0 until doc.numberOfPages) {
                    out.add(TocItem(title.take(120), chapterIndex = -1, page = page, level = level))
                }
            }
            runCatching { walkOutline(doc, current.firstChild, level + 1, out) }
            item = runCatching { current.nextSibling }.getOrNull()
        }
    }

    private fun generateToc(doc: PDDocument, pages: Int, sampleSink: StringBuilder): List<TocItem> {
        val out = mutableListOf<TocItem>()
        val heading = Regex(
            "^\\s*(第[0-9零〇一二三四五六七八九十百千万两]+[章回节卷部篇集幕].{0,36}|" +
                "Chapter\\s+[0-9IVXLCDM]+.{0,40}|" +
                "CHAPTER\\s+[0-9IVXLCDM]+.{0,40}|序章|前言|后记|尾声|番外|参考文献|附录)\\s*$",
            RegexOption.IGNORE_CASE
        )
        val stripper = PDFTextStripper().apply { sortByPosition = true }
        val limit = minOf(pages, MAX_SCAN_PAGES)
        for (page in 1..limit) {
            stripper.startPage = page
            stripper.endPage = page
            val text = runCatching { stripper.getText(doc) }.getOrDefault("")
            sampleSink.append(text).append('\n')
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(6)
            for (line in lines) {
                if (line.length in 2..48 && heading.matches(line)) {
                    out.add(TocItem(line, chapterIndex = -1, page = page - 1, level = 0))
                    break
                }
            }
        }
        if (out.size < 2) {
            out.clear()
            var p = 0
            var n = 1
            while (p < pages) {
                val end = minOf(pages, p + 20)
                out.add(TocItem("第 $n 节 · 第 ${p + 1}-${end} 页", chapterIndex = -1, page = p))
                p = end
                n++
            }
        }
        return out
    }

    companion object {
        private const val MAX_SCAN_PAGES = 60
    }

    private fun renderCover(file: File): File? {
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use rendererUse@ { renderer ->
                    if (renderer.pageCount <= 0) return@rendererUse null
                    renderer.openPage(0).use { page ->
                        val pw = page.width.coerceAtLeast(1)
                        val ph = page.height.coerceAtLeast(1)
                        val width = 600
                        val height = (width * ph.toFloat() / pw.toFloat()).toInt().coerceIn(1, 1400)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            CoverUtil.saveBitmap(bitmap, book.id)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }.getOrNull()
    }
}
