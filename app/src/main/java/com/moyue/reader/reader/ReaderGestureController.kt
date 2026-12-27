package com.moyue.reader.reader

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import com.moyue.reader.data.ReaderSettings
import kotlin.math.abs

/**
 * 统一的阅读手势控制器（从 ReaderActivity 抽离）：
 * - 左缘上下滑动调节亮度（受 settings.edgeBrightnessGesture 控制）
 * - 正文双指捏合实时调节字号（受 settings.pinchFontSizeGesture 控制）
 * - 九宫格点按（受 settings.tapZoneEnabled 控制，且自动避让链接/笔记高亮）
 * - PDF/漫画水平滑动翻页（受 settings.swipePageTurn 控制）
 */
internal class ReaderGestureController(
    private val context: Context,
    private val settings: ReaderSettings,
    private val isReady: () -> Boolean,
    private val isInteractiveTouchRecent: () -> Boolean,
    private val onZoneTap: (width: Int, height: Int, x: Float, y: Float) -> Unit,
    private val onSwipeTurn: (delta: Int) -> Unit,
    private val onBrightnessPreview: (brightness: Float) -> Unit,
    private val onBrightnessCommit: () -> Unit,
    private val onFontSizePreview: (fontSize: Float) -> Unit,
    private val onFontSizeCommit: () -> Unit,
    private val onChapterLinkLongPress: (url: String) -> Unit
) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val swipeMinDist = (48f * context.resources.displayMetrics.density)

    @SuppressLint("ClickableViewAccessibility")
    fun attach(view: View, allowPinchFontSize: Boolean, allowNativeSwipe: Boolean) {
        if (view is WebView) {
            view.setOnLongClickListener { v ->
                val hit = (v as WebView).hitTestResult
                val type = hit.type
                @Suppress("DEPRECATION")
                if (type == WebView.HitTestResult.ANCHOR_TYPE ||
                    type == WebView.HitTestResult.SRC_ANCHOR_TYPE
                ) {
                    val url = hit.extra.orEmpty()
                    if (url.startsWith("chapter://")) {
                        onChapterLinkLongPress(url)
                        true
                    } else false
                } else false
            }
        }

        var pinchActive = false
        var pinchStartSize = settings.fontSize
        var pinchSpanStart = 1f
        val scaleDetector = if (allowPinchFontSize) {
            ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    if (!settings.pinchFontSizeGesture || !isReady()) return false
                    (view as? NativeTxtPageView)?.cancelPendingLongPress()
                    pinchActive = true
                    pinchStartSize = settings.fontSize
                    pinchSpanStart = detector.currentSpan.coerceAtLeast(1f)
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (!pinchActive) return false
                    val ratio = (detector.currentSpan / pinchSpanStart).coerceIn(0.6f, 1.8f)
                    val next = (pinchStartSize * ratio).coerceIn(12f, 40f)
                    if (abs(next - settings.fontSize) >= 0.3f) {
                        settings.fontSize = (next * 2f).toInt() / 2f
                        onFontSizePreview(settings.fontSize)
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    if (pinchActive) {
                        pinchActive = false
                        onFontSizeCommit()
                    }
                }
            })
        } else null

        var downX = 0f
        var downY = 0f
        var downAt = 0L
        var moved = false
        var multiTouch = false
        var edgeBrightActive = false
        var edgeBrightStart = 0.5f

        view.setOnTouchListener { v, event ->
            if (scaleDetector != null && settings.pinchFontSizeGesture) {
                scaleDetector.onTouchEvent(event)
                if (pinchActive) {
                    multiTouch = true
                    moved = true
                    return@setOnTouchListener true
                }
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downAt = SystemClock.uptimeMillis()
                    moved = false
                    multiTouch = false
                    edgeBrightActive = false
                    edgeBrightStart = if (settings.brightness in 0f..1f) settings.brightness else 0.5f
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    multiTouch = true
                    moved = true
                    edgeBrightActive = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (!multiTouch && settings.edgeBrightnessGesture && isReady() && v.width > 0 && v.height > 0) {
                        if (!edgeBrightActive && downX <= v.width * 0.14f && abs(dy) > slop * 1.4f && abs(dy) > abs(dx) * 1.6f) {
                            edgeBrightActive = true
                            (v as? NativeTxtPageView)?.cancelPendingLongPress()
                        }
                        if (edgeBrightActive) {
                            val delta = -dy / (v.height * 0.65f)
                            val target = (edgeBrightStart + delta).coerceIn(0.05f, 1.0f)
                            settings.brightness = target
                            onBrightnessPreview(target)
                            return@setOnTouchListener true
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (edgeBrightActive) {
                        edgeBrightActive = false
                        onBrightnessCommit()
                        return@setOnTouchListener true
                    }
                    val elapsed = SystemClock.uptimeMillis() - downAt
                    val hitInteractive = (view is WebView || view is NativeTxtPageView) && isInteractiveTouchRecent()
                    if (!moved && !multiTouch && !hitInteractive && elapsed < 420 && settings.tapZoneEnabled && isReady()) {
                        onZoneTap(v.width, v.height, event.x, event.y)
                    } else if (allowNativeSwipe && moved && !multiTouch && elapsed < 600 && settings.swipePageTurn && isReady()) {
                        val zoomed = (v as? ImageZoomView)?.isZoomed() == true
                        if (!zoomed) {
                            val dx = event.x - downX
                            val dy = event.y - downY
                            if (abs(dx) >= swipeMinDist && abs(dx) > abs(dy) * 1.35f) {
                                onSwipeTurn(if (dx < 0) 1 else -1)
                            }
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (edgeBrightActive) {
                        edgeBrightActive = false
                        onBrightnessCommit()
                    }
                }
            }
            false
        }
    }
}
