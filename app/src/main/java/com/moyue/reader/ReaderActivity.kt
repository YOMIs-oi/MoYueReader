package com.moyue.reader

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.moyue.reader.ai.FloatingAssistantView
import com.moyue.reader.data.Book
import com.moyue.reader.data.BookCache
import com.moyue.reader.data.BookFormat
import com.moyue.reader.data.BookState
import com.moyue.reader.data.Bookmark
import com.moyue.reader.data.Chapter
import com.moyue.reader.data.Note
import com.moyue.reader.data.ParsedBook
import com.moyue.reader.data.Progress
import com.moyue.reader.data.ReaderSettings
import com.moyue.reader.data.Store
import com.moyue.reader.data.TapAction
import com.moyue.reader.data.TapActionIcons
import com.moyue.reader.data.TocItem
import com.moyue.reader.databinding.ActivityReaderBinding
import com.moyue.reader.format.BookLoader
import com.moyue.reader.reader.ChapterPageTracker
import com.moyue.reader.reader.ImageZoomDialog
import com.moyue.reader.reader.ImageZoomView
import com.moyue.reader.reader.ReaderAssets
import com.moyue.reader.reader.ReaderWebView
import com.moyue.reader.reader.ReaderWebViewPool
import com.moyue.reader.ui.AppearanceSheet
import com.moyue.reader.ui.BookInfoDialog
import com.moyue.reader.ui.SearchSheet
import com.moyue.reader.ui.SettingsSheet
import com.moyue.reader.ui.TocSheet
import com.moyue.reader.util.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

class ReaderActivity : AppCompatActivity() {
    private lateinit var binding: ActivityReaderBinding
    private lateinit var book: Book
    private lateinit var settings: ReaderSettings
    private lateinit var state: BookState
    private var webView: ReaderWebView? = null
    private var parsed: ParsedBook? = null
    private var bookMeta: BookCache.BookMeta? = null
    private var currentChapterData: Chapter? = null
    private var pageTracker: ChapterPageTracker? = null
    private val gson = Gson()

    private var isPdf = false
    private var isComic = false
    private var isPaged = false
    private var isNativeTxt = false
    private var ready = false
    private var shellReady = false
    private var pendingChapterRender: (() -> Unit)? = null
    private var chapterLoadJob: Job? = null
    private var prefetchJob: Job? = null

    private var totalPages = 0
    private var currentPage = 0
    private var chapterIndex = 0
    private var chapterPage = 1
    private var chapterPages = 1
    private var anchorOffset = 0
    private var percent = 0f
    private var chapterName = ""
    private val chapterLabelCache = mutableMapOf<Int, String>()
    private val recentChapterLinkKeys = mutableMapOf<String, Long>()
    private val recentChapterLinkChapters = mutableMapOf<Int, Long>()

    private var barsVisible = true
    private var seekDragging = false
    private var batteryLevel = -1
    private var footerReceiverRegistered = false
    private var lastSystemBarTop = 0
    private var lastSystemBarBottom = 0
    private var lastCutoutTop = 0
    private var lastCutoutBottom = 0
    private var lastCutoutLeft = 0
    private var lastCutoutRight = 0
    private var lastInteractiveTouchAt = 0L
    private var lastWebLayoutSignature = ""
    private var sessionStartedAtMs = 0L
    private var notesCoordinator: com.moyue.reader.reader.ReaderNotesCoordinator? = null
    private var gestureController: com.moyue.reader.reader.ReaderGestureController? = null
    private var hudHideRunnable: Runnable? = null

    private var assistant: FloatingAssistantView? = null
    private var tocSheet: TocSheet? = null
    private var appearanceSheet: AppearanceSheet? = null
    private var settingsSheet: SettingsSheet? = null
    private var searchSheet: SearchSheet? = null

