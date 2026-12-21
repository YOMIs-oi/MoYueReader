package com.moyue.reader.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import android.widget.Toast
import com.google.gson.Gson

class ReaderWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : WebView(context, attrs, defStyleAttr) {

    data class SelectionInfo(
        val chapterIndex: Int = 0,
        val start: Int = 0,
        val end: Int = 0,
        val text: String = "",
        val page: Int = 0,
        val chapterTitle: String = ""
    )

    var onSelectionAction: ((String, SelectionInfo) -> Unit)? = null

    private val gson = Gson()

    fun captureSelection(onResult: (SelectionInfo?) -> Unit) {
        evaluateJavascript("JSON.stringify(window.Reader ? Reader.selectionInfo() : null)") { raw ->
            val info = runCatching {
                val inner = gson.fromJson(raw, String::class.java)
                if (inner == null || inner == "null") null
                else gson.fromJson(inner, SelectionInfo::class.java)
            }.getOrNull()
            onResult(info)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        return super.startActionMode(ReaderActionMode(callback), type)
    }

    override fun startActionModeForChild(
        originalView: View?,
        callback: ActionMode.Callback?,
        type: Int
    ): ActionMode? {
        return super.startActionModeForChild(originalView, ReaderActionMode(callback), type)
    }

    private inner class ReaderActionMode(
        private val delegate: ActionMode.Callback?
    ) : ActionMode.Callback2() {
        private var mode: ActionMode? = null

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            this.mode = mode
            // Let WebView initialize its action mode first, then replace the
            // system entries with our reader-specific menu.
            runCatching { delegate?.onCreateActionMode(mode, menu) }
            menu.clear()
            menu.add(Menu.NONE, MENU_COPY, 0, "复制")
            menu.add(Menu.NONE, MENU_SELECT_ALL, 1, "全选")
            menu.add(Menu.NONE, MENU_NOTE, 2, "笔记")
            menu.add(Menu.NONE, MENU_EXPLAIN, 3, "问DeepSeek")
            menu.add(Menu.NONE, MENU_READ, 4, "朗读")
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (item.itemId) {
                MENU_SELECT_ALL -> {
                    evaluateJavascript("Reader.selectAll()", null)
                    return true
                }
                MENU_COPY, MENU_NOTE, MENU_EXPLAIN, MENU_READ -> {
                    val action = when (item.itemId) {
                        MENU_COPY -> "copy"
                        MENU_NOTE -> "note"
                        MENU_EXPLAIN -> "explain"
                        else -> "read"
                    }
                    captureSelection { info ->
                        mode.finish()
                        if (info == null || info.text.isBlank()) {
                            Toast.makeText(context, "请先选中一段文字", Toast.LENGTH_SHORT).show()
                        } else {
                            onSelectionAction?.invoke(action, info)
                        }
                    }
                    return true
                }
            }
            return false
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            runCatching { delegate?.onDestroyActionMode(mode) }
            this.mode = null
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            val cb = delegate
            if (cb is ActionMode.Callback2) cb.onGetContentRect(mode, view, outRect)
            else super.onGetContentRect(mode, view, outRect)
        }
    }

    companion object {
        private const val MENU_COPY = 0x4D01
        private const val MENU_SELECT_ALL = 0x4D02
        private const val MENU_NOTE = 0x4D03
        private const val MENU_EXPLAIN = 0x4D04
        private const val MENU_READ = 0x4D05
    }
}
