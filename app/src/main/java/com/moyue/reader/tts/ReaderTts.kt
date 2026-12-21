package com.moyue.reader.tts

import android.content.Context

/**
 * 朗读入口：优先使用 APK 内置的 sherpa-onnx 离线中文语音；
 * 如果设备 ABI 不匹配或模型加载失败，则无缝回退到系统 TTS。
 */
class ReaderTts(
    context: Context,
    private val onReady: (Boolean) -> Unit,
    private val onFinished: () -> Unit,
    private val onFocusLost: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private var system: TtsController? = null
    private var systemReady = false
    private var initializing = false
    private var usingSystem = false
    private var pendingText: String? = null
    private var pendingSpeed = 1f
    @Volatile
    var ready = false
        private set

    private val bundled = BundledTts(
        context = appContext,
        onReady = { ok ->
            initializing = false
            if (ok) {
                ready = true
                onReady(true)
                flushPending()
            } else {
                initSystem()
            }
        },
        onFinished = onFinished,
        onError = { /* 加载失败会通过 onReady(false) 回退系统引擎 */ },
        onFocusLost = onFocusLost
    )

    /**
     * Deliberately lazy: loading the 116 MB voice model while the book is
     * opening made every reading session slower. Initialize only when the
     * reader actually opens the TTS panel or presses play.
     */
    fun initialize() {
        if (ready || initializing) return
        initializing = true
        bundled.init()
    }

    private fun initSystem() {
        if (system != null) return
        system = TtsController(
            appContext,
            onReady = { ok ->
                systemReady = ok
                initializing = false
                usingSystem = ok
                if (ok) {
                    ready = true
                    onReady(true)
                    flushPending()
                } else {
                    onReady(false)
                }
            },
            onFinished = onFinished
        )
    }

    fun speak(text: String, speed: Float) {
        if (text.isBlank()) return
        if (!ready && !initializing) initialize()
        when {
            bundled.ready -> bundled.speak(text, speed)
            systemReady -> system?.speak(text, speed)
            else -> {
                pendingText = text
                pendingSpeed = speed
            }
        }
    }

    private fun flushPending() {
        val text = pendingText ?: return
        val speed = pendingSpeed
        pendingText = null
        speak(text, speed)
    }

    fun stop() {
        pendingText = null
        bundled.stop()
        system?.stop()
    }

    val engineName: String
        get() = when {
            bundled.ready -> BundledTts.ENGINE_NAME
            usingSystem -> "系统语音"
            else -> "内置语音准备中"
        }

    fun shutdown() {
        pendingText = null
        bundled.shutdown()
        system?.shutdown()
        system = null
        systemReady = false
        initializing = false
        usingSystem = false
        ready = false
    }
}
