package com.moyue.reader.data

import com.google.gson.annotations.SerializedName
import java.io.File

enum class BookFormat {
    TXT, EPUB, PDF, MOBI, COMIC;

    val label: String
        get() = when (this) {
            TXT -> "TXT"
            EPUB -> "EPUB"
            PDF -> "PDF"
            MOBI -> "MOBI"
            COMIC -> "漫画"
        }

    companion object {
        fun fromFileName(name: String): BookFormat? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "txt", "text" -> TXT
                "epub", "equb" -> EPUB
                "pdf" -> PDF
                "mobi", "azw", "azw3", "prc" -> MOBI
                "cbz", "cbr", "zip", "rar" -> COMIC
                else -> null
            }
        }
    }
}

data class Book(
    val id: String,
    var title: String = "",
    var author: String = "",
    var format: BookFormat = BookFormat.TXT,
    var filePath: String = "",
    var coverPath: String? = null,
    var sizeBytes: Long = 0L,
    var charCount: Long = 0L,
    var wordCount: Long = 0L,
    var chapterCount: Int = 0,
    var pageCount: Int = 0,
    var folderId: String? = null,
    var addedAt: Long = System.currentTimeMillis(),
    var lastOpenedAt: Long = 0L,
    var importedFileName: String = "",
    var readingPercent: Int = 0,
    var lastPage: Int = 1,
    var contentHash: String = ""
) {
    val file: File get() = File(filePath)
}

data class Folder(
    val id: String,
    var name: String,
    var parentId: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class LibraryData(
    val books: MutableList<Book> = mutableListOf(),
    val folders: MutableList<Folder> = mutableListOf()
)

data class Progress(
    var chapterIndex: Int = 0,
    var charOffset: Int = 0,
    var page: Int = 0,
    var chapterPage: Int = 0,
    var percent: Float = 0f,
    var updatedAt: Long = 0L,
    var layoutKey: String = ""
)

data class Note(
    val id: String,
    var chapterIndex: Int,
    var startOffset: Int,
    var endOffset: Int,
    var selectedText: String,
    var content: String,
    var page: Int = 0,
    var chapterTitle: String = "",
    var createdAt: Long = System.currentTimeMillis(),
    var color: String = "yellow"
)

data class Bookmark(
    val id: String,
    var chapterIndex: Int,
    var charOffset: Int,
    var page: Int,
    var title: String = "",
    var preview: String = "",
    var createdAt: Long = System.currentTimeMillis()
)

data class BookState(
    var progress: Progress = Progress(),
    val notes: MutableList<Note> = mutableListOf(),
    val bookmarks: MutableList<Bookmark> = mutableListOf()
)

enum class TapAction(val label: String) {
    NONE("无"),
    PREV_PAGE("上一页"),
    NEXT_PAGE("下一页"),
    MENU("菜单"),
    TOC("目录"),
    APPEARANCE("界面"),
    SETTINGS("设置"),
    TOGGLE_BARS("显隐菜单");

    companion object {
        fun from(name: String?): TapAction = entries.firstOrNull { it.name == name } ?: NONE
    }
}

data class ReaderSettings(
    var fontSize: Float = 19f,
    var lineHeight: Float = 1.75f,
    var letterSpacing: Float = 0.2f,
    var imageScale: Int = 100,
    var marginH: Int = 22,
    var marginV: Int = 26,
    var fontFamily: String = "serif",
    var textColor: String = "#332D25",
    var backgroundColor: String = "#F4EAD6",
    var themeId: String = "paper",
    var justify: Boolean = true,
    var textIndent: Boolean = true,
    var paragraphSpacing: Float = 0.72f,
    var readingMode: String = "page",
    var scrollChapterNav: Boolean = true,
    var edgeBrightnessGesture: Boolean = true,
    var pinchFontSizeGesture: Boolean = true,
    var nativeTxtEngine: Boolean = false,
    var hideSystemBars: Boolean = false,
    var brightness: Float = -1f,
    var pageAnimation: Boolean = true,
    var keepScreenOn: Boolean = true,
    var tapActions: MutableList<String> = defaultTaps(),
    var tapZoneEnabled: Boolean = true,
    var swipePageTurn: Boolean = true,
    var volumeKeyPageTurn: Boolean = false,
    var showFooterInfo: Boolean = true,
    var pdfNightInvert: Boolean = false,
    var pdfAutoCrop: Boolean = false,
    var customFontPath: String = "",
    var customFontName: String = "",
    var shelfSort: String = "recent",
    var shelfViewMode: String = "grid",
    var appThemeMode: String = "system"
) {
    companion object {
        fun defaultTaps(): MutableList<String> = mutableListOf(
            TapAction.PREV_PAGE.name, TapAction.MENU.name, TapAction.NEXT_PAGE.name,
            TapAction.PREV_PAGE.name, TapAction.MENU.name, TapAction.NEXT_PAGE.name,
            TapAction.PREV_PAGE.name, TapAction.TOC.name, TapAction.NEXT_PAGE.name
        )
    }
}

data class ThemePreset(
    val id: String,
    val name: String,
    val background: String,
    val foreground: String,
    val accent: String,
    val statusBarDarkIcons: Boolean,
    val paperTexture: Boolean = false
)

object ReaderThemes {
    val presets = listOf(
        ThemePreset("paper", "纸质护眼", "#F4EAD6", "#332D25", "#8A6A45", true, true),
        ThemePreset("eye", "护眼绿", "#CFE6CD", "#26382B", "#4F7354", true),
        ThemePreset("day", "日间", "#FAF9F5", "#242321", "#7A5B3B", true),
        ThemePreset("dark", "深色", "#1B1C1E", "#D3CEC4", "#B79B78", false),
        ThemePreset("night", "夜间", "#000000", "#8F8F8F", "#6F6152", false)
    )

    fun get(id: String): ThemePreset = presets.firstOrNull { it.id == id } ?: presets.first()
}

object TapActionIcons {
    fun short(action: TapAction): String = when (action) {
        TapAction.NONE -> "—"
        TapAction.PREV_PAGE -> "‹"
        TapAction.NEXT_PAGE -> "›"
        TapAction.MENU -> "≡"
        TapAction.TOC -> "☰"
        TapAction.APPEARANCE -> "◐"
        TapAction.SETTINGS -> "⚙"
        TapAction.TOGGLE_BARS -> "▣"
    }
}

data class Chapter(
    val title: String,
    val html: String,
    val text: String,
    val href: String = "",
    val anchor: String = ""
)

data class TocItem(
    val title: String,
    val chapterIndex: Int,
    val anchor: String = "",
    val page: Int = -1,
    val level: Int = 0
)

data class ParsedBook(
    val title: String,
    val author: String,
    val chapters: List<Chapter>,
    val toc: List<TocItem>,
    val charCount: Long,
    val wordCount: Long,
    val pageCount: Int = 0,
    val coverFile: File? = null,
    val language: String = "",
    val tocGenerated: Boolean = false
)

data class SearchHit(
    val chapterIndex: Int,
    val charOffset: Int,
    val title: String,
    val snippet: String,
    val page: Int = -1
)

data class TextStats(val chars: Long, val words: Long)

data class PageInfo(
    val page: Int = 1,
    val total: Int = 1,
    val chapterIndex: Int = 0,
    val chapterPage: Int = 1,
    val chapterPages: Int = 1,
    val chapterTitle: String = "",
    val offset: Int = 0,
    val percent: Double = 0.0
)
