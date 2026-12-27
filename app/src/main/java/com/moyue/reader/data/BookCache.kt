package com.moyue.reader.data

import android.content.Context
import android.util.LruCache
import com.google.gson.Gson
import com.moyue.reader.reader.ReaderAssets
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/**
 * 分离索引 + 随机访问章节二进制缓存（v17）与内存 LRU 缓存。
 * 打开书籍时只读取极小的 meta.json（< 50 KB）和当前单章（RandomAccessFile 定位 < 1 ms），
 * 不再一次性把整本 10+ MB 的 JSON/HTML 全部加载到内存或 DOM。
 */
object BookCache {
    private val gson = Gson()
    private const val CACHE_VERSION = 17
    private const val LEGACY_VERSION = 16

    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "moyue-cache-io").apply { isDaemon = true }
    }

    private val metaMemCache = LruCache<String, BookMeta>(8)
    private val chapterMemCache = LruCache<String, Chapter>(32)
    private val bookLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun lockFor(bookId: String): Any = bookLocks.computeIfAbsent(bookId) { Any() }

    data class ChapterMeta(
        val title: String = "",
        val href: String = "",
        val anchor: String = "",
        val textLength: Int = 0,
        val offset: Long = 0L,
        val length: Int = 0
    )

    data class BookMeta(
        val title: String = "",
        val author: String = "",
        val language: String = "",
        val charCount: Long = 0,
        val wordCount: Long = 0,
        val pageCount: Int = 0,
        val tocGenerated: Boolean = false,
        val toc: List<TocItem> = emptyList(),
        val chapters: List<ChapterMeta> = emptyList(),
        val version: Int = CACHE_VERSION
    ) {
        fun toLightParsedBook(book: Book): ParsedBook {
            val cover = book.coverPath?.let { File(it) }?.takeIf { it.isFile }
            return ParsedBook(
                title = title,
                author = author,
                chapters = chapters.map {
                    Chapter(title = it.title, html = "", text = "", href = it.href, anchor = it.anchor)
                },
                toc = toc,
                charCount = charCount,
                wordCount = wordCount,
                pageCount = pageCount,
                coverFile = cover,
                language = language,
                tocGenerated = tocGenerated
            )
        }
    }

    data class CachedBook(
        val title: String = "",
        val author: String = "",
        val language: String = "",
        val charCount: Long = 0,
        val wordCount: Long = 0,
        val pageCount: Int = 0,
        val tocGenerated: Boolean = false,
        val chapters: List<Chapter> = emptyList(),
        val toc: List<TocItem> = emptyList(),
        val version: Int = 0
    )

    fun legacyMetaFile(bookId: String): File = File(Store.cacheDir, "$bookId.json")

    fun metaFile(bookId: String): File = File(Store.cacheDir, "$bookId.meta.json")

    fun chaptersFile(bookId: String): File = File(Store.cacheDir, "$bookId.chapters.bin")

    fun htmlFile(bookId: String): File = File(Store.cacheDir, "$bookId.html")

    data class PageRange(val start: Int = 0, val end: Int = 0)

    data class ChapterLayout(
        val key: String = "",
        val total: Int = 0,
        val starts: List<Int> = emptyList(),
        val pages: List<List<PageRange>> = emptyList(),
        val counts: List<Int> = emptyList(),
        val exact: List<Boolean> = emptyList()
    )

    fun layoutFile(bookId: String): File = File(Store.cacheDir, "layout_$bookId.json")

    fun evict(bookId: String) {
        metaMemCache.remove(bookId)
        val snapshot = chapterMemCache.snapshot()
        val prefix = "$bookId:"
        for (key in snapshot.keys) {
            if (key.startsWith(prefix)) chapterMemCache.remove(key)
        }
    }

    fun loadLayout(bookId: String, key: String): ChapterLayout? {
        val file = layoutFile(bookId)
        if (!file.isFile || file.length() == 0L) return null
        val layout = runCatching {
            gson.fromJson(file.readText(), ChapterLayout::class.java)
        }.getOrNull() ?: return null
        if (layout.key != key || layout.total <= 0 ||
            layout.starts.isEmpty() || layout.starts.first() != 0
        ) return null
        return layout
    }

    fun saveLayout(
        bookId: String,
        key: String,
        total: Int,
        starts: List<Int>,
        pages: List<List<PageRange>>? = null,
        counts: List<Int>? = null,
        exact: List<Boolean>? = null
    ) {
        if (total <= 0 || starts.isEmpty()) return
        runCatching {
            val existing = if (pages == null) loadLayout(bookId, key) else null
            writeText(
                layoutFile(bookId),
                gson.toJson(
                    ChapterLayout(
                        key = key,
                        total = total,
                        starts = starts,
                        pages = pages ?: existing?.pages.orEmpty(),
                        counts = counts.orEmpty(),
                        exact = exact.orEmpty()
                    )
                )
            )
        }
    }

    fun saveLayoutAsync(
        bookId: String,
        key: String,
        total: Int,
        starts: List<Int>,
        counts: List<Int> = emptyList(),
        exact: List<Boolean> = emptyList()
    ) {
        if (total <= 0 || starts.isEmpty()) return
        val payload = gson.toJson(
            ChapterLayout(
                key = key,
                total = total,
                starts = starts.toList(),
                counts = counts.toList(),
                exact = exact.toList()
            )
        )
        ioExecutor.execute {
            runCatching { writeText(layoutFile(bookId), payload) }
        }
    }

    /**
     * 快速加载书籍元数据（不含章节正文），耗时通常 < 5 ms。
     * 若命中旧版 v16 整本 JSON 缓存，会自动无痛迁移到 v17 索引二进制格式。
     */
    fun loadMeta(@Suppress("UNUSED_PARAMETER") context: Context, book: Book): BookMeta? {
        metaMemCache.get(book.id)?.let { return it }

        val mFile = metaFile(book.id)
        if (mFile.isFile && mFile.length() > 0L) {
            val meta = runCatching {
                gson.fromJson(mFile.readText(), BookMeta::class.java)
            }.getOrNull()
            if (meta != null && meta.version == CACHE_VERSION) {
                val needsBin = book.format != BookFormat.PDF && book.format != BookFormat.COMIC
                if (!needsBin || (meta.chapters.isNotEmpty() && chaptersFile(book.id).isFile)) {
                    metaMemCache.put(book.id, meta)
                    return meta
                }
            }
        }

        // Migrate legacy v16 cache transparently under a per-book lock so concurrent warmup & reader never race.
        val legacy = legacyMetaFile(book.id)
        if (legacy.isFile && legacy.length() > 0L) {
            synchronized(lockFor(book.id)) {
                metaMemCache.get(book.id)?.let { return it }
                if (legacy.isFile && legacy.length() > 0L) {
                    val old = runCatching {
                        gson.fromJson(legacy.readText(), CachedBook::class.java)
                    }.getOrNull()
                    if (old != null && old.version == LEGACY_VERSION &&
                        (old.chapters.isNotEmpty() || book.format == BookFormat.PDF || book.format == BookFormat.COMIC)
                    ) {
                        val cover = book.coverPath?.let { File(it) }?.takeIf { it.isFile }
                        val parsed = ParsedBook(
                            title = old.title,
                            author = old.author,
                            chapters = old.chapters,
                            toc = old.toc,
                            charCount = old.charCount,
                            wordCount = old.wordCount,
                            pageCount = old.pageCount,
                            coverFile = cover,
                            language = old.language,
                            tocGenerated = old.tocGenerated
                        )
                        val migrated = saveAndReturnMeta(book, parsed)
                        runCatching { legacy.delete() }
                        runCatching { htmlFile(book.id).delete() }
                        return migrated
                    }
                }
            }
        }
        return null
    }

    /**
     * 纯内存查询单章（零磁盘 I/O，可安全在主线程调用）。
     */
    fun peekChapter(bookId: String, index: Int): Chapter? = chapterMemCache.get("$bookId:$index")

    /**
     * 按章节索引随机读取单章内容，优先命中内存 LRU 缓存，未命中则 RandomAccessFile 定位读取（< 1 ms）。
     */
    fun loadChapter(bookId: String, index: Int, meta: BookMeta? = metaMemCache.get(bookId)): Chapter? {
        val cacheKey = "$bookId:$index"
        chapterMemCache.get(cacheKey)?.let { return it }

        val m = meta ?: run {
            val file = metaFile(bookId)
            if (!file.isFile) return null
            runCatching { gson.fromJson(file.readText(), BookMeta::class.java) }.getOrNull()
                ?.takeIf { it.version == CACHE_VERSION }
                ?.also { metaMemCache.put(bookId, it) }
        } ?: return null

        val cm = m.chapters.getOrNull(index) ?: return null
        val bin = chaptersFile(bookId)
        if (!bin.isFile) return null
        if (cm.length <= 0) {
            return Chapter(cm.title, "", "", cm.href, cm.anchor)
        }
        return runCatching {
            val bytes = ByteArray(cm.length)
            RandomAccessFile(bin, "r").use { raf ->
                raf.seek(cm.offset)
                raf.readFully(bytes)
            }
            val dis = DataInputStream(bytes.inputStream())
            val htmlLen = dis.readInt()
            val htmlBytes = ByteArray(htmlLen)
            dis.readFully(htmlBytes)
            val textLen = dis.readInt()
            val textBytes = ByteArray(textLen)
            dis.readFully(textBytes)
            Chapter(
                title = cm.title,
                html = String(htmlBytes, Charsets.UTF_8),
                text = String(textBytes, Charsets.UTF_8),
                href = cm.href,
                anchor = cm.anchor
            ).also { chapterMemCache.put(cacheKey, it) }
        }.getOrNull()
    }

    /**
     * 顺序流式遍历所有章节纯文本（供全书搜索使用，避免把全书 HTML 载入内存）。
     * callback 返回 false 可提前中止遍历。
     */
    fun forEachChapterText(
        bookId: String,
        meta: BookMeta? = metaMemCache.get(bookId),
        action: (index: Int, title: String, text: String) -> Boolean
    ): Boolean {
        val m = meta ?: run {
            val file = metaFile(bookId)
            if (!file.isFile) return false
            runCatching { gson.fromJson(file.readText(), BookMeta::class.java) }.getOrNull()
                ?.takeIf { it.version == CACHE_VERSION }
        } ?: return false
        val bin = chaptersFile(bookId)
        if (!bin.isFile || m.chapters.isEmpty()) return false
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(bin), 64 * 1024)).use { dis ->
                for ((index, cm) in m.chapters.withIndex()) {
                    val htmlLen = dis.readInt()
                    var skipped = 0
                    while (skipped < htmlLen) {
                        val n = dis.skipBytes(htmlLen - skipped)
                        if (n <= 0) break
                        skipped += n
                    }
                    val textLen = dis.readInt()
                    val textBytes = ByteArray(textLen)
                    dis.readFully(textBytes)
                    val text = String(textBytes, Charsets.UTF_8)
                    if (!action(index, cm.title, text)) break
                }
            }
            true
        }.getOrDefault(false)
    }

    fun load(context: Context, book: Book): ParsedBook? {
        val meta = loadMeta(context, book) ?: return null
        if (book.format == BookFormat.PDF || book.format == BookFormat.COMIC) {
            return meta.toLightParsedBook(book)
        }
        val chapters = ArrayList<Chapter>(meta.chapters.size)
        val bin = chaptersFile(book.id)
        if (!bin.isFile) return null
        val ok = runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(bin), 64 * 1024)).use { dis ->
                for ((index, cm) in meta.chapters.withIndex()) {
                    val htmlLen = dis.readInt()
                    val htmlBytes = ByteArray(htmlLen)
                    dis.readFully(htmlBytes)
                    val textLen = dis.readInt()
                    val textBytes = ByteArray(textLen)
                    dis.readFully(textBytes)
                    val ch = Chapter(
                        title = cm.title,
                        html = String(htmlBytes, Charsets.UTF_8),
                        text = String(textBytes, Charsets.UTF_8),
                        href = cm.href,
                        anchor = cm.anchor
                    )
                    chapters.add(ch)
                    if (index < 4) chapterMemCache.put("${book.id}:$index", ch)
                }
            }
            true
        }.getOrDefault(false)
        if (!ok || chapters.isEmpty()) return null
        val cover = book.coverPath?.let { File(it) }?.takeIf { it.isFile }
        return ParsedBook(
            title = meta.title,
            author = meta.author,
            chapters = chapters,
            toc = meta.toc,
            charCount = meta.charCount,
            wordCount = meta.wordCount,
            pageCount = meta.pageCount,
            coverFile = cover,
            language = meta.language,
            tocGenerated = meta.tocGenerated
        )
    }

    fun save(@Suppress("UNUSED_PARAMETER") context: Context, book: Book, parsed: ParsedBook) {
        saveAndReturnMeta(book, parsed)
    }

    fun saveAndReturnMeta(book: Book, parsed: ParsedBook): BookMeta = synchronized(lockFor(book.id)) {
        evict(book.id)
        val chapterMetas = ArrayList<ChapterMeta>(parsed.chapters.size)
        if (parsed.chapters.isNotEmpty()) {
            val binFile = chaptersFile(book.id)
            binFile.parentFile?.mkdirs()
            val tmpBin = File(binFile.parentFile, binFile.name + ".tmp")
            var offset = 0L
            FileOutputStream(tmpBin).use { fos ->
                DataOutputStream(BufferedOutputStream(fos, 64 * 1024)).use { dos ->
                    for ((index, ch) in parsed.chapters.withIndex()) {
                        val htmlBytes = ch.html.toByteArray(Charsets.UTF_8)
                        val textBytes = ch.text.toByteArray(Charsets.UTF_8)
                        val recordLen = 4 + htmlBytes.size + 4 + textBytes.size
                        dos.writeInt(htmlBytes.size)
                        dos.write(htmlBytes)
                        dos.writeInt(textBytes.size)
                        dos.write(textBytes)
                        chapterMetas.add(
                            ChapterMeta(
                                title = ch.title,
                                href = ch.href,
                                anchor = ch.anchor,
                                textLength = ch.text.length,
                                offset = offset,
                                length = recordLen
                            )
                        )
                        offset += recordLen
                        if (index < 3) chapterMemCache.put("${book.id}:$index", ch)
                    }
                    dos.flush()
                }
            }
            if (!tmpBin.renameTo(binFile)) {
                tmpBin.copyTo(binFile, overwrite = true)
                tmpBin.delete()
            }
        }
        val meta = BookMeta(
            title = parsed.title,
            author = parsed.author,
            language = parsed.language,
            charCount = parsed.charCount,
            wordCount = parsed.wordCount,
            pageCount = parsed.pageCount,
            tocGenerated = parsed.tocGenerated,
            toc = parsed.toc,
            chapters = chapterMetas,
            version = CACHE_VERSION
        )
        writeText(metaFile(book.id), gson.toJson(meta))
        metaMemCache.put(book.id, meta)
        meta
    }

    fun ensureHtml(context: Context, book: Book, parsed: ParsedBook): Boolean {
        if (book.format == BookFormat.PDF || book.format == BookFormat.COMIC) return true
        val file = htmlFile(book.id)
        if (file.isFile && file.length() > 0) return true
        if (parsed.chapters.isEmpty()) return false
        return runCatching {
            val html = ReaderAssets.buildStandaloneHtml(context, book.id, parsed.chapters)
            writeText(file, html)
            true
        }.getOrDefault(false)
    }

    private fun writeText(file: File, text: String) {
        Store.writeTextAtomic(file, text)
    }
}
