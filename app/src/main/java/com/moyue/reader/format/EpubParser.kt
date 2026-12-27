package com.moyue.reader.format

import android.content.Context
import android.net.Uri
import com.moyue.reader.data.Book
import com.moyue.reader.data.Chapter
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.TocItem
import com.moyue.reader.util.CoverUtil
import com.moyue.reader.util.Fmt
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class EpubParser(private val context: Context, private val book: Book) {
    private data class Item(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    private lateinit var zip: ZipFile
    private val zipEntryByPath = mutableMapOf<String, ZipEntry>()
    private val zipEntryByFileName = mutableMapOf<String, ZipEntry>()
    private lateinit var opfPath: String
    private var opfDoc: Document? = null
    private val items = mutableMapOf<String, Item>()
    private val spine = mutableListOf<Item>()
    private val hrefToChapter = mutableMapOf<String, Int>()
    private val chapterHeads = mutableListOf<MutableList<TocItem>>()

    fun parse(): ParsedBook {
        val file = File(book.filePath)
        zip = ZipFile(file)
        try {
            indexZipEntries()
            opfPath = readContainer()
            val root = readOpf(opfPath)
            opfDoc = root
            parseManifest(root)
            parseSpine(root)
            if (spine.isEmpty()) throw BookParseException("EPUB 中没有可阅读的章节。")

            val metadata = root.getElementsByTag("metadata").firstOrNull() ?: root
            val title = dc(metadata, "title").ifBlank { book.title.ifBlank { Fmt.cleanTitle(file.name) } }
            val author = dc(metadata, "creator").ifBlank { "未知作者" }
            val language = dc(metadata, "language")

            spine.forEachIndexed { index, item ->
                hrefToChapter[normalize(item.href)] = index
            }

            val cover = findCover(root, metadata)
            val navToc = parseNavToc()
            val ncxToc = if (navToc.isEmpty()) parseNcx(root) else emptyList()

            val chapters = mutableListOf<Chapter>()
            val spineToChapter = mutableMapOf<Int, Int>()
            for ((index, item) in spine.withIndex()) {
                val bytes = readEntry(item.href) ?: continue
                val doc = runCatching {
                    Jsoup.parse(bytes.inputStream(), null, "")
                }.getOrElse { Jsoup.parse(String(bytes, Charsets.UTF_8)) }
                val body = doc.body() ?: continue
                sanitize(body)
                extractImages(body, item.href)
                rewriteLinks(body, item.href, index)
                val text = body.text()
                if (text.isBlank() && body.select("img,svg,image").isEmpty()) continue
                val chapterTitle = findTitleForChapter(index, navToc.ifEmpty { ncxToc })
                    ?: body.selectFirst("h1,h2,h3")?.text()?.take(60)
                    ?: "第 ${index + 1} 章"
                // Do not inject a generated "第 N 章" heading into the body.
                // The title is still kept for the TOC and metadata.
                val chapterIndex = chapters.size
                spineToChapter[index] = chapterIndex
                chapterHeads.add(mutableListOf())
                collectHeadings(body, chapterIndex)
                chapters.add(
                    Chapter(
                        title = chapterTitle,
                        html = body.html(),
                        text = text,
                        href = item.href
                    )
                )
            }
            if (chapters.isEmpty()) throw BookParseException("EPUB 中没有可显示的正文。")

            // Remap chapter:// spine indices inside rendered HTML to final chapters indices
            val remappedChapters = chapters.map { ch ->
                val rewritten = Regex("chapter://(\\d+)").replace(ch.html) { m ->
                    val rawSpine = m.groupValues[1].toIntOrNull() ?: return@replace m.value
                    val mapped = spineToChapter[rawSpine] ?: return@replace m.value
                    "chapter://$mapped"
                }
                if (rewritten === ch.html || rewritten == ch.html) ch else ch.copy(html = rewritten)
            }
            chapters.clear()
            chapters.addAll(remappedChapters)

            var toc = navToc.ifEmpty { ncxToc }
                .mapNotNull { item ->
                    val mapped = spineToChapter[item.chapterIndex] ?: return@mapNotNull null
                    item.copy(chapterIndex = mapped)
                }
                .filter { it.chapterIndex in chapters.indices }
                .distinctBy { "${it.chapterIndex}-${it.anchor}-${it.title}" }
            var generated = false
            if (toc.size < 2) {
                generated = true
                val auto = chapterHeads.flatten().filter { it.chapterIndex in chapters.indices }
                toc = if (auto.isNotEmpty()) auto.distinctBy { "${it.chapterIndex}-${it.anchor}" } else {
                    chapters.mapIndexed { i, c -> TocItem(c.title, i) }
                }
            } else {
                // Nav/NCX often starts at the first volume and omits cover,
                // title page or preface. Add those leading chapters back so
                // they remain reachable from the TOC.
                val merged = mutableListOf<TocItem>()
                var added = false
                for (i in chapters.indices) {
                    val existing = toc.filter { it.chapterIndex == i }
                    if (existing.isEmpty()) {
                        merged.add(TocItem(chapters[i].title, i, level = 0))
                        added = true
                    } else {
                        merged.addAll(existing)
                    }
                }
                if (added) {
                    toc = merged
                    generated = true
                }
            }

            val allText = chapters.joinToString("\n") { it.text }
            val stats = HtmlUtil.stats(allText)
            return ParsedBook(
                title = title,
                author = author,
                chapters = chapters,
                toc = toc,
                charCount = stats.chars,
                wordCount = stats.words,
                coverFile = cover,
                language = language,
                tocGenerated = generated
            )
        } catch (e: BookParseException) {
            throw e
        } catch (e: Exception) {
            throw BookParseException("EPUB 文件结构不完整。", e)
        } finally {
            runCatching { zip.close() }
        }
    }

    private fun readContainer(): String {
        val entry = zip.getEntry("META-INF/container.xml")
            ?: throw BookParseException("EPUB 缺少 container.xml。")
        val doc = zip.getInputStream(entry).use { Jsoup.parse(it, null, "", Parser.xmlParser()) }
        val rootfile = doc.selectFirst("rootfile") ?: throw BookParseException("EPUB 缺少 OPF。")
        return normalize(rootfile.attr("full-path"))
    }

    private fun readOpf(path: String): Document {
        val bytes = readEntry(path) ?: throw BookParseException("EPUB 缺少 OPF 文件。")
        return Jsoup.parse(bytes.inputStream(), null, "", Parser.xmlParser())
    }

    private fun parseManifest(root: Document) {
        for (el in root.getElementsByTag("item")) {
            val id = el.attr("id")
            val href = decode(el.attr("href"))
            if (id.isBlank() || href.isBlank()) continue
            val item = Item(id, normalize(resolve(opfPath, href)), el.attr("media-type"), el.attr("properties"))
            items[id] = item
        }
    }

    private fun parseSpine(root: Document) {
        for (el in root.getElementsByTag("itemref")) {
            val item = items[el.attr("idref")] ?: continue
            if (item.mediaType.contains("html") || item.mediaType.contains("xml") || item.mediaType.isBlank()) {
                spine.add(item)
            }
        }
        if (spine.isEmpty()) {
            items.values.filter { it.mediaType.contains("html") }
                .sortedBy { it.href }
                .forEach { spine.add(it) }
        }
    }

    private fun dc(metadata: Element, name: String): String {
        return metadata.getElementsByTag("dc:$name").firstOrNull()?.text()
            ?: metadata.getElementsByTag(name).firstOrNull()?.text()
            ?: ""
    }

    private fun findCover(@Suppress("UNUSED_PARAMETER") root: Document, metadata: Element): File? {
        val coverId = metadata.select("meta[name=cover]").firstOrNull()?.attr("content")
        var item = coverId?.let { items[it] }
        if (item == null) {
            item = items.values.firstOrNull { it.properties.split(Regex("\\s+")).contains("cover-image") }
        }
        if (item == null) {
            item = items.values.firstOrNull {
                it.mediaType.startsWith("image/") && it.href.contains("cover", true)
            }
        }
        if (item == null) return null
        val bytes = readEntry(item.href) ?: return null
        return CoverUtil.saveCover(context, bytes, book.id)
    }

    private fun parseNavToc(): List<TocItem> {
        val navItem = items.values.firstOrNull {
            it.properties.split(Regex("\\s+")).contains("nav")
        } ?: return emptyList()
        val bytes = readEntry(navItem.href) ?: return emptyList()
        val doc = Jsoup.parse(bytes.inputStream(), null, "")
        val nav = doc.select("nav").firstOrNull {
            it.attr("epub:type").contains("toc", true) || it.attr("type").contains("toc", true)
        } ?: doc.selectFirst("nav") ?: doc
        val list = nav.selectFirst("ol")
        val out = mutableListOf<TocItem>()
        if (list != null) {
            parseNavList(list, 0, navItem.href, out)
        } else {
            nav.select("a[href]").forEach {
                toTocItem(it.text(), it.attr("href"), 0, navItem.href)?.let(out::add)
            }
        }
        return out
    }

    private fun parseNavList(ol: Element, level: Int, base: String, out: MutableList<TocItem>) {
        for (li in ol.children().toList().filter { it.tagName() == "li" }) {
            val a = li.children().firstOrNull { it.tagName() == "a" && it.hasAttr("href") }
            if (a != null) {
                val item = toTocItem(a.text(), a.attr("href"), level, base)
                if (item != null) out.add(item)
            }
            val sub = li.children().firstOrNull { it.tagName() == "ol" }
            if (sub != null) parseNavList(sub, level + 1, base, out)
        }
    }

    private fun parseNcx(root: Document): List<TocItem> {
        val tocId = root.getElementsByTag("spine").firstOrNull()?.attr("toc").orEmpty()
        val ncxItem = (if (tocId.isNotBlank()) items[tocId] else null)
            ?: items.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
            ?: items.values.firstOrNull { it.href.endsWith(".ncx", true) }
            ?: return emptyList()
        val bytes = readEntry(ncxItem.href) ?: return emptyList()
        val doc = Jsoup.parse(bytes.inputStream(), null, "", Parser.xmlParser())
        val out = mutableListOf<TocItem>()
        val navMap = doc.getElementsByTag("navMap").firstOrNull() ?: return emptyList()
        fun walk(parent: Element, level: Int) {
            for (np in parent.children().toList().filter { it.tagName() == "navPoint" }) {
                val label = np.children().firstOrNull { it.tagName() == "navLabel" }
                val text = label?.selectFirst("text")?.text()?.trim().orEmpty()
                val src = np.children().firstOrNull { it.tagName() == "content" }?.attr("src").orEmpty()
                if (text.isNotBlank() && src.isNotBlank()) {
                    toTocItem(text, src, level, ncxItem.href)?.let(out::add)
                }
                walk(np, level + 1)
            }
        }
        walk(navMap, 0)
        return out
    }

    private fun toTocItem(title: String, href: String, level: Int, base: String): TocItem? {
        if (title.isBlank() || href.isBlank()) return null
        if (href.startsWith("http://") || href.startsWith("https://") || href.startsWith("mailto:")) return null
        val frag = decode(href.substringAfter('#', ""))
        val path = normalize(resolve(base, decode(href.substringBefore('#'))))
        val targetName = path.substringAfterLast('/')
        val index = hrefToChapter[path]
            ?: hrefToChapter.entries.firstOrNull {
                it.key == targetName || it.key.endsWith("/$targetName")
            }?.value
            ?: return null
        return TocItem(title.trim(), index, frag, level = level)
    }

    private fun findTitleForChapter(index: Int, toc: List<TocItem>): String? {
        // A volume and its first chapter can point at the same file. Prefer the
        // deepest TOC entry so the chapter keeps its own title instead of
        // showing only the volume name.
        return toc.filter { it.chapterIndex == index }
            .maxByOrNull { it.level }
            ?.title
    }

    private fun sanitize(body: Element) {
        // Keep header/footer/nav so EPUB3 chapter titles, footnotes and HTML TOC pages survive.
        body.select("script,style,link,meta,iframe,object,embed,video,audio,form,input,button").remove()
        for (el in body.allElements) {
            val tag = el.tagName().lowercase()
            val preserveSize = tag == "image" || tag == "svg"
            val keys = el.attributes().asList().map { it.key }
            var safeStyle = ""
            for (key in keys) {
                when {
                    key.startsWith("on") -> el.removeAttr(key)
                    key == "style" -> {
                        safeStyle = filterSafeInlineStyle(el.attr("style"))
                        if (safeStyle.isEmpty()) el.removeAttr(key)
                    }
                    key == "class" && tag !in setOf("p", "div") -> el.removeAttr(key)
                    !preserveSize && (key == "width" || key == "height") -> el.removeAttr(key)
                }
            }
            if (safeStyle.isNotEmpty()) el.attr("style", safeStyle)
        }
    }

    /**
     * 仅保留安全的轻量排版样式（对齐、粗斜体、缩进、上下标间距），避免出版书失去诗歌/题记/居中排式。
     */
    private fun filterSafeInlineStyle(raw: String): String {
        val allowed = mutableListOf<String>()
        for (decl in raw.split(';')) {
            val prop = decl.substringBefore(':').trim().lowercase()
            val value = decl.substringAfter(':', "").trim()
            if (prop.isEmpty() || value.isEmpty() || value.contains("url(", true) || value.contains("expression", true)) continue
            val ok = when (prop) {
                "text-align" -> value.lowercase() in setOf("left", "center", "right", "justify")
                "font-weight" -> value.lowercase() in setOf("bold", "bolder", "normal", "lighter", "400", "500", "600", "700")
                "font-style" -> value.lowercase() in setOf("italic", "oblique", "normal")
                "text-decoration" -> value.lowercase() in setOf("underline", "line-through", "none")
                "text-indent" -> value.matches(Regex("^-?\\d+(\\.\\d+)?(em|px|rem|%|pt)$"))
                "vertical-align" -> value.lowercase() in setOf("super", "sub", "middle", "top", "bottom")
                else -> false
            }
            if (ok) allowed.add("$prop: $value")
        }
        return allowed.joinToString("; ")
    }

    private fun extractImages(body: Element, itemHref: String) {
        for (img in body.select("img[src], image")) {
            val attr = if (img.tagName() == "image") {
                if (img.hasAttr("xlink:href")) "xlink:href" else "href"
            } else "src"
            val src = img.attr(attr)
            if (src.isBlank() || src.startsWith("data:") || src.startsWith("http")) continue
            val path = normalize(resolve(itemHref, src))
            val entry = findEntry(path)
            if (entry == null) {
                img.remove()
                continue
            }
            // 不在导入时把全部插图解压写盘，改为阅读时由 BookAssetHandler 按需从 EPUB ZIP 直出，
            // 大幅加快多图 EPUB 导入速度并减少磁盘占用。
            val encoded = Uri.encode(entry.name, "/")
            if (img.tagName() == "image") {
                img.attr("xlink:href", encoded)
                img.attr("href", encoded)
            } else {
                img.attr("src", encoded)
            }
            img.removeAttr("srcset")
        }
    }

    private fun rewriteLinks(body: Element, itemHref: String, chapterIndex: Int) {
        for (a in body.select("a[href]")) {
            val raw = a.attr("href")
            if (raw.isBlank()) continue
            if (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("mailto:") || raw.startsWith("tel:")) {
                continue
            }
            if (raw.startsWith("javascript:", true) || raw.startsWith("data:", true)) {
                a.removeAttr("href")
                continue
            }
            val frag = decode(raw.substringAfter('#', ""))
            if (raw.startsWith("#")) {
                a.attr("href", "chapter://$chapterIndex#$frag")
                continue
            }
            val path = normalize(resolve(itemHref, decode(raw.substringBefore('#'))))
            val targetName = path.substringAfterLast('/')
            val target = hrefToChapter[path]
                ?: hrefToChapter.entries.firstOrNull {
                    it.key == targetName || it.key.endsWith("/$targetName")
                }?.value
            if (target != null) {
                a.attr("href", "chapter://$target#$frag")
            } else {
                a.removeAttr("href")
            }
        }
    }

    private fun collectHeadings(body: Element, chapterIndex: Int) {
        var i = 0
        for (h in body.select("h1,h2,h3,h4")) {
            val text = h.text().trim()
            if (text.isBlank()) continue
            var id = h.id()
            if (id.isBlank()) {
                id = "auto-h-$chapterIndex-$i"
                h.attr("id", id)
            }
            chapterHeads.getOrNull(chapterIndex)?.add(TocItem(text.take(80), chapterIndex, id, level = h.tagName().last().digitToIntOrNull()?.minus(1) ?: 0))
            i++
        }
    }

    private fun readEntry(path: String): ByteArray? {
        val entry = findEntry(path) ?: return null
        return runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull()
    }

    private fun indexZipEntries() {
        zipEntryByPath.clear()
        zipEntryByFileName.clear()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            zipEntryByPath[e.name] = e
            val fileName = e.name.substringAfterLast('/')
            if (fileName.isNotEmpty() && !zipEntryByFileName.containsKey(fileName)) {
                zipEntryByFileName[fileName] = e
            }
        }
    }

    private fun findEntry(path: String): ZipEntry? {
        val candidates = listOf(path, decode(path), path.replace(" ", "%20"), decode(path).replace(" ", "%20"))
        for (p in candidates.distinct()) {
            zipEntryByPath[p]?.let { return it }
            zipEntryByPath[p.removePrefix("/")]?.let { return it }
        }
        val fileName = path.substringAfterLast('/')
        return zipEntryByFileName[fileName]
            ?: zipEntryByFileName[decode(fileName)]
    }

    private fun resolve(base: String, href: String): String {
        val clean = href.substringBefore('#').substringBefore('?')
        if (clean.isBlank()) return normalize(base)
        if (clean.startsWith("/")) return normalize(clean.removePrefix("/"))
        val dir = base.substringBeforeLast('/', "")
        return normalize(if (dir.isBlank()) clean else "$dir/$clean")
    }

    private fun normalize(path: String): String {
        val out = ArrayDeque<String>()
        for (part in path.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeLast()
                else -> out.addLast(part)
            }
        }
        return out.joinToString("/")
    }

    private fun decode(s: String): String = runCatching {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(s)
}
