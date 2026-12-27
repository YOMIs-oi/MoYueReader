package com.moyue.reader.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.google.gson.GsonBuilder

/**
 * 墨阅本地 SQLite 事务数据库（WAL 模式 + 外键 + 索引 + schema 版本管理）。
 * 取代脆弱的全量 JSON 文件覆盖写入，从底层根治并发修改异常、半写丢数据与升级缺字段问题。
 */
internal class MoYueDatabase(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val gson = GsonBuilder().serializeNulls().create()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        runCatching { db.enableWriteAheadLogging() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS books (
                id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                author TEXT NOT NULL,
                format TEXT NOT NULL,
                file_path TEXT NOT NULL,
                cover_path TEXT,
                size_bytes INTEGER NOT NULL DEFAULT 0,
                char_count INTEGER NOT NULL DEFAULT 0,
                word_count INTEGER NOT NULL DEFAULT 0,
                chapter_count INTEGER NOT NULL DEFAULT 0,
                page_count INTEGER NOT NULL DEFAULT 0,
                folder_id TEXT,
                added_at INTEGER NOT NULL DEFAULT 0,
                last_opened_at INTEGER NOT NULL DEFAULT 0,
                imported_file_name TEXT NOT NULL DEFAULT '',
                reading_percent INTEGER NOT NULL DEFAULT 0,
                last_page INTEGER NOT NULL DEFAULT 1,
                content_hash TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_folder ON books(folder_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_last_opened ON books(last_opened_at)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS folders (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                parent_id TEXT,
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_folders_parent ON folders(parent_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS book_progress (
                book_id TEXT PRIMARY KEY NOT NULL,
                chapter_index INTEGER NOT NULL DEFAULT 0,
                char_offset INTEGER NOT NULL DEFAULT 0,
                page INTEGER NOT NULL DEFAULT 0,
                chapter_page INTEGER NOT NULL DEFAULT 0,
                percent REAL NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                layout_key TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notes (
                id TEXT PRIMARY KEY NOT NULL,
                book_id TEXT NOT NULL,
                chapter_index INTEGER NOT NULL DEFAULT 0,
                start_offset INTEGER NOT NULL DEFAULT 0,
                end_offset INTEGER NOT NULL DEFAULT 0,
                selected_text TEXT NOT NULL DEFAULT '',
                content TEXT NOT NULL DEFAULT '',
                page INTEGER NOT NULL DEFAULT 0,
                chapter_title TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL DEFAULT 0,
                color TEXT NOT NULL DEFAULT 'yellow'
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notes_book_loc ON notes(book_id, chapter_index, start_offset)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bookmarks (
                id TEXT PRIMARY KEY NOT NULL,
                book_id TEXT NOT NULL,
                chapter_index INTEGER NOT NULL DEFAULT 0,
                char_offset INTEGER NOT NULL DEFAULT 0,
                page INTEGER NOT NULL DEFAULT 0,
                title TEXT NOT NULL DEFAULT '',
                preview TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bookmarks_book ON bookmarks(book_id, chapter_index)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS settings (
                k TEXT PRIMARY KEY NOT NULL,
                v TEXT NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reading_stats (
                day TEXT PRIMARY KEY NOT NULL,
                seconds INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE books ADD COLUMN content_hash TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE notes ADD COLUMN color TEXT NOT NULL DEFAULT 'yellow'") }
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS reading_stats (
                    day TEXT PRIMARY KEY NOT NULL,
                    seconds INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
        }
    }

    fun isMigrated(): Boolean {
        val db = readableDatabase
        db.rawQuery("SELECT v FROM settings WHERE k = ?", arrayOf(KEY_MIGRATED)).use { c ->
            return c.moveToFirst() && c.getString(0) == "1"
        }
    }

    fun markMigrated() {
        writableDatabase.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("k", KEY_MIGRATED)
                put("v", "1")
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun migrateFromLegacy(
        library: LibraryData,
        settings: ReaderSettings,
        states: Map<String, BookState>
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (folder in library.folders) {
                upsertFolderLocked(db, folder)
            }
            for (book in library.books) {
                upsertBookLocked(db, book)
            }
            for ((bookId, st) in states) {
                saveStateLocked(db, bookId, st)
            }
            saveSettingsLocked(db, settings)
            db.insertWithOnConflict(
                "settings",
                null,
                ContentValues().apply {
                    put("k", KEY_MIGRATED)
                    put("v", "1")
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadAllBooks(): MutableList<Book> {
        val out = mutableListOf<Book>()
        readableDatabase.rawQuery(
            """
            SELECT id, title, author, format, file_path, cover_path, size_bytes,
                   char_count, word_count, chapter_count, page_count, folder_id,
                   added_at, last_opened_at, imported_file_name, reading_percent, last_page,
                   content_hash
            FROM books
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val fmtName = c.getString(3)
                val fmt = runCatching { BookFormat.valueOf(fmtName) }.getOrDefault(BookFormat.TXT)
                out.add(
                    Book(
                        id = c.getString(0),
                        title = c.getString(1).orEmpty(),
                        author = c.getString(2).orEmpty(),
                        format = fmt,
                        filePath = c.getString(4).orEmpty(),
                        coverPath = if (c.isNull(5)) null else c.getString(5),
                        sizeBytes = c.getLong(6),
                        charCount = c.getLong(7),
                        wordCount = c.getLong(8),
                        chapterCount = c.getInt(9),
                        pageCount = c.getInt(10),
                        folderId = if (c.isNull(11)) null else c.getString(11),
                        addedAt = c.getLong(12),
                        lastOpenedAt = c.getLong(13),
                        importedFileName = c.getString(14).orEmpty(),
                        readingPercent = c.getInt(15),
                        lastPage = c.getInt(16).coerceAtLeast(1),
                        contentHash = if (c.isNull(17)) "" else c.getString(17).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun loadAllFolders(): MutableList<Folder> {
        val out = mutableListOf<Folder>()
        readableDatabase.rawQuery(
            "SELECT id, name, parent_id, created_at FROM folders ORDER BY created_at ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Folder(
                        id = c.getString(0),
                        name = c.getString(1).orEmpty(),
                        parentId = if (c.isNull(2)) null else c.getString(2),
                        createdAt = c.getLong(3)
                    )
                )
            }
        }
        return out
    }

    fun upsertBook(book: Book) {
        val db = writableDatabase
        upsertBookLocked(db, book)
    }

    fun upsertBooks(books: Collection<Book>) {
        if (books.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (b in books) upsertBookLocked(db, b)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun upsertBookLocked(db: SQLiteDatabase, b: Book) {
        db.insertWithOnConflict(
            "books",
            null,
            ContentValues().apply {
                put("id", b.id)
                put("title", b.title)
                put("author", b.author)
                put("format", b.format.name)
                put("file_path", b.filePath)
                if (b.coverPath != null) put("cover_path", b.coverPath) else putNull("cover_path")
                put("size_bytes", b.sizeBytes)
                put("char_count", b.charCount)
                put("word_count", b.wordCount)
                put("chapter_count", b.chapterCount)
                put("page_count", b.pageCount)
                if (b.folderId != null) put("folder_id", b.folderId) else putNull("folder_id")
                put("added_at", b.addedAt)
                put("last_opened_at", b.lastOpenedAt)
                put("imported_file_name", b.importedFileName)
                put("reading_percent", b.readingPercent)
                put("last_page", b.lastPage)
                put("content_hash", b.contentHash)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun deleteBooks(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) {
                db.delete("books", "id = ?", arrayOf(id))
                db.delete("book_progress", "book_id = ?", arrayOf(id))
                db.delete("notes", "book_id = ?", arrayOf(id))
                db.delete("bookmarks", "book_id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun upsertFolder(folder: Folder) {
        upsertFolderLocked(writableDatabase, folder)
    }

    private fun upsertFolderLocked(db: SQLiteDatabase, f: Folder) {
        db.insertWithOnConflict(
            "folders",
            null,
            ContentValues().apply {
                put("id", f.id)
                put("name", f.name)
                if (f.parentId != null) put("parent_id", f.parentId) else putNull("parent_id")
                put("created_at", f.createdAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun deleteFoldersAndDetachBooks(folderIds: Collection<String>) {
        if (folderIds.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val detach = ContentValues().apply { putNull("folder_id") }
            for (id in folderIds) {
                db.update("books", detach, "folder_id = ?", arrayOf(id))
                db.delete("folders", "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadState(bookId: String): BookState {
        val db = readableDatabase
        val progress = db.rawQuery(
            """
            SELECT chapter_index, char_offset, page, chapter_page, percent, updated_at, layout_key
            FROM book_progress WHERE book_id = ?
            """.trimIndent(),
            arrayOf(bookId)
        ).use { c ->
            if (c.moveToFirst()) {
                Progress(
                    chapterIndex = c.getInt(0),
                    charOffset = c.getInt(1),
                    page = c.getInt(2),
                    chapterPage = c.getInt(3),
                    percent = c.getFloat(4),
                    updatedAt = c.getLong(5),
                    layoutKey = c.getString(6).orEmpty()
                )
            } else {
                Progress()
            }
        }
        val notes = mutableListOf<Note>()
        db.rawQuery(
            """
            SELECT id, chapter_index, start_offset, end_offset, selected_text,
                   content, page, chapter_title, created_at, color
            FROM notes WHERE book_id = ?
            ORDER BY chapter_index ASC, start_offset ASC
            """.trimIndent(),
            arrayOf(bookId)
        ).use { c ->
            while (c.moveToNext()) {
                notes.add(
                    Note(
                        id = c.getString(0),
                        chapterIndex = c.getInt(1),
                        startOffset = c.getInt(2),
                        endOffset = c.getInt(3),
                        selectedText = c.getString(4).orEmpty(),
                        content = c.getString(5).orEmpty(),
                        page = c.getInt(6),
                        chapterTitle = c.getString(7).orEmpty(),
                        createdAt = c.getLong(8),
                        color = if (c.isNull(9)) "yellow" else c.getString(9).orEmpty().ifBlank { "yellow" }
                    )
                )
            }
        }
        val bookmarks = mutableListOf<Bookmark>()
        db.rawQuery(
            """
            SELECT id, chapter_index, char_offset, page, title, preview, created_at
            FROM bookmarks WHERE book_id = ?
            ORDER BY chapter_index ASC, char_offset ASC
            """.trimIndent(),
            arrayOf(bookId)
        ).use { c ->
            while (c.moveToNext()) {
                bookmarks.add(
                    Bookmark(
                        id = c.getString(0),
                        chapterIndex = c.getInt(1),
                        charOffset = c.getInt(2),
                        page = c.getInt(3),
                        title = c.getString(4).orEmpty(),
                        preview = c.getString(5).orEmpty(),
                        createdAt = c.getLong(6)
                    )
                )
            }
        }
        return BookState(progress = progress, notes = notes, bookmarks = bookmarks)
    }

    fun saveState(bookId: String, state: BookState) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            saveStateLocked(db, bookId, state)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun saveStateLocked(db: SQLiteDatabase, bookId: String, state: BookState) {
        val p = state.progress
        db.insertWithOnConflict(
            "book_progress",
            null,
            ContentValues().apply {
                put("book_id", bookId)
                put("chapter_index", p.chapterIndex)
                put("char_offset", p.charOffset)
                put("page", p.page)
                put("chapter_page", p.chapterPage)
                put("percent", p.percent)
                put("updated_at", p.updatedAt)
                put("layout_key", p.layoutKey)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        db.delete("notes", "book_id = ?", arrayOf(bookId))
        for (n in state.notes) {
            db.insertWithOnConflict(
                "notes",
                null,
                ContentValues().apply {
                    put("id", n.id)
                    put("book_id", bookId)
                    put("chapter_index", n.chapterIndex)
                    put("start_offset", n.startOffset)
                    put("end_offset", n.endOffset)
                    put("selected_text", n.selectedText)
                    put("content", n.content)
                    put("page", n.page)
                    put("chapter_title", n.chapterTitle)
                    put("created_at", n.createdAt)
                    put("color", n.color.ifBlank { "yellow" })
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
        db.delete("bookmarks", "book_id = ?", arrayOf(bookId))
        for (bm in state.bookmarks) {
            db.insertWithOnConflict(
                "bookmarks",
                null,
                ContentValues().apply {
                    put("id", bm.id)
                    put("book_id", bookId)
                    put("chapter_index", bm.chapterIndex)
                    put("char_offset", bm.charOffset)
                    put("page", bm.page)
                    put("title", bm.title)
                    put("preview", bm.preview)
                    put("created_at", bm.createdAt)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
    }

    fun loadSettingsJson(): String? {
        readableDatabase.rawQuery(
            "SELECT v FROM settings WHERE k = ?",
            arrayOf(KEY_SETTINGS)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun saveSettings(settings: ReaderSettings) {
        saveSettingsLocked(writableDatabase, settings)
    }

    private fun saveSettingsLocked(db: SQLiteDatabase, settings: ReaderSettings) {
        db.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("k", KEY_SETTINGS)
                put("v", gson.toJson(settings))
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun addReadingSeconds(day: String, deltaSeconds: Long) {
        if (deltaSeconds <= 0L) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val prev = db.rawQuery(
                "SELECT seconds FROM reading_stats WHERE day = ?",
                arrayOf(day)
            ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            db.insertWithOnConflict(
                "reading_stats",
                null,
                ContentValues().apply {
                    put("day", day)
                    put("seconds", prev + deltaSeconds)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadAllNotesWithBookId(): List<Pair<String, Note>> {
        val out = mutableListOf<Pair<String, Note>>()
        readableDatabase.rawQuery(
            """
            SELECT book_id, id, chapter_index, start_offset, end_offset, selected_text,
                   content, page, chapter_title, created_at, color
            FROM notes
            ORDER BY created_at DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val bookId = c.getString(0)
                val note = Note(
                    id = c.getString(1),
                    chapterIndex = c.getInt(2),
                    startOffset = c.getInt(3),
                    endOffset = c.getInt(4),
                    selectedText = c.getString(5).orEmpty(),
                    content = c.getString(6).orEmpty(),
                    page = c.getInt(7),
                    chapterTitle = c.getString(8).orEmpty(),
                    createdAt = c.getLong(9),
                    color = if (c.isNull(10)) "yellow" else c.getString(10).orEmpty().ifBlank { "yellow" }
                )
                out.add(bookId to note)
            }
        }
        return out
    }

    fun loadReadingStats(): Map<String, Long> {
        val out = linkedMapOf<String, Long>()
        readableDatabase.rawQuery(
            "SELECT day, seconds FROM reading_stats ORDER BY day DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out[c.getString(0)] = c.getLong(1)
            }
        }
        return out
    }

    companion object {
        private const val DB_NAME = "moyue_reader.db"
        private const val DB_VERSION = 2
        private const val KEY_SETTINGS = "reader_settings_json"
        private const val KEY_MIGRATED = "legacy_json_migrated"
    }
}
