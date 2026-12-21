package com.moyue.reader.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.GsonBuilder
import com.moyue.reader.App
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Store {
    private val gson = GsonBuilder().serializeNulls().create()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "moyue-store-io").apply { isDaemon = false }
    }
    private lateinit var app: Context
    private var library: LibraryData? = null
    private var settings: ReaderSettings? = null
    private val stateCache = mutableMapOf<String, BookState>()

    val filesDir: File get() = File(app.filesDir, "reader").apply { mkdirs() }
    val booksDir: File get() = File(filesDir, "books").apply { mkdirs() }
    val coversDir: File get() = File(filesDir, "covers").apply { mkdirs() }
    val assetsDir: File get() = File(filesDir, "assets").apply { mkdirs() }
    val statesDir: File get() = File(filesDir, "states").apply { mkdirs() }
    val cacheDir: File get() = File(filesDir, "cache").apply { mkdirs() }
    private val libraryFile: File get() = File(filesDir, "library.json")
    private val settingsFile: File get() = File(filesDir, "settings.json")

    fun init(context: Context) {
        app = context.applicationContext
        filesDir.mkdirs()
        booksDir.mkdirs()
        coversDir.mkdirs()
        assetsDir.mkdirs()
        statesDir.mkdirs()
        library = readJson(libraryFile, LibraryData::class.java) ?: LibraryData()
        settings = readJson(settingsFile, ReaderSettings::class.java) ?: ReaderSettings()
    }

    private fun <T> readJson(file: File, clazz: Class<T>): T? {
        return runCatching {
            if (file.exists() && file.length() > 0) gson.fromJson(file.readText(), clazz) else null
        }.getOrNull()
    }

    private fun writeJsonAsync(file: File, value: Any) {
        val json = gson.toJson(value)
        ioExecutor.execute {
            runCatching { writeTextAtomic(file, json) }
        }
    }

    private fun writeTextAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    @Synchronized
    fun library(): LibraryData {
        if (library == null) library = LibraryData()
        return library!!
    }

    @Synchronized
    fun saveLibrary() {
        writeJsonAsync(libraryFile, library())
    }

    @Synchronized
    fun addBook(book: Book) {
        library().books.removeAll { it.id == book.id }
        library().books.add(book)
        saveLibrary()
    }

    @Synchronized
    fun updateBook(book: Book) {
        val list = library().books
        val idx = list.indexOfFirst { it.id == book.id }
        if (idx >= 0) list[idx] = book else list.add(book)
        saveLibrary()
    }

    @Synchronized
    fun updateBooks(books: Collection<Book>) {
        if (books.isEmpty()) return
        val list = library().books
        for (book in books) {
            val idx = list.indexOfFirst { it.id == book.id }
            if (idx >= 0) list[idx] = book else list.add(book)
        }
        saveLibrary()
    }

    @Synchronized
    fun removeBook(id: String): Book? {
        val book = library().books.firstOrNull { it.id == id }
        if (book != null) {
            library().books.remove(book)
            saveLibrary()
        }
        stateCache.remove(id)
        ioExecutor.execute { runCatching { File(statesDir, "$id.json").delete() } }
        return book
    }

    @Synchronized
    fun removeBooks(ids: Collection<String>): List<Book> {
        if (ids.isEmpty()) return emptyList()
        val idSet = ids.toSet()
        val removed = library().books.filter { it.id in idSet }
        if (removed.isNotEmpty()) {
            library().books.removeAll { it.id in idSet }
            saveLibrary()
        }
        for (id in idSet) {
            stateCache.remove(id)
        }
        ioExecutor.execute {
            for (id in idSet) {
                runCatching { File(statesDir, "$id.json").delete() }
            }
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
        saveLibrary()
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
        saveLibrary()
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
        saveLibrary()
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
            val parentId = current?.parentId ?: break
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
        writeJsonAsync(settingsFile, settings())
    }

    @Synchronized
    fun state(bookId: String): BookState {
        stateCache[bookId]?.let { return it }
        val state = runCatching {
            val file = File(statesDir, "$bookId.json")
            if (file.exists()) gson.fromJson(file.readText(), BookState::class.java) else null
        }.getOrNull() ?: BookState()
        stateCache[bookId] = state
        return state
    }

    @Synchronized
    fun saveState(bookId: String) {
        stateCache[bookId]?.let { writeJsonAsync(File(statesDir, "$bookId.json"), it) }
    }

    fun flush(timeoutMs: Long = 1500L) {
        runCatching {
            ioExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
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
