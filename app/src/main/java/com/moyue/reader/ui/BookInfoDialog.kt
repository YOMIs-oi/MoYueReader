package com.moyue.reader.ui

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.moyue.reader.R
import com.moyue.reader.data.Book
import com.moyue.reader.databinding.DialogBookInfoBinding
import com.moyue.reader.util.CoverUtil
import com.moyue.reader.util.Fmt

object BookInfoDialog {
    fun show(activity: AppCompatActivity, book: Book) {
        val info = DialogBookInfoBinding.inflate(activity.layoutInflater)
        info.infoTitle.text = book.title
        info.infoAuthor.text = book.author.ifBlank { "未知作者" }
        info.infoFormat.text = book.format.label
        info.infoInitial.text = book.title.take(1)
        info.infoInitial.setBackgroundColor(CoverUtil.placeholderColor(book.id))
        val cover = book.coverPath?.let { java.io.File(it) }?.takeIf { it.exists() }
        if (cover != null) {
            info.infoInitial.visibility = android.view.View.GONE
            CoverLoader.load(cover.absolutePath, info.infoCover)
        } else {
            info.infoInitial.visibility = android.view.View.VISIBLE
        }

        val rows = listOf(
            activity.getString(R.string.info_size) to Fmt.bytes(book.sizeBytes),
            activity.getString(R.string.info_words) to if (book.wordCount > 0) Fmt.number(book.wordCount) else "—",
            activity.getString(R.string.info_chars) to if (book.charCount > 0) Fmt.number(book.charCount) else "—",
            activity.getString(R.string.info_chapters) to if (book.chapterCount > 0) "${book.chapterCount}" else "—",
            activity.getString(R.string.info_pages) to if (book.pageCount > 0) "${book.pageCount}" else "—",
            activity.getString(R.string.info_added) to Fmt.date(book.addedAt),
            activity.getString(R.string.info_last_read) to Fmt.date(book.lastOpenedAt),
            activity.getString(R.string.info_progress) to "${book.readingPercent}% · 第 ${book.lastPage} 页"
        )
        val density = activity.resources.displayMetrics.density
        for ((label, value) in rows) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (9 * density).toInt(), 0, (9 * density).toInt())
            }
            val l = TextView(activity).apply {
                text = label
                textSize = 13f
                setTextColor(ContextCompat.getColor(activity, R.color.muted))
            }
            val v = TextView(activity).apply {
                text = value
                textSize = 13f
                gravity = Gravity.END
                setTextColor(ContextCompat.getColor(activity, R.color.ink))
            }
            row.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            info.infoRows.addView(row)
        }
        MaterialAlertDialogBuilder(activity)
            .setView(info.root)
            .setPositiveButton(R.string.close, null)
            .show()
    }
}
