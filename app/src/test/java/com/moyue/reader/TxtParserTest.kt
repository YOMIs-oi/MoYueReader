package com.moyue.reader

import com.moyue.reader.data.Book
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.TapAction
import com.moyue.reader.format.TxtParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TxtParserTest {
    @Test
    fun splitsChineseChaptersAndMarksGeneratedToc() {
        val file = File.createTempFile("moyue-test", ".txt")
        file.writeText(
            """
            书名：山中书简
            作者：林见鹿

            第一章 山中来信
            清晨的雾还没有散尽，山道上先传来一阵很轻的铃声。
            她停下脚步，看见石阶尽头站着一个穿灰布长衫的人。

            第二章 旧书铺
            城里的旧书铺开在一条很窄的巷子里。
            门楣上的字已经被风雨磨得发白。

            第三章 灯下
            地下室里只有一张桌子和一把椅子。
            """.trimIndent()
        )
        val book = Book(
            id = "test",
            title = "",
            format = BookFormat.TXT,
            filePath = file.absolutePath
        )
        val parsed = TxtParser.parse(file, book)
        assertEquals("山中书简", parsed.title)
        assertEquals("林见鹿", parsed.author)
        assertEquals(4, parsed.chapters.size)
        assertEquals("前言", parsed.chapters.first().title)
        assertTrue(parsed.tocGenerated)
        assertTrue(parsed.charCount > 30)
        assertTrue(parsed.toc.any { it.title.contains("第二章") })
        file.delete()
    }

    @Test
    fun defaultTapGridHasPageTurnsAndMenu() {
        val taps = com.moyue.reader.data.ReaderSettings.defaultTaps().map { TapAction.from(it) }
        assertEquals(TapAction.PREV_PAGE, taps[0])
        assertEquals(TapAction.MENU, taps[1])
        assertEquals(TapAction.NEXT_PAGE, taps[2])
        assertEquals(9, taps.size)
    }

    @Test
    fun chapterPageTrackerEstimatesAndLocatesPages() {
        val tracker = com.moyue.reader.reader.ChapterPageTracker(intArrayOf(1200, 2400, 600))
        tracker.updateChapter(0, 2) // 600 chars/page -> counts become [2, 4, 1], total = 7
        assertEquals(7, tracker.totalPages)
        assertEquals(0 to 0, tracker.locateGlobalPage(0))
        assertEquals(1 to 0, tracker.locateGlobalPage(2))
        assertEquals(1 to 3, tracker.locateGlobalPage(5))
        assertEquals(2 to 0, tracker.locateGlobalPage(6))
    }

    @Test
    fun palmDocLiteralRunDecompressesExactBytes() {
        // Control byte 0x03 means copy the next 3 literal bytes verbatim (e.g. UTF-8 '中' = E4 B8 AD)
        val encoded = byteArrayOf(0x03, 0xE4.toByte(), 0xB8.toByte(), 0xAD.toByte(), 'A'.code.toByte())
        val decoded = com.moyue.reader.format.MobiParser.decompressPalmDocBytes(encoded)
        assertEquals("中A", String(decoded, Charsets.UTF_8))
    }

    @Test
    fun readerSettingsIncludeSwipeAndVolumeDefaults() {
        val s = com.moyue.reader.data.ReaderSettings()
        assertTrue(s.swipePageTurn)
        assertEquals(false, s.volumeKeyPageTurn)
        assertTrue(s.showFooterInfo)
        assertEquals("grid", s.shelfViewMode)
        assertEquals("recent", s.shelfSort)
    }

    @Test
    fun chapterSplitterBreaksOversizedChapters() {
        val bigBody = (1..200).joinToString("\n") { "第${it}段测试文本内容用于检验超大章节自动切分逻辑是否正常工作。" }
        val bigChapter = com.moyue.reader.data.Chapter("超长章节", "<p>x</p>", bigBody)
        val split = com.moyue.reader.format.ChapterSplitter.splitOversizedPlain(listOf(bigChapter), maxChars = 1000)
        assertTrue(split.size >= 4)
        assertTrue(split.all { it.text.length <= 1200 })
    }
}
