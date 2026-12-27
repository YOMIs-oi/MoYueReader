package com.moyue.reader.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.moyue.reader.R
import com.moyue.reader.data.Book
import com.moyue.reader.data.Note
import com.moyue.reader.data.Store
import com.moyue.reader.reader.ReaderNotesCoordinator

/**
 * 全书架笔记汇总弹窗：跨书浏览所有摘录与想法，点击条目直达对应书籍，支持一键导出全部笔记。
 */
object AllNotesDialog {
    fun show(
        activity: AppCompatActivity,
        onOpenBook: (Book, Note) -> Unit,
        onExportAll: () -> Unit
    ) {
        val items = Store.allNotesGrouped()
        if (items.isEmpty()) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("全部笔记汇总")
                .setMessage("还没有任何笔记。在阅读界面长按选中文字即可添加笔记。")
                .setPositiveButton(R.string.close, null)
                .show()
            return
        }
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val colorMap = ReaderNotesCoordinator.COLORS.toMap()

        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        var dialogRef: androidx.appcompat.app.AlertDialog? = null
        for ((book, note) in items.take(200)) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_search)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                setOnClickListener {
                    dialogRef?.dismiss()
                    onOpenBook(book, note)
                }
            }
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val dot = View(activity).apply {
                val hex = colorMap[note.color] ?: "#EBC248"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(hex))
                }
            }
            header.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
            header.addView(TextView(activity).apply {
                text = "《${book.title}》 · ${note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" }}"
                textSize = 11f
                setTextColor(ContextCompat.getColor(activity, R.color.accent_dark))
                maxLines = 1
            })
            card.addView(header)
            if (note.selectedText.isNotBlank()) {
                card.addView(TextView(activity).apply {
                    text = "「${note.selectedText.take(100)}」"
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(activity, R.color.muted))
                    setPadding(0, dp(4), 0, 0)
                })
            }
            card.addView(TextView(activity).apply {
                text = note.content
                textSize = 13f
                setTextColor(ContextCompat.getColor(activity, R.color.ink))
                setPadding(0, dp(4), 0, 0)
            })
            list.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            )
        }
        val scroll = ScrollView(activity).apply { addView(list) }
        val d = MaterialAlertDialogBuilder(activity)
            .setTitle("全部笔记汇总（${items.size} 条）")
            .setView(scroll)
            .setNeutralButton("导出 Markdown") { _, _ -> onExportAll() }
            .setPositiveButton(R.string.close, null)
            .create()
        dialogRef = d
        d.show()
    }
}
