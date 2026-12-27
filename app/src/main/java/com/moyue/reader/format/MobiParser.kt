package com.moyue.reader.format

import android.content.Context
import com.moyue.reader.data.Book
import com.moyue.reader.data.Chapter
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.TocItem
import com.moyue.reader.util.CoverUtil
import com.moyue.reader.util.Fmt
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

class MobiParser(private val context: Context, private val book: Book) {
    private lateinit var data: ByteArray
    private lateinit var offsets: IntArray
    private var recordCount = 0

    fun parse(): ParsedBook {
        data = File(book.filePath).readBytes()
        if (data.size < 100) throw BookParseException("MOBI 文件不完整。")
        recordCount = u16(data, 76)
        if (recordCount <= 1) throw BookParseException("MOBI 文件没有正文记录。")
        offsets = IntArray(recordCount) { i -> u32(data, 78 + i * 8) }
        val rec0 = record(0)
        val compression = u16(rec0, 0)
        val textLength = u32(rec0, 4)
        var textRecords = u16(rec0, 8)
        val encryption = u16(rec0, 12)
        if (encryption != 0) throw BookParseException("这本 MOBI 带有 DRM 保护，无法打开。")
        if (compression != 1 && compression != 2) {
            throw BookParseException("这本 MOBI 使用了暂不支持的 HUFF/CDIC 压缩。")
        }
        if (textRecords <= 0) textRecords = (recordCount - 1).coerceAtLeast(1)

        val mobiStart = 16
        val isMobi = rec0.size >= 24 && String(rec0, mobiStart, 4, Charsets.US_ASCII) == "MOBI"
        var encoding = 65001
        var headerLength = 0
        var fullName = ""
        var firstImage = 0
        var extraDataFlags = 0
        if (isMobi) {
            headerLength = u32(rec0, mobiStart + 4)
            encoding = u32(rec0, mobiStart + 12)
            val nameOffset = u32(rec0, mobiStart + 68)
            val nameLength = u32(rec0, mobiStart + 72)
            if (nameOffset > 0 && nameLength > 0 &&
                nameOffset.toLong() + nameLength.toLong() <= rec0.size.toLong()
            ) {
                val nameCharset = if (encoding == 65001) Charsets.UTF_8 else Charset.forName("windows-1252")
                fullName = decodeBytes(rec0.copyOfRange(nameOffset, nameOffset + nameLength), nameCharset).trim()
            }
            firstImage = u32(rec0, mobiStart + 92)
            if (headerLength >= 228 && mobiStart + 228 <= rec0.size) {
                extraDataFlags = u16(rec0, mobiStart + 226)
            }
        }
        val charset = when (encoding) {
            65001 -> Charsets.UTF_8
            1252 -> Charset.forName("windows-1252")
            65002 -> Charsets.UTF_16LE
            else -> Charset.forName("windows-1252")
        }

        if (fullName.isBlank()) {
            fullName = String(data, 0, minOf(32, data.size), charset).substringBefore('\u0000').trim()
        }

        val exth = if (isMobi && headerLength > 0) parseExth(rec0, mobiStart + headerLength) else Exth()
        val title = exth.title.ifBlank { fullName.ifBlank { book.title.ifBlank { Fmt.cleanTitle(File(book.filePath).name) } } }
        val author = exth.author.ifBlank { "未知作者" }

        val safeCap = textLength.coerceIn(1024, 32 * 1024 * 1024)
        val raw = ByteArrayOutputStream(safeCap)
        for (i in 1..minOf(textRecords, recordCount - 1)) {
            val rawRec = record(i)
            val rec = stripTrailingExtraData(rawRec, extraDataFlags)
            val chunk = if (compression == 2) decompressPalmDoc(rec) else rec
            raw.write(chunk)
        }
        var bytes = raw.toByteArray()
        if (textLength in 1..bytes.size) bytes = bytes.copyOf(textLength)
        var html = decodeBytes(bytes, charset).replace("\u0000", "")

        val cover = runCatching {
            val coverOffset = if (exth.coverOffset >= 0) exth.coverOffset else exth.thumbOffset
            if (coverOffset >= 0 && firstImage > 0) {
                val idx = firstImage + coverOffset
                if (idx in 1 until recordCount) {
                    val img = record(idx)
                    CoverUtil.saveCover(context, img, book.id)
                } else null
            } else null
        }.getOrNull()

        if (!html.contains("<", ignoreCase = false)) {
            html = HtmlUtil.paragraphsToHtml(html)
        }

        val parts = Regex("(?is)<mbp:pagebreak[^>]*>").split(html)
        val chapters = mutableListOf<Chapter>()
        val chapterHeads = mutableListOf<MutableList<TocItem>>()
        for ((partIndex, part) in parts.withIndex()) {
            val doc = runCatching { Jsoup.parse(part) }.getOrNull() ?: continue
            val body = doc.body() ?: continue
            body.select("script,style,link,iframe,object,embed,video,audio,form,input,button").remove()
            for (el in body.allElements) {
                val keys = el.attributes().asList().map { it.key }
                for (key in keys) {
                    if (key.startsWith("on")) el.removeAttr(key)
                }
            }
            body.select("[style]").removeAttr("style")
            body.select("a[filepos]").forEach { it.removeAttr("href") }
            body.select("a[href^=javascript], a[href^=data]").forEach { it.removeAttr("href") }
            body.select("img").forEach { img ->
                val rawSrc = img.attr("src").trim()
                val recIdx = img.attr("recindex").trim().toIntOrNull()
                    ?: if (rawSrc.startsWith("kindle:embed:", ignoreCase = true)) {
                        rawSrc.removePrefix("kindle:embed:").substringBefore('?').toIntOrNull(16)
                    } else null
                if (recIdx != null && recIdx > 0 && firstImage > 0) {
                    val targetIdx = firstImage + recIdx - 1
                    val savedName = if (targetIdx in 1 until recordCount) {
                        extractMobiImage(targetIdx, recIdx)
                    } else null
                    if (savedName != null) {
                        img.attr("src", savedName)
                        img.removeAttr("recindex")
                        img.removeAttr("width")
                        img.removeAttr("height")
                    } else {
                        img.remove()
                    }
                } else if (img.attr("recindex").isNotBlank() || rawSrc.startsWith("kindle:embed:", ignoreCase = true)) {
                    img.remove()
                }
            }
            val text = body.select("p,div,h1,h2,h3,h4,li,blockquote").joinToString("\n") { it.text().trim() }
                .ifBlank { body.text().trim() }
            if (text.isBlank() && body.select("img,svg").isEmpty()) continue
            val h = body.selectFirst("h1,h2,h3")
            val chapterTitle = h?.text()?.trim()?.take(60)
                ?: if (parts.size == 1) "正文" else "第 ${partIndex + 1} 节"
            // Keep generated section names in the TOC only; do not print a
            // synthetic "第 N 节" heading in the reading text.
            chapterHeads.add(mutableListOf())
            collectHeads(body, chapters.size, chapterHeads.last())
            chapters.add(Chapter(chapterTitle, body.html(), text))
        }
        if (chapters.isEmpty()) throw BookParseException("这本 MOBI 没有可显示的正文。")

        val finalChapters = if (chapters.any { it.text.length > 30000 } && chapterHeads.flatten().size < 2) {
            ChapterSplitter.splitOversizedPlain(chapters, maxChars = 25000)
        } else {
            chapters
        }
        var toc = if (finalChapters === chapters) {
            chapterHeads.flatten().distinctBy { "${it.chapterIndex}-${it.anchor}" }
        } else {
            emptyList()
        }
        if (toc.size < 2) toc = finalChapters.mapIndexed { i, c -> TocItem(c.title, i) }
        val all = finalChapters.joinToString("\n") { it.text }
        val stats = HtmlUtil.stats(all)
        return ParsedBook(
            title = title,
            author = author,
            chapters = finalChapters,
            toc = toc,
            charCount = stats.chars,
            wordCount = stats.words,
            coverFile = cover,
            tocGenerated = true
        )
    }

