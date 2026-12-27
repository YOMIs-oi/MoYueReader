package com.moyue.reader.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.moyue.reader.R
import com.moyue.reader.data.Book
import com.moyue.reader.data.Folder
import com.moyue.reader.databinding.ItemBookBinding
import com.moyue.reader.databinding.ItemBookListBinding
import com.moyue.reader.databinding.ItemFolderBinding
import com.moyue.reader.databinding.ItemFolderListBinding
import com.moyue.reader.util.CoverUtil

class LibraryAdapter(
    private val onBookClick: (Book, View) -> Unit,
    private val onBookLongClick: (Book, View) -> Unit,
    private val onFolderClick: (FolderItem) -> Unit,
    private val onFolderLongClick: (Folder, View) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    data class FolderItem(
        val title: String,
        val subtitle: String,
        val badge: String,
        val folder: Folder?,
        val isBack: Boolean = false
    )

    private sealed class Row {
        data class FolderRow(val item: FolderItem) : Row()
        data class BookRow(val book: Book) : Row()
    }

    private val rows = mutableListOf<Row>()
    private var selectionMode = false
    private var selectedIds: Set<String> = emptySet()
    private var listMode = false

    fun setListMode(isList: Boolean) {
        if (listMode == isList) return
        listMode = isList
        notifyDataSetChanged()
    }

    fun submit(
        folders: List<FolderItem>,
        books: List<Book>,
        mode: Boolean = selectionMode,
        ids: Set<String> = selectedIds
    ) {
        selectionMode = mode
        selectedIds = ids
        rows.clear()
        folders.forEach { rows.add(Row.FolderRow(it)) }
        books.forEach { rows.add(Row.BookRow(it)) }
        notifyDataSetChanged()
    }

    fun setSelection(mode: Boolean, ids: Set<String>) {
        selectionMode = mode
        selectedIds = ids
        notifyDataSetChanged()
    }

    fun bookAt(position: Int): Book? {
        if (position !in rows.indices) return null
        return (rows[position] as? Row.BookRow)?.book
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.FolderRow -> if (listMode) TYPE_FOLDER_LIST else TYPE_FOLDER
        is Row.BookRow -> if (listMode) TYPE_BOOK_LIST else TYPE_BOOK
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_FOLDER -> FolderHolder(ItemFolderBinding.inflate(inflater, parent, false))
            TYPE_FOLDER_LIST -> FolderListHolder(ItemFolderListBinding.inflate(inflater, parent, false))
            TYPE_BOOK_LIST -> BookListHolder(ItemBookListBinding.inflate(inflater, parent, false))
            else -> BookHolder(ItemBookBinding.inflate(inflater, parent, false))
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.FolderRow -> when (holder) {
                is FolderListHolder -> holder.bind(row.item)
                is FolderHolder -> holder.bind(row.item)
            }
            is Row.BookRow -> when (holder) {
                is BookListHolder -> holder.bind(row.book)
                is BookHolder -> holder.bind(row.book)
            }
        }
    }

    inner class FolderHolder(val binding: ItemFolderBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: FolderItem) {
            binding.folderName.text = item.title
            binding.folderSub.text = item.subtitle
            binding.folderBadge.text = item.badge
            binding.folderBadge.visibility = if (item.badge.isBlank()) View.GONE else View.VISIBLE
            binding.folderIcon.visibility = if (item.isBack) View.GONE else View.VISIBLE
            binding.backIcon.visibility = if (item.isBack) View.VISIBLE else View.GONE
            binding.root.alpha = if (selectionMode) 0.55f else 1f
            binding.root.setOnClickListener { onFolderClick(item) }
            binding.root.setOnLongClickListener {
                item.folder?.let { folder -> onFolderLongClick(folder, binding.root) }
                true
            }
        }
    }

    inner class FolderListHolder(val binding: ItemFolderListBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: FolderItem) {
            binding.folderName.text = item.title
            binding.folderSub.text = item.subtitle
            binding.folderBadge.text = item.badge
            binding.folderBadge.visibility = if (item.badge.isBlank()) View.GONE else View.VISIBLE
            binding.folderIcon.visibility = if (item.isBack) View.GONE else View.VISIBLE
            binding.backIcon.visibility = if (item.isBack) View.VISIBLE else View.GONE
            binding.root.alpha = if (selectionMode) 0.55f else 1f
            binding.root.setOnClickListener { onFolderClick(item) }
            binding.root.setOnLongClickListener {
                item.folder?.let { folder -> onFolderLongClick(folder, binding.root) }
                true
            }
        }
    }

    inner class BookHolder(val binding: ItemBookBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(book: Book) {
            val selected = selectionMode && selectedIds.contains(book.id)
            binding.title.text = book.title
            binding.coverInitial.text = book.title.take(1)
            binding.coverInitial.setBackgroundColor(CoverUtil.placeholderColor(book.id))
            binding.formatBadge.text = book.format.label
            binding.author.text = buildString {
                append(book.author.ifBlank { "未知作者" })
                if (book.readingPercent > 0) append(" · 已读 ${book.readingPercent}%")
            }
            CoverLoader.load(book.coverPath, binding.cover, binding.coverInitial)
            binding.progress.progress = book.readingPercent.coerceIn(0, 100)
            binding.progress.visibility = if (book.readingPercent > 0) View.VISIBLE else View.GONE
            binding.selectionMark.visibility = if (selected) View.VISIBLE else View.GONE
            binding.coverCard.strokeWidth = if (selected) dp(2) else 0
            binding.coverCard.strokeColor = ContextCompat.getColor(binding.root.context, R.color.accent)
            binding.root.alpha = if (selectionMode && !selected) 0.7f else 1f
            binding.root.setOnClickListener { onBookClick(book, binding.root) }
            binding.root.setOnLongClickListener {
                onBookLongClick(book, binding.root)
                true
            }
            binding.cover.setOnClickListener { onBookClick(book, binding.cover) }
            binding.cover.setOnLongClickListener {
                onBookLongClick(book, binding.cover)
                true
            }
        }
    }

    inner class BookListHolder(val binding: ItemBookListBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(book: Book) {
            val selected = selectionMode && selectedIds.contains(book.id)
            binding.title.text = book.title
            binding.coverInitial.text = book.title.take(1)
            binding.coverInitial.setBackgroundColor(CoverUtil.placeholderColor(book.id))
            binding.formatBadge.text = book.format.label
            binding.author.text = buildString {
                append(book.author.ifBlank { "未知作者" })
                if (book.readingPercent > 0) append(" · 已读 ${book.readingPercent}%")
                if (book.pageCount > 0) append(" · ${book.pageCount} 页")
            }
            CoverLoader.load(book.coverPath, binding.cover, binding.coverInitial)
            binding.progress.progress = book.readingPercent.coerceIn(0, 100)
            binding.progress.visibility = if (book.readingPercent > 0) View.VISIBLE else View.GONE
            binding.selectionMark.visibility = if (selected) View.VISIBLE else View.GONE
            binding.coverCard.strokeWidth = if (selected) dp(2) else 0
            binding.coverCard.strokeColor = ContextCompat.getColor(binding.root.context, R.color.accent)
            binding.root.alpha = if (selectionMode && !selected) 0.7f else 1f
            binding.root.setOnClickListener { onBookClick(book, binding.root) }
            binding.root.setOnLongClickListener {
                onBookLongClick(book, binding.root)
                true
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        when (holder) {
            is BookHolder -> {
                holder.binding.cover.tag = null
                holder.binding.cover.setImageDrawable(null)
            }
            is BookListHolder -> {
                holder.binding.cover.tag = null
                holder.binding.cover.setImageDrawable(null)
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

    companion object {
        private const val TYPE_FOLDER = 0
        private const val TYPE_BOOK = 1
        private const val TYPE_BOOK_LIST = 2
        private const val TYPE_FOLDER_LIST = 3
    }
}
