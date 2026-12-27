package com.moyue.reader.reader

import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.moyue.reader.data.Store
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 单实例 WebView 预热与复用池：
 * 1. 书架首帧绘制后在主线程空闲时提前初始化 Chromium 并加载静态 shell.html；
 * 2. 点开书籍时直接复用已就绪的 ReaderWebView，省去 250-700ms 内核与壳加载耗时；
 * 3. 支持直接从 EPUB ZipFile 按需流式读取插图（无需导入时解压写盘）与加载本地自定义字体；
 * 4. 退出阅读页时解绑 Activity 上下文并清空 DOM，零内存泄漏。
 */
object ReaderWebViewPool {

    interface BridgeListener {
        fun onShellReady()
        fun onChapterReady(json: String)
        fun onPageChanged(json: String)
        fun onChapterBoundary(delta: Int)
        fun onNoteTap(id: String)
        fun onImageTap(url: String)
        fun onChapterLink(url: String)
        fun onError(message: String)
        fun onInteractiveTouch() {}
    }

    private var appContext: Context? = null
    private var contextWrapper: MutableContextWrapper? = null
    private var pooledWebView: ReaderWebView? = null
    private var assetLoader: WebViewAssetLoader? = null

    @Volatile
    var shellReady: Boolean = false
        private set

    @Volatile
    private var activeBridge: BridgeListener? = null

    @Volatile
    private var activeUrlHandler: ((Uri) -> Boolean)? = null

    @Volatile
    private var activeBookId: String = ""

    @Volatile
    private var activeEpubFile: File? = null

    private val zipLock = Any()
    private var openedZipFile: File? = null
    private var openedZip: ZipFile? = null
    private var zipEntriesByPath: Map<String, ZipEntry> = emptyMap()
    private var zipEntriesByName: Map<String, ZipEntry> = emptyMap()

    fun warmup(context: Context) {
        if (pooledWebView != null) return
        val app = context.applicationContext
        appContext = app
        runCatching {
            ensureCreated(app)
        }
    }

    fun acquire(
        activity: Activity,
        bookId: String,
        epubFile: File?,
        bridge: BridgeListener,
        urlHandler: (Uri) -> Boolean
    ): ReaderWebView {
        val app = activity.applicationContext
        appContext = app
        val webView = ensureCreated(app)
        (webView.parent as? ViewGroup)?.removeView(webView)
        contextWrapper?.baseContext = activity
        activeBookId = bookId
        setActiveEpub(epubFile)
        activeBridge = bridge
        activeUrlHandler = urlHandler
        return webView
    }

    fun release(webView: ReaderWebView?, ownerBridge: BridgeListener? = null) {
        if (webView == null) return
        if (ownerBridge != null && activeBridge !== ownerBridge) return
        activeBridge = null
        activeUrlHandler = null
        webView.onSelectionAction = null
        webView.setOnTouchListener(null)
        webView.setOnLongClickListener(null)
        runCatching {
            webView.evaluateJavascript("window.Reader && Reader.clear()", null)
        }
        (webView.parent as? ViewGroup)?.removeView(webView)
        appContext?.let { contextWrapper?.baseContext = it }
        closeEpubZip()
    }

    /**
     * 供大图缩放器按需从当前书籍的 EPUB ZIP 或私有 assets 目录读取插图字节。
     */
    fun readBookAssetBytes(bookId: String, relativePath: String): ByteArray? {
        val clean = relativePath.trimStart('/')
        // 1. 优先尝试从磁盘缓存目录读取（兼容旧版已解压的 EPUB 与 MOBI 插图）
        val root = File(Store.assetsDir, bookId).canonicalFile
        val diskFile = runCatching { File(root, clean).canonicalFile }.getOrNull()
        if (diskFile != null && diskFile.path.startsWith(root.path + File.separator) && diskFile.isFile) {
            return runCatching { diskFile.readBytes() }.getOrNull()
        }
        // 2. 按需从当前书籍的 EPUB ZIP 直出
        if (bookId == activeBookId) {
            return readFromEpubZip(clean)
        }
        return null
    }