    private var errorShown = false
    private var jumpOverlayTarget = -1
    private var pagePreviewBitmap: Bitmap? = null
    private var snapshotRunnable: Runnable? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val jumpStack = ArrayDeque<JumpPoint>()
    private var styleRunnable: Runnable? = null
    private var saveRunnable: Runnable? = null
    private var barsRunnable: Runnable? = null
    private var loadTimeoutRunnable: Runnable? = null
    private var zoneOverlay: View? = null

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val fontPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCustomFont(uri)
    }

    private val exportNotesLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) exportNotesToUri(uri)
    }

    private val footerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (level >= 0 && scale > 0) {
                    batteryLevel = (level * 100 / scale).coerceIn(0, 100)
                }
            }
            updateFooterTimeAndBattery()
        }
    }

    private data class JsChapterInfo(
        val chapterIndex: Int = 0,
        val chapterPage: Int = 1,
        val chapterPages: Int = 1,
        val chapterTitle: String = "",
        val offset: Int = 0
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("bookId")
        val found = id?.let { Store.findBook(it) }
        if (found == null) {
            Toast.makeText(this, "找不到这本书", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        book = found
        settings = Store.settings()
        state = Store.state(book.id)
        val initialBg = runCatching { Color.parseColor(settings.backgroundColor) }
            .getOrDefault(ContextCompat.getColor(this, R.color.paper))

        // 彻底根治隐藏状态栏/导航栏时刘海屏/挖孔屏顶部出现黑边：
        // 允许窗口延伸至刘海/挖孔短边区域，并采用 Edge-to-Edge 全屏绘制背景色。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        window.setBackgroundDrawable(ColorDrawable(initialBg))

        binding = ActivityReaderBinding.inflate(layoutInflater)
        binding.readerRoot.setBackgroundColor(initialBg)
        setContentView(binding.root)
        setupEdgeToEdgeInsets()

        isPdf = book.format == BookFormat.PDF
        isComic = book.format == BookFormat.COMIC
        isPaged = isPdf || isComic
        isNativeTxt = book.format == BookFormat.TXT && settings.nativeTxtEngine && settings.readingMode != "scroll"
        binding.pdfView.visibility = if (isPdf) View.VISIBLE else View.GONE
        binding.comicView.visibility = if (isComic) View.VISIBLE else View.GONE
        binding.nativeTxtView.visibility = if (isNativeTxt) View.VISIBLE else View.GONE
        binding.webContainer.visibility = if (isPaged || isNativeTxt) View.GONE else View.INVISIBLE
        binding.loading.visibility = View.GONE
        binding.pagePreview.setBackgroundColor(initialBg)
        setupLoadingPanel(initialBg)
        if (!isNativeTxt) loadCachedPagePreviewAsync()
        binding.errorBack.setOnClickListener { finish() }

        setupControls()
        setupNativeTxtCallbacks()
        setupTapZones(binding.pdfView)
        setupTapZones(binding.comicView)
        setupTapZones(binding.nativeTxtView)
        setupBack()

        if (isPaged) {
            val pagedView = if (isPdf) binding.pdfView else binding.comicView
            pagedView.isClickable = true
            pagedView.setOnLongClickListener {
                showNoteEditor(
                    currentPage, 0, 0,
                    "第 ${currentPage + 1} 页",
                    currentPage + 1,
                    "第 ${currentPage + 1} 页",
                    null
                )
                true
            }
            binding.prevChapterBtn.text = "上10页"
            binding.nextChapterBtn.text = "下10页"
        }

        registerFooterReceiver()
        applyWindowTheme()
        applyBrightness()
        applyKeepScreen()
        applySystemBars(relayout = false)

        // 复用预热好的 WebView 池，不再冷启动 Chromium；同时异步加载轻量元数据与当前章。
        binding.readerRoot.post {
            if (!isFinishing && !isDestroyed) {
                if (!isPaged && !isNativeTxt) attachPooledWebView()
                loadBook()
            }
        }
    }

    private fun setupNativeTxtCallbacks() {
        if (!isNativeTxt) return
        binding.nativeTxtView.onChapterReady = { chIdx, page1, pagesCnt, off ->
            applyJsChapterState(
                JsChapterInfo(
                    chapterIndex = chIdx,
                    chapterPage = page1,
                    chapterPages = pagesCnt,
                    chapterTitle = displayChapterName(chIdx, currentChapterData?.title.orEmpty()),
                    offset = off
                ),
                isChapterReady = true
            )
        }
        binding.nativeTxtView.onPageChanged = { chIdx, page1, pagesCnt, off ->
            applyJsChapterState(
                JsChapterInfo(
                    chapterIndex = chIdx,
                    chapterPage = page1,
                    chapterPages = pagesCnt,
                    chapterTitle = displayChapterName(chIdx, currentChapterData?.title.orEmpty()),
                    offset = off
                ),
                isChapterReady = false
            )
        }
        binding.nativeTxtView.onChapterBoundary = { delta ->
            val count = bookMeta?.chapters?.size ?: 0
            val next = chapterIndex + delta
            if (next in 0 until count) {
                openChapter(next, targetPage = if (delta > 0) 0 else -1)
            }
        }
        binding.nativeTxtView.onNoteTap = { id ->
            state.notes.firstOrNull { it.id == id }?.let { showNoteDetail(it) }
        }
        binding.nativeTxtView.onTextLongPress = { info ->
            lastInteractiveTouchAt = SystemClock.uptimeMillis()
            showNativeSelectionDialog(info)
        }
    }

    private fun showNativeSelectionDialog(info: ReaderWebView.SelectionInfo) {
        val actions = arrayOf("复制选中文字", "记笔记（多色高亮）", "问 DeepSeek", "全选本页")
        val d = MaterialAlertDialogBuilder(this)
            .setTitle(info.text.take(28) + if (info.text.length > 28) "…" else "")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> onSelectionAction("copy", info)
                    1 -> onSelectionAction("note", info)
                    2 -> onSelectionAction("explain", info)
                    3 -> binding.nativeTxtView.currentPageSelectionInfo()?.let { pageInfo ->
                        showNativeSelectionDialog(pageInfo)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        d.setOnDismissListener {
            binding.nativeTxtView.clearSelection()
        }
        d.show()
    }

    private fun setupEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.readerRoot) { _, windowInsets ->
            val sysBars = windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
            val cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            lastSystemBarTop = sysBars.top
            lastSystemBarBottom = sysBars.bottom
            lastCutoutTop = cutout.top
            lastCutoutBottom = cutout.bottom
            lastCutoutLeft = cutout.left
            lastCutoutRight = cutout.right
            applyEdgeInsets()
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.readerRoot)
    }

    private fun applyEdgeInsets() {
        if (!::binding.isInitialized) return
        val topSafe = if (settings.hideSystemBars) lastCutoutTop else maxOf(lastSystemBarTop, lastCutoutTop)
        val bottomSafe = if (settings.hideSystemBars) lastCutoutBottom else maxOf(lastSystemBarBottom, lastCutoutBottom)
        val leftSafe = lastCutoutLeft
        val rightSafe = lastCutoutRight

        val contentBottom = bottomSafe + dp(24)
        if (binding.contentContainer.paddingLeft != leftSafe ||
            binding.contentContainer.paddingTop != topSafe ||
            binding.contentContainer.paddingRight != rightSafe ||
            binding.contentContainer.paddingBottom != contentBottom
        ) {
            binding.contentContainer.setPadding(leftSafe, topSafe, rightSafe, contentBottom)
        }

        (binding.topBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != topSafe) {
                lp.topMargin = topSafe
                binding.topBar.layoutParams = lp
            }
        }
        val topBarStart = dp(6) + leftSafe
        val topBarEnd = dp(6) + rightSafe
        if (binding.topBar.paddingLeft != topBarStart || binding.topBar.paddingRight != topBarEnd) {
            binding.topBar.setPadding(topBarStart, 0, topBarEnd, 0)
        }

        val topScrimH = dp(116) + topSafe
        if (binding.topScrim.layoutParams.height != topScrimH) {
            binding.topScrim.layoutParams = binding.topScrim.layoutParams.apply { height = topScrimH }
        }

        val bottomBarStart = dp(10) + leftSafe
        val bottomBarEnd = dp(10) + rightSafe
        val bottomBarBottom = bottomSafe + dp(4)
        if (binding.bottomBar.paddingLeft != bottomBarStart ||
            binding.bottomBar.paddingRight != bottomBarEnd ||
            binding.bottomBar.paddingBottom != bottomBarBottom
        ) {
            binding.bottomBar.setPadding(bottomBarStart, dp(4), bottomBarEnd, bottomBarBottom)
        }

        val bottomScrimH = dp(196) + bottomSafe
        if (binding.bottomScrim.layoutParams.height != bottomScrimH) {
            binding.bottomScrim.layoutParams = binding.bottomScrim.layoutParams.apply { height = bottomScrimH }
        }

        (binding.footerBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.bottomMargin != bottomSafe) {
                lp.bottomMargin = bottomSafe
                binding.footerBar.layoutParams = lp
            }
        }
        val footerStart = dp(16) + leftSafe
        val footerEnd = dp(16) + rightSafe
        if (binding.footerBar.paddingLeft != footerStart || binding.footerBar.paddingRight != footerEnd) {
            binding.footerBar.setPadding(footerStart, 0, footerEnd, 0)
        }

        (binding.seekPreviewChip.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val chipBottom = dp(132) + bottomSafe
            if (lp.bottomMargin != chipBottom) {
                lp.bottomMargin = chipBottom
                binding.seekPreviewChip.layoutParams = lp
            }
        }
    }

    private fun attachPooledWebView() {
        if (webView != null) return
        val epubFile = if (book.format == BookFormat.EPUB) File(book.filePath) else null
        val wv = ReaderWebViewPool.acquire(
            activity = this,
            bookId = book.id,
            epubFile = epubFile,
            bridge = webBridgeListener,
            urlHandler = { uri -> handleUrl(uri) }
        )
        wv.onSelectionAction = { action, info -> onSelectionAction(action, info) }
        setupTapZones(wv)
        binding.webContainer.removeAllViews()
        binding.webContainer.addView(
            wv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        webView = wv
        shellReady = ReaderWebViewPool.shellReady
        if (shellReady) {
            val pending = pendingChapterRender
            pendingChapterRender = null
            pending?.invoke()
        }
    }

    private val webBridgeListener = object : ReaderWebViewPool.BridgeListener {
        override fun onShellReady() {
            runOnUiThread {
                shellReady = true
                val pending = pendingChapterRender
                pendingChapterRender = null
                pending?.invoke()
            }
        }

        override fun onChapterReady(json: String) {
            runOnUiThread {
                if (isPaged || isFinishing) return@runOnUiThread
                val info = runCatching { gson.fromJson(json, JsChapterInfo::class.java) }.getOrNull()
                    ?: return@runOnUiThread
                applyJsChapterState(info, isChapterReady = true)
            }
        }

        override fun onPageChanged(json: String) {
            runOnUiThread {
                if (isPaged || isFinishing) return@runOnUiThread
                val info = runCatching { gson.fromJson(json, JsChapterInfo::class.java) }.getOrNull()
                    ?: return@runOnUiThread
                applyJsChapterState(info, isChapterReady = false)
            }
        }

        override fun onChapterBoundary(delta: Int) {
            runOnUiThread {
                if (isPaged || isFinishing) return@runOnUiThread
                val count = bookMeta?.chapters?.size ?: 0
                val next = chapterIndex + delta
                if (next in 0 until count) {
                    openChapter(next, targetPage = if (delta > 0) 0 else -1)
                }
            }
        }

        override fun onNoteTap(id: String) {
            runOnUiThread {
                val note = state.notes.firstOrNull { it.id == id } ?: return@runOnUiThread
                showNoteDetail(note)
            }
        }

        override fun onImageTap(url: String) {
            runOnUiThread { openIllustration(url) }
        }

        override fun onChapterLink(url: String) {
            runOnUiThread { handleChapterLinkUrl(url) }
        }

        override fun onError(message: String) {
            runOnUiThread {
                if (!ready) showError(message) else toast(message)
            }
        }

        override fun onInteractiveTouch() {
            lastInteractiveTouchAt = android.os.SystemClock.uptimeMillis()
        }
    }

    private data class LoadedBookBundle(
        val meta: BookCache.BookMeta,
        val lightParsed: ParsedBook,
        val initialChapterIndex: Int,
        val initialChapter: Chapter?,
        val savedLayout: BookCache.ChapterLayout?
    )

    private fun loadBook() {
        startLoadTimeout()
        val key = readerLayoutKey()
        val savedChapterIdx = state.progress.chapterIndex
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val meta = BookCache.loadMeta(this@ReaderActivity, book)
                        ?: BookLoader.parse(this@ReaderActivity, book).let { full ->
                            BookCache.saveAndReturnMeta(book, full)
                        }
                    val light = meta.toLightParsedBook(book)
                    if (isPaged) {
                        LoadedBookBundle(meta, light, 0, null, null)
                    } else {
                        val idx = savedChapterIdx.coerceIn(0, (meta.chapters.size - 1).coerceAtLeast(0))
                        val ch = BookCache.loadChapter(book.id, idx, meta)
                        val layout = BookCache.loadLayout(book.id, key)
                        LoadedBookBundle(meta, light, idx, ch, layout)
                    }
                }
            }
            if (errorShown || isFinishing || isDestroyed) return@launch
            result.onSuccess { bundle ->
                bookMeta = bundle.meta
                parsed = bundle.lightParsed
                chapterLabelCache.clear()
                applyParsedMetadata(bundle.lightParsed)
                if (isPdf) {
                    showPdf(bundle.lightParsed)
                } else if (isComic) {
                    showComic(bundle.lightParsed)
                } else {
                    if (bundle.meta.chapters.isEmpty() || bundle.initialChapter == null) {
                        showError("这本书没有可显示的正文。")
                        return@launch
                    }
                    val tracker = ChapterPageTracker(
                        IntArray(bundle.meta.chapters.size) { i -> bundle.meta.chapters[i].textLength }
                    )
                    tracker.restore(bundle.savedLayout)
                    pageTracker = tracker
                    totalPages = tracker.totalPages

                    val jumpCh = intent.getIntExtra("jumpChapter", -1)
                    val jumpOff = intent.getIntExtra("jumpOffset", 0)
                    if (jumpCh >= 0 && jumpCh in bundle.meta.chapters.indices) {
                        intent.removeExtra("jumpChapter")
                        intent.removeExtra("jumpOffset")
                        openChapter(jumpCh, targetOffset = jumpOff)
                    } else {
                        val sameLayout = state.progress.layoutKey == key && state.progress.chapterPage > 0
                        val targetPage = if (sameLayout) (state.progress.chapterPage - 1).coerceAtLeast(0) else null
                        val targetOffset = if (!sameLayout && state.progress.charOffset > 0) state.progress.charOffset else null
                        dispatchChapterToWebView(
                            index = bundle.initialChapterIndex,
                            chapter = bundle.initialChapter,
                            targetPage = targetPage,
                            targetOffset = targetOffset,
                            targetAnchor = null
                        )
                    }
                }
            }.onFailure { e ->
                showError(e.message ?: getString(R.string.parse_failed))
            }
        }
    }

    private fun dispatchChapterToWebView(
        index: Int,
        chapter: Chapter,
        targetPage: Int? = null,
        targetOffset: Int? = null,
        targetAnchor: String? = null
    ) {
        if (isNativeTxt) {
            currentChapterData = chapter
            chapterIndex = index
            val title = displayChapterName(index, chapter.title)
            binding.nativeTxtView.loadChapter(
                index = index,
                title = title,
                text = chapter.text,
                readerSettings = settings,
                notes = state.notes,
                targetPage = targetPage,
                targetOffset = targetOffset
            )
            return
        }
        val action = {
            val wv = webView
            if (!isFinishing && !isDestroyed && wv != null) {
                val runRender = {
                    if (!isFinishing && !isDestroyed && webView === wv) {
                        currentChapterData = chapter
                        chapterIndex = index
                        val title = displayChapterName(index, chapter.title)
                        val payload = ReaderAssets.chapterPayloadJson(
                            bookId = book.id,
                            chapterIndex = index,
                            title = title,
                            html = chapter.html,
                            settings = settings,
                            notes = state.notes,
                            targetPage = targetPage,
                            targetOffset = targetOffset,
                            targetAnchor = targetAnchor
                        )
                        wv.evaluateJavascript("Reader.loadChapter($payload)", null)
                        prefetchAdjacentChapters(index)
                    }
                }
                // 确保复用池刚挂载的 WebView 已完成首次布局（width/height > 0）再测量分页
                if (wv.width > 0 && wv.height > 0) {
                    runRender()
                } else {
                    wv.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View, l: Int, t: Int, r: Int, b: Int,
                            ol: Int, ot: Int, or: Int, ob: Int
                        ) {
                            if (v.width > 0 && v.height > 0) {
                                v.removeOnLayoutChangeListener(this)
                                v.post { runRender() }
                            }
                        }
                    })
                }
            }
        }
        if (shellReady && webView != null) {
            action()
        } else {
            pendingChapterRender = action
        }
    }

    private fun openChapter(
        index: Int,
        targetPage: Int? = null,
        targetOffset: Int? = null,
        targetAnchor: String? = null
    ) {
        val meta = bookMeta ?: return
        if (index !in meta.chapters.indices) return
        chapterLoadJob?.cancel()

        // 纯内存查询（零主线程磁盘 I/O）
        val memHit = BookCache.peekChapter(book.id, index)
        if (memHit != null) {
            dispatchChapterToWebView(index, memHit, targetPage, targetOffset, targetAnchor)
            return
        }
        chapterLoadJob = lifecycleScope.launch {
            val ch = withContext(Dispatchers.IO) { BookCache.loadChapter(book.id, index, meta) }
            if (ch != null && !isFinishing && !isDestroyed) {
                dispatchChapterToWebView(index, ch, targetPage, targetOffset, targetAnchor)
            }
        }
    }

    /**
     * 后台预取前后两章到内存，并提前推送至 JS 内存缓冲区，实现跨章 ~10ms 瞬切。
     */
    private fun prefetchAdjacentChapters(center: Int) {
        val meta = bookMeta ?: return
        prefetchJob?.cancel()
        prefetchJob = lifecycleScope.launch {
            val neighbors = withContext(Dispatchers.IO) {
                val list = mutableListOf<Pair<Int, Chapter>>()
                if (center + 1 < meta.chapters.size) {
                    BookCache.loadChapter(book.id, center + 1, meta)?.let { list.add(center + 1 to it) }
                }
                if (center - 1 >= 0) {
                    BookCache.loadChapter(book.id, center - 1, meta)?.let { list.add(center - 1 to it) }
                }
                list
            }
            if (isFinishing || isDestroyed || !shellReady || chapterIndex != center) return@launch
            for ((idx, ch) in neighbors) {
                val payload = ReaderAssets.chapterPayloadJson(
                    bookId = book.id,
                    chapterIndex = idx,
                    title = displayChapterName(idx, ch.title),
                    html = ch.html,
                    settings = settings,
                    notes = state.notes
                )
                webView?.evaluateJavascript("Reader.prefetchChapter($payload)", null)
            }
        }
    }

    private fun startLoadTimeout() {
        cancelLoadTimeout()
        val timeout = Runnable {
            if (!ready && !errorShown && !isFinishing) {
                showError("加载超时。请返回书架后重新打开；如果仍然很慢，可能是书籍文件过大。")
            }
        }
        loadTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, 30_000)
    }

    private fun cancelLoadTimeout() {
        loadTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        loadTimeoutRunnable = null
    }

    private fun applyParsedMetadata(p: ParsedBook) {
        var changed = false
        if (book.title.isBlank() && p.title.isNotBlank()) { book.title = p.title; changed = true }
        if ((book.author.isBlank() || book.author == "未知作者") &&
            p.author.isNotBlank() && p.author != "未知作者"
        ) {
            book.author = p.author; changed = true
        }
        if (book.coverPath.isNullOrBlank() && p.coverFile != null) {
            book.coverPath = p.coverFile.absolutePath; changed = true
        }
        if (book.charCount != p.charCount) { book.charCount = p.charCount; changed = true }
        if (book.wordCount != p.wordCount) { book.wordCount = p.wordCount; changed = true }
        val chCount = if (isPaged) p.toc.size else p.chapters.size
        if (book.chapterCount != chCount) { book.chapterCount = chCount; changed = true }
        if (p.pageCount > 0 && book.pageCount != p.pageCount) { book.pageCount = p.pageCount; changed = true }
        if (changed) Store.updateBook(book)
    }

    private fun showPdf(p: ParsedBook) {
        totalPages = p.pageCount.coerceAtLeast(1)
        val jumpPage = intent.getIntExtra("jumpChapter", -1)
        currentPage = if (jumpPage in 0 until totalPages) {
            intent.removeExtra("jumpChapter")
            intent.removeExtra("jumpOffset")
            jumpPage
        } else {
            (state.progress.page - 1).coerceIn(0, totalPages - 1)
        }
        binding.pdfView.nightInvert = settings.pdfNightInvert
        binding.pdfView.autoCrop = settings.pdfAutoCrop
        binding.pdfView.onPageChanged = { page ->
            currentPage = page
            percent = if (totalPages > 0) (page + 1f) / totalPages else 0f
            chapterIndex = page
            chapterPage = 1
            chapterPages = 1
            chapterName = pdfChapterName(page)
            anchorOffset = 0
            updatePageUi()
            updateBookmarkState()
            updatePdfNoteBadge()
            scheduleSave()
        }
        val opened = binding.pdfView.open(File(book.filePath), currentPage)
        if (!opened) {
            showError(getString(R.string.pdf_broken))
            return
        }
        preparedPaged()
    }

    private fun showComic(p: ParsedBook) {
        totalPages = p.pageCount.coerceAtLeast(1)
        val jumpPage = intent.getIntExtra("jumpChapter", -1)
        currentPage = if (jumpPage in 0 until totalPages) {
            intent.removeExtra("jumpChapter")
            intent.removeExtra("jumpOffset")
            jumpPage
        } else {
            (state.progress.page - 1).coerceIn(0, totalPages - 1)
        }
        binding.comicView.onPageError = { message ->
            runOnUiThread {
                if (!isFinishing) toast(message)
            }
        }
        binding.comicView.onPageChanged = { page ->
            currentPage = page
            percent = if (totalPages > 0) (page + 1f) / totalPages else 0f
            chapterIndex = page
            chapterPage = 1
            chapterPages = 1
            chapterName = "第 ${page + 1} 页"
            anchorOffset = 0
            updatePageUi()
            updateBookmarkState()
            updatePdfNoteBadge()
            scheduleSave()
        }
        binding.comicView.openAsync(
            file = File(book.filePath),
            initialPage = currentPage,
            onOpened = { count ->
                if (isFinishing || isDestroyed) return@openAsync
                totalPages = count.coerceAtLeast(1)
                currentPage = currentPage.coerceIn(0, totalPages - 1)
                preparedPaged()
            },
            onError = { message ->
                if (!isFinishing && !isDestroyed) {
                    showError(message.ifBlank { getString(R.string.comic_open_failed) })
                }
            }
        )
    }

    private fun preparedPaged() {
        ready = true
        cancelLoadTimeout()
        binding.loading.visibility = View.GONE
        binding.loadingPanel.visibility = View.GONE
        chapterIndex = currentPage
        chapterPage = 1
        chapterPages = 1
        chapterName = if (isPdf) pdfChapterName(currentPage) else "第 ${currentPage + 1} 页"
        anchorOffset = 0
        percent = if (totalPages > 0) (currentPage + 1f) / totalPages else 0f
        updatePageUi()
        updateBookmarkState()
        updatePdfNoteBadge()
        applyReaderSettings(applyWebStyle = false)
        showBars(true)
        scheduleSave()
    }

    private fun showError(message: String) {
        if (errorShown) return
        errorShown = true
        cancelLoadTimeout()
        binding.loading.visibility = View.GONE
        binding.loadingPanel.visibility = View.GONE
        binding.jumpOverlay.visibility = View.GONE
        hidePagePreview()
        binding.errorPanel.visibility = View.VISIBLE
        binding.errorTitle.text = getString(R.string.parse_failed)
        binding.errorMessage.text = message
        binding.topBar.visibility = View.GONE
        binding.bottomBar.visibility = View.GONE
        binding.topScrim.visibility = View.GONE
        binding.bottomScrim.visibility = View.GONE
        binding.footerBar.visibility = View.GONE
    }

    private fun handleUrl(uri: Uri): Boolean {
        val scheme = uri.scheme.orEmpty()
        if (scheme == "chapter") {
            val target = uri.host?.toIntOrNull() ?: uri.pathSegments.firstOrNull()?.toIntOrNull()
            if (target != null) {
                handleChapterLinkTarget(target, uri.fragment.orEmpty())
            }
            return true
        }
        if (scheme == "http" || scheme == "https" || scheme == "mailto" || scheme == "tel") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            return true
        }
        return false
    }

    private fun applyJsChapterState(info: JsChapterInfo, isChapterReady: Boolean) {
        val prevCh = chapterIndex
        val tracker = pageTracker
        chapterIndex = info.chapterIndex
        chapterPage = info.chapterPage.coerceAtLeast(1)
        chapterPages = info.chapterPages.coerceAtLeast(1)
        anchorOffset = info.offset.coerceAtLeast(0)
        chapterName = displayChapterName(chapterIndex, info.chapterTitle)

        // 若 JS 本地通过预取缓冲区直接切换了章节，同步刷新当前章数据并继续预取新的相邻章
        if (isChapterReady && (currentChapterData == null || prevCh != chapterIndex)) {
            BookCache.peekChapter(book.id, chapterIndex)?.let { currentChapterData = it }
            prefetchAdjacentChapters(chapterIndex)
        }

        if (tracker != null) {
            val changed = tracker.updateChapter(chapterIndex, chapterPages)
            totalPages = tracker.totalPages
            currentPage = tracker.globalPage0(chapterIndex, chapterPage)
            if (changed) {
                BookCache.saveLayoutAsync(
                    book.id,
                    readerLayoutKey(),
                    tracker.totalPages,
                    tracker.snapshotStarts(),
                    tracker.snapshotCounts(),
                    tracker.snapshotExact()
                )
            }
        } else {
            totalPages = chapterPages
            currentPage = (chapterPage - 1).coerceAtLeast(0)
        }
        percent = if (totalPages > 0) (currentPage + 1f) / totalPages else 0f

        if (isChapterReady && !ready) {
            ready = true
            cancelLoadTimeout()
            binding.loading.visibility = View.GONE
            binding.loadingPanel.visibility = View.GONE
            hidePagePreview()
            binding.webContainer.visibility = View.VISIBLE
            applyReaderSettings(applyWebStyle = false)
            showBars(true)
        }
        hideJumpOverlayIfReached()
        updatePageUi()
        updateBookmarkState()
        scheduleSave()
        if (isChapterReady) scheduleSnapshotCapture()
    }

    private fun setupControls() {
        binding.backButton.setOnClickListener { finish() }
        binding.bookmarkButton.setOnClickListener { toggleBookmark() }
        binding.readerMoreButton.setOnClickListener { showReaderMenu() }
        binding.menuToc.setOnClickListener { showToc() }
        binding.menuAppearance.setOnClickListener { showAppearance() }
        binding.menuSettings.setOnClickListener { showSettings() }
        binding.pageIndicator.setOnClickListener { showJumpDialog() }
        binding.pdfNoteBadge.setOnClickListener {
            val notes = state.notes.filter { it.chapterIndex == currentPage }
            if (notes.isNotEmpty()) showNoteDetail(notes.first())
        }
        binding.chapterTitle.text = book.title
        binding.bookTitle.text = book.author.ifBlank { "未知作者" }

        binding.prevChapterBtn.setOnClickListener {
            if (!ready) return@setOnClickListener
            if (isPaged) {
                showPagedPage((currentPage - 10).coerceAtLeast(0))
            } else {
                val target = chapterIndex - 1
                if (target >= 0) openChapter(target, targetPage = 0)
                else toast("已经是第一章")
            }
            showBars(true)
        }
        binding.nextChapterBtn.setOnClickListener {
            if (!ready) return@setOnClickListener
            if (isPaged) {
                showPagedPage((currentPage + 10).coerceAtMost((totalPages - 1).coerceAtLeast(0)))
            } else {
                val count = bookMeta?.chapters?.size ?: 0
                val target = chapterIndex + 1
                if (target < count) openChapter(target, targetPage = 0)
                else toast("已经是最后一章")
            }
            showBars(true)
        }
        binding.pageSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || totalPages <= 0) return
                val targetPage = progress.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                val pct = ((targetPage + 1) * 100f / totalPages).roundToInt().coerceIn(0, 100)
                val label = if (isPaged) {
                    "第 ${targetPage + 1} / $totalPages 页 · $pct%"
                } else {
                    val ch = pageTracker?.locateGlobalPage(targetPage)?.first ?: chapterIndex
                    val chName = displayChapterName(ch, "")
                    "第 ${targetPage + 1}/$totalPages 页 ($pct%) · $chName"
                }
                binding.seekPreviewChip.text = label
                binding.seekPreviewChip.visibility = View.VISIBLE
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                seekDragging = true
                barsRunnable?.let { mainHandler.removeCallbacks(it) }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekDragging = false
                binding.seekPreviewChip.visibility = View.GONE
                val target = (seekBar?.progress ?: currentPage).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                if (target != currentPage) jumpToPage(target)
                else showBars(true)
            }
        })
    }

    private fun registerFooterReceiver() {
        if (footerReceiverRegistered) return
        footerReceiverRegistered = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val sticky = runCatching { registerReceiver(footerReceiver, filter) }.getOrNull()
        if (sticky != null) {
            val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) batteryLevel = (level * 100 / scale).coerceIn(0, 100)
        }
        updateFooterTimeAndBattery()
    }

    private fun updateFooterTimeAndBattery() {
        if (!::binding.isInitialized) return
        binding.footerTime.text = timeFormat.format(Date())
        binding.footerBattery.text = if (batteryLevel >= 0) "${batteryLevel}%" else ""
        val showExtra = settings.showFooterInfo
        binding.footerTime.visibility = if (showExtra) View.VISIBLE else View.INVISIBLE
        binding.footerBattery.visibility = if (showExtra) View.VISIBLE else View.INVISIBLE
    }

    private fun loadCachedPagePreviewAsync() {
        if (isPaged || state.progress.page <= 0) return
        val expectedPage = state.progress.page
        val expectedSig = "${settings.themeId}|${readerLayoutKey()}"
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                com.moyue.reader.reader.ReaderSnapshotHelper.loadMatching(
                    book.id, expectedPage, expectedSig
                )
            }
            if (bmp == null) return@launch
            if (ready || errorShown || isFinishing || isDestroyed) {
                bmp.recycle()
                return@launch
            }
            pagePreviewBitmap?.let { if (!it.isRecycled) it.recycle() }
            pagePreviewBitmap = bmp
            binding.pagePreview.setImageBitmap(bmp)
            binding.pagePreview.visibility = View.VISIBLE
            binding.loadingPanel.visibility = View.GONE
        }
    }

    private fun hidePagePreview() {
        binding.pagePreview.visibility = View.GONE
        pagePreviewBitmap?.let { if (!it.isRecycled) it.recycle() }
        pagePreviewBitmap = null
        binding.pagePreview.setImageDrawable(null)
    }

    private fun scheduleSnapshotCapture() {
        snapshotRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (ready && !isFinishing && !isDestroyed) capturePagePreview()
        }
        snapshotRunnable = runnable
        mainHandler.postDelayed(runnable, 1500)
    }

    private fun capturePagePreview() {
        if (isPaged || !ready || errorShown) return
        val source = webView ?: return
        val page = currentPage + 1
        val signature = "${settings.themeId}|${readerLayoutKey()}"
        com.moyue.reader.reader.ReaderSnapshotHelper.captureAndSaveAsync(
            book.id, source, page, signature
        )
    }

    private fun setupLoadingPanel(background: Int) {
        binding.loadingPanel.setBackgroundColor(background)
        val fg = runCatching { Color.parseColor(settings.textColor) }.getOrDefault(Color.DKGRAY)
        val muted = Color.argb(170, Color.red(fg), Color.green(fg), Color.blue(fg))
        binding.loadingTitle.setTextColor(fg)
        binding.loadingPage.setTextColor(muted)
        binding.loadingTitle.text = book.title
        val page = state.progress.page
        val total = book.pageCount
        binding.loadingPage.text = if (page > 0) {
            if (total > 0) "上次读到第 $page 页 · 共 $total 页" else "上次读到第 $page 页"
        } else {
            "正在打开书籍…"
        }
    }

    private fun showJumpOverlay(page: Int) {
        jumpOverlayTarget = page
        val background = runCatching { Color.parseColor(settings.backgroundColor) }
            .getOrDefault(Color.WHITE)
        val fg = runCatching { Color.parseColor(settings.textColor) }.getOrDefault(Color.DKGRAY)
        binding.jumpOverlay.setBackgroundColor(background)
        binding.jumpOverlayText.setTextColor(fg)
        binding.jumpOverlayText.text = "第 ${page + 1} 页"
        binding.jumpOverlay.visibility = View.VISIBLE
        mainHandler.postDelayed({
            if (jumpOverlayTarget == page) {
                jumpOverlayTarget = -1
                binding.jumpOverlay.visibility = View.GONE
            }
        }, 1200)
    }

    private fun hideJumpOverlayIfReached() {
        if (jumpOverlayTarget >= 0) {
            jumpOverlayTarget = -1
            mainHandler.postDelayed({
                if (jumpOverlayTarget == -1) binding.jumpOverlay.visibility = View.GONE
            }, 120)
        }
    }

    private fun setupBack() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    assistant?.isShowing == true -> assistant?.dismiss()
                    else -> finish()
                }
            }
        })
    }

    private fun showGestureHud(text: String) {
        if (!::binding.isInitialized) return
        binding.gestureHud.text = text
        binding.gestureHud.visibility = View.VISIBLE
        hudHideRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (::binding.isInitialized) binding.gestureHud.visibility = View.GONE
        }
        hudHideRunnable = r
        mainHandler.postDelayed(r, 900L)
    }

    private fun ensureGestureController(): com.moyue.reader.reader.ReaderGestureController {
        return gestureController ?: com.moyue.reader.reader.ReaderGestureController(
            context = this,
            settings = settings,
            isReady = { ready },
            isInteractiveTouchRecent = {
                (android.os.SystemClock.uptimeMillis() - lastInteractiveTouchAt) < 600L
            },
            onZoneTap = { w, h, x, y -> handleZoneTap(w, h, x, y) },
            onSwipeTurn = { delta -> turnPage(delta) },
            onBrightnessPreview = { b ->
                applyBrightness()
                showGestureHud("亮度 ${(b * 100).roundToInt()}%")
            },
            onBrightnessCommit = { Store.saveSettings() },
            onFontSizePreview = { size ->
                showGestureHud("字号 ${String.format(Locale.US, "%.1f", size)}")
                scheduleApplyStyle()
            },
            onFontSizeCommit = {
                Store.saveSettings()
                applyReaderSettings()
            },
            onChapterLinkLongPress = { url -> handleChapterLinkUrl(url) }
        ).also { gestureController = it }
    }

    private fun setupTapZones(view: View) {
        val allowPinchFont = !isPaged && (view is WebView || view is com.moyue.reader.reader.NativeTxtPageView)
        val allowNativeSwipe = isPaged
        ensureGestureController().attach(view, allowPinchFontSize = allowPinchFont, allowNativeSwipe = allowNativeSwipe)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (ready && settings.volumeKeyPageTurn) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    turnPage(-1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    turnPage(1)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (ready && settings.volumeKeyPageTurn &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun handleZoneTap(width: Int, height: Int, x: Float, y: Float) {
        if (width <= 0 || height <= 0) return
        if (isNativeTxt) {
            val hitNoteId = binding.nativeTxtView.hitTestNoteAt(x, y)
            if (hitNoteId != null) {
                state.notes.firstOrNull { it.id == hitNoteId }?.let { showNoteDetail(it) }
                return
            }
        }
        val col = (x / width * 3).toInt().coerceIn(0, 2)
        val row = (y / height * 3).toInt().coerceIn(0, 2)
        val action = TapAction.from(settings.tapActions.getOrNull(row * 3 + col))
        when (action) {
            TapAction.NONE -> Unit
            TapAction.PREV_PAGE -> turnPage(-1)
            TapAction.NEXT_PAGE -> turnPage(1)
            TapAction.MENU, TapAction.TOGGLE_BARS -> {
                if (barsVisible) hideBars() else showBars(true)
            }
            TapAction.TOC -> showToc()
            TapAction.APPEARANCE -> showAppearance()
            TapAction.SETTINGS -> showSettings()
        }
    }

    private fun turnPage(delta: Int) {
        if (!ready) return
        if (isPaged) {
            val next = (currentPage + delta).coerceIn(0, totalPages - 1)
            if (next != currentPage) showPagedPage(next)
        } else if (isNativeTxt) {
            if (delta > 0) binding.nativeTxtView.nextPage() else binding.nativeTxtView.prevPage()
        } else {
            webView?.evaluateJavascript(
                if (delta > 0) "Reader.nextPage()" else "Reader.prevPage()",
                null
            )
        }
    }

    private fun showBars(autoHide: Boolean = true) {
        if (errorShown) return
        barsVisible = true
        binding.footerBar.visibility = View.GONE
        barsRunnable?.let { mainHandler.removeCallbacks(it) }
        binding.topBar.visibility = View.VISIBLE
        binding.bottomBar.visibility = View.VISIBLE
        binding.topScrim.visibility = View.VISIBLE
        binding.bottomScrim.visibility = View.VISIBLE
        binding.topBar.animate().alpha(1f).setDuration(150).start()
        binding.bottomBar.animate().alpha(1f).setDuration(150).start()
        binding.topScrim.animate().alpha(1f).setDuration(150).start()
        binding.bottomScrim.animate().alpha(1f).setDuration(150).start()
        syncProgressSeekBar()
        if (autoHide) {
            val runnable = Runnable {
                if (barsVisible && !seekDragging && assistant?.isShowing != true) hideBars()
            }
            barsRunnable = runnable
            mainHandler.postDelayed(runnable, 4500)
        }
    }

    private fun hideBars() {
        if (!barsVisible || errorShown) return
        barsVisible = false
        barsRunnable?.let { mainHandler.removeCallbacks(it) }
        barsRunnable = null
        binding.seekPreviewChip.visibility = View.GONE
        binding.topBar.animate().alpha(0f).setDuration(150).start()
        binding.bottomBar.animate().alpha(0f).setDuration(150).start()
        binding.topScrim.animate().alpha(0f).setDuration(150).start()
        binding.bottomScrim.animate().alpha(0f).setDuration(150).start()
        mainHandler.postDelayed({
            if (!barsVisible) {
                binding.topBar.visibility = View.GONE
                binding.bottomBar.visibility = View.GONE
                binding.topScrim.visibility = View.GONE
                binding.bottomScrim.visibility = View.GONE
            }
        }, 180)
        updatePageUi()
    }

    private fun syncProgressSeekBar() {
        if (seekDragging || totalPages <= 0) return
        binding.pageSeekBar.max = (totalPages - 1).coerceAtLeast(1)
        binding.pageSeekBar.progress = currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    }

    private fun handleChapterLinkUrl(url: String) {
        runCatching {
            webView?.evaluateJavascript("try{window.getSelection().removeAllRanges()}catch(e){}", null)
        }
        runCatching { Uri.parse(url) }.getOrNull()?.let { uri ->
            if (uri.scheme != "chapter") return
            val target = uri.host?.toIntOrNull() ?: return
            handleChapterLinkTarget(target, uri.fragment.orEmpty())
        }
    }

    private fun isVolumeTitle(title: String): Boolean = VOLUME_REGEX.matches(title.trim())

    private fun displayChapterName(index: Int, fallback: String): String {
        if (index < 0) return fallback
        chapterLabelCache[index]?.let { return it }
        val toc = parsed?.toc.orEmpty()
        val entries = toc.withIndex().filter { it.value.chapterIndex == index }
        val entry = entries.maxByOrNull { it.value.level }
        var own = entry?.value?.title?.trim().orEmpty()
        if (own.isBlank()) own = parsed?.chapters?.getOrNull(index)?.title?.trim().orEmpty()
        if (own.isBlank()) own = fallback.trim()
        if (own.isBlank()) own = "第 ${index + 1} 章"
        val volume = entry?.let { volumeTitleFor(toc, it.index, it.value) }
        val label = if (volume != null && !own.contains(volume)) "$volume · $own" else own
        chapterLabelCache[index] = label
        return label
    }

    private fun pdfChapterName(page: Int): String {
        val toc = parsed?.toc.orEmpty()
        val entry = toc.withIndex()
            .filter { it.value.page in 0..page }
            .maxWithOrNull(compareBy({ it.value.page }, { it.value.level }))
            ?: return "第 ${page + 1} 页"
        val own = entry.value.title.trim().ifBlank { "第 ${page + 1} 页" }
        val volume = volumeTitleFor(toc, entry.index, entry.value)
        return if (volume != null && !own.contains(volume)) "$volume · $own" else own
    }

    private fun volumeTitleFor(toc: List<TocItem>, position: Int, entry: TocItem): String? {
        toc.subList(0, (position + 1).coerceAtMost(toc.size)).lastOrNull {
            it.chapterIndex == entry.chapterIndex &&
                it.level < entry.level &&
                isVolumeTitle(it.title)
        }?.let { return it.title }
        return toc.subList(0, position.coerceAtMost(toc.size)).lastOrNull {
            it.level < entry.level && isVolumeTitle(it.title)
        }?.title
    }

    private fun updatePageUi() {
        syncProgressSeekBar()
        if (!ready || totalPages <= 0 || barsVisible) {
            binding.footerBar.visibility = View.GONE
            return
        }
        binding.footerBar.visibility = View.VISIBLE
        binding.chapterTitle.text = book.title
        binding.bookTitle.text = book.author.ifBlank { "未知作者" }
        val pct = (percent * 100f).roundToInt().coerceIn(0, 100)
        if (isPaged) {
            binding.pageIndicator.text = "${getString(R.string.pdf_page_indicator, currentPage + 1, totalPages)} · $pct%"
        } else {
            binding.pageIndicator.text = "${getString(R.string.page_indicator, currentPage + 1, totalPages, chapterPage, chapterPages)} · $pct%"
        }
        updateFooterTimeAndBattery()
        updatePdfNoteBadge()
    }

    private fun applyWindowTheme() {
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        val bg = Fmt.hexColor(settings.backgroundColor, Color.parseColor("#F4EAD6"))
        val fg = Fmt.hexColor(settings.textColor, Color.parseColor("#332D25"))
        val lightBg = luminance(bg) > 0.55
        binding.readerRoot.setBackgroundColor(bg)
        binding.contentContainer.setBackgroundColor(bg)
        binding.errorPanel.setBackgroundColor(bg)
        binding.pdfView.pageBackground = bg
        binding.pdfView.nightInvert = settings.pdfNightInvert
        binding.pdfView.autoCrop = settings.pdfAutoCrop
        binding.comicView.pageBackground = bg
        binding.comicView.canvasColor = bg
        binding.topScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(alpha(bg, 0xF2), Color.TRANSPARENT)
        )
        binding.bottomScrim.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(alpha(bg, 0xF2), Color.TRANSPARENT)
        )
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.setBackgroundDrawable(ColorDrawable(bg))
        val controller = WindowInsetsControllerCompat(window, binding.readerRoot)
        controller.isAppearanceLightStatusBars = lightBg
        controller.isAppearanceLightNavigationBars = lightBg

        val iconTint = android.content.res.ColorStateList.valueOf(fg)
        binding.backButton.imageTintList = iconTint
        binding.bookmarkButton.imageTintList = iconTint
        binding.readerMoreButton.imageTintList = iconTint
        binding.chapterTitle.setTextColor(fg)
        binding.bookTitle.setTextColor(alpha(fg, 0x99))
        val dim = alpha(fg, 0xB8)
        binding.prevChapterBtn.setTextColor(dim)
        binding.nextChapterBtn.setTextColor(dim)
        binding.footerTime.setTextColor(alpha(fg, 0x99))
        binding.footerBattery.setTextColor(alpha(fg, 0x99))
        tintMenu(binding.menuToc, dim)
        tintMenu(binding.menuAppearance, dim)
        tintMenu(binding.menuSettings, dim)
        binding.errorTitle.setTextColor(fg)
        binding.errorMessage.setTextColor(alpha(fg, 0x99))
        binding.pageIndicator.setTextColor(alpha(fg, 0xCC))
        binding.pageIndicator.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(alpha(fg, if (lightBg) 0x12 else 0x1E))
        }
        binding.pdfNoteBadge.background = ContextCompat.getDrawable(this, R.drawable.bg_page_indicator)
    }

    private fun tintMenu(menu: ViewGroup, color: Int) {
        for (i in 0 until menu.childCount) {
            val child = menu.getChildAt(i)
            when (child) {
                is ImageView -> child.imageTintList = android.content.res.ColorStateList.valueOf(color)
                is TextView -> child.setTextColor(color)
                is ViewGroup -> tintMenu(child, color)
            }
        }
    }

    private fun applySystemBars(relayout: Boolean = false) {
        val controller = WindowInsetsControllerCompat(window, binding.readerRoot)
        if (settings.hideSystemBars) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        applyEdgeInsets()
        if (relayout) {
            pageTracker?.resetForStyleChange()
            lastWebLayoutSignature = ""
            mainHandler.postDelayed({ relayoutText() }, 240)
        }
    }

    private fun relayoutText() {
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        if (!isPaged && ready) {
            if (isNativeTxt) {
                binding.nativeTxtView.applyStyle(settings)
            } else {
                webView?.evaluateJavascript("Reader.relayout()", null)
            }
        }
    }

    private fun applyReaderSettings(applyWebStyle: Boolean = true) {
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        applyWindowTheme()
        applyBrightness()
        applyKeepScreen()
        updateFooterTimeAndBattery()
        if (applyWebStyle && !isPaged && ready) {
            val layoutSig = readerLayoutKey()
            if (layoutSig != lastWebLayoutSignature) {
                lastWebLayoutSignature = layoutSig
                pageTracker?.resetForStyleChange()
            }
            if (isNativeTxt) {
                binding.nativeTxtView.applyStyle(settings)
            } else {
                val json = ReaderAssets.styleJson(settings)
                webView?.evaluateJavascript("Reader.setStyle($json)", null)
            }
        }
    }

    private fun scheduleApplyStyle() {
        styleRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable { applyReaderSettings() }
        styleRunnable = runnable
        mainHandler.postDelayed(runnable, 60)
    }

    private fun applyBrightness() {
        window.attributes = window.attributes.apply {
            screenBrightness = if (settings.brightness in 0f..1f) settings.brightness else -1f
        }
    }

    private fun applyKeepScreen() {
        if (settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun importCustomFont(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val displayName = Fmt.displayName(this@ReaderActivity, uri)
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    if (ext !in setOf("ttf", "otf", "woff", "woff2")) {
                        throw IllegalArgumentException("请选择 .ttf / .otf / .woff2 字体文件")
                    }
                    val safeName = "custom_font_${System.currentTimeMillis()}.$ext"
                    val target = File(Store.fontsDir, safeName)
                    contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalArgumentException("无法读取字体文件")
                    // Clean up previous custom font files so storage stays tidy
                    Store.fontsDir.listFiles().orEmpty()
                        .filter { it.isFile && it.name != safeName && it.name.startsWith("custom_font") }
                        .forEach { runCatching { it.delete() } }
                    target to displayName
                }
            }
            result.onSuccess { (file, name) ->
                settings.customFontPath = file.absolutePath
                settings.customFontName = name
                settings.fontFamily = "custom"
                Store.saveSettings()
                settingsSheet?.refreshCustomFont()
                applyReaderSettings()
                toast("已应用字体：$name")
            }.onFailure { e ->
                toast(e.message ?: "字体导入失败")
            }
        }
    }

    private fun exportNotesToUri(uri: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val md = Store.exportNotesMarkdown(book, state)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(md.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            toast(if (ok) "笔记已导出" else "导出失败")
        }
    }

    private fun showAppearance() {
        showBars(false)
        appearanceSheet = AppearanceSheet(
            this,
            settings,
            isPdf = isPdf,
            onLive = { scheduleApplyStyle() },
            onHideBarsChanged = { applySystemBars(relayout = true) },
            onSave = {
                Store.saveSettings()
                applyReaderSettings()
            }
        ).also { it.show() }
    }

    private fun showSettings() {
        showBars(false)
        settingsSheet = SettingsSheet(
            this,
            settings,
            onLive = { scheduleApplyStyle() },
            onCommit = {
                Store.saveSettings()
                applyReaderSettings()
            },
            onBookInfo = { showBookInfo() },
            onPreviewZones = {
                settingsSheet?.dismiss()
                mainHandler.postDelayed({ showZonePreview() }, 220)
            },
            onRestore = {
                Store.saveSettings()
                val wantNative = book.format == BookFormat.TXT && settings.nativeTxtEngine && settings.readingMode != "scroll"
                if (wantNative != isNativeTxt) {
                    saveProgress(true)
                    settingsSheet?.dismiss()
                    recreate()
                } else {
                    applyReaderSettings()
                    applySystemBars(relayout = true)
                }
            },
            onImportFont = {
                fontPickerLauncher.launch(arrayOf("*/*"))
            },
            onEngineToggled = {
                Store.saveSettings()
                saveProgress(true)
                if (book.format == BookFormat.TXT) {
                    settingsSheet?.dismiss()
                    recreate()
                } else {
                    applyReaderSettings()
                }
            }
        ).also { it.show() }
    }

    private fun showReaderMenu() {
        showBars(false)
        val popup = PopupMenu(this, binding.readerMoreButton)
        popup.menu.add(0, 1, 0, getString(R.string.search_in_book))
        popup.menu.add(0, 2, 1, getString(R.string.jump_page))
        popup.menu.add(0, 3, 2, getString(R.string.book_info))
        if (state.notes.isNotEmpty() || state.bookmarks.isNotEmpty()) {
            popup.menu.add(0, 6, 3, "导出本书笔记")
        }
        popup.menu.add(0, 7, 4, "重新解析本书缓存")
        if (isPaged) popup.menu.add(0, 4, 5, getString(R.string.add_page_note))
        if (isPaged) popup.menu.add(0, 5, 6, getString(R.string.open_page_image))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showSearch("")
                2 -> showJumpDialog()
                3 -> showBookInfo()
                4 -> showNoteEditor(
                    currentPage, 0, 0,
                    getString(R.string.page_note) + " · 第 ${currentPage + 1} 页",
                    currentPage + 1,
                    "第 ${currentPage + 1} 页",
                    null
                )
                5 -> showFullPageImage()
                6 -> exportNotesLauncher.launch("${book.title}_笔记.md")
                7 -> {
                    saveProgress(true)
                    Store.clearBookCacheOnly(book.id)
                    toast("缓存已清理，正在重新解析…")
                    recreate()
                }
            }
            true
        }
        popup.show()
    }

    private fun showBookInfo() {
        BookInfoDialog.show(this, book)
    }

    private fun showJumpDialog() {
        if (totalPages <= 0) return
        if (!isPaged) {
            webView?.evaluateJavascript(
                "Reader.pinPage(${(chapterPage - 1).coerceAtLeast(0)}); Reader.setKeyboardOpen(true)",
                null
            )
        }
        val originalSoftInput = window.attributes.softInputMode
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.jump_hint, totalPages)
            setText((currentPage + 1).toString())
            setSelectAllOnFocus(true)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.jump_page)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.done) { _, _ ->
                val page = input.text.toString().filter { it.isDigit() }.toIntOrNull()
                if (page == null || page !in 1..totalPages) {
                    toast(getString(R.string.invalid_page))
                } else {
                    jumpToPage(page - 1)
                }
            }
            .create()
        dialog.setOnShowListener {
            input.requestFocus()
            input.setSelection(0, input.text.length)
            dialog.window?.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            )
        }
        dialog.setOnDismissListener {
            window.setSoftInputMode(originalSoftInput)
            if (!isPaged) {
                webView?.evaluateJavascript("Reader.setKeyboardOpen(false)", null)
            }
        }
        dialog.show()
    }

    private fun jumpToPage(page: Int, push: Boolean = true) {
        if (push) pushJump()
        showJumpOverlay(page)
        if (isPaged) {
            showPagedPage(page)
            hideJumpOverlayIfReached()
            hideBars()
            return
        }
        val tracker = pageTracker ?: run {
            hideJumpOverlayIfReached()
            return
        }
        val (targetCh, localPage) = tracker.locateGlobalPage(page)
        if (targetCh == chapterIndex) {
            if (isNativeTxt) {
                binding.nativeTxtView.goToLocalPage(localPage)
            } else {
                webView?.evaluateJavascript("Reader.goToLocalPage($localPage)", null)
            }
            hideJumpOverlayIfReached()
        } else {
            openChapter(targetCh, targetPage = localPage)
        }
        hideBars()
    }

    private fun showToc() {
        showBars(false)
        tocSheet = TocSheet(
            this,
            book,
            parsed,
            state,
            chapterIndex,
            onToc = { item ->
                jumpStack.clear()
                if (isPaged) {
                    if (item.page >= 0) {
                        showPagedPage(item.page)
                        hideBars()
                    }
                } else {
                    navigateToChapter(item.chapterIndex, item.anchor, push = false)
                }
            },
            onNote = { note -> jumpToNote(note) },
            onBookmark = { bookmark -> jumpToBookmark(bookmark) },
            onDeleteNote = { note ->
                state.notes.removeAll { it.id == note.id }
                Store.saveState(book.id)
                renderNotes()
                updatePdfNoteBadge()
            },
            onDeleteBookmark = { bookmark ->
                state.bookmarks.removeAll { it.id == bookmark.id }
                Store.saveState(book.id)
                updateBookmarkState()
            }
        ).also { it.show() }
    }

    private fun showSearch(initial: String) {
        if (isComic) {
            toast(getString(R.string.comic_search_unsupported))
            return
        }
        showBars(false)
        searchSheet = SearchSheet(this, book, parsed) { hit ->
            if (isPdf && hit.page > 0) {
                pushJump()
                showPagedPage(hit.page - 1)
                hideBars()
            } else {
                pushJump()
                navigateToOffset(hit.chapterIndex, hit.charOffset, push = false)
            }
        }.also { it.show(initial) }
    }

    private fun onSelectionAction(action: String, info: ReaderWebView.SelectionInfo) {
        val globalPage = (pageTracker?.globalPage0(info.chapterIndex, info.page) ?: currentPage) + 1
        when (action) {
            "copy" -> copyText(info.text)
            "note" -> showNoteEditor(
                info.chapterIndex,
                info.start,
                info.end,
                info.text,
                globalPage,
                displayChapterName(info.chapterIndex, info.chapterTitle),
                null
            )
            "explain" -> {
                assistant?.dismiss()
                assistant = FloatingAssistantView(this, binding.readerRoot) { visible ->
                    if (!isPaged && ready) {
                        webView?.evaluateJavascript("Reader.setKeyboardOpen($visible)", null)
                    }
                }.also {
                    it.explain(info.text, displayChapterName(info.chapterIndex, info.chapterTitle))
                }
            }
            "search" -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle("搜索选中的文字")
                    .setItems(arrayOf(getString(R.string.search_in_book), getString(R.string.web_search))) { _, which ->
                        if (which == 0) {
                            showSearch(info.text.take(60))
                        } else {
                            val intent = Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", info.text)
                            runCatching { startActivity(intent) }.onFailure {
                                runCatching {
                                    startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.baidu.com/s?wd=" + Uri.encode(info.text)))
                                    )
                                }
                            }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun openIllustration(url: String) {
        if (url.isBlank()) return
        val uri = Uri.parse(url)
        val decodedPath = Uri.decode(uri.path ?: url)
        val marker = "/book/${book.id}/"
        val relative = when {
            decodedPath.contains(marker) -> decodedPath.substringAfter(marker)
            decodedPath.startsWith("book/") -> decodedPath.removePrefix("book/").substringAfter('/', "")
            else -> decodedPath.trimStart('/')
        }
        if (relative.isBlank()) {
            toast("找不到这张插图")
            return
        }
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ReaderWebViewPool.readBookAssetBytes(book.id, relative) ?: return@runCatching null
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    if (opts.outWidth <= 0) return@runCatching null
                    var sample = 1
                    while (opts.outWidth / sample > 2600 || opts.outHeight / sample > 3400) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                    )
                }.getOrNull()
            }
            if (isFinishing || isDestroyed) {
                bitmap?.recycle()
                return@launch
            }
            if (bitmap == null) {
                toast("插图无法解码")
            } else {
                ImageZoomDialog.show(this@ReaderActivity, bitmap, "插图")
            }
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("墨阅", text))
        toast(getString(R.string.selection_copy_done))
    }

    private fun ensureNotesCoordinator(): com.moyue.reader.reader.ReaderNotesCoordinator {
        return notesCoordinator ?: com.moyue.reader.reader.ReaderNotesCoordinator(
            activity = this,
            book = book,
            state = state,
            isPaged = isPaged,
            onNotesChanged = {
                renderNotes()
                updatePdfNoteBadge()
            },
            onKeyboardToggle = { open ->
                if (open && ready) {
                    webView?.evaluateJavascript(
                        "Reader.pinPage(${(chapterPage - 1).coerceAtLeast(0)}); Reader.setKeyboardOpen(true)",
                        null
                    )
                } else if (!open && ready) {
                    webView?.evaluateJavascript("Reader.setKeyboardOpen(false)", null)
                }
            }
        ).also { notesCoordinator = it }
    }

    private fun showNoteEditor(
        chapter: Int,
        start: Int,
        end: Int,
        selectedText: String,
        page: Int,
        title: String,
        existing: Note?
    ) {
        ensureNotesCoordinator().showEditor(chapter, start, end, selectedText, page, title, existing)
    }

    private fun showNoteDetail(note: Note) {
        ensureNotesCoordinator().showDetail(note)
    }

    private fun renderNotes() {
        if (!isPaged && ready) {
            if (isNativeTxt) {
                binding.nativeTxtView.setNotes(state.notes)
            } else {
                val chapterNotes = state.notes.filter { it.chapterIndex == chapterIndex }
                val json = ReaderAssets.notesJson(chapterNotes)
                webView?.evaluateJavascript("Reader.setNotes($json)", null)
            }
        }
    }

    private fun updatePdfNoteBadge() {
        if (!isPaged) {
            binding.pdfNoteBadge.visibility = View.GONE
            return
        }
        val count = state.notes.count { it.chapterIndex == currentPage }
        if (count <= 0) {
            binding.pdfNoteBadge.visibility = View.GONE
        } else {
            binding.pdfNoteBadge.visibility = View.VISIBLE
            binding.pdfNoteBadge.text = "● 本页 $count 条笔记"
        }
    }

    private fun toggleBookmark() {
        val existing = findBookmark()
        if (existing != null) {
            state.bookmarks.removeAll { it.id == existing.id }
            toast(getString(R.string.bookmark_removed))
        } else {
            val title = if (isPaged) "第 ${currentPage + 1} 页" else chapterName
            val preview = if (isPaged) {
                "第 ${currentPage + 1} 页"
            } else {
                val text = currentChapterData?.text.orEmpty()
                val at = anchorOffset.coerceIn(0, text.length)
                text.substring(at, minOf(text.length, at + 90)).replace(Regex("\\s+"), " ").trim()
            }
            state.bookmarks.add(
                Bookmark(
                    id = UUID.randomUUID().toString(),
                    chapterIndex = if (isPaged) currentPage else chapterIndex,
                    charOffset = if (isPaged) 0 else anchorOffset,
                    page = currentPage + 1,
                    title = title,
                    preview = preview
                )
            )
            toast(getString(R.string.bookmark_added))
        }
        Store.saveState(book.id)
        updateBookmarkState()
    }

    private fun findBookmark(): Bookmark? {
        return if (isPaged) {
            state.bookmarks.firstOrNull { it.page == currentPage + 1 }
        } else {
            state.bookmarks.firstOrNull {
                it.chapterIndex == chapterIndex && abs(it.charOffset - anchorOffset) <= 12
            }
        }
    }

    private fun updateBookmarkState() {
        val exists = findBookmark() != null
        binding.bookmarkButton.setImageResource(
            if (exists) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outline
        )
        val fg = Fmt.hexColor(settings.textColor, Color.DKGRAY)
        binding.bookmarkButton.imageTintList = android.content.res.ColorStateList.valueOf(fg)
    }

    private fun jumpToBookmark(bookmark: Bookmark) {
        pushJump()
        if (isPaged) {
            showPagedPage(bookmark.page - 1)
            hideBars()
        } else {
            navigateToOffset(bookmark.chapterIndex, bookmark.charOffset, push = false)
        }
    }

    private fun jumpToNote(note: Note) {
        pushJump()
        if (isPaged) {
            showPagedPage(note.chapterIndex)
            hideBars()
        } else {
            navigateToOffset(note.chapterIndex, note.startOffset, push = false)
        }
    }

    private fun pushJump() {
        if (totalPages <= 0) return
        val point = JumpPoint(chapterIndex, anchorOffset, currentPage, chapterPage - 1, chapterName)
        if (jumpStack.lastOrNull() == point) return
        jumpStack.addLast(point)
        while (jumpStack.size > 20) jumpStack.removeFirst()
    }

    private fun handleChapterLinkTarget(chapter: Int, anchor: String) {
        val now = SystemClock.elapsedRealtime()
        val key = "$chapter#$anchor"
        if (now - (recentChapterLinkKeys[key] ?: 0L) < 2000L) return
        if (anchor.isBlank() && now - (recentChapterLinkChapters[chapter] ?: 0L) < 2000L) return
        recentChapterLinkKeys[key] = now
        recentChapterLinkChapters[chapter] = now
        if (recentChapterLinkKeys.size > 60) {
            recentChapterLinkKeys.entries.removeAll { now - it.value > 5000L }
            recentChapterLinkChapters.entries.removeAll { now - it.value > 5000L }
        }
        if (anchor.isBlank() || chapter != chapterIndex) {
            decideChapterLinkTarget(chapter, -1, anchor)
            return
        }
        webView?.evaluateJavascript(
            "Reader.anchorOffset($chapter, ${gson.toJson(anchor)})"
        ) { raw ->
            val offset = raw?.trim()?.toIntOrNull() ?: -1
            decideChapterLinkTarget(chapter, offset, anchor)
        }
    }

    private fun decideChapterLinkTarget(chapter: Int, targetOffset: Int, anchor: String) {
        var matchIndex = jumpStack.indexOfLast { point ->
            point.chapterIndex == chapter &&
                (targetOffset < 0 || abs(point.offset - targetOffset) < 600)
        }
        if (matchIndex < 0 && targetOffset >= 0 && jumpStack.size == 1) {
            if (abs(jumpStack[0].offset - targetOffset) < 600) matchIndex = 0
        }
        if (matchIndex >= 0) {
            val point = jumpStack[matchIndex]
            while (jumpStack.size > matchIndex) jumpStack.removeLast()
            restoreJumpPoint(point)
            toast(getString(R.string.jump_back))
        } else {
            pushJump()
            navigateToChapter(chapter, anchor, push = false)
        }
    }

    private fun restoreJumpPoint(point: JumpPoint) {
        if (isPaged) {
            showPagedPage(point.page)
        } else if (point.chapterIndex == chapterIndex) {
            webView?.evaluateJavascript("Reader.goToLocalPage(${point.localPage})", null)
        } else {
            openChapter(point.chapterIndex, targetPage = point.localPage)
        }
    }

    private fun navigateToChapter(chapter: Int, anchor: String, push: Boolean) {
        if (isPaged) return
        if (push) pushJump()
        if (chapter == chapterIndex) {
            if (isNativeTxt) {
                binding.nativeTxtView.goToLocalPage(0)
            } else if (anchor.isNotBlank()) {
                webView?.evaluateJavascript("Reader.goToLocalAnchor(${gson.toJson(anchor)})", null)
            } else {
                webView?.evaluateJavascript("Reader.goToLocalPage(0)", null)
            }
        } else {
            openChapter(chapter, targetPage = if (anchor.isBlank()) 0 else null, targetAnchor = anchor.ifBlank { null })
        }
        hideBars()
    }

    private fun navigateToOffset(chapter: Int, offset: Int, push: Boolean) {
        if (isPaged) return
        if (push) pushJump()
        if (chapter == chapterIndex) {
            if (isNativeTxt) {
                binding.nativeTxtView.goToLocalOffset(offset)
            } else {
                webView?.evaluateJavascript("Reader.goToLocalOffset($offset)", null)
            }
        } else {
            openChapter(chapter, targetOffset = offset)
        }
        hideBars()
    }

    private fun showFullPageImage() {
        val bmp = if (isPdf) binding.pdfView.snapshot() else binding.comicView.snapshot()
        if (bmp == null) {
            toast("页面还在加载，请稍后再试")
            return
        }
        ImageZoomDialog.show(this, bmp, "第 ${currentPage + 1} 页")
    }

    private fun showPagedPage(index: Int) {
        if (!isPaged) return
        val page = index.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        currentPage = page
        if (isPdf) binding.pdfView.showPage(page) else binding.comicView.showPage(page)
        updatePageUi()
        updateBookmarkState()
        updatePdfNoteBadge()
        scheduleSave()
    }

    private fun showZonePreview() {
        zoneOverlay?.let { binding.readerRoot.removeView(it) }
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { binding.readerRoot.removeView(this) }
        }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (row in 0..2) {
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            for (col in 0..2) {
                val index = row * 3 + col
                val action = TapAction.from(settings.tapActions.getOrNull(index))
                val cell = TextView(this).apply {
                    text = "${TapActionIcons.short(action)}\n${action.label}"
                    gravity = Gravity.CENTER
                    textSize = 11f
                    setTextColor(Color.parseColor("#3A2E20"))
                    background = ContextCompat.getDrawable(this@ReaderActivity, R.drawable.bg_zone)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                    setOnClickListener { binding.readerRoot.removeView(overlay) }
                }
                rowView.addView(cell)
            }
            grid.addView(rowView)
        }
        overlay.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(8), dp(70), dp(8), dp(70))
        })
        binding.readerRoot.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        zoneOverlay = overlay
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed && ::binding.isInitialized && zoneOverlay === overlay) {
                binding.readerRoot.removeView(overlay)
                zoneOverlay = null
            }
        }, 2800)
    }

    private fun scheduleSave() {
        if (!ready) return
        saveRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable { saveProgress(false) }
        saveRunnable = runnable
        mainHandler.postDelayed(runnable, 900)
    }

    private fun readerLayoutKey(): String {
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        return listOf(
            String.format(Locale.US, "%.2f", settings.fontSize),
            String.format(Locale.US, "%.2f", settings.lineHeight),
            String.format(Locale.US, "%.2f", settings.letterSpacing),
            settings.marginH,
            settings.marginV,
            settings.fontFamily,
            settings.customFontName,
            if (settings.justify) 1 else 0,
            if (settings.textIndent) 1 else 0,
            String.format(Locale.US, "%.2f", settings.paragraphSpacing),
            settings.readingMode,
            settings.imageScale,
            if (settings.hideSystemBars) 1 else 0,
            w,
            h
        ).joinToString("|")
    }

    private fun saveProgress(updateLibrary: Boolean) {
        if (!ready) return
        val p = Progress(
            chapterIndex = if (isPaged) currentPage else chapterIndex,
            charOffset = if (isPaged) 0 else anchorOffset,
            page = currentPage + 1,
            chapterPage = chapterPage,
            percent = percent,
            updatedAt = System.currentTimeMillis(),
            layoutKey = readerLayoutKey()
        )
        state.progress = p
        Store.saveState(book.id)
        book.lastPage = currentPage + 1
        book.readingPercent = (percent * 100).roundToInt().coerceIn(0, 100)
        if (totalPages > 0) book.pageCount = totalPages
        if (updateLibrary) Store.updateBook(book)
    }

    override fun onPause() {
        super.onPause()
        if (sessionStartedAtMs > 0L) {
            val secs = (SystemClock.elapsedRealtime() - sessionStartedAtMs) / 1000L
            Store.recordReadingSession(secs)
            sessionStartedAtMs = 0L
        }
        saveProgress(true)
        capturePagePreview()
        assistant?.dismiss()
        assistant = null
    }

    override fun onStop() {
        super.onStop()
        saveProgress(true)
        Store.flush()
    }

    override fun onResume() {
        super.onResume()
        sessionStartedAtMs = SystemClock.elapsedRealtime()
        if (!::binding.isInitialized) return
        applyBrightness()
        applyKeepScreen()
        applySystemBars(relayout = false)
        updateFooterTimeAndBattery()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::binding.isInitialized && !isFinishing && !isDestroyed && settings.hideSystemBars) {
            applySystemBars(relayout = false)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::binding.isInitialized) return
        pageTracker?.resetForStyleChange()
        lastWebLayoutSignature = ""
        applyWindowTheme()
        applySystemBars(relayout = false)
        mainHandler.postDelayed({ relayoutText() }, 240)
    }

    override fun onDestroy() {
        chapterLoadJob?.cancel()
        prefetchJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        cancelLoadTimeout()
        if (footerReceiverRegistered) {
            runCatching { unregisterReceiver(footerReceiver) }
            footerReceiverRegistered = false
        }
        tocSheet?.dismiss()
        tocSheet = null
        appearanceSheet?.dismiss()
        appearanceSheet = null
        settingsSheet?.dismiss()
        settingsSheet = null
        searchSheet?.dismiss()
        searchSheet = null
        assistant?.dismiss()
        assistant = null
        if (::binding.isInitialized) {
            saveProgress(true)
            ready = false
            binding.comicView.release()
            binding.pdfView.release()
            hidePagePreview()
        } else {
            ready = false
        }
        ReaderWebViewPool.release(webView, webBridgeListener)
        webView = null
        super.onDestroy()
    }

    private fun luminance(color: Int): Double {
        return (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
    }

    private fun alpha(color: Int, a: Int): Int = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private data class JumpPoint(
        val chapterIndex: Int,
        val offset: Int,
        val page: Int,
        val localPage: Int,
        val title: String
    )

    companion object {
        private val VOLUME_REGEX = Regex(
            "^\\s*第[0-9零〇一二三四五六七八九十百千万两]+[卷部篇集册](?:[\\s　:：·、.].*)?$"
        )
    }
}
