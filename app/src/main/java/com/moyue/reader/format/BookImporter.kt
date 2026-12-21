package com.moyue.reader.format

import android.content.Context
import android.net.Uri
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookCache
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.Store
import com.moyue.reader.util.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

object BookImporter {
    suspend fun import(
        context: Context,
        uri: Uri,
        folderId: String?,
        onStep: (String) -> Unit = {}
    ): Book = withContext(Dispatchers.IO) {
        val displayName = Fmt.displayName(context, uri)
        onStep(displayName)
        var format = BookFormat.fromFileName(displayName)
        if (format == null) {
            val mime = context.contentResolver.getType(uri).orEmpty()
            format = when {
                mime.contains("epub") -> BookFormat.EPUB
                mime.contains("pdf") -> BookFormat.PDF
                mime.contains("mobipocket") || mime.contains("x-mobipocket") -> BookFormat.MOBI
                mime.startsWith("text/") -> BookFormat.TXT
                else -> null
            }
        }
        if (format == null) {
            format = detectFormat(context, uri, displayName)
        }
        format ?: throw BookParseException("暂不支持该格式：$displayName")
        val ext = displayName.substringAfterLast('.', "").lowercase().ifBlank {
            when (format) {
                BookFormat.TXT -> "txt"
                BookFormat.EPUB -> "epub"
                BookFormat.PDF -> "pdf"
                BookFormat.MOBI -> "mobi"
                BookFormat.COMIC -> if (displayName.contains("cbr", true) || displayName.contains("rar", true)) "cbr" else "cbz"
            }
        }
        val size = Fmt.sizeOf(context, uri)
        val duplicate = Store.library().books.firstOrNull {
            it.importedFileName == displayName && (size <= 0 || it.sizeBytes == size)
        }
        if (duplicate != null) throw DuplicateBookException(displayName)

        val id = UUID.randomUUID().toString()
        val target = File(Store.booksDir, "$id.$ext")
        var copied = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                copied = input.copyTo(output)
            }
        } ?: throw BookParseException("无法读取文件")
        if (copied <= 0) {
            target.delete()
            throw BookParseException("无法读取文件")
        }

        val book = Book(
            id = id,
            title = Fmt.cleanTitle(displayName),
            author = "",
            format = format,
            filePath = target.absolutePath,
            sizeBytes = copied,
            folderId = folderId,
            importedFileName = displayName
        )
        try {
            onStep("正在整理《${book.title}》…")
            val parsed = BookLoader.parse(context, book)
            book.title = parsed.title.ifBlank { book.title }
            book.author = parsed.author.ifBlank { "未知作者" }
            book.charCount = parsed.charCount
            book.wordCount = parsed.wordCount
            book.chapterCount = if (format == BookFormat.PDF || format == BookFormat.COMIC) parsed.toc.size else parsed.chapters.size
            book.pageCount = parsed.pageCount
            book.coverPath = parsed.coverFile?.absolutePath
            onStep("正在缓存书页…")
            runCatching { BookCache.save(context, book, parsed) }
            Store.addBook(book)
            book
        } catch (e: Exception) {
            runCatching { target.delete() }
            runCatching { File(Store.coversDir, "$id.jpg").delete() }
            runCatching { File(Store.assetsDir, id).deleteRecursively() }
            throw e
        }
    }
}

class DuplicateBookException(val name: String) : Exception("重复书籍：$name")

private fun detectFormat(context: Context, uri: Uri, name: String): BookFormat? {
    val head = ByteArray(8192)
    val read = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            var total = 0
            while (total < head.size) {
                val n = input.read(head, total, head.size - total)
                if (n <= 0) break
                total += n
            }
            total
        } ?: 0
    }.getOrDefault(0)
    if (read <= 0) return null
    if (read >= 4 && head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() &&
        head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()
    ) return BookFormat.PDF
    if (read >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
        return detectZipFormat(context, uri)
    }
    if (read >= 68) {
        val type = String(head, 60, 8, Charsets.US_ASCII)
        if (type == "BOOKMOBI" || type == "TEXtREAd") return BookFormat.MOBI
    }
    var printable = 0
    for (i in 0 until read) {
        val b = head[i].toInt() and 0xFF
        if (b == 0) break
        if (b == 9 || b == 10 || b == 13 || b in 32..126 || b >= 0xC0) printable++
    }
    if (printable > read * 0.75) return BookFormat.TXT
    return null
}

private fun detectZipFormat(context: Context, uri: Uri): BookFormat {
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            java.util.zip.ZipInputStream(input).use { zis ->
                var hasImages = false
                var scanned = 0
                while (scanned < 64) {
                    val entry = zis.nextEntry ?: break
                    val entryName = entry.name
                    if (entryName.equals("META-INF/container.xml", true) ||
                        entryName.equals("mimetype", true)
                    ) {
                        return@use BookFormat.EPUB
                    }
                    val ext = entryName.substringAfterLast('.', "").lowercase()
                    if (ext in com.moyue.reader.reader.ComicSource.IMAGE_EXTENSIONS) {
                        hasImages = true
                    }
                    scanned++
                }
                if (hasImages) BookFormat.COMIC else BookFormat.EPUB
            }
        } ?: BookFormat.EPUB
    }.getOrDefault(BookFormat.EPUB)
}