    private fun ensureCreated(app: Context): ReaderWebView {
        pooledWebView?.let { return it }
        val wrapper = MutableContextWrapper(app)
        contextWrapper = wrapper
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/book/", BookAssetHandler())
            .addPathHandler("/reader/", ReaderShellHandler(app))
            .addPathHandler("/fonts/", FontAssetHandler())
            .build()
        assetLoader = loader

        val wv = ReaderWebView(wrapper)
        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            loadsImagesAutomatically = true
            textZoom = 100
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
        }
        wv.setBackgroundColor(Color.TRANSPARENT)
        wv.overScrollMode = WebView.OVER_SCROLL_NEVER
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.addJavascriptInterface(BridgeProxy(), "ReaderBridge")
        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                return loader.shouldInterceptRequest(url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                return activeUrlHandler?.invoke(uri) ?: false
            }
        }
        shellReady = false
        pooledWebView = wv
        wv.loadUrl("https://appassets.androidplatform.net/reader/shell.html")
        return wv
    }

    private fun setActiveEpub(file: File?) {
        synchronized(zipLock) {
            if (openedZipFile?.absolutePath != file?.absolutePath) {
                runCatching { openedZip?.close() }
                openedZip = null
                openedZipFile = null
                zipEntriesByPath = emptyMap()
                zipEntriesByName = emptyMap()
            }
            activeEpubFile = file
        }
    }

    private fun closeEpubZip() {
        synchronized(zipLock) {
            runCatching { openedZip?.close() }
            openedZip = null
            openedZipFile = null
            activeEpubFile = null
            zipEntriesByPath = emptyMap()
            zipEntriesByName = emptyMap()
        }
    }

    private fun readFromEpubZip(relative: String): ByteArray? {
        synchronized(zipLock) {
            val file = activeEpubFile ?: return null
            if (!file.isFile) return null
            val zip = openedZip ?: run {
                val z = runCatching { ZipFile(file) }.getOrNull() ?: return null
                val byPath = HashMap<String, ZipEntry>()
                val byName = HashMap<String, ZipEntry>()
                val en = z.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    byPath[e.name] = e
                    val fn = e.name.substringAfterLast('/')
                    if (fn.isNotEmpty() && !byName.containsKey(fn)) byName[fn] = e
                }
                openedZip = z
                openedZipFile = file
                zipEntriesByPath = byPath
                zipEntriesByName = byName
                z
            }
            val decoded = runCatching { URLDecoder.decode(relative.replace("+", "%2B"), "UTF-8") }.getOrDefault(relative)
            val entry = zipEntriesByPath[relative]
                ?: zipEntriesByPath[decoded]
                ?: zipEntriesByPath[relative.removePrefix("/")]
                ?: zipEntriesByName[relative.substringAfterLast('/')]
                ?: zipEntriesByName[decoded.substringAfterLast('/')]
                ?: return null
            return runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull()
        }
    }

    private class ReaderShellHandler(private val app: Context) : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            return runCatching {
                val html = ReaderAssets.buildShellHtml(app, "")
                WebResourceResponse(
                    "text/html",
                    "UTF-8",
                    ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
                )
            }.getOrNull()
        }
    }

    private class BookAssetHandler : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            return runCatching {
                val decoded = Uri.decode(path).removePrefix("/").removePrefix("book/")
                val bookId = decoded.substringBefore('/', "")
                val relative = decoded.substringAfter('/', "")
                if (bookId.isBlank() || relative.isBlank()) return null
                val bytes = readBookAssetBytes(bookId, relative) ?: return null
                val mime = mimeFor(relative)
                WebResourceResponse(mime, "UTF-8", ByteArrayInputStream(bytes))
            }.getOrNull()
        }
    }

    private class FontAssetHandler : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            return runCatching {
                val decoded = Uri.decode(path).removePrefix("/").removePrefix("fonts/")
                val root = Store.fontsDir.canonicalFile
                val file = File(root, decoded).canonicalFile
                if (!file.path.startsWith(root.path + File.separator) || !file.isFile) return null
                val mime = mimeFor(file.name)
                WebResourceResponse(mime, "UTF-8", file.inputStream())
            }.getOrNull()
        }
    }

    private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "css" -> "text/css"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        else -> "application/octet-stream"
    }

    private class BridgeProxy {
        @JavascriptInterface
        fun onShellReady() {
            shellReady = true
            activeBridge?.onShellReady()
        }

        @JavascriptInterface
        fun onChapterReady(json: String) {
            activeBridge?.onChapterReady(json)
        }

        @JavascriptInterface
        fun onPageChanged(json: String) {
            activeBridge?.onPageChanged(json)
        }

        @JavascriptInterface
        fun onChapterBoundary(delta: Int) {
            activeBridge?.onChapterBoundary(delta)
        }

        @JavascriptInterface
        fun onNoteTap(id: String) {
            activeBridge?.onNoteTap(id)
        }

        @JavascriptInterface
        fun onImageTap(url: String) {
            activeBridge?.onImageTap(url)
        }

        @JavascriptInterface
        fun onChapterLink(url: String) {
            activeBridge?.onChapterLink(url)
        }

        @JavascriptInterface
        fun onError(message: String) {
            activeBridge?.onError(message)
        }

        @JavascriptInterface
        fun onInteractiveTouch() {
            activeBridge?.onInteractiveTouch()
        }
    }
}
