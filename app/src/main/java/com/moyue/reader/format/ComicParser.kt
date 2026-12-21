package com.moyue.reader.format

import android.content.Context
import com.moyue.reader.data.Book
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.TocItem
import com.moyue.reader.reader.ComicSource
import com.moyue.reader.util.CoverUtil
import java.io.File

object ComicParser {
    fun parse(context: Context, book: Book): ParsedBook {
        val file = File(book.filePath)
        val source = ComicSource(file)
        try {
            val pages = source.pageCount
            if (pages <= 0) throw BookParseException("漫画里没有图片")
            val cover = runCatching {
                source.open(0)?.use { it.readBytes() }?.let {
                    CoverUtil.saveCover(context, it, book.id)
                }
            }.getOrNull()
            val toc = mutableListOf<TocItem>()
            var start = 0
            var section = 1
            while (start < pages) {
                val end = minOf(pages, start + 20)
                toc.add(
                    TocItem(
                        title = if (start == 0 && end == 1) "第 1 页" else "第 ${start + 1}-${end} 页",
                        chapterIndex = -1,
                        page = start,
                        level = 0
                    )
                )
                start = end
                section++
            }
            return ParsedBook(
                title = book.title,
                author = "未知作者",
                chapters = emptyList(),
                toc = toc,
                charCount = 0,
                wordCount = 0,
                pageCount = pages,
                coverFile = cover,
                tocGenerated = true
            )
        } finally {
            source.close()
        }
    }
}
