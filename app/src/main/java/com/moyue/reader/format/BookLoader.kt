package com.moyue.reader.format

import android.content.Context
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.Chapter
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.TextStats
import com.moyue.reader.data.TocItem
import com.moyue.reader.util.Fmt
import java.io.File
import java.nio.charset.Charset

class BookParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

object BookLoader {
    fun parse(context: Context, book: Book): ParsedBook {
        val file = File(book.filePath)
        if (!file.exists()) throw BookParseException("书籍文件不存在")
        return when (book.format) {
            BookFormat.TXT -> TxtParser.parse(file, book)
            BookFormat.EPUB -> EpubParser(context, book).parse()
            BookFormat.PDF -> PdfParser(context, book).parse()
            BookFormat.MOBI -> MobiParser(context, book).parse()
            BookFormat.COMIC -> ComicParser.parse(context, book)
        }
    }
}

object HtmlUtil {
    fun escape(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    fun stats(text: String): TextStats {
        val (chars, words) = Fmt.countText(text)
        return TextStats(chars, words)
    }

    fun isChinese(text: String): Boolean {
        var n = 0
        for (ch in text) if (ch.code in 0x3400..0x9FFF) n++
        return n > text.length / 20
    }

    fun paragraphsToHtml(text: String): String {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim('\n')
        val blocks = normalized.split(Regex("\\n\\s*\\n"))
        val sb = StringBuilder()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            if (isChinese(block) && lines.size > 1) {
                // 中文 TXT 常见“一行一段”，保留原有的段落节奏。
                for (line in lines) {
                    sb.append("<p>").append(escape(line)).append("</p>\n")
                }
            } else {
                val joined = if (isChinese(block)) lines.joinToString("") else lines.joinToString(" ")
                sb.append("<p>").append(escape(joined.trim())).append("</p>\n")
            }
        }
        return sb.toString()
    }

    fun firstHeading(html: String): String? {
        val m = Regex("<h[1-4][^>]*>(.*?)</h[1-4]>", RegexOption.IGNORE_CASE).find(html)
        return m?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotEmpty() }
    }
}

object TxtParser {
    private val headingRegex = Regex(
        "^\\s*(第[0-9零〇一二三四五六七八九十百千万两]+[章回节卷部篇集幕](?:[\\s　:：·、.]+.{0,36})?|" +
            "Chapter\\s+[0-9IVXLCDM]+(?:[\\s:：.-]+.{0,50})?|" +
            "CHAPTER\\s+[0-9IVXLCDM]+(?:[\\s:：.-]+.{0,50})?|" +
            "序章|序言|楔子|引子|前言|后记|尾声|终章|大结局|番外(?:篇)?|写在前面|写在后面)\\s*$",
        RegexOption.IGNORE_CASE
    )

