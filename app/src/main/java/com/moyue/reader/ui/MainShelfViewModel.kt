package com.moyue.reader.ui

import androidx.lifecycle.ViewModel
import com.moyue.reader.data.Book
import com.moyue.reader.data.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 书架状态管理 ViewModel：集中管理当前目录筛选、搜索词、排序与「继续阅读」目标书，
 * 将状态筛选与排序逻辑从 MainActivity 剥离出来。
 */
class MainShelfViewModel : ViewModel() {
    data class ShelfSnapshot(
        val allBooks: List<Book> = emptyList(),
        val visibleBooks: List<Book> = emptyList(),
        val continueBook: Book? = null,
        val todayMinutes: Long = 0L,
        val streakDays: Int = 0
    )

    private val _state = MutableStateFlow(ShelfSnapshot())
    val state: StateFlow<ShelfSnapshot> = _state.asStateFlow()

    fun refresh(selectedFolder: String, query: String, allKey: String, noneKey: String): ShelfSnapshot {
        val books = Store.allBooks()
        val comparator: Comparator<Book> = when (Store.settings().shelfSort) {
            "title" -> compareBy<Book> { it.title.lowercase() }
            "added" -> compareByDescending<Book> { it.addedAt }
            "progress" -> compareByDescending<Book> { it.readingPercent }.thenByDescending { it.lastOpenedAt }
            else -> compareByDescending<Book> { it.lastOpenedAt }.thenByDescending { it.addedAt }
        }
        val filtered = books.asSequence()
            .filter { book ->
                when (selectedFolder) {
                    allKey -> true
                    noneKey -> book.folderId == null
                    else -> book.folderId == selectedFolder
                }
            }
            .filter { book ->
                query.isBlank() || book.title.contains(query, true) ||
                    book.author.contains(query, true) || book.importedFileName.contains(query, true)
            }
            .sortedWith(comparator)
            .toList()
        val continueBook = books.filter { it.lastOpenedAt > 0L }.maxByOrNull { it.lastOpenedAt }
        val summary = Store.readingSummary()
        val snap = ShelfSnapshot(
            allBooks = books,
            visibleBooks = filtered,
            continueBook = continueBook,
            todayMinutes = summary.todaySeconds / 60L,
            streakDays = summary.streakDays
        )
        _state.value = snap
        return snap
    }
}