    private data class Exth(
        val title: String = "",
        val author: String = "",
        val coverOffset: Int = -1,
        val thumbOffset: Int = -1
    )

    private fun parseExth(rec0: ByteArray, start: Int): Exth {
        var pos = start
        if (pos < 0 || pos + 12 > rec0.size) return Exth()
        if (String(rec0, pos, 4, Charsets.US_ASCII) != "EXTH") {
            var found = -1
            for (p in (start + 1)..minOf(rec0.size - 4, start + 24)) {
                if (String(rec0, p, 4, Charsets.US_ASCII) == "EXTH") {
                    found = p; break
                }
            }
            if (found < 0) return Exth()
            pos = found
        }
        val count = u32(rec0, pos + 8)
        var p = pos + 12
        var title = ""
        var author = ""
        var cover = -1
        var thumb = -1
        var guard = 0
        while (p + 8 <= rec0.size && guard < minOf(count, 512)) {
            val type = u32(rec0, p)
            val len = u32(rec0, p + 4)
            if (len < 8 || p.toLong() + len.toLong() > rec0.size.toLong()) break
            val payload = rec0.copyOfRange(p + 8, p + len)
            when (type) {
                100, 517 -> if (author.isBlank()) author = decodeBytes(payload, Charsets.UTF_8).trim()
                503, 508 -> if (title.isBlank()) title = decodeBytes(payload, Charsets.UTF_8).trim()
                201 -> if (payload.size >= 4) cover = u32(payload, 0)
                202 -> if (payload.size >= 4) thumb = u32(payload, 0)
            }
            p += len
            guard++
        }
        return Exth(title, author, cover, thumb)
    }