    fun parse(file: File, book: Book): ParsedBook {
        val (charset, skipBytes) = detectCharset(file)
        var title = book.title.ifBlank { Fmt.cleanTitle(file.name) }
        var author = book.author
        val chapters = mutableListOf<Chapter>()
        var currentHeading: String? = null
        var currentShowHeading = false
        val buffer = StringBuilder(4096)
        var sectionCounter = 0
        var headingMatches = 0
        var lineIndex = 0
        var hasContent = false

        fun flushBuffer(splitSuffix: Int = 0) {
            val body = buffer.toString().trim()
            buffer.setLength(0)
            if (body.isEmpty() && currentHeading == null) return
            hasContent = true
            val baseTitle = currentHeading ?: run {
                sectionCounter++
                if (headingMatches > 0 && chapters.isEmpty()) "前言" else "第 $sectionCounter 节"
            }
            val finalTitle = if (splitSuffix > 1) "$baseTitle ($splitSuffix)" else baseTitle
            chapters.add(
                makeChapter(
                    title = finalTitle,
                    body = body,
                    heading = baseTitle,
                    showHeading = currentShowHeading && splitSuffix <= 1
                )
            )
        }

        var splitPart = 0
        java.io.FileInputStream(file).use { fis ->
            if (skipBytes > 0) fis.skip(skipBytes.toLong())
            java.io.BufferedReader(java.io.InputStreamReader(fis, charset), 64 * 1024).use { reader ->
                while (true) {
                    val rawLine = reader.readLine() ?: break
                    val t = rawLine.trim()
                    if (lineIndex < 12 && t.length in 2..80) {
                        val mt = Regex("^(?:书名|标题)\\s*[:：]\\s*(.+)$").find(t)
                        val ma = Regex("^(?:作者|著者)\\s*[:：]\\s*(.+)$").find(t)
                        if (mt != null && mt.groupValues[1].isNotBlank()) title = mt.groupValues[1].trim()
                        if (ma != null && ma.groupValues[1].isNotBlank()) author = ma.groupValues[1].trim()
                    }
                    lineIndex++

                    val isHeading = t.isNotEmpty() && t.length <= 48 &&
                        headingRegex.matches(t) && !t.endsWith("。") && !t.contains("，")
                    if (isHeading) {
                        headingMatches++
                        if (buffer.isNotEmpty() || currentHeading != null) {
                            flushBuffer(if (splitPart > 0) splitPart + 1 else 0)
                        }
                        currentHeading = t
                        currentShowHeading = true
                        splitPart = 0
                        continue
                    }

                    if (buffer.isNotEmpty()) buffer.append('\n')
                    buffer.append(rawLine)
                    // Stream-split oversized chapters/unheaded books on the fly so peak RAM stays minimal.
                    val chunkLimit = if (currentHeading == null) 9000 else 25000
                    if (buffer.length >= chunkLimit) {
                        splitPart++
                        flushBuffer(if (currentHeading != null) splitPart else 0)
                        if (currentHeading == null) splitPart = 0
                    }
                }
            }
        }
        if (buffer.isNotEmpty() || currentHeading != null) {
            flushBuffer(if (splitPart > 0) splitPart + 1 else 0)
        }
        if (!hasContent || chapters.isEmpty()) throw BookParseException("这本书没有可显示的正文。")

        val merged = mergeVolumeContext(chapters)
        val toc = merged.mapIndexed { index, ch -> TocItem(ch.title, index, level = 0) }
        var totalChars = 0L
        var totalWords = 0L
        for (ch in merged) {
            val st = HtmlUtil.stats(ch.text)
            totalChars += st.chars
            totalWords += st.words
        }
        return ParsedBook(
            title = title,
            author = author.ifBlank { "未知作者" },
            chapters = merged,
            toc = toc,
            charCount = totalChars,
            wordCount = totalWords,
            tocGenerated = true
        )
    }

