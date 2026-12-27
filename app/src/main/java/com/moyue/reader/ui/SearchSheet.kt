package com.moyue.reader.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.moyue.reader.R
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.SearchHit
import com.moyue.reader.databinding.ItemSearchBinding
import com.moyue.reader.databinding.SheetSearchBinding
import com.moyue.reader.reader.PdfTextRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SearchSheet(
    private val activity: AppCompatActivity,
    private val book: Book,
    private val parsed: ParsedBook?,
    private val onJump: (SearchHit) -> Unit
) {
    private val binding = SheetSearchBinding.inflate(LayoutInflater.from(activity))
    private val dialog = BottomSheetDialog(activity)
    private val adapter = ResultAdapter()
    private var searchJob: Job? = null
    private var pendingInitial: String = ""

    init {
        dialog.setContentView(binding.root)
        runCatching {
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        binding.searchResults.layoutManager = LinearLayoutManager(activity)
        binding.searchResults.adapter = adapter
        binding.searchClose.setOnClickListener { dialog.dismiss() }
        binding.searchGo.setOnClickListener { performSearch() }
        binding.searchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else false
        }
        binding.searchWeb.setOnClickListener { openWeb() }
        dialog.setOnDismissListener {
            searchJob?.cancel()
            searchJob = null
        }
        dialog.setOnShowListener {
            if (pendingInitial.isNotBlank()) {
                binding.searchQuery.setText(pendingInitial)
                binding.searchQuery.setSelection(pendingInitial.length)
                performSearch()
            }
            binding.searchQuery.requestFocus()
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(binding.searchQuery, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun show(initialQuery: String = "") {
        pendingInitial = initialQuery
        if (dialog.isShowing) {
            if (initialQuery.isNotBlank()) {
                binding.searchQuery.setText(initialQuery)
                performSearch()
            }
            return
        }
        dialog.show()
        runCatching {
            dialog.behavior.isDraggable = false
            dialog.behavior.skipCollapsed = true
        }
    }

    fun dismiss() {
        searchJob?.cancel()
        searchJob = null
        dialog.dismiss()
    }

    private fun performSearch() {
        val query = binding.searchQuery.text.toString().trim()
        if (query.isBlank()) return
        searchJob?.cancel()
        binding.searchProgress.visibility = View.VISIBLE
        binding.searchEmpty.visibility = View.GONE
        binding.searchCount.visibility = View.GONE
        binding.searchResults.visibility = View.GONE
        adapter.submit(emptyList())
        searchJob = activity.lifecycleScope.launch {
            try {
                val hits = withContext(Dispatchers.Default) {
                    searchBlocking(query) { isActive }
                }
                if (!isActive || activity.isFinishing || activity.isDestroyed) return@launch
                binding.searchProgress.visibility = View.GONE
                adapter.submit(hits)
                binding.searchResults.visibility = if (hits.isEmpty()) View.GONE else View.VISIBLE
                binding.searchEmpty.visibility = if (hits.isEmpty()) View.VISIBLE else View.GONE
                binding.searchCount.visibility = View.VISIBLE
                binding.searchCount.text = activity.getString(R.string.search_results, hits.size)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                binding.searchProgress.visibility = View.GONE
                binding.searchEmpty.visibility = View.VISIBLE
                binding.searchCount.visibility = View.VISIBLE
                binding.searchCount.text = e.message ?: "搜索失败"
            }
        }
    }

    private fun searchBlocking(query: String, stillActive: () -> Boolean): List<SearchHit> {
        val needle = query.lowercase()
        val hits = mutableListOf<SearchHit>()
        if (book.format == BookFormat.PDF) {
            val repo = PdfTextRepository(File(book.filePath))
            try {
                val pages = repo.allPages()
                for ((index, text) in pages.withIndex()) {
                    if (!stillActive()) break
                    var from = 0
                    var count = 0
                    while (count < 3) {
                        val found = text.lowercase().indexOf(needle, from)
                        if (found < 0) break
                        hits.add(
                            SearchHit(
                                chapterIndex = index,
                                charOffset = 0,
                                title = "第 ${index + 1} 页",
                                snippet = snippet(text, found, query.length),
                                page = index + 1
                            )
                        )
                        from = found + needle.length
                        count++
                    }
                    if (hits.size >= 120) break
                }
            } catch (e: Exception) {
                throw IllegalStateException("该 PDF 暂不支持全文搜索（可能已加密或文件损坏）", e)
            } finally {
                repo.close()
            }
            return hits
        }
        val chapters = parsed?.chapters.orEmpty()
        val hasInlineText = chapters.any { it.text.isNotEmpty() }
        if (hasInlineText) {
            for ((index, chapter) in chapters.withIndex()) {
                if (!stillActive()) break
                var from = 0
                var count = 0
                val lower = chapter.text.lowercase()
                while (count < 3) {
                    val found = lower.indexOf(needle, from)
                    if (found < 0) break
                    hits.add(
                        SearchHit(
                            chapterIndex = index,
                            charOffset = found,
                            title = chapter.title.ifBlank { "第 ${index + 1} 章" },
                            snippet = snippet(chapter.text, found, query.length)
                        )
                    )
                    from = found + needle.length
                    count++
                    if (hits.size >= 120) return hits
                }
            }
            return hits
        }
        com.moyue.reader.data.BookCache.forEachChapterText(book.id) { index, title, text ->
            if (!stillActive()) return@forEachChapterText false
            var from = 0
            var count = 0
            val lower = text.lowercase()
            while (count < 3) {
                val found = lower.indexOf(needle, from)
                if (found < 0) break
                hits.add(
                    SearchHit(
                        chapterIndex = index,
                        charOffset = found,
                        title = title.ifBlank { "第 ${index + 1} 章" },
                        snippet = snippet(text, found, query.length)
                    )
                )
                from = found + needle.length
                count++
                if (hits.size >= 120) return@forEachChapterText false
            }
            true
        }
        return hits
    }

    private fun snippet(text: String, index: Int, length: Int): String {
        val start = (index - 34).coerceAtLeast(0)
        val end = (index + length + 60).coerceAtMost(text.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        return prefix + text.substring(start, end).replace(Regex("\\s+"), " ") + suffix
    }

    private fun openWeb() {
        val query = binding.searchQuery.text.toString().trim()
        if (query.isBlank()) return
        val intent = Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", query)
        runCatching { activity.startActivity(intent) }.onFailure {
            runCatching {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.baidu.com/s?wd=" + Uri.encode(query)))
                )
            }
        }
    }

    private inner class ResultAdapter : RecyclerView.Adapter<ResultAdapter.Holder>() {
        private val items = mutableListOf<SearchHit>()

        fun submit(list: List<SearchHit>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            return Holder(ItemSearchBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        inner class Holder(val binding: ItemSearchBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(hit: SearchHit) {
                binding.hitTitle.text = hit.title
                binding.hitSnippet.text = hit.snippet
                binding.root.setOnClickListener {
                    dialog.dismiss()
                    onJump(hit)
                }
            }
        }
    }
}
