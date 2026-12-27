package com.moyue.reader.reader

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.Closeable
import java.io.File

/**
 * 线程安全的 PDF 文本抽取器：
 * 所有 PDDocument 加载、抽取与关闭统一加锁，并使用临时文件缓存防止大 PDF OOM 或句柄泄漏。
 */
class PdfTextRepository(private val file: File) : Closeable {
    private val lock = Any()
    private var doc: PDDocument? = null
    private var allTexts: List<String>? = null
    @Volatile
    private var closed = false

    private fun documentLocked(): PDDocument? {
        if (closed) return null
        doc?.let { return it }
        com.moyue.reader.App.ensurePdfBox()
        val loaded = PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly())
        if (closed) {
            runCatching { loaded.close() }
            return null
        }
        doc = loaded
        return loaded
    }

    fun pageText(page: Int): String = synchronized(lock) {
        val d = documentLocked() ?: return ""
        if (page < 0 || page >= d.numberOfPages) return ""
        runCatching {
            PDFTextStripper().apply {
                sortByPosition = true
                startPage = page + 1
                endPage = page + 1
            }.getText(d)
        }.getOrDefault("")
    }

    fun allPages(): List<String> = synchronized(lock) {
        allTexts?.let { return it }
        val d = documentLocked() ?: return emptyList()
        val out = ArrayList<String>(d.numberOfPages)
        val stripper = PDFTextStripper().apply { sortByPosition = true }
        for (i in 1..d.numberOfPages) {
            if (closed) break
            stripper.startPage = i
            stripper.endPage = i
            out.add(runCatching { stripper.getText(d) }.getOrDefault(""))
        }
        if (!closed) allTexts = out
        out
    }

    override fun close() {
        closed = true
        synchronized(lock) {
            runCatching { doc?.close() }
            doc = null
            allTexts = null
        }
    }
}