    private fun collectHeads(body: Element, chapterIndex: Int, out: MutableList<TocItem>) {
        var n = 0
        for (h in body.select("h1,h2,h3,h4")) {
            val text = h.text().trim()
            if (text.isBlank()) continue
            var id = h.id()
            if (id.isBlank()) {
                id = "mobi-h-$chapterIndex-$n"
                h.attr("id", id)
            }
            out.add(TocItem(text.take(80), chapterIndex, id, level = (h.tagName().lastOrNull()?.digitToIntOrNull() ?: 1) - 1))
            n++
        }
    }

    private fun extractMobiImage(recordIndex: Int, recIdx: Int): String? {
        return runCatching {
            val bytes = record(recordIndex)
            if (bytes.size < 16) return null
            val ext = when {
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "png"
                bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() -> "gif"
                bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() -> "webp"
                else -> return null
            }
            val fileName = "mobi_img_$recIdx.$ext"
            val target = File(File(context.filesDir, "reader/assets/${book.id}"), fileName)
            if (!target.exists()) {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
            fileName
        }.getOrNull()
    }

    private fun decompressPalmDoc(input: ByteArray): ByteArray = decompressPalmDocBytes(input)

    /**
     * 剥离 MOBI6/KF8 记录尾部的 extraDataFlags 附加字节（含多字节重叠标记），
     * 防止每 ~4KB 出现乱码与断裂标签。
     */
    private fun stripTrailingExtraData(record: ByteArray, extraDataFlags: Int): ByteArray {
        if (extraDataFlags == 0 || record.isEmpty()) return record
        var end = record.size
        // Process high-order extra entry bits (bit 1..15) backwards using variable-width trailing integer size
        var flags = extraDataFlags shr 1
        while (flags != 0 && end > 0) {
            if ((flags and 1) != 0) {
                var size = 0
                var shift = 0
                var pos = end - 1
                while (pos >= 0 && shift < 28) {
                    val b = record[pos].toInt() and 0xFF
                    size = size or ((b and 0x7F) shl shift)
                    shift += 7
                    pos--
                    if ((b and 0x80) != 0) break
                }
                end = (end - size).coerceAtLeast(0)
            }
            flags = flags shr 1
        }
        // Bit 0: multibyte character overlap trailer (low 2 bits of last byte + 1)
        if ((extraDataFlags and 1) != 0 && end > 0) {
            val overlap = (record[end - 1].toInt() and 0x03) + 1
            end = (end - overlap).coerceAtLeast(0)
        }
        return if (end == record.size) record else record.copyOf(end)
    }

    companion object {
        fun decompressPalmDocBytes(input: ByteArray): ByteArray {
            var out = ByteArray(maxOf(input.size * 3, 4096))
            var len = 0
            fun ensure(extra: Int) {
                if (len + extra <= out.size) return
                var size = out.size
                while (size < len + extra) size *= 2
                out = out.copyOf(size)
            }
            fun put(value: Int) {
                ensure(1)
                out[len++] = value.toByte()
            }
            var i = 0
            while (i < input.size) {
                val c = input[i].toInt() and 0xFF
                i++
                when {
                    c == 0 -> put(0)
                    c <= 8 -> {
                        repeat(c) {
                            if (i < input.size) {
                                put(input[i].toInt() and 0xFF)
                                i++
                            }
                        }
                    }
                    c <= 0x7F -> put(c)
                    c <= 0xBF -> {
                        if (i < input.size) {
                            val c2 = (c shl 8) or (input[i].toInt() and 0xFF)
                            i++
                            val distance = (c2 shr 3) and 0x7FF
                            val length = (c2 and 0x07) + 3
                            if (distance in 1..len) {
                                repeat(length) {
                                    ensure(1)
                                    out[len] = out[len - distance]
                                    len++
                                }
                            }
                        }
                    }
                    else -> {
                        put(' '.code)
                        put(c xor 0x80)
                    }
                }
            }
            return out.copyOf(len)
        }
    }

    private fun record(index: Int): ByteArray {
        val start = offsets.getOrElse(index) { data.size }
        val end = if (index + 1 < offsets.size) offsets[index + 1] else data.size
        if (start < 0 || end > data.size || end < start) return ByteArray(0)
        return data.copyOfRange(start, end)
    }

    private fun decodeBytes(bytes: ByteArray, charset: Charset): String = runCatching {
        String(bytes, charset)
    }.getOrDefault(String(bytes, Charsets.UTF_8))

    private fun u16(b: ByteArray, o: Int): Int {
        if (o + 2 > b.size) return 0
        return ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    }

    private fun u32(b: ByteArray, o: Int): Int {
        if (o + 4 > b.size) return 0
        return ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)
    }
}
