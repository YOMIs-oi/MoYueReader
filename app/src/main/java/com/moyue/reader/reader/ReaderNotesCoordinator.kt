package com.moyue.reader.reader

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.moyue.reader.R
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookState
import com.moyue.reader.data.Note
import com.moyue.reader.data.Store
import java.util.UUID

/**
 * 独立的笔记编辑与多色高亮协调器（黄 / 绿 / 蓝 / 粉），
 * 从 ReaderActivity 抽离笔记弹窗、颜色选择与详情管理逻辑。
 */
internal class ReaderNotesCoordinator(
    private val activity: AppCompatActivity,
    private val book: Book,
    private val state: BookState,
    private val isPaged: Boolean,
    private val onNotesChanged: () -> Unit,
    private val onKeyboardToggle: (Boolean) -> Unit
) {
    private val density get() = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    fun showEditor(
        chapter: Int,
        start: Int,
        end: Int,
        selectedText: String,
        page: Int,
        title: String,
        existing: Note?
    ) {
        var selectedColor = existing?.color?.takeIf { it in COLORS.map { c -> c.first } } ?: "yellow"
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(6), dp(20), 0)
        }
        val quote = TextView(activity).apply {
            text = selectedText.take(260)
            textSize = 12f
            setTextColor(ContextCompat.getColor(activity, R.color.ink_soft))
            setBackgroundColor(ContextCompat.getColor(activity, R.color.paper_deep))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        container.addView(
            quote,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        if (!isPaged) {
            val colorRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(2))
            }
            val label = TextView(activity).apply {
                text = "高亮颜色"
                textSize = 12f
                setTextColor(ContextCompat.getColor(activity, R.color.muted))
                setPadding(0, 0, dp(10), 0)
            }
            colorRow.addView(label)
            val swatches = mutableListOf<Pair<String, View>>()
            fun refreshSwatches() {
                for ((key, view) in swatches) {
                    val hex = COLORS.first { it.first == key }.second
                    view.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(hex))
                        if (key == selectedColor) {
                            setStroke(dp(3), ContextCompat.getColor(activity, R.color.ink))
                        } else {
                            setStroke(dp(1), 0x44000000)
                        }
                    }
                }
            }
            for ((key, _) in COLORS) {
                val dot = View(activity).apply {
                    isClickable = true
                    setOnClickListener {
                        selectedColor = key
                        refreshSwatches()
                    }
                }
                swatches.add(key to dot)
                colorRow.addView(
                    dot,
                    LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) }
                )
            }
            refreshSwatches()
            container.addView(colorRow)
        }

        val edit = EditText(activity).apply {
            hint = activity.getString(R.string.note_hint)
            setText(existing?.content ?: "")
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP
            textSize = 13f
            setTextColor(ContextCompat.getColor(activity, R.color.ink))
            setHintTextColor(ContextCompat.getColor(activity, R.color.muted))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(Color.TRANSPARENT)
        }
        container.addView(
            edit,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(136)).apply {
                topMargin = dp(8)
            }
        )
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(if (existing == null) activity.getString(R.string.note_title) else "编辑笔记")
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val content = edit.text.toString().trim()
                if (content.isEmpty()) {
                    edit.error = "写点什么吧"
                } else {
                    if (existing != null) {
                        existing.content = content
                        existing.color = selectedColor
                    } else {
                        state.notes.add(
                            Note(
                                id = UUID.randomUUID().toString(),
                                chapterIndex = chapter,
                                startOffset = start,
                                endOffset = end,
                                selectedText = selectedText,
                                content = content,
                                page = page,
                                chapterTitle = title,
                                color = selectedColor
                            )
                        )
                    }
                    Store.saveState(book.id)
                    onNotesChanged()
                    Toast.makeText(activity, R.string.note_saved, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
        }
        if (!isPaged) onKeyboardToggle(true)
        dialog.setOnDismissListener {
            if (!isPaged) onKeyboardToggle(false)
        }
        dialog.show()
    }

    fun showDetail(note: Note) {
        val message = buildString {
            if (note.selectedText.isNotBlank()) {
                append("「").append(note.selectedText.take(160)).append("」\n\n")
            }
            append(note.content)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(
                activity.getString(
                    R.string.note_at,
                    note.chapterTitle.ifBlank { "第 ${note.chapterIndex + 1} 章" }
                )
            )
            .setMessage(message)
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.delete) { _, _ ->
                state.notes.removeAll { it.id == note.id }
                Store.saveState(book.id)
                onNotesChanged()
                Toast.makeText(activity, R.string.note_deleted, Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("编辑") { _, _ ->
                showEditor(
                    note.chapterIndex,
                    note.startOffset,
                    note.endOffset,
                    note.selectedText,
                    note.page,
                    note.chapterTitle,
                    note
                )
            }
            .show()
    }

    companion object {
        val COLORS = listOf(
            "yellow" to "#EBC248",
            "green" to "#5CB876",
            "blue" to "#5898E0",
            "pink" to "#E27280"
        )
    }
}
