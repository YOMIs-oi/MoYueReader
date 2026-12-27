package com.moyue.reader.ui

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.moyue.reader.R
import com.moyue.reader.transfer.WifiTransferServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 局域网 Wi-Fi 传书开关弹窗：默认关闭，拨动开关即时启停本地 HTTP 服务，关闭弹窗自动停服。
 */
object WifiTransferDialog {
    fun show(activity: AppCompatActivity, onBookImported: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        var server: WifiTransferServer? = null

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(6))
        }
        val toggle = MaterialSwitch(activity).apply {
            text = "开启局域网传书服务"
            textSize = 14f
            setTextColor(ContextCompat.getColor(activity, R.color.ink))
            isChecked = false
        }
        val urlView = TextView(activity).apply {
            text = "开启后，在电脑浏览器输入此地址即可拖拽传书。"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(activity, R.color.accent_dark))
            setBackgroundResource(R.drawable.bg_search)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setTextIsSelectable(true)
        }
        val statusView = TextView(activity).apply {
            text = "当前状态：未开启（请确保手机与电脑连接同一 Wi-Fi）"
            textSize = 12f
            setTextColor(ContextCompat.getColor(activity, R.color.muted))
        }
        root.addView(toggle)
        root.addView(urlView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        root.addView(statusView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        var importedCount = 0
        var dismissed = false
        toggle.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                toggle.isEnabled = false
                statusView.text = "正在启动局域网传书服务…"
                val s = WifiTransferServer(
                    context = activity.applicationContext,
                    onBookImported = { title ->
                        importedCount++
                        activity.runOnUiThread {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                statusView.text = "已成功导入 $importedCount 本 · 最新：《$title》"
                                onBookImported()
                            }
                        }
                    },
                    onStatus = { msg ->
                        activity.runOnUiThread {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                statusView.text = msg
                            }
                        }
                    }
                )
                activity.lifecycleScope.launch {
                    val url = withContext(Dispatchers.IO) { s.start() }
                    toggle.isEnabled = true
                    if (dismissed || !toggle.isChecked) {
                        withContext(Dispatchers.IO) { s.stop() }
                        return@launch
                    }
                    if (url == null) {
                        toggle.isChecked = false
                        statusView.text = "端口被占用，启动失败，请稍后重试"
                    } else {
                        server = s
                        urlView.text = url
                        statusView.text = "服务已开启：保持此弹窗打开，电脑浏览器访问上方地址"
                    }
                }
            } else {
                val old = server
                server = null
                activity.lifecycleScope.launch(Dispatchers.IO) { old?.stop() }
                urlView.text = "服务已关闭"
                statusView.text = "当前状态：已停止"
            }
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("局域网 Wi-Fi 传书")
            .setView(root)
            .setPositiveButton(R.string.close, null)
            .create()
        dialog.setOnDismissListener {
            dismissed = true
            val old = server
            server = null
            if (old != null) {
                Thread { old.stop() }.start()
            }
        }
        dialog.show()
    }
}
