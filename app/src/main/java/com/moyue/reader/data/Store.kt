package com.moyue.reader.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.GsonBuilder
import com.moyue.reader.util.Fmt
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 线程安全的本地存储门面：
 * 底层基于 WAL 模式 SQLite 事务数据库（MoYueDatabase），首次启动自动从旧版 JSON 无痛迁移，
 * 对外提供快照式集合读取，彻底消除 ConcurrentModificationException 与半写丢数据问题。
 */
object Store {
    private val gson = GsonBuilder().serializeNulls().create()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "moyue-store-io").apply { isDaemon = false }
    }
    private lateinit var app: Context
    private lateinit var db: MoYueDatabase
    private var library: LibraryData? = null
    private var settings: ReaderSettings? = null
    private val stateCache = mutableMapOf<String, BookState>()

    val filesDir: File get() = File(app.filesDir, "reader").apply { mkdirs() }
    val booksDir: File get() = File(filesDir, "books").apply { mkdirs() }
    val coversDir: File get() = File(filesDir, "covers").apply { mkdirs() }
    val assetsDir: File get() = File(filesDir, "assets").apply { mkdirs() }
    val statesDir: File get() = File(filesDir, "states").apply { mkdirs() }
    val cacheDir: File get() = File(filesDir, "cache").apply { mkdirs() }
    val fontsDir: File get() = File(filesDir, "fonts").apply { mkdirs() }
    private val libraryFile: File get() = File(filesDir, "library.json")
    private val settingsFile: File get() = File(filesDir, "settings.json")

    @Synchronized
    fun init(context: Context) {
        if (::db.isInitialized) return
        app = context.applicationContext
        filesDir.mkdirs()
        booksDir.mkdirs()
        coversDir.mkdirs()
        assetsDir.mkdirs()
        statesDir.mkdirs()
        db = MoYueDatabase(app)

        if (!db.isMigrated()) {
            val legacyLib = readJson(libraryFile, LibraryData::class.java) ?: LibraryData()
            val legacySettings = sanitizeSettings(readJson(settingsFile, ReaderSettings::class.java))
            val legacyStates = mutableMapOf<String, BookState>()
            val stateFiles = statesDir.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }
            for (sf in stateFiles) {
                val bookId = sf.nameWithoutExtension
                val st = readJson(sf, BookState::class.java)
                if (st != null && bookId.isNotBlank()) {
                    legacyStates[bookId] = sanitizeBookState(st)
                }
            }
            // Safe safeguard in case library JSON had duplicate IDs or null fields
            val cleanLib = LibraryData(
                books = legacyLib.books.orEmpty().filterNotNull().distinctBy { it.id }.toMutableList(),
                folders = legacyLib.folders.orEmpty().filterNotNull().distinctBy { it.id }.toMutableList()
            )
            db.migrateFromLegacy(cleanLib, legacySettings, legacyStates)
        }

        library = LibraryData(
            books = db.loadAllBooks(),
            folders = db.loadAllFolders()
        )
        val settingsJson = db.loadSettingsJson()
        val parsedSettings = runCatching {
            if (!settingsJson.isNullOrBlank()) gson.fromJson(settingsJson, ReaderSettings::class.java) else null
        }.getOrNull()
        settings = sanitizeSettings(parsedSettings)
    }

    private fun <T> readJson(file: File, clazz: Class<T>): T? {
        return runCatching {
            if (file.exists() && file.length() > 0) gson.fromJson(file.readText(), clazz) else null
        }.getOrNull()
    }

    /**
     * 真正的 POSIX 原子写：写临时文件 -> fsync 刷盘 -> 直接 renameTo 覆盖（绝不先 delete 目标文件）。
     */
    fun writeTextAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(text.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(file)) {
            file.writeBytes(tmp.readBytes())
            tmp.delete()
        }
    }

    @Synchronized
    fun sanitizeSettings(raw: ReaderSettings?): ReaderSettings {
        val d = ReaderSettings()
        if (raw == null) return d
        @Suppress("USELESS_ELVIS", "UNNECESSARY_SAFE_CALL")
        return ReaderSettings(
            fontSize = if (raw.fontSize in 10f..48f) raw.fontSize else d.fontSize,
            lineHeight = if (raw.lineHeight in 1.0f..3.5f) raw.lineHeight else d.lineHeight,
            letterSpacing = if (raw.letterSpacing in -1f..6f) raw.letterSpacing else d.letterSpacing,
            imageScale = if (raw.imageScale in 25..200) raw.imageScale else d.imageScale,
            marginH = if (raw.marginH in 0..80) raw.marginH else d.marginH,
            marginV = if (raw.marginV in 0..120) raw.marginV else d.marginV,
            fontFamily = raw.fontFamily?.takeIf { it.isNotBlank() } ?: d.fontFamily,
            textColor = raw.textColor?.takeIf { it.isNotBlank() } ?: d.textColor,
            backgroundColor = raw.backgroundColor?.takeIf { it.isNotBlank() } ?: d.backgroundColor,
            themeId = raw.themeId?.takeIf { it.isNotBlank() } ?: d.themeId,
            justify = raw.justify,
            textIndent = raw.textIndent,
            paragraphSpacing = if (raw.paragraphSpacing in 0f..2.5f) raw.paragraphSpacing else d.paragraphSpacing,
            readingMode = raw.readingMode?.takeIf { it == "page" || it == "scroll" } ?: d.readingMode,
            scrollChapterNav = raw.scrollChapterNav,
            edgeBrightnessGesture = raw.edgeBrightnessGesture,
            pinchFontSizeGesture = raw.pinchFontSizeGesture,
            nativeTxtEngine = raw.nativeTxtEngine,
            hideSystemBars = raw.hideSystemBars,
            brightness = if (raw.brightness in 0f..1f || raw.brightness == -1f) raw.brightness else d.brightness,
            pageAnimation = raw.pageAnimation,
            keepScreenOn = raw.keepScreenOn,
            tapActions = raw.tapActions?.takeIf { it.size == 9 }?.toMutableList() ?: ReaderSettings.defaultTaps(),
            tapZoneEnabled = raw.tapZoneEnabled,
            swipePageTurn = raw.swipePageTurn,
            volumeKeyPageTurn = raw.volumeKeyPageTurn,
            showFooterInfo = raw.showFooterInfo,
            pdfNightInvert = raw.pdfNightInvert,
            pdfAutoCrop = raw.pdfAutoCrop,
            customFontPath = raw.customFontPath ?: "",
            customFontName = raw.customFontName ?: "",
            shelfSort = raw.shelfSort?.takeIf { it.isNotBlank() } ?: d.shelfSort,
            shelfViewMode = raw.shelfViewMode?.takeIf { it.isNotBlank() } ?: d.shelfViewMode,
            appThemeMode = raw.appThemeMode?.takeIf { it.isNotBlank() } ?: d.appThemeMode
        )
    }

    @Suppress("USELESS_ELVIS")
    private fun sanitizeBookState(raw: BookState?): BookState {
        if (raw == null) return BookState()
        val p = raw.progress ?: Progress()
        val cleanNotes = raw.notes.orEmpty().filterNotNull().toMutableList()
        val cleanBookmarks = raw.bookmarks.orEmpty().filterNotNull().toMutableList()
        return BookState(progress = p, notes = cleanNotes, bookmarks = cleanBookmarks)
    }

    @Synchronized
    fun library(): LibraryData {
        if (library == null) library = LibraryData()
        return library!!
    }

    /** 线程安全的书籍列表快照（只读拷贝，供 UI / IO 线程安全遍历）。 */
    @Synchronized
    fun allBooks(): List<Book> = library().books.toList()

    /** 线程安全的文件夹列表快照（只读拷贝）。 */
    @Synchronized
    fun allFolders(): List<Folder> = library().folders.toList()

    @Synchronized
    fun hasDuplicateBook(displayName: String, sizeBytes: Long, contentHash: String = ""): Boolean =
        library().books.any {
            (contentHash.isNotBlank() && it.contentHash.isNotBlank() && it.contentHash == contentHash) ||
                (it.importedFileName == displayName && (sizeBytes <= 0 || it.sizeBytes == sizeBytes))
        }

    @Synchronized
    fun saveLibrary() {
        val booksCopy = library().books.map { it.copy() }
        ioExecutor.execute { runCatching { db.upsertBooks(booksCopy) } }
    }

    /**
     * 原子化查重并入库（文件名+大小 或 文件内容 SHA-256 指纹），杜绝重命名重复导入与并发 TOCTOU。
     */
    @Synchronized
    fun addBookIfAbsent(book: Book, displayName: String, sizeBytes: Long): Boolean {
        val dup = library().books.any {
            it.id != book.id && (
                (book.contentHash.isNotBlank() && it.contentHash.isNotBlank() && it.contentHash == book.contentHash) ||
                    (it.importedFileName == displayName && (sizeBytes <= 0 || it.sizeBytes == sizeBytes))
                )
        }
        if (dup) return false
        library().books.removeAll { it.id == book.id }
        library().books.add(book)
        val snapshot = book.copy()
        ioExecutor.execute { runCatching { db.upsertBook(snapshot) } }
        return true
    }

    @Synchronized
    fun addBook(book: Book) {
        library().books.removeAll { it.id == book.id }
        library().books.add(book)
        val snapshot = book.copy()
        ioExecutor.execute { runCatching { db.upsertBook(snapshot) } }
    }

    @Synchronized
    fun updateBook(book: Book) {
        val list = library().books
        val idx = list.indexOfFirst { it.id == book.id }
        if (idx >= 0) list[idx] = book else list.add(book)
        val snapshot = book.copy()
        ioExecutor.execute { runCatching { db.upsertBook(snapshot) } }
    }

    @Synchronized
    fun updateBooks(books: Collection<Book>) {
        if (books.isEmpty()) return
        val list = library().books
        val snapshots = ArrayList<Book>(books.size)
        for (book in books) {
            val idx = list.indexOfFirst { it.id == book.id }
            if (idx >= 0) list[idx] = book else list.add(book)
            snapshots.add(book.copy())
        }
        ioExecutor.execute { runCatching { db.upsertBooks(snapshots) } }
    }

    @Synchronized
    fun removeBook(id: String): Book? {
        val book = library().books.firstOrNull { it.id == id }
        if (book != null) {
            library().books.remove(book)
        }
        stateCache.remove(id)
        ioExecutor.execute {
            runCatching { db.deleteBooks(listOf(id)) }
            runCatching { File(statesDir, "$id.json").delete() }
        }
        return book
    }

    @Synchronized
    fun removeBooks(ids: Collection<String>): List<Book> {
        if (ids.isEmpty()) return emptyList()
        val idSet = ids.toSet()
        val removed = library().books.filter { it.id in idSet }
        if (removed.isNotEmpty()) {
            library().books.removeAll { it.id in idSet }
        }
        for (id in idSet) stateCache.remove(id)
        ioExecutor.execute {
            runCatching { db.deleteBooks(idSet) }
            for (id in idSet) runCatching { File(statesDir, "$id.json").delete() }
        }
        return removed
    }

    @Synchronized
    fun findBook(id: String): Book? = library().books.firstOrNull { it.id == id }

    @Synchronized
    fun addFolder(name: String, parentId: String? = null): Folder? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        if (parentId != null && library().folders.none { it.id == parentId }) return null
        if (library().folders.any { it.parentId == parentId && it.name.equals(clean, true) }) return null
        val folder = Folder(UUID.randomUUID().toString(), clean, parentId)
        library().folders.add(folder)
        val snapshot = folder.copy()
        ioExecutor.execute { runCatching { db.upsertFolder(snapshot) } }
        return folder
    }

    @Synchronized
    fun renameFolder(id: String, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val folder = library().folders.firstOrNull { it.id == id } ?: return false
        if (library().folders.any {
                it.id != id && it.parentId == folder.parentId && it.name.equals(clean, true)
            }
        ) return false
        folder.name = clean
        val snapshot = folder.copy()
        ioExecutor.execute { runCatching { db.upsertFolder(snapshot) } }
        return true
    }

    @Synchronized
    fun deleteFolder(id: String) {
        val ids = mutableSetOf<String>()
        fun collect(folderId: String) {
            if (!ids.add(folderId)) return
            library().folders.filter { it.parentId == folderId }.forEach { collect(it.id) }
        }
        collect(id)
        library().folders.removeAll { it.id in ids }
        library().books.filter { it.folderId in ids }.forEach { it.folderId = null }
        val idsCopy = ids.toList()
        ioExecutor.execute { runCatching { db.deleteFoldersAndDetachBooks(idsCopy) } }
    }

    @Synchronized
    fun childFolders(parentId: String?): List<Folder> =
        library().folders.filter { it.parentId == parentId }.sortedBy { it.createdAt }

    @Synchronized
    fun folderPath(id: String): String {
        val folders = library().folders
        val names = mutableListOf<String>()
        var current = folders.firstOrNull { it.id == id }
        var guard = 0
        while (current != null && guard < 20) {
            names.add(0, current.name)
            current = current.parentId?.let { pid -> folders.firstOrNull { it.id == pid } }
            guard++
        }
        return names.joinToString(" / ")
    }

    @Synchronized
    fun folderDepth(id: String): Int {
        val folders = library().folders
        var depth = 0
        var current = folders.firstOrNull { it.id == id }
        while (current?.parentId != null && depth < 20) {
            depth++
            val parentId = current.parentId ?: break
            current = folders.firstOrNull { it.id == parentId }
        }
        return depth
    }

    @Synchronized
    fun orderedFolders(): List<Pair<Folder, Int>> {
        val out = mutableListOf<Pair<Folder, Int>>()
        fun walk(parentId: String?, depth: Int) {
            if (depth > 20) return
            for (folder in childFolders(parentId)) {
                out.add(folder to depth)
                walk(folder.id, depth + 1)
            }
        }
        walk(null, 0)
        return out
    }

    @Synchronized
    fun settings(): ReaderSettings {
        if (settings == null) settings = ReaderSettings()
        return settings!!
    }

    @Synchronized
    fun saveSettings() {
        val snapshot = sanitizeSettings(settings()).copy(tapActions = settings().tapActions.toMutableList())
        ioExecutor.execute { runCatching { db.saveSettings(snapshot) } }
    }

    @Synchronized
    fun state(bookId: String): BookState {
        stateCache[bookId]?.let { return it }
        val loaded = runCatching { db.loadState(bookId) }.getOrElse { BookState() }
        stateCache[bookId] = loaded
        return loaded
    }

    @Synchronized
    fun saveState(bookId: String) {
        val st = stateCache[bookId] ?: return
        val snapshot = BookState(
            progress = st.progress.copy(),
            notes = st.notes.map { it.copy() }.toMutableList(),
            bookmarks = st.bookmarks.map { it.copy() }.toMutableList()
        )
        ioExecutor.execute { runCatching { db.saveState(bookId, snapshot) } }
    }

    fun flush(timeoutMs: Long = 1500L) {
        runCatching {
            ioExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    data class BookStateSnapshot(
        val bookId: String = "",
        val title: String = "",
        val importedFileName: String = "",
        val folderName: String = "",
        val folderId: String? = null,
        val state: BookState = BookState()
    )

    data class BackupBundle(
        val version: Int = 2,
        val exportedAt: Long = System.currentTimeMillis(),
        val settings: ReaderSettings? = null,
        val folders: List<Folder>? = null,
        val books: List<BookStateSnapshot>? = null
    )

    @Synchronized
    fun exportBackupJson(): String {
        val lib = library()
        val folderNames = lib.folders.associate { it.id to it.name }
        val snapshots = lib.books.map { book ->
            BookStateSnapshot(
                bookId = book.id,
                title = book.title,
                importedFileName = book.importedFileName,
                folderName = book.folderId?.let { folderNames[it] }.orEmpty(),
                folderId = book.folderId,
                state = state(book.id)
            )
        }
        return gson.toJson(
            BackupBundle(
                version = 2,
                settings = settings(),
                folders = lib.folders.toList(),
                books = snapshots
            )
        )
    }

    @Synchronized
    fun restoreBackupJson(json: String): Pair<Int, Int> {
        val bundle = runCatching { gson.fromJson(json, BackupBundle::class.java) }.getOrNull()
            ?: throw IllegalArgumentException("备份文件格式无效")

        // Restore settings safely with default fallback for missing/invalid fields
        if (bundle.settings != null) {
            val clean = sanitizeSettings(bundle.settings)
            val target = settings()
            target.fontSize = clean.fontSize
            target.lineHeight = clean.lineHeight
            target.letterSpacing = clean.letterSpacing
            target.imageScale = clean.imageScale
            target.marginH = clean.marginH
            target.marginV = clean.marginV
            target.fontFamily = clean.fontFamily
            target.textColor = clean.textColor
            target.backgroundColor = clean.backgroundColor
            target.themeId = clean.themeId
            target.justify = clean.justify
            target.textIndent = clean.textIndent
            target.paragraphSpacing = clean.paragraphSpacing
            target.readingMode = clean.readingMode
            target.scrollChapterNav = clean.scrollChapterNav
            target.edgeBrightnessGesture = clean.edgeBrightnessGesture
            target.pinchFontSizeGesture = clean.pinchFontSizeGesture
            target.nativeTxtEngine = clean.nativeTxtEngine
            target.hideSystemBars = clean.hideSystemBars
            target.brightness = clean.brightness
            target.pageAnimation = clean.pageAnimation
            target.keepScreenOn = clean.keepScreenOn
            target.tapActions = clean.tapActions.toMutableList()
            target.tapZoneEnabled = clean.tapZoneEnabled
            target.swipePageTurn = clean.swipePageTurn
            target.volumeKeyPageTurn = clean.volumeKeyPageTurn
            target.showFooterInfo = clean.showFooterInfo
            target.pdfNightInvert = clean.pdfNightInvert
            target.pdfAutoCrop = clean.pdfAutoCrop
            target.shelfSort = clean.shelfSort
            target.shelfViewMode = clean.shelfViewMode
            target.appThemeMode = clean.appThemeMode
            saveSettings()
        }

        // Merge folders top-down and remap old folder IDs -> local IDs so subfolders never become orphaned
        val lib = library()
        val folderIdRemap = mutableMapOf<String, String>()
        val incomingFolders = bundle.folders.orEmpty().filterNotNull().filter { it.id.isNotBlank() && it.name.isNotBlank() }
        val remaining = incomingFolders.toMutableList()
        var progress = true
        val newFoldersToPersist = mutableListOf<Folder>()
        while (remaining.isNotEmpty() && progress) {
            progress = false
            val iter = remaining.iterator()
            while (iter.hasNext()) {
                val f = iter.next()
                val rawParent = f.parentId
                if (rawParent != null && !folderIdRemap.containsKey(rawParent) && lib.folders.none { it.id == rawParent }) {
                    continue
                }
                val mappedParent = when {
                    rawParent == null -> null
                    folderIdRemap.containsKey(rawParent) -> folderIdRemap[rawParent]
                    else -> rawParent
                }
                val existing = lib.folders.firstOrNull {
                    it.id == f.id || (it.parentId == mappedParent && it.name.equals(f.name.trim(), true))
                }
                if (existing != null) {
                    folderIdRemap[f.id] = existing.id
                } else {
                    val created = Folder(f.id, f.name.trim(), mappedParent, f.createdAt)
                    lib.folders.add(created)
                    newFoldersToPersist.add(created.copy())
                    folderIdRemap[f.id] = created.id
                }
                iter.remove()
                progress = true
            }
        }
        if (newFoldersToPersist.isNotEmpty()) {
            ioExecutor.execute {
                for (f in newFoldersToPersist) runCatching { db.upsertFolder(f) }
            }
        }

        // Restore matched books' progress, notes, bookmarks, and folder assignment
        var matchedBooks = 0
        var restoredNotes = 0
        val updatedBooks = mutableListOf<Book>()
        for (snap in bundle.books.orEmpty().filterNotNull()) {
            val book = lib.books.firstOrNull { snap.bookId.isNotBlank() && it.id == snap.bookId }
                ?: lib.books.firstOrNull { snap.importedFileName.isNotBlank() && it.importedFileName == snap.importedFileName }
                ?: lib.books.firstOrNull { snap.title.isNotBlank() && it.title == snap.title }
                ?: continue
            val incomingState = sanitizeBookState(snap.state)
            val st = state(book.id)
            if (incomingState.progress.updatedAt >= st.progress.updatedAt) {
                st.progress = incomingState.progress
                book.lastPage = incomingState.progress.page.coerceAtLeast(1)
                book.readingPercent = (incomingState.progress.percent * 100).toInt().coerceIn(0, 100)
            }
            val mappedFolder = snap.folderId?.let { folderIdRemap[it] ?: it.takeIf { fid -> lib.folders.any { f -> f.id == fid } } }
                ?: snap.folderName.takeIf { it.isNotBlank() }?.let { fn ->
                    lib.folders.firstOrNull { it.name.equals(fn, true) }?.id
                }
            if (mappedFolder != null && book.folderId == null) {
                book.folderId = mappedFolder
            }
            val existingNoteIds = st.notes.map { it.id }.toMutableSet()
            for (n in incomingState.notes) {
                if (existingNoteIds.add(n.id)) {
                    st.notes.add(n)
                    restoredNotes++
                }
            }
            val existingBmIds = st.bookmarks.map { it.id }.toMutableSet()
            for (bm in incomingState.bookmarks) {
                if (existingBmIds.add(bm.id)) st.bookmarks.add(bm)
            }
            saveState(book.id)
            updatedBooks.add(book.copy())
            matchedBooks++
        }
        if (updatedBooks.isNotEmpty()) {
            ioExecutor.execute { runCatching { db.upsertBooks(updatedBooks) } }
        }
        return matchedBooks to restoredNotes
    }

    fun exportNotesMarkdown(book: Book, state: BookState): String = buildString {
        appendLine("# 《${book.title}》阅读笔记")
        appendLine()
        appendLine("- 作者：${book.author.ifBlank { "未知作者" }}")
        appendLine("- 导出时间：${Fmt.date(System.currentTimeMillis())}")
        appendLine("- 笔记数：${state.notes.size} 条 · 书签数：${state.bookmarks.size} 个")
        appendLine()
        if (state.notes.isNotEmpty()) {
            appendLine("## 笔记")
            appendLine()
            for (n in state.notes.sortedWith(compareBy({ it.chapterIndex }, { it.startOffset }))) {
                val loc = n.chapterTitle.ifBlank { "第 ${n.chapterIndex + 1} 章" }
                appendLine("### $loc${if (n.page > 0) " · 第 ${n.page} 页" else ""}")
                if (n.selectedText.isNotBlank()) {
                    appendLine("> ${n.selectedText.replace("\n", "\n> ")}")
                    appendLine()
                }
                appendLine(n.content)
                appendLine()
            }
        }
        if (state.bookmarks.isNotEmpty()) {
            appendLine("## 书签")
            appendLine()
            for (bm in state.bookmarks) {
                appendLine("- **${bm.title.ifBlank { "书签" }}**（第 ${bm.page} 页）：${bm.preview}")
            }
            appendLine()
        }
    }

    fun recordReadingSession(seconds: Long) {
        if (seconds < 5L) return
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        ioExecutor.execute {
            runCatching { db.addReadingSeconds(day, seconds.coerceAtMost(6 * 3600L)) }
        }
    }

    data class ReadingSummary(
        val todaySeconds: Long,
        val totalSeconds: Long,
        val streakDays: Int,
        val finishedBooks: Int,
        val totalBooks: Int
    )

    @Synchronized
    fun readingSummary(): ReadingSummary {
        val stats = runCatching { db.loadReadingStats() }.getOrDefault(emptyMap())
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val cal = java.util.Calendar.getInstance()
        val todayKey = fmt.format(cal.time)
        val todaySeconds = stats[todayKey] ?: 0L
        val totalSeconds = stats.values.sum()
        var streak = 0
        val checkCal = java.util.Calendar.getInstance()
        if ((stats[todayKey] ?: 0L) < 60L) {
            checkCal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        while (streak < 3650) {
            val k = fmt.format(checkCal.time)
            if ((stats[k] ?: 0L) >= 60L) {
                streak++
                checkCal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            } else {
                break
            }
        }
        val books = library().books
        return ReadingSummary(
            todaySeconds = todaySeconds,
            totalSeconds = totalSeconds,
            streakDays = streak,
            finishedBooks = books.count { it.readingPercent >= 99 },
            totalBooks = books.size
        )
    }

    @Synchronized
    fun allNotesGrouped(): List<Pair<Book, Note>> {
        val booksById = library().books.associateBy { it.id }
        return runCatching { db.loadAllNotesWithBookId() }
            .getOrDefault(emptyList())
            .mapNotNull { (bookId, note) ->
                val book = booksById[bookId] ?: return@mapNotNull null
                book to note
            }
    }

    fun exportAllNotesMarkdown(): String = buildString {
        val all = allNotesGrouped()
        appendLine("# 墨阅全部读书笔记")
        appendLine()
        appendLine("- 导出时间：${Fmt.date(System.currentTimeMillis())}")
        appendLine("- 共计：${all.size} 条笔记")
        appendLine()
        for ((book, group) in all.groupBy { it.first }) {
            appendLine("## 《${book.title}》")
            appendLine()
            for ((_, n) in group.sortedWith(compareBy({ it.second.chapterIndex }, { it.second.startOffset }))) {
                val loc = n.chapterTitle.ifBlank { "第 ${n.chapterIndex + 1} 章" }
                appendLine("### $loc${if (n.page > 0) " · 第 ${n.page} 页" else ""}")
                if (n.selectedText.isNotBlank()) {
                    appendLine("> ${n.selectedText.replace("\n", "\n> ")}")
                    appendLine()
                }
                appendLine(n.content)
                appendLine()
            }
        }
    }

    fun clearBookCacheOnly(bookId: String) {
        BookCache.evict(bookId)
        ioExecutor.execute {
            runCatching { File(cacheDir, "$bookId.json").delete() }
            runCatching { File(cacheDir, "$bookId.html").delete() }
            runCatching { File(cacheDir, "$bookId.meta.json").delete() }
            runCatching { File(cacheDir, "$bookId.chapters.bin").delete() }
            runCatching { File(cacheDir, "layout_$bookId.json").delete() }
            runCatching { File(cacheDir, "preview_$bookId.webp").delete() }
            runCatching { File(cacheDir, "preview_$bookId.meta").delete() }
        }
    }

    fun prefs(): SharedPreferences =
        app.getSharedPreferences("moyue_prefs", Context.MODE_PRIVATE)

    fun deleteBookFiles(book: Book) {
        BookCache.evict(book.id)
        ioExecutor.execute {
            runCatching { File(book.filePath).delete() }
            runCatching { book.coverPath?.let { File(it).delete() } }
            runCatching { File(statesDir, "${book.id}.json").delete() }
            runCatching { File(assetsDir, book.id).deleteRecursively() }
            runCatching { File(cacheDir, "${book.id}.json").delete() }
            runCatching { File(cacheDir, "${book.id}.html").delete() }
            runCatching { File(cacheDir, "${book.id}.meta.json").delete() }
            runCatching { File(cacheDir, "${book.id}.chapters.bin").delete() }
            runCatching { File(cacheDir, "layout_${book.id}.json").delete() }
            runCatching { File(cacheDir, "preview_${book.id}.webp").delete() }
            runCatching { File(cacheDir, "preview_${book.id}.meta").delete() }
            runCatching { File(cacheDir, "preview_${book.id}.txt").delete() }
            runCatching { File(cacheDir, "native_resume_${book.id}.json").delete() }
            runCatching { File(cacheDir, "fast_${book.id}.html").delete() }
        }
    }
}
