package com.moyue.reader.format

import android.content.Context
import android.net.Uri
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookCache
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.Store
import com.moyue.reader.util.Fmt
import kotlinx.coroutines.CancellationException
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
                mime.contains("mobipocket") || mime.contains("x-mobipocket") || mime.contains("amazon.ebook") -> BookFormat.MOBI
                mime.contains("comicbook") -> BookFormat.COMIC
                mime.startsWith("text/") -> BookFormat.TXT
                else -> null
            }
        }
        if (format == null) {
            format = detectFormat(context, uri)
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
        if (Store.hasDuplicateBook(displayName, size)) throw DuplicateBookException(displayName)

        val id = UUID.randomUUID().toString()
        val target = File(Store.booksDir, "$id.$ext")
        var copied = 0L
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    copied += n
                }
            }
        } ?: throw BookParseException("无法读取文件")
        if (copied <= 0) {
            target.delete()
            throw BookParseException("无法读取文件")
        }
        val contentHash = digest.digest().joinToString("") { "%02x".format(it) }
        if (Store.hasDuplicateBook(displayName, copied, contentHash)) {
            target.delete()
            throw DuplicateBookException(displayName)
        }

        val book = Book(
            id = id,
            title = Fmt.cleanTitle(displayName),
            author = "",
            format = format,
            filePath = target.absolutePath,
            sizeBytes = copied,
            folderId = folderId,
            importedFileName = displayName,
            contentHash = contentHash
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
                .onFailure { if (it is CancellationException) throw it }
            if (!Store.addBookIfAbsent(book, displayName, size)) {
                throw DuplicateBookException(displayName)
            }
            book
        } catch (e: Exception) {
            runCatching { target.delete() }
            runCatching { File(Store.coversDir, "$id.jpg").delete() }
            runCatching { File(Store.assetsDir, id).deleteRecursively() }
            throw e
        }
    }

    /**
     * 从本地临时文件直接导入书架（供局域网 Wi-Fi 传书使用）。
     */
    suspend fun importLocalFile(
        context: Context,
        sourceFile: File,
        displayName: String,
        folderId: String?,
        onStep: (String) -> Unit = {}
    ): Book = withContext(Dispatchers.IO) {
        onStep(displayName)
        var format = BookFormat.fromFileName(displayName)
        if (format == null) {
            format = detectFormatFromFile(sourceFile)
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
        val size = sourceFile.length()
        if (size <= 0L) throw BookParseException("空文件无法导入")
        if (Store.hasDuplicateBook(displayName, size)) throw DuplicateBookException(displayName)

        val id = UUID.randomUUID().toString()
        val target = File(Store.booksDir, "$id.$ext")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        sourceFile.inputStream().use { input ->
            target.outputStream().use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    digest.update(buf, 0, n)
                }
            }
        }
        val contentHash = digest.digest().joinToString("") { "%02x".format(it) }
        if (Store.hasDuplicateBook(displayName, size, contentHash)) {
            target.delete()
            throw DuplicateBookException(displayName)
        }
        val book = Book(
            id = id,
            title = Fmt.cleanTitle(displayName),
            author = "",
            format = format,
            filePath = target.absolutePath,
            sizeBytes = size,
            folderId = folderId,
            importedFileName = displayName,
            contentHash = contentHash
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
                .onFailure { if (it is CancellationException) throw it }
            if (!Store.addBookIfAbsent(book, displayName, size)) {
                throw DuplicateBookException(displayName)
            }
            book
        } catch (e: Exception) {
            runCatching { target.delete() }
            runCatching { File(Store.coversDir, "$id.jpg").delete() }
            runCatching { File(Store.assetsDir, id).deleteRecursively() }
            throw e
        }
    }
}

private fun detectFormatFromFile(file: File): BookFormat? {
    val head = ByteArray(8192)
    val read = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
    if (read <= 0) return null
    if (read >= 4 && head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() &&
        head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()
    ) return BookFormat.PDF
    if (read >= 4 && head[0] == 'R'.code.toByte() && head[1] == 'a'.code.toByte() &&
        head[2] == 'r'.code.toByte() && head[3] == '!'.code.toByte()
    ) return BookFormat.COMIC
    if (read >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
        return runCatching {
            java.util.zip.ZipFile(file).use { zf ->
                if (zf.getEntry("META-INF/container.xml") != null || zf.getEntry("mimetype") != null) {
                    BookFormat.EPUB
                } else {
                    BookFormat.COMIC
                }
            }
        }.getOrDefault(BookFormat.EPUB)
    }
    if (read >= 68) {
        val type = String(head, 60, 8, Charsets.US_ASCII)
        if (type == "BOOKMOBI" || type == "TEXtREAd") return BookFormat.MOBI
    }
    var printable = 0
    for (i in 0 until read) {
        val b = head[i].toInt() and 0xFF
        if (b == 0) return null
        if (b == 9 || b == 10 || b == 13 || b in 32..126 || b >= 0x80) printable++
    }
    return if (printable > read * 0.75) BookFormat.TXT else null
}

class DuplicateBookException(val name: String) : Exception("重复书籍：$name")

private fun detectFormat(context: Context, uri: Uri): BookFormat? {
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
    if (read >= 4 && head[0] == 'R'.code.toByte() && head[1] == 'a'.code.toByte() &&
        head[2] == 'r'.code.toByte() && head[3] == '!'.code.toByte()
    ) return BookFormat.COMIC
    if (read >= 2 && (
            (head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) ||
            (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte())
        )
    ) return BookFormat.TXT
    if (read >= 68) {
        val type = String(head, 60, 8, Charsets.US_ASCII)
        if (type == "BOOKMOBI" || type == "TEXtREAd") return BookFormat.MOBI
    }
    var printable = 0
    for (i in 0 until read) {
        val b = head[i].toInt() and 0xFF
        if (b == 0) return null
        // Include UTF-8 continuation / GBK trailing bytes (0x80..0xBF) so Chinese TXT is recognized
        if (b == 9 || b == 10 || b == 13 || b in 32..126 || b >= 0x80) printable++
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
                        return@runCatching BookFormat.EPUB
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
