package com.moyue.reader.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.moyue.reader.R
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.BookState
import com.moyue.reader.data.Bookmark
import com.moyue.reader.data.Note
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.TocItem
import com.moyue.reader.databinding.ItemTocBinding
import com.moyue.reader.databinding.SheetTocBinding

class TocSheet(
    private val activity: AppCompatActivity,
    private val book: Book,
    private val parsed: ParsedBook?,
    private val state: BookState,
    private val currentChapter: Int,
    private val onToc: (TocItem) -> Unit,
    private val onNote: (Note) -> Unit,
    private val onBookmark: (Bookmark) -> Unit,
    private val onDeleteNote: (Note) -> Unit,
    private val onDeleteBookmark: (Bookmark) -> Unit
) {
    private val binding = SheetTocBinding.inflate(LayoutInflater.from(activity))
    private val dialog = BottomSheetDialog(activity)
    private val adapter = RowAdapter()
    private var tab = 0

    init {
        dialog.setContentView(binding.root)
        val height = (activity.resources.displayMetrics.heightPixels * 0.74f).toInt()
        binding.root.layoutParams = android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            height
        )
        runCatching {
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        binding.tocList.layoutManager = LinearLayoutManager(activity)
        binding.tocList.adapter = adapter
        binding.tocClose.setOnClickListener { dialog.dismiss() }
        binding.tocTabs.addTab(binding.tocTabs.newTab().setText(R.string.toc_tab))
        binding.tocTabs.addTab(binding.tocTabs.newTab().setText(R.string.notes_tab))
        binding.tocTabs.addTab(binding.tocTabs.newTab().setText(R.string.bookmarks_tab))
        binding.tocTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                this@TocSheet.tab = tab.position
                refresh()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        refresh()
    }

    private var activeTocPos = -1

    fun dismiss() {
        dialog.dismiss()
    }

    fun show() {
        dialog.show()
        runCatching {
            dialog.behavior.isDraggable = false
            dialog.behavior.skipCollapsed = true
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun refresh() {
        val rows = mutableListOf<Row>()
        when (tab) {
            0 -> {
                val toc = parsed?.toc.orEmpty()
                for (item in toc) {
                    rows.add(
                        Row(
                            title = item.title,
                            subtitle = if ((book.format == BookFormat.PDF || book.format == BookFormat.COMIC) && item.page >= 0)
                                "第 ${item.page + 1} 页" else null,
                            indent = item.level,
                            chapterIndex = item.chapterIndex,
                            kind = Kind.TOC,
                            toc = item
                        )
                    )
                }
                binding.tocGeneratedNote.visibility =
                    if (parsed?.tocGenerated == true) android.view.View.VISIBLE else android.view.View.GONE
                binding.tocEmpty.text = activity.getString(R.string.no_toc)
            }
            1 -> {
                for (note in state.notes.sortedWith(compareBy({ it.chapterIndex }, { it.startOffset }))) {
                    rows.add(
                        Row(
                            title = note.chapterTitle.ifBlank {
                                if (book.format == BookFormat.PDF || book.format == BookFormat.COMIC) "第 ${note.chapterIndex + 1} 页"
                                else "第 ${note.chapterIndex + 1} 章"
                            },
                            subtitle = note.selectedText.take(80) + " · " + note.content.take(80),
                            indent = 0,
                            chapterIndex = note.chapterIndex,
                            kind = Kind.NOTE,
                            note = note
                        )
                    )
                }
                binding.tocGeneratedNote.visibility = android.view.View.GONE
                binding.tocEmpty.text = activity.getString(R.string.no_notes)
            }
            else -> {
                for (bookmark in state.bookmarks) {
                    rows.add(
                        Row(
                            title = bookmark.title.ifBlank { "书签" },
                            subtitle = bookmark.preview,
                            indent = 0,
                            chapterIndex = bookmark.chapterIndex,
                            kind = Kind.BOOKMARK,
                            bookmark = bookmark
                        )
                    )
                }
                binding.tocGeneratedNote.visibility = android.view.View.GONE
                binding.tocEmpty.text = activity.getString(R.string.no_bookmarks)
            }
        }
        val isPaged = book.format == BookFormat.PDF || book.format == BookFormat.COMIC
        activeTocPos = if (tab == 0 && rows.isNotEmpty()) {
            if (isPaged) rows.indexOfLast { (it.toc?.page ?: -1) in 0..currentChapter }
            else rows.indexOfFirst { it.chapterIndex == currentChapter }
        } else -1
        adapter.submit(rows)
        binding.tocEmpty.visibility = if (rows.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        binding.tocList.visibility = if (rows.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        if (activeTocPos > 0) {
            binding.tocList.post {
                val lm = binding.tocList.layoutManager as? LinearLayoutManager
                lm?.scrollToPositionWithOffset(activeTocPos, dp(110))
            }
        }
    }

    private enum class Kind { TOC, NOTE, BOOKMARK }

    private data class Row(
        val title: String,
        val subtitle: String?,
        val indent: Int,
        val chapterIndex: Int,
        val kind: Kind,
        val toc: TocItem? = null,
        val note: Note? = null,
        val bookmark: Bookmark? = null
    )

    private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.Holder>() {
        private val items = mutableListOf<Row>()

        fun submit(rows: List<Row>) {
            items.clear()
            items.addAll(rows)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            return Holder(ItemTocBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position], position == activeTocPos)
        }

        inner class Holder(val binding: ItemTocBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(row: Row, isCurrent: Boolean) {
                binding.rowTitle.text = row.title
                binding.rowTitle.setPadding(dp(4 + row.indent * 14), 0, 0, 0)
                binding.rowTitle.setTextColor(
                    if (isCurrent && row.kind == Kind.TOC)
                        ContextCompat.getColor(activity, R.color.accent_dark)
                    else ContextCompat.getColor(activity, R.color.ink)
                )
                if (row.subtitle.isNullOrBlank()) {
                    binding.rowSubtitle.visibility = android.view.View.GONE
                } else {
                    binding.rowSubtitle.visibility = android.view.View.VISIBLE
                    binding.rowSubtitle.text = row.subtitle
                }
                binding.root.setOnClickListener {
                    when (row.kind) {
                        Kind.TOC -> row.toc?.let {
                            dialog.dismiss()
                            onToc(it)
                        }
                        Kind.NOTE -> row.note?.let {
                            dialog.dismiss()
                            onNote(it)
                        }
                        Kind.BOOKMARK -> row.bookmark?.let {
                            dialog.dismiss()
                            onBookmark(it)
                        }
                    }
                }
                binding.root.setOnLongClickListener {
                    when (row.kind) {
                        Kind.NOTE -> {
                            val note = row.note ?: return@setOnLongClickListener false
                            MaterialAlertDialogBuilder(activity)
                                .setMessage(R.string.delete_note_confirm)
                                .setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.delete) { _, _ ->
                                    onDeleteNote(note)
                                    refresh()
                                }
                                .show()
                            true
                        }
                        Kind.BOOKMARK -> {
                            val bookmark = row.bookmark ?: return@setOnLongClickListener false
                            MaterialAlertDialogBuilder(activity)
                                .setMessage("删除这个书签？")
                                .setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.delete) { _, _ ->
                                    onDeleteBookmark(bookmark)
                                    refresh()
                                }
                                .show()
                            true
                        }
                        else -> false
                    }
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
