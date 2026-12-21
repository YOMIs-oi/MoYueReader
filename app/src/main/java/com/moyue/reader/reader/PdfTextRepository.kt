package com.moyue.reader.reader

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.Closeable
import java.io.File

class PdfTextRepository(file: File) : Closeable {
    private val file: File = file
    private var doc: PDDocument? = null
    private var allTexts: List<String>? = null

    private fun document(): PDDocument {
        doc?.let { return it }
        com.moyue.reader.App.ensurePdfBox()
        val loaded = PDDocument.load(file)
        doc = loaded
        return loaded
    }

    fun pageText(page: Int): String {
        val d = document()
        if (page < 0 || page >= d.numberOfPages) return ""
        return runCatching {
            PDFTextStripper().apply {
                sortByPosition = true
                startPage = page + 1
                endPage = page + 1
            }.getText(d)
        }.getOrDefault("")
    }

    fun allPages(): List<String> {
        allTexts?.let { return it }
        val d = document()
        val out = ArrayList<String>(d.numberOfPages)
        val stripper = PDFTextStripper().apply { sortByPosition = true }
        for (i in 1..d.numberOfPages) {
            stripper.startPage = i
            stripper.endPage = i
            out.add(runCatching { stripper.getText(d) }.getOrDefault(""))
        }
        allTexts = out
        return out
    }

    override fun close() {
        runCatching { doc?.close() }
        doc = null
        allTexts = null
    }
}