    private fun detectCharset(file: File): Pair<Charset, Int> {
        val sample = ByteArray(64 * 1024)
        val len = runCatching {
            java.io.FileInputStream(file).use { input ->
                var total = 0
                while (total < sample.size) {
                    val n = input.read(sample, total, sample.size - total)
                    if (n <= 0) break
                    total += n
                }
                total
            }
        }.getOrDefault(0)
        if (len >= 3 && sample[0] == 0xEF.toByte() && sample[1] == 0xBB.toByte() && sample[2] == 0xBF.toByte()) {
            return Charsets.UTF_8 to 3
        }
        if (len >= 2 && sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) {
            return Charsets.UTF_16LE to 2
        }
        if (len >= 2 && sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) {
            return Charsets.UTF_16BE to 2
        }
        // Check UTF-8 validity on sample (stop 4 bytes early to avoid cutting a multibyte char at sample boundary)
        val checkLen = if (len == sample.size) len - 4 else len
        var validUtf8Seq = 0
        var invalidUtf8Seq = 0
        var i = 0
        while (i < checkLen) {
            val b0 = sample[i].toInt() and 0xFF
            when {
                b0 < 0x80 -> i++
                b0 in 0xC2..0xDF && i + 1 < len && (sample[i + 1].toInt() and 0xC0) == 0x80 -> {
                    validUtf8Seq++; i += 2
                }
                b0 in 0xE0..0xEF && i + 2 < len &&
                    (sample[i + 1].toInt() and 0xC0) == 0x80 &&
                    (sample[i + 2].toInt() and 0xC0) == 0x80 -> {
                    validUtf8Seq++; i += 3
                }
                b0 in 0xF0..0xF4 && i + 3 < len &&
                    (sample[i + 1].toInt() and 0xC0) == 0x80 &&
                    (sample[i + 2].toInt() and 0xC0) == 0x80 &&
                    (sample[i + 3].toInt() and 0xC0) == 0x80 -> {
                    validUtf8Seq++; i += 4
                }
                else -> { invalidUtf8Seq++; i++ }
            }
        }
        if (invalidUtf8Seq == 0 || (validUtf8Seq > 20 && validUtf8Seq > invalidUtf8Seq * 20)) {
            return Charsets.UTF_8 to 0
        }
        val gb = runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)
        return gb to 0
    }

    private fun isVolumeTitle(title: String): Boolean {
        return Regex(
            "^\\s*第[0-9零〇一二三四五六七八九十百千万两]+[卷部篇集册](?:[\\s　:：·、.].*)?$"
        ).matches(title.trim())
    }

    private fun mergeVolumeContext(chapters: List<Chapter>): List<Chapter> {
        val out = mutableListOf<Chapter>()
        var volume: String? = null
        for (chapter in chapters) {
            val title = chapter.title.trim()
            if (isVolumeTitle(title)) {
                volume = title
                // A volume title with no real body is only a divider. Fold it
                // into the next chapter instead of creating an empty page.
                if (chapter.text.trim().length < 40) continue
                out.add(chapter)
                continue
            }
            val combined = volume?.let { vol ->
                if (title.contains(vol) || vol.contains(title)) title else "$vol · $title"
            } ?: title
            out.add(if (combined == chapter.title) chapter else chapter.copy(title = combined))
        }
        return if (out.isEmpty()) chapters else out
    }

    private fun makeChapter(
        title: String,
        body: String,
        heading: String = title,
        showHeading: Boolean = true
    ): Chapter {
        val html = buildString {
            if (showHeading) {
                append("<h2 class=\"chapter-title\">").append(HtmlUtil.escape(heading)).append("</h2>\n")
            }
            append(HtmlUtil.paragraphsToHtml(body))
        }
        return Chapter(title = title, html = html, text = body)
    }
}

/**
 * 超大章节自动切分器：防止个别无分章或合集 TXT/MOBI 单章超过数十万字导致排版卡顿。
 */
object ChapterSplitter {
    fun splitOversizedPlain(chapters: List<Chapter>, maxChars: Int = 25000): List<Chapter> {
        if (chapters.none { it.text.length > maxChars }) return chapters
        val out = ArrayList<Chapter>(chapters.size + 8)
        for (ch in chapters) {
            if (ch.text.length <= maxChars) {
                out.add(ch)
                continue
            }
            val lines = ch.text.split('\n')
            val chunks = mutableListOf<String>()
            val current = StringBuilder()
            for (line in lines) {
                if (current.length > 0 && current.length + line.length + 1 > maxChars) {
                    chunks.add(current.toString().trim())
                    current.setLength(0)
                }
                if (current.isNotEmpty()) current.append('\n')
                current.append(line)
            }
            if (current.isNotBlank()) chunks.add(current.toString().trim())
            if (chunks.size <= 1) {
                out.add(ch)
            } else {
                chunks.forEachIndexed { idx, body ->
                    val partTitle = if (idx == 0) ch.title else "${ch.title} (${idx + 1})"
                    val html = buildString {
                        if (idx == 0 && ch.html.contains("chapter-title")) {
                            append("<h2 class=\"chapter-title\">").append(HtmlUtil.escape(ch.title)).append("</h2>\n")
                        }
                        append(HtmlUtil.paragraphsToHtml(body))
                    }
                    out.add(Chapter(title = partTitle, html = html, text = body, href = ch.href, anchor = ch.anchor))
                }
            }
        }
        return out
    }
}
