package com.moyue.reader

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookCache
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.Folder
import com.moyue.reader.data.Store
import com.moyue.reader.databinding.ActivityMainBinding
import com.moyue.reader.databinding.DialogBookInfoBinding
import com.moyue.reader.databinding.DialogProgressBinding
import com.moyue.reader.format.BookImporter
import com.moyue.reader.format.DuplicateBookException
import com.moyue.reader.format.FolderImporter
import com.moyue.reader.ui.LibraryAdapter
import com.moyue.reader.util.CoverUtil
import com.moyue.reader.util.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: LibraryAdapter
    private val shelfViewModel: com.moyue.reader.ui.MainShelfViewModel by viewModels()
    private var selectedFolder: String = ALL
    private var query: String = ""
    private var lastChipsSignature: String = ""
    private var importDialog: androidx.appcompat.app.AlertDialog? = null
    private var selectionMode = false
    private val selectedIds = linkedSetOf<String>()
    private var visibleBooks: List<Book> = emptyList()

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) startImport(uris)
    }

    private val folderImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            startFolderImport(uri)
        }
    }

    private val backupExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportBackup(uri)
    }

    private val backupImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBackup(uri)
    }

    private var coverEditBook: Book? = null
    private val coverPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val book = coverEditBook
        coverEditBook = null
        if (uri != null && book != null) replaceBookCover(book, uri)
    }

    private val allNotesExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) exportAllNotesToUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.statusBarColor = ContextCompat.getColor(this, R.color.paper)
        window.navigationBarColor = ContextCompat.getColor(this, R.color.paper)
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, binding.root).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }

        adapter = LibraryAdapter(
            onBookClick = { book, _ ->
                if (selectionMode) toggleSelection(book.id) else openBook(book)
            },
            onBookLongClick = { book, _ ->
                // Once in selection mode, long-press is used to start a
                // press-and-drag selection. A plain tap still toggles.
                if (!selectionMode) enterSelection(book.id)
            },
            onFolderClick = { item ->
                exitSelection()
                selectedFolder = if (item.isBack) parentOf(selectedFolder) else
                    (item.folder?.id ?: ALL)
                reload()
                binding.bookGrid.scrollToPosition(0)
            },
            onFolderLongClick = { folder, view -> showFolderMenu(folder, view) }
        )
        applyShelfLayoutMode()
        binding.bookGrid.adapter = adapter
        binding.bookGrid.setHasFixedSize(true)
        setupDragSelection()

        binding.selectionClose.setOnClickListener { exitSelection() }
        binding.selectionAll.setOnClickListener { toggleSelectAll() }
        binding.selectionMove.setOnClickListener { showBatchMoveDialog() }
        binding.selectionDelete.setOnClickListener { confirmBatchDelete() }
        binding.selectionMore.setOnClickListener {
            val book = visibleBooks.firstOrNull { selectedIds.contains(it.id) }
            if (selectedIds.size == 1 && book != null) showBookMenu(book, binding.selectionMore)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectionMode) exitSelection() else finish()
            }
        })

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim().orEmpty()
                binding.clearSearch.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                if (selectionMode) exitSelection()
                reload()
            }
        })
        binding.clearSearch.setOnClickListener {
            binding.searchInput.setText("")
            binding.searchInput.clearFocus()
        }
        binding.importFab.setOnClickListener { pickBooks() }
        binding.emptyImport.setOnClickListener { pickBooks() }
        binding.moreButton.setOnClickListener { showMainMenu() }

        reload()
        warmLastBook()
        // 主线程首帧绘制空闲后预热 WebView 池，消除首次打开书籍的 Chromium 冷启动延迟。
        android.os.Looper.myQueue().addIdleHandler {
            if (!isFinishing && !isDestroyed) {
                com.moyue.reader.reader.ReaderWebViewPool.warmup(this@MainActivity)
            }
            false
        }
        handleIncomingViewIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingViewIntent(intent)
    }

    private fun handleIncomingViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        // 清空 action 防止旋转或恢复时重复导入
        intent.action = Intent.ACTION_MAIN
        val progress = DialogProgressBinding.inflate(layoutInflater)
        progress.progressText.text = "正在打开外部书籍…"
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(progress.root)
            .setCancelable(false)
            .create()
        importDialog = dialog
        dialog.show()
        lifecycleScope.launch {
            val result = runCatching {
                val displayName = withContext(Dispatchers.IO) { Fmt.displayName(this@MainActivity, uri) }
                val size = withContext(Dispatchers.IO) { Fmt.sizeOf(this@MainActivity, uri) }
                val existing = Store.allBooks().firstOrNull {
                    it.importedFileName == displayName && (size <= 0 || it.sizeBytes == size)
                }
                existing ?: try {
                    BookImporter.import(this@MainActivity, uri, null) { step ->
                        runOnUiThread { if (!isFinishing) progress.progressText.text = step }
                    }
                } catch (dup: DuplicateBookException) {
                    Store.allBooks().firstOrNull { it.importedFileName == dup.name }
                        ?: throw dup
                }
            }
            importDialog?.dismiss()
            importDialog = null
            reload()
            result.onSuccess { book ->
                openBook(book)
            }.onFailure { e ->
                toast(e.message ?: "无法导入此文件")
            }
        }
    }

    private fun applyShelfLayoutMode() {
        val isList = Store.settings().shelfViewMode == "list"
        val span = if (isList) 1 else if (resources.configuration.screenWidthDp >= 600) 3 else 2
        binding.bookGrid.layoutManager = GridLayoutManager(this, span)
        adapter.setListMode(isList)
    }

    /**
     * 预热最近打开的书籍状态、元数据与当前章到内存缓存，点开书架即可秒开。
     */
    private fun warmLastBook() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val book = Store.allBooks().maxByOrNull { it.lastOpenedAt } ?: return@launch
                val st = Store.state(book.id)
                if (book.format == BookFormat.PDF || book.format == BookFormat.COMIC) return@launch
                if (!File(book.filePath).isFile) return@launch
                val meta = BookCache.loadMeta(this@MainActivity, book) ?: return@launch
                val ch = st.progress.chapterIndex
                    .coerceIn(0, (meta.chapters.size - 1).coerceAtLeast(0))
                BookCache.loadChapter(book.id, ch, meta)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) {
            reload()
            warmLastBook()
        }
    }

    override fun onDestroy() {
        importDialog?.dismiss()
        importDialog = null
        super.onDestroy()
    }

    private fun pickBooks() {
        importLauncher.launch(arrayOf("*/*"))
    }

    private fun reload() {
        val snap = shelfViewModel.refresh(selectedFolder, query, ALL, NONE)
        val books = snap.allBooks
        selectedIds.retainAll(books.map { it.id }.toSet())
        if (selectionMode && selectedIds.isEmpty()) selectionMode = false
        buildFolderChips(books)

        // Show Continue Reading card when viewing All Books without search or multi-select
        val cb = snap.continueBook
        if (cb != null && selectedFolder == ALL && query.isBlank() && !selectionMode) {
            binding.continueCard.visibility = View.VISIBLE
            binding.continueTitle.text = cb.title
            binding.continueInitial.text = cb.title.take(1)
            binding.continueInitial.setBackgroundColor(CoverUtil.placeholderColor(cb.id))
            com.moyue.reader.ui.CoverLoader.load(cb.coverPath, binding.continueCover, binding.continueInitial)
            binding.continueProgress.progress = cb.readingPercent.coerceIn(0, 100)
            val todayText = if (snap.todayMinutes > 0) " · 今日已读 ${snap.todayMinutes} 分钟" else ""
            binding.continueLabel.text = "继续阅读$todayText"
            binding.continueMeta.text = "已读 ${cb.readingPercent}% · 第 ${cb.lastPage} 页"
            binding.continueCard.setOnClickListener { openBook(cb) }
        } else {
            binding.continueCard.visibility = View.GONE
        }

        val filtered = snap.visibleBooks
        visibleBooks = filtered
        val folders = buildFolderItems(books)
        adapter.submit(folders, filtered, selectionMode, selectedIds)
        updateSelectionUi()

        val empty = filtered.isEmpty() && folders.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.bookGrid.visibility = if (empty) View.GONE else View.VISIBLE
        if (empty) {
            when {
                query.isNotBlank() -> {
                    binding.emptyTitle.text = "没有找到这本书"
                    binding.emptySub.text = "换个书名或作者试试"
                    binding.emptyImport.visibility = View.GONE
                }
                selectedFolder != ALL && selectedFolder != NONE -> {
                    binding.emptyTitle.text = getString(R.string.empty_folder)
                    binding.emptySub.text = "这个文件夹里还没有书，可以导入或新建子文件夹"
                    binding.emptyImport.visibility = View.VISIBLE
                }
                books.isNotEmpty() -> {
                    binding.emptyTitle.text = getString(R.string.empty_folder)
                    binding.emptySub.text = "把书移动到「${folderName(selectedFolder)}」，或导入一本新书"
                    binding.emptyImport.visibility = View.VISIBLE
                }
                else -> {
                    binding.emptyTitle.text = getString(R.string.empty_title)
                    binding.emptySub.text = getString(R.string.empty_sub)
                    binding.emptyImport.visibility = View.VISIBLE
                }
            }
        }

        val customFolder = selectedFolder != ALL && selectedFolder != NONE
        binding.folderCrumb.visibility =
            if (customFolder && query.isBlank() && !selectionMode) View.VISIBLE else View.GONE
        binding.folderCrumb.text = if (customFolder) "当前位置：${Store.folderPath(selectedFolder)}" else ""
    }

    private fun buildFolderItems(books: List<Book>): List<LibraryAdapter.FolderItem> {
        if (query.isNotBlank() || selectionMode) return emptyList()
        if (selectedFolder == ALL || selectedFolder == NONE) return emptyList()
        val current = Store.library().folders.firstOrNull { it.id == selectedFolder } ?: return emptyList()
        val out = mutableListOf<LibraryAdapter.FolderItem>()
        val parentId = current.parentId
        out.add(
            LibraryAdapter.FolderItem(
                title = "返回上一级",
                subtitle = if (parentId == null) "回到全部书籍" else "回到「${folderName(parentId)}」",
                badge = "",
                folder = null,
                isBack = true
            )
        )
        for (child in Store.childFolders(current.id)) {
            val direct = books.count { it.folderId == child.id }
            val subCount = Store.childFolders(child.id).size
            out.add(
                LibraryAdapter.FolderItem(
                    title = child.name,
                    subtitle = if (subCount > 0) "$direct 本 · $subCount 个子文件夹" else "$direct 本书",
                    badge = if (direct > 0) "$direct 本" else "空",
                    folder = child
                )
            )
        }
        return out
    }

    private fun buildFolderChips(books: List<Book>) {
        val topFolders = Store.childFolders(null)
        val uncategorized = books.count { it.folderId == null }
        val signature = buildString {
            append(selectedFolder).append('|').append(books.size).append('|').append(uncategorized)
            for (f in topFolders) {
                append('|').append(f.id).append(':').append(f.name).append(':').append(books.count { it.folderId == f.id })
            }
        }
        if (signature == lastChipsSignature) return
        lastChipsSignature = signature

        binding.folderRow.removeAllViews()
        addChip(getString(R.string.all_books) + " " + books.size, ALL, null)
        addChip(getString(R.string.uncategorized) + " " + uncategorized, NONE, null)
        for (folder in topFolders) {
            val count = books.count { it.folderId == folder.id }
            addChip("${folder.name} $count", folder.id, folder)
        }
        val parentForNew = if (selectedFolder != ALL && selectedFolder != NONE) selectedFolder else null
        val add = TextView(this).apply {
            text = if (parentForNew != null) "+ 子文件夹" else "+ ${getString(R.string.new_folder)}"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_chip)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_soft))
            setOnClickListener { showCreateFolder(parentForNew) }
        }
        binding.folderRow.addView(add, chipParams())
    }

    private fun addChip(label: String, folderId: String, folder: Folder?) {
        val chip = TextView(this).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(7), dp(16), dp(7))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_chip)
            setTextColor(ContextCompat.getColorStateList(this@MainActivity, R.color.chip_text))
            isSelected = selectedFolder == folderId
            setOnClickListener {
                exitSelection()
                selectedFolder = folderId
                reload()
                binding.bookGrid.scrollToPosition(0)
            }
            if (folder != null) {
                setOnLongClickListener { view ->
                    showFolderMenu(folder, view)
                    true
                }
            }
        }
        binding.folderRow.addView(chip, chipParams())
    }

    private fun parentOf(folderId: String): String {
        val parent = Store.library().folders.firstOrNull { it.id == folderId }?.parentId
        return parent ?: ALL
    }

    private fun enterSelection(bookId: String) {
        selectionMode = true
        selectedIds.clear()
        selectedIds.add(bookId)
        reload()
    }

    private fun toggleSelection(bookId: String) {
        if (selectedIds.contains(bookId)) selectedIds.remove(bookId) else selectedIds.add(bookId)
        if (selectedIds.isEmpty()) {
            exitSelection()
        } else {
            reload()
        }
    }

    private fun exitSelection() {
        if (!selectionMode && selectedIds.isEmpty()) return
        selectionMode = false
        selectedIds.clear()
        updateSelectionUi()
        adapter.setSelection(false, emptySet())
        reload()
    }

    private fun updateSelectionUi() {
        val selecting = selectionMode && selectedIds.isNotEmpty()
        binding.selectionBar.visibility = if (selecting) View.VISIBLE else View.GONE
        binding.header.visibility = if (selecting) View.GONE else View.VISIBLE
        binding.searchBar.visibility = if (selecting) View.GONE else View.VISIBLE
        binding.folderScroll.visibility = if (selecting) View.GONE else View.VISIBLE
        binding.folderCrumb.visibility = if (selecting) View.GONE else binding.folderCrumb.visibility
        binding.importFab.visibility = if (selecting) View.GONE else View.VISIBLE
        if (!selecting) return
        binding.selectionCount.text = "已选 ${selectedIds.size} 本"
        val allVisible = visibleBooks.isNotEmpty() && selectedIds.containsAll(visibleBooks.map { it.id })
        binding.selectionAll.text = if (allVisible) "取消全选" else "全选"
        binding.selectionMore.visibility = if (selectedIds.size == 1) View.VISIBLE else View.GONE
    }

    private fun toggleSelectAll() {
        if (visibleBooks.isEmpty()) return
        if (selectedIds.containsAll(visibleBooks.map { it.id })) {
            selectedIds.removeAll(visibleBooks.map { it.id }.toSet())
        } else {
            selectedIds.addAll(visibleBooks.map { it.id })
        }
        if (selectedIds.isEmpty()) exitSelection() else reload()
    }

    private fun selectedBooks(): List<Book> {
        val ids = selectedIds.toSet()
        return Store.library().books.filter { ids.contains(it.id) }
    }

    private fun confirmBatchDelete() {
        val books = selectedBooks()
        if (books.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("删除 ${books.size} 本书")
            .setMessage("确定删除选中的 ${books.size} 本书？应用内的书籍文件和笔记会一并删除。")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                val removed = Store.removeBooks(books.map { it.id })
                for (book in removed) {
                    Store.deleteBookFiles(book)
                }
                exitSelection()
                toast("已删除 ${books.size} 本")
            }
            .show()
    }

    private fun showBatchMoveDialog() {
        val books = selectedBooks()
        if (books.isEmpty()) return
        chooseMoveTarget { target ->
            for (book in books) {
                book.folderId = target
            }
            Store.updateBooks(books)
            exitSelection()
            toast("已移动 ${books.size} 本")
        }
    }

    private fun setupDragSelection() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var startPosition = -1
        var pressing = false
        var dragSelecting = false
        var autoScroll: Runnable? = null
        val rv = binding.bookGrid

        fun stopAutoScroll() {
            autoScroll?.let { handler.removeCallbacks(it) }
        }

        fun selectAt(x: Float, y: Float) {
            if (startPosition < 0) return
            val child = rv.findChildViewUnder(x, y) ?: return
            val current = rv.getChildAdapterPosition(child)
            selectRange(startPosition, current)
        }

        val autoScrollRunnable = object : Runnable {
            override fun run() {
                if (!dragSelecting) return
                val edge = dp(72)
                when {
                    lastY > rv.height - edge -> rv.scrollBy(0, dp(14))
                    lastY < edge -> rv.scrollBy(0, -dp(14))
                }
                selectAt(lastX, lastY)
                handler.postDelayed(this, 16)
            }
        }
        autoScroll = autoScrollRunnable

        val longPress = Runnable {
            if (!pressing || !selectionMode || startPosition < 0) return@Runnable
            dragSelecting = true
            selectAt(lastX, lastY)
            rv.parent?.requestDisallowInterceptTouchEvent(true)
            handler.post(autoScrollRunnable)
        }

        rv.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(view: RecyclerView, e: MotionEvent): Boolean {
                if (!selectionMode) {
                    pressing = false
                    dragSelecting = false
                    stopAutoScroll()
                    return false
                }
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x
                        downY = e.y
                        lastX = e.x
                        lastY = e.y
                        pressing = true
                        dragSelecting = false
                        val child = view.findChildViewUnder(e.x, e.y)
                        startPosition = if (child != null) view.getChildAdapterPosition(child) else -1
                        if (adapter.bookAt(startPosition) == null) startPosition = -1
                        if (startPosition >= 0) {
                            handler.postDelayed(longPress, 420)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lastX = e.x
                        lastY = e.y
                        if (dragSelecting) {
                            selectAt(e.x, e.y)
                            return true
                        }
                        if (pressing && startPosition >= 0 &&
                            (kotlin.math.abs(e.x - downX) > slop ||
                                kotlin.math.abs(e.y - downY) > slop)
                        ) {
                            // Moved before the long-press timer: this is a
                            // normal scroll, not a drag selection.
                            pressing = false
                            handler.removeCallbacks(longPress)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pressing = false
                        handler.removeCallbacks(longPress)
                        if (dragSelecting) {
                            selectAt(e.x, e.y)
                            dragSelecting = false
                            stopAutoScroll()
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            return true
                        }
                    }
                }
                return dragSelecting
            }

            override fun onTouchEvent(view: RecyclerView, e: MotionEvent) {
                if (!dragSelecting) return
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        lastX = e.x
                        lastY = e.y
                        selectAt(e.x, e.y)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        selectAt(e.x, e.y)
                        dragSelecting = false
                        pressing = false
                        stopAutoScroll()
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }

            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
        })
    }

    private fun selectRange(from: Int, to: Int) {
        if (from < 0 || to < 0) return
        var changed = false
        for (position in minOf(from, to)..maxOf(from, to)) {
            val book = adapter.bookAt(position) ?: continue
            if (selectedIds.add(book.id)) changed = true
        }
        if (changed) {
            updateSelectionUi()
            adapter.setSelection(true, selectedIds)
        }
    }

    private fun chipParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(36)
        ).apply {
            marginEnd = dp(8)
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    private fun showMainMenu() {
        val popup = PopupMenu(this, binding.moreButton)
        val isList = Store.settings().shelfViewMode == "list"
        popup.menu.add(0, 1, 0, "新建文件夹")
        popup.menu.add(0, 4, 1, getString(R.string.from_folder))
        val lastUri = Store.prefs().getString("last_folder_uri", "")
        val lastName = Store.prefs().getString("last_folder_name", "")
        if (!lastUri.isNullOrBlank()) {
            val label = if (lastName.isNullOrBlank()) "上次文件夹" else lastName
            popup.menu.add(0, 5, 2, getString(R.string.rescan_folder, label))
        }
        popup.menu.add(0, 6, 3, if (isList) "切换为网格视图" else "切换为列表视图")
        popup.menu.add(0, 7, 4, "书架排序方式")
        popup.menu.add(0, 8, 5, "外观模式（深色/浅色）")
        popup.menu.add(0, 9, 6, "备份阅读记录与笔记")
        popup.menu.add(0, 10, 7, "恢复阅读记录与笔记")
        popup.menu.add(0, 11, 8, "阅读统计")
        popup.menu.add(0, 12, 9, "全部笔记汇总")
        popup.menu.add(0, 13, 10, "局域网 Wi-Fi 传书")
        popup.menu.add(0, 2, 11, "DeepSeek 设置")
        popup.menu.add(0, 3, 12, "关于墨阅")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showCreateFolder(null)
                4 -> folderImportLauncher.launch(null)
                5 -> if (!lastUri.isNullOrBlank()) {
                    runCatching { startFolderImport(Uri.parse(lastUri)) }
                        .onFailure { toast(getString(R.string.folder_permission_lost)) }
                }
                6 -> {
                    Store.settings().shelfViewMode = if (isList) "grid" else "list"
                    Store.saveSettings()
                    applyShelfLayoutMode()
                }
                7 -> showSortDialog()
                8 -> showAppThemeDialog()
                9 -> backupExportLauncher.launch("墨阅阅读备份.json")
                10 -> backupImportLauncher.launch(arrayOf("application/json", "*/*"))
                11 -> showReadingStats()
                12 -> showAllNotes()
                13 -> com.moyue.reader.ui.WifiTransferDialog.show(this) { reload() }
                2 -> startActivity(Intent(this, SettingsActivity::class.java))
                3 -> showAbout()
            }
            true
        }
        popup.show()
    }

    private fun showSortDialog() {
        val keys = arrayOf("recent", "title", "added", "progress")
        val labels = arrayOf("最近阅读", "按书名", "按导入时间", "按阅读进度")
        val current = keys.indexOf(Store.settings().shelfSort).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("书架排序方式")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                Store.settings().shelfSort = keys[which]
                Store.saveSettings()
                dialog.dismiss()
                reload()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAppThemeDialog() {
        val keys = arrayOf("system", "light", "dark")
        val labels = arrayOf("跟随系统", "始终浅色", "始终深色")
        val current = keys.indexOf(Store.settings().appThemeMode).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("书架与弹窗外观")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                Store.settings().appThemeMode = keys[which]
                Store.saveSettings()
                dialog.dismiss()
                App.applyAppTheme(keys[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun exportBackup(uri: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = Store.exportBackupJson()
                    contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            toast(if (ok) "阅读记录、设置与笔记已备份" else "备份失败")
        }
    }

    private fun importBackup(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val maxBytes = 16 * 1024 * 1024
                    val json = contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) throw IllegalArgumentException("备份文件过大（超过 16 MB）")
                            out.write(buf, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    } ?: throw IllegalArgumentException("无法读取备份文件")
                    Store.restoreBackupJson(json)
                }
            }
            result.onSuccess { (booksMatched, notesRestored) ->
                App.applyAppTheme(Store.settings().appThemeMode)
                applyShelfLayoutMode()
                reload()
                toast("已恢复 $booksMatched 本书的进度与 $notesRestored 条笔记")
            }.onFailure { e ->
                toast(e.message ?: "恢复备份失败")
            }
        }
    }

    private fun showCreateFolder(parentId: String?) {
        val title = if (parentId != null) "新建子文件夹" else getString(R.string.create_folder)
        showInputDialog(title, "", getString(R.string.folder_name)) { name ->
            val folder = Store.addFolder(name, parentId)
            if (folder == null) {
                toast(getString(R.string.folder_exists))
            } else {
                selectedFolder = folder.id
                reload()
            }
        }
    }

    private fun showFolderMenu(folder: Folder, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 4, 0, "新建子文件夹")
        popup.menu.add(0, 1, 1, getString(R.string.rename))
        popup.menu.add(0, 2, 2, getString(R.string.delete))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                4 -> showCreateFolder(folder.id)
                1 -> showInputDialog(getString(R.string.rename), folder.name, getString(R.string.folder_name)) { name ->
                    if (!Store.renameFolder(folder.id, name)) toast(getString(R.string.folder_exists))
                    reload()
                }
                2 -> {
                    MaterialAlertDialogBuilder(this)
                        .setMessage("删除文件夹“${folder.name}”及其所有子文件夹？里面的书会回到未分类。")
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.delete) { _, _ ->
                            Store.deleteFolder(folder.id)
                            if (selectedFolder != ALL && selectedFolder != NONE &&
                                Store.library().folders.none { it.id == selectedFolder }
                            ) selectedFolder = ALL
                            reload()
                        }
                        .show()
                }
            }
            true
        }
        popup.show()
    }

    private fun showBookMenu(book: Book, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, getString(R.string.move_to))
        popup.menu.add(0, 2, 1, "编辑书名与作者")
        popup.menu.add(0, 6, 2, "更换封面")
        popup.menu.add(0, 3, 3, getString(R.string.book_info))
        popup.menu.add(0, 5, 4, "重新解析本书缓存")
        popup.menu.add(0, 4, 5, getString(R.string.delete))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showMoveDialog(book)
                2 -> showEditBookMetaDialog(book)
                6 -> {
                    coverEditBook = book
                    coverPickerLauncher.launch("image/*")
                }
                3 -> showBookInfo(book)
                5 -> {
                    Store.clearBookCacheOnly(book.id)
                    toast("已清理《${book.title}》缓存，下次打开将重新解析")
                }
                4 -> confirmDelete(book)
            }
            true
        }
        popup.show()
    }

    private fun showEditBookMetaDialog(book: Book) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        val titleEdit = EditText(this).apply {
            hint = "书名"
            setText(book.title)
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
        }
        val authorEdit = EditText(this).apply {
            hint = "作者"
            setText(book.author)
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
        }
        container.addView(titleEdit)
        container.addView(authorEdit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        MaterialAlertDialogBuilder(this)
            .setTitle("编辑书名与作者")
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val newTitle = titleEdit.text.toString().trim()
                if (newTitle.isNotBlank()) book.title = newTitle
                book.author = authorEdit.text.toString().trim().ifBlank { "未知作者" }
                Store.updateBook(book)
                reload()
                toast("已更新书籍信息")
            }
            .show()
    }

    private fun replaceBookCover(book: Book, uri: Uri) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
                    CoverUtil.saveCover(this@MainActivity, bytes, book.id)
                }.getOrNull()
            }
            if (saved != null) {
                com.moyue.reader.ui.CoverLoader.invalidate(book.coverPath)
                com.moyue.reader.ui.CoverLoader.invalidate(saved.absolutePath)
                book.coverPath = saved.absolutePath
                Store.updateBook(book)
                reload()
                toast("封面已更换")
            } else {
                toast("无法读取所选图片")
            }
        }
    }

    private fun showAllNotes() {
        com.moyue.reader.ui.AllNotesDialog.show(
            activity = this,
            onOpenBook = { book, note ->
                if (!File(book.filePath).exists()) {
                    toast("书籍文件已丢失")
                    return@show
                }
                book.lastOpenedAt = System.currentTimeMillis()
                Store.updateBook(book)
                startActivity(
                    Intent(this, ReaderActivity::class.java)
                        .putExtra("bookId", book.id)
                        .putExtra("jumpChapter", note.chapterIndex)
                        .putExtra("jumpOffset", note.startOffset)
                )
            },
            onExportAll = {
                allNotesExportLauncher.launch("墨阅全部笔记.md")
            }
        )
    }

    private fun exportAllNotesToUri(uri: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val md = Store.exportAllNotesMarkdown()
                    contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(md.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            toast(if (ok) "全部笔记已导出" else "导出失败")
        }
    }

    private fun showReadingStats() {
        val s = Store.readingSummary()
        val todayMin = s.todaySeconds / 60L
        val totalHrs = s.totalSeconds / 3600.0
        val msg = buildString {
            appendLine("今日阅读：$todayMin 分钟")
            appendLine("累计阅读：${String.format(java.util.Locale.getDefault(), "%.1f", totalHrs)} 小时")
            appendLine("连续阅读：${s.streakDays} 天")
            appendLine("藏书数量：${s.totalBooks} 本")
            append("已读完：${s.finishedBooks} 本")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("阅读统计")
            .setMessage(msg)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun showMoveDialog(book: Book) {
        chooseMoveTarget { target ->
            book.folderId = target
            Store.updateBook(book)
            reload()
        }
    }

    private fun buildFolderRadioList(
        names: List<String>,
        checked: Int,
        hint: String,
        onSelected: (Int) -> Unit
    ): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(2), dp(20), 0)
        }
        container.addView(TextView(this).apply {
            text = hint
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
            setPadding(0, 0, 0, dp(6))
        })
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        names.forEachIndexed { index, name ->
            val button = RadioButton(this).apply {
                id = View.generateViewId()
                text = name
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                setPadding(0, dp(7), 0, dp(7))
                isChecked = index == checked
                setOnClickListener { onSelected(index) }
            }
            group.addView(
                button,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(
                group,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val height = (names.size * 48).coerceIn(96, 320)
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(height)
            )
        )
        return container
    }

    private fun chooseMoveTarget(onTarget: (String?) -> Unit) {
        // The first tab only shows top-level folders. Subfolders belong in the
        // second tab that opens after confirming a parent folder.
        val topLevel = Store.childFolders(null)
        val candidates = if (topLevel.isNotEmpty()) {
            topLevel.map { it to 0 }
        } else {
            // Orphaned/nested-only data: still give the user something usable.
            Store.orderedFolders()
        }
        val names = mutableListOf(getString(R.string.uncategorized))
        names.addAll(candidates.map { (folder, depth) ->
            "${"　".repeat(depth)}${folder.name}"
        })
        var selected = -1
        val first = MaterialAlertDialogBuilder(this)
            .setTitle("选择主文件夹")
            .setView(buildFolderRadioList(names, -1, "选择要移入的主文件夹，再点「确认」。") { which ->
                selected = which
            })
            .setNegativeButton("取消", null)
            .setPositiveButton("确认", null)
            .create()
        first.setOnShowListener {
            first.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (selected < 0) {
                    toast("请先选择一个主文件夹")
                    return@setOnClickListener
                }
                if (selected == 0) {
                    first.dismiss()
                    onTarget(null)
                } else {
                    val top = candidates[selected - 1].first
                    val descendants = descendantsOf(top.id)
                    if (descendants.isEmpty()) {
                        first.dismiss()
                        onTarget(top.id)
                    } else {
                        showSubfolderDialog(first, top, descendants, onTarget)
                    }
                }
            }
        }
        first.show()
    }

    private fun showSubfolderDialog(
        parent: androidx.appcompat.app.AlertDialog,
        top: Folder,
        descendants: List<Pair<Folder, Int>>,
        onTarget: (String?) -> Unit
    ) {
        val names = mutableListOf<String>()
        names.addAll(descendants.map { (folder, depth) ->
            "${"　".repeat(depth - 1)}${folder.name}"
        })
        names.add("不移入子文件夹")
        val noSubIndex = names.lastIndex
        var selected = noSubIndex
        val sub = MaterialAlertDialogBuilder(this)
            .setTitle("「${top.name}」的子文件夹")
            .setView(buildFolderRadioList(names, noSubIndex, "选择要移入的子文件夹；也可以选择不移入。") { which ->
                selected = which
            })
            .setNeutralButton("返回上一级", null)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认", null)
            .create()
        sub.setOnShowListener {
            sub.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                // 只关闭当前子文件夹页，主文件夹选择页仍然保留。
                sub.dismiss()
            }
            sub.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                sub.dismiss()
                parent.dismiss()
            }
            sub.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val target = if (selected == noSubIndex) top.id else descendants[selected].first.id
                sub.dismiss()
                parent.dismiss()
                onTarget(target)
            }
        }
        sub.show()
    }

    private fun descendantsOf(folderId: String): List<Pair<Folder, Int>> {
        val out = mutableListOf<Pair<Folder, Int>>()
        fun walk(id: String, depth: Int) {
            if (depth > 20) return
            for (child in Store.childFolders(id)) {
                out.add(child to depth)
                walk(child.id, depth + 1)
            }
        }
        walk(folderId, 1)
        return out
    }

    private fun confirmDelete(book: Book) {
        MaterialAlertDialogBuilder(this)
            .setTitle(book.title)
            .setMessage(getString(R.string.delete_book_confirm, book.title))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                Store.removeBook(book.id)
                Store.deleteBookFiles(book)
                reload()
            }
            .show()
    }

    private fun showBookInfo(book: Book) {
        com.moyue.reader.ui.BookInfoDialog.show(this, book)
    }

    private fun showAbout() {
        MaterialAlertDialogBuilder(this)
            .setTitle("${getString(R.string.about)}  v${BuildConfig.VERSION_NAME}")
            .setMessage(getString(R.string.about_text) + "\n\nMade by LinJC with deepseek HARNESS")
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun openBook(book: Book) {
        if (!File(book.filePath).exists()) {
            toast("书籍文件已丢失")
            return
        }
        book.lastOpenedAt = System.currentTimeMillis()
        Store.updateBook(book)
        // The native-only reader is still an experiment. Keep the full reader
        // as the default until its page restore and feature parity are proven.
        startActivity(Intent(this, ReaderActivity::class.java).putExtra("bookId", book.id))
    }

    private fun startFolderImport(treeUri: Uri) {
        val folderName = runCatching {
            DocumentFile.fromTreeUri(this, treeUri)?.name
        }.getOrNull() ?: "所选文件夹"
        Store.prefs().edit()
            .putString("last_folder_uri", treeUri.toString())
            .putString("last_folder_name", folderName)
            .apply()

        val progress = DialogProgressBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(progress.root)
            .setCancelable(false)
            .create()
        importDialog = dialog
        dialog.show()
        val targetFolderId = if (selectedFolder == ALL || selectedFolder == NONE) null else selectedFolder
        lifecycleScope.launch {
            val result = runCatching {
                FolderImporter.importFolder(this@MainActivity, treeUri, targetFolderId) { step ->
                    runOnUiThread {
                        if (!isFinishing) progress.progressText.text = step
                    }
                }
            }
            importDialog?.dismiss()
            importDialog = null
            if (isFinishing || isDestroyed) return@launch
            result.onSuccess { r ->
                Store.prefs().edit().putString("last_folder_name", r.folderName).apply()
                reload()
                if (r.found == 0) {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(r.folderName)
                        .setMessage(getString(R.string.folder_no_books))
                        .setPositiveButton(R.string.done, null)
                        .show()
                } else {
                    val message = buildString {
                        append(getString(R.string.folder_import_done, r.imported, r.skipped))
                        if (r.failures.isNotEmpty()) {
                            append("\n\n")
                            append(r.failures.take(12).joinToString("\n"))
                            if (r.failures.size > 12) append("\n…")
                        }
                    }
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(r.folderName)
                        .setMessage(message)
                        .setPositiveButton(R.string.done, null)
                        .show()
                }
            }.onFailure { e ->
                reload()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.import_failed)
                    .setMessage(e.message ?: getString(R.string.folder_permission_lost))
                    .setPositiveButton(R.string.done, null)
                    .show()
            }
        }
    }

    private fun startImport(uris: List<android.net.Uri>) {
        val progress = DialogProgressBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(progress.root)
            .setCancelable(false)
            .create()
        importDialog = dialog
        dialog.show()
        val folderId = if (selectedFolder == ALL || selectedFolder == NONE) null else selectedFolder
        lifecycleScope.launch {
            var success = 0
            val errors = mutableListOf<String>()
            for ((index, uri) in uris.withIndex()) {
                progress.progressText.text = "正在导入 ${index + 1}/${uris.size}…"
                try {
                    BookImporter.import(this@MainActivity, uri, folderId) { step ->
                        runOnUiThread {
                            if (!isFinishing) progress.progressText.text = step
                        }
                    }
                    success++
                } catch (e: DuplicateBookException) {
                    errors.add("《${e.name}》已在书架")
                } catch (e: Exception) {
                    errors.add(e.message ?: "导入失败")
                }
            }
            withContext(Dispatchers.Main) {
                importDialog?.dismiss()
                importDialog = null
                if (isFinishing || isDestroyed) return@withContext
                reload()
                if (success > 0) toast(getString(R.string.import_done, success))
                if (errors.isNotEmpty()) {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("导入结果")
                        .setMessage(errors.joinToString("\n\n"))
                        .setPositiveButton(R.string.done, null)
                        .show()
                }
            }
        }
    }

    private fun showInputDialog(title: String, initial: String, hint: String, onOk: (String) -> Unit) {
        val edit = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            this.hint = hint
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        val container = FrameLayout(this).apply {
            setPadding(dp(8), dp(4), dp(8), 0)
            addView(edit, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = edit.text.toString().trim()
                if (value.isEmpty()) {
                    edit.error = "请输入名称"
                } else {
                    dialog.dismiss()
                    onOk(value)
                }
            }
            edit.requestFocus()
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.show()
    }

    private fun folderName(id: String): String {
        val path = Store.folderPath(id)
        return path.ifBlank { getString(R.string.uncategorized) }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val ALL = "__all__"
        private const val NONE = "__none__"
    }
}
