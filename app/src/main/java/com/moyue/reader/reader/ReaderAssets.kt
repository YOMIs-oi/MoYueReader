package com.moyue.reader.reader

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.moyue.reader.data.Chapter
import com.moyue.reader.data.Note
import com.moyue.reader.data.Progress
import com.moyue.reader.data.ReaderSettings
import org.json.JSONObject
import java.io.File

object ReaderAssets {
    private val gson = Gson()
    @Volatile
    private var cachedShellTemplate: String? = null

    fun buildShellHtml(context: Context, bookId: String): String {
        val template = cachedShellTemplate ?: synchronized(this) {
            cachedShellTemplate ?: run {
                val html = read(context, "reader/reader.html")
                val css = read(context, "reader/reader.css")
                val js = read(context, "reader/reader.js")
                html.replace("/*__CSS__*/", css)
                    .replace("/*__JS__*/", js)
                    .also { cachedShellTemplate = it }
            }
        }
        val base = if (bookId.isBlank()) "https://appassets.androidplatform.net/book/"
        else "https://appassets.androidplatform.net/book/$bookId/"
        return template.replace("__BASE_URL__", base)
    }

    fun chapterPayloadJson(
        bookId: String,
        chapterIndex: Int,
        title: String,
        html: String,
        settings: ReaderSettings,
        notes: List<Note>,
        targetPage: Int? = null,
        targetOffset: Int? = null,
        targetAnchor: String? = null
    ): String {
        val target = mutableMapOf<String, Any>()
        if (!targetAnchor.isNullOrBlank()) {
            target["anchor"] = targetAnchor
        } else if (targetPage != null) {
            target["page"] = targetPage
        } else if (targetOffset != null && targetOffset > 0) {
            target["offset"] = targetOffset
        }
        val payload = mapOf(
            "baseUrl" to "https://appassets.androidplatform.net/book/$bookId/",
            "chapterIndex" to chapterIndex,
            "title" to title,
            "html" to html,
            "style" to styleMap(settings),
            "notes" to notes.filter { it.chapterIndex == chapterIndex }.map {
                mapOf(
                    "id" to it.id,
                    "chapterIndex" to it.chapterIndex,
                    "startOffset" to it.startOffset,
                    "endOffset" to it.endOffset,
                    "color" to it.color.ifBlank { "yellow" }
                )
            },
            "target" to target
        )
        return gson.toJson(payload)
    }

    fun buildHtml(
        context: Context,
        @Suppress("UNUSED_PARAMETER") chapters: List<Chapter>,
        @Suppress("UNUSED_PARAMETER") settings: ReaderSettings,
        @Suppress("UNUSED_PARAMETER") notes: List<Note>,
        @Suppress("UNUSED_PARAMETER") progress: Progress,
        baseUrl: String = ""
    ): String = buildShellHtml(context, baseUrl)

    fun buildStandaloneHtml(
        context: Context,
        bookId: String,
        @Suppress("UNUSED_PARAMETER") chapters: List<Chapter>
    ): String = buildShellHtml(context, bookId)

    fun styleJson(settings: ReaderSettings): String = configJson(settings)

    fun notesJson(notes: List<Note>): String = gson.toJson(notes.map {
        mapOf(
            "id" to it.id,
            "chapterIndex" to it.chapterIndex,
            "startOffset" to it.startOffset,
            "endOffset" to it.endOffset,
            "color" to it.color.ifBlank { "yellow" }
        )
    }).replace("</", "<\\/")

    private fun customFontUrl(settings: ReaderSettings): String {
        val path = settings.customFontPath
        if (path.isBlank()) return ""
        val f = File(path)
        if (!f.isFile) return ""
        val ver = "${f.lastModified()}_${f.length()}"
        return "https://appassets.androidplatform.net/fonts/${Uri.encode(f.name)}?v=$ver"
    }

    private fun styleMap(settings: ReaderSettings): Map<String, Any> {
        val theme = com.moyue.reader.data.ReaderThemes.get(settings.themeId)
        return mapOf(
            "fontSize" to settings.fontSize,
            "lineHeight" to settings.lineHeight,
            "letterSpacing" to settings.letterSpacing,
            "imageScale" to settings.imageScale,
            "marginH" to settings.marginH,
            "marginV" to settings.marginV,
            "fontFamily" to settings.fontFamily,
            "customFontUrl" to customFontUrl(settings),
            "textColor" to settings.textColor,
            "backgroundColor" to settings.backgroundColor,
            "accent" to theme.accent,
            "paperTexture" to theme.paperTexture,
            "justify" to settings.justify,
            "textIndent" to settings.textIndent,
            "paragraphSpacing" to settings.paragraphSpacing,
            "readingMode" to settings.readingMode,
            "scrollChapterNav" to settings.scrollChapterNav,
            "swipeEnabled" to settings.swipePageTurn,
            "animate" to settings.pageAnimation,
            "themeId" to settings.themeId
        )
    }

    private fun configJson(settings: ReaderSettings): String {
        val theme = com.moyue.reader.data.ReaderThemes.get(settings.themeId)
        val obj = JSONObject()
        obj.put("fontSize", settings.fontSize)
        obj.put("lineHeight", settings.lineHeight)
        obj.put("letterSpacing", settings.letterSpacing)
        obj.put("imageScale", settings.imageScale)
        obj.put("marginH", settings.marginH)
        obj.put("marginV", settings.marginV)
        obj.put("fontFamily", settings.fontFamily)
        obj.put("customFontUrl", customFontUrl(settings))
        obj.put("textColor", settings.textColor)
        obj.put("backgroundColor", settings.backgroundColor)
        obj.put("accent", theme.accent)
        obj.put("paperTexture", theme.paperTexture)
        obj.put("justify", settings.justify)
        obj.put("textIndent", settings.textIndent)
        obj.put("paragraphSpacing", settings.paragraphSpacing)
        obj.put("readingMode", settings.readingMode)
        obj.put("scrollChapterNav", settings.scrollChapterNav)
        obj.put("swipeEnabled", settings.swipePageTurn)
        obj.put("animate", settings.pageAnimation)
        obj.put("themeId", settings.themeId)
        return obj.toString()
    }

    private fun read(context: Context, path: String): String =
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
}
