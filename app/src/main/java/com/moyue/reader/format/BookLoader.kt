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
        val bytes = file.readBytes()
        val text = decode(bytes).replace("\r\n", "\n").replace('\r', '\n')
        if (text.isBlank()) throw BookParseException("这本书没有可显示的正文。")

        val lines = text.lines()
        var title = book.title.ifBlank { Fmt.cleanTitle(file.name) }
        var author = book.author
        for (line in lines.take(12)) {
            val t = line.trim()
            if (t.length in 2..80) {
                val mt = Regex("^(?:书名|标题)\\s*[:：]\\s*(.+)$").find(t)
                val ma = Regex("^(?:作者|著者)\\s*[:：]\\s*(.+)$").find(t)
                if (mt != null && mt.groupValues[1].isNotBlank()) title = mt.groupValues[1].trim()
                if (ma != null && ma.groupValues[1].isNotBlank()) author = ma.groupValues[1].trim()
            }
        }

        val headingIndices = mutableListOf<Int>()
        for ((i, line) in lines.withIndex()) {
            val t = line.trim()
            if (t.isEmpty() || t.length > 48) continue
            if (headingRegex.matches(t) && !t.endsWith("。") && !t.contains("，")) {
                headingIndices.add(i)
            }
        }

        val chapters = mutableListOf<Chapter>()
        if (headingIndices.size >= 2) {
            val first = headingIndices.first()
            if (first > 0) {
                val preface = lines.subList(0, first).joinToString("\n").trim()
                if (preface.isNotBlank()) {
                    chapters.add(makeChapter("前言", preface, showHeading = false))
                }
            }
            for ((n, idx) in headingIndices.withIndex()) {
                val end = if (n + 1 < headingIndices.size) headingIndices[n + 1] else lines.size
                val heading = lines[idx].trim()
                val body = lines.subList(idx + 1, end).joinToString("\n").trim()
                chapters.add(makeChapter(heading, body, heading))
            }
        }

        if (chapters.sumOf { it.text.length } < text.length / 2) {
            chapters.clear()
            val cleanLines = lines.filter { it.isNotBlank() }
            var start = 0
            var section = 1
            while (start < cleanLines.size) {
                var end = start
                var size = 0
                while (end < cleanLines.size && size < 9000) {
                    size += cleanLines[end].length
                    end++
                }
                if (end < cleanLines.size && end - start > 8) {
                    // try to stop at a blank-ish boundary
                    var probe = end
                    while (probe > start + 4 && cleanLines[probe - 1].trim().isNotEmpty()) probe--
                    if (probe > start + 4) end = probe
                }
                val body = cleanLines.subList(start, end).joinToString("\n")
                chapters.add(makeChapter("第 $section 节", body, showHeading = false))
                section++
                start = end
            }
        }

        if (chapters.isEmpty()) chapters.add(makeChapter("正文", text, showHeading = false))

        val merged = mergeVolumeContext(chapters)
        val safeChapters = ChapterSplitter.splitOversizedPlain(merged, maxChars = 25000)
        chapters.clear()
        chapters.addAll(safeChapters)

        val toc = chapters.mapIndexed { index, ch ->
            TocItem(ch.title, index, level = 0)
        }
        val allText = chapters.joinToString("\n") { it.text }
        val stats = HtmlUtil.stats(allText)
        return ParsedBook(
            title = title,
            author = author.ifBlank { "未知作者" },
            chapters = chapters,
            toc = toc,
            charCount = stats.chars,
            wordCount = stats.words,
            tocGenerated = true
        )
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

    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val utf8 = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()
        if (utf8 != null) return utf8
        val gb = runCatching { String(bytes, Charset.forName("GB18030")) }.getOrNull()
        if (gb != null && gb.isNotBlank()) return gb
        return String(bytes, Charsets.UTF_8)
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
