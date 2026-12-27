package com.moyue.reader.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.moyue.reader.R
import com.moyue.reader.SettingsActivity
import com.moyue.reader.databinding.ViewFloatingAssistantBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingAssistantView(
    private val activity: AppCompatActivity,
    private val parent: FrameLayout,
    private val onVisibilityChanged: ((Boolean) -> Unit)? = null
) {
    private val binding = ViewFloatingAssistantBinding.inflate(LayoutInflater.from(activity))
    private var job: Job? = null
    private val messages = mutableListOf<Pair<String, String>>()
    private val transcript = StringBuilder()
    private var selectedText = ""
    private var chapterTitle = ""
    private var lastAnswer = ""

    val isShowing: Boolean get() = binding.root.parent != null

    init {
        binding.assistantClose.setOnClickListener { dismiss() }
        binding.assistantCopy.setOnClickListener {
            val text = lastAnswer.ifBlank { binding.assistantAnswer.text.toString() }
            if (text.isNotBlank()) {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("DeepSeek", text))
                Toast.makeText(activity, R.string.selection_copy_done, Toast.LENGTH_SHORT).show()
            }
        }
        binding.assistantSend.setOnClickListener { sendFollowUp() }
        binding.assistantInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendFollowUp()
                true
            } else false
        }
        binding.assistantGoSettings.setOnClickListener {
            activity.startActivity(Intent(activity, SettingsActivity::class.java))
        }
        binding.assistantOpenApp.setOnClickListener { openDeepSeekApp() }
        setupDrag()
    }

    fun explain(text: String, chapterTitle: String = "") {
        selectedText = text.trim()
        this.chapterTitle = chapterTitle
        messages.clear()
        transcript.clear()
        lastAnswer = ""
        val prompt = buildString {
            appendLine("你是一位博学、克制的中文阅读助手。请解释下面这段文字，帮助读者理解它的含义、背景、典故或难点。")
            appendLine("要求：先给出一句话概括，再分点解释关键词与背景；如果涉及文学手法，请点明。不要编造事实。")
            if (chapterTitle.isNotBlank()) appendLine("【所在章节】$chapterTitle")
            appendLine("【选中文字】")
            appendLine(selectedText.take(3000))
        }
        messages.add("user" to prompt)
        showWindow()
        if (DeepSeekClient.apiKey(activity).isBlank()) {
            showFallback()
        } else {
            binding.assistantFallback.visibility = View.GONE
            binding.assistantAskRow.visibility = View.VISIBLE
            binding.assistantAnswer.text = activity.getString(R.string.thinking)
            request()
        }
    }

    fun showWindow() {
        if (binding.root.parent == null) {
            val width = (activity.resources.displayMetrics.widthPixels * 0.9f).toInt().coerceAtMost(dp(380))
            val height = dp(380)
            val params = FrameLayout.LayoutParams(width, height).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = dp(14)
                topMargin = dp(84)
            }
            parent.addView(binding.root, params)
            binding.root.alpha = 0f
            binding.root.animate().alpha(1f).setDuration(160).start()
            onVisibilityChanged?.invoke(true)
        }
        binding.root.bringToFront()
    }

    private fun showFallback() {
        binding.assistantFallback.visibility = View.VISIBLE
        binding.assistantAskRow.visibility = View.GONE
        binding.assistantAnswer.text = activity.getString(R.string.deepseek_setup)
        binding.assistantProgress.visibility = View.GONE
    }

    private fun request(isFollowUp: Boolean = false) {
        val key = DeepSeekClient.apiKey(activity)
        if (key.isBlank()) {
            showFallback()
            return
        }
        job?.cancel()
        binding.assistantProgress.visibility = View.VISIBLE
        binding.assistantSend.isEnabled = false
        val snapshot = messages.toList()
        val currentJob = activity.lifecycleScope.launch {
            try {
                val answer = DeepSeekClient.chat(activity, key, snapshot)
                lastAnswer = answer
                messages.add("assistant" to answer)
                if (transcript.isNotEmpty() && !transcript.endsWith("\n")) transcript.append("\n")
                transcript.append(answer)
                binding.assistantAnswer.text = transcript.toString()
                binding.assistantProgress.visibility = View.GONE
                binding.assistantSend.isEnabled = true
                scrollBottom()
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                // Roll back the failed trailing user message so retries never send consecutive user turns.
                if (isFollowUp && messages.lastOrNull()?.first == "user") {
                    messages.removeAt(messages.lastIndex)
                }
                val errMsg = activity.getString(R.string.deepseek_error, error.message ?: "未知错误")
                if (transcript.isNotEmpty()) {
                    binding.assistantAnswer.text = transcript.toString() + "\n" + errMsg
                } else {
                    binding.assistantAnswer.text = errMsg
                }
                binding.assistantProgress.visibility = View.GONE
                binding.assistantSend.isEnabled = true
                if (DeepSeekClient.apiKey(activity).isBlank()) showFallback()
            }
        }
        job = currentJob
    }

    private fun sendFollowUp() {
        val question = binding.assistantInput.text.toString().trim()
        if (question.isEmpty()) return
        if (DeepSeekClient.apiKey(activity).isBlank()) {
            showFallback()
            return
        }
        binding.assistantInput.setText("")
        messages.add("user" to question)
        if (transcript.isNotEmpty()) transcript.append("\n\n")
        transcript.append("—— 追问 ——\n").append(question).append("\n\n")
        binding.assistantAnswer.text = transcript.toString() + activity.getString(R.string.thinking)
        scrollBottom()
        request(isFollowUp = true)
    }

    private fun scrollBottom() {
        binding.assistantScroll.post {
            binding.assistantScroll.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun openDeepSeekApp() {
        val text = buildString {
            append("请解释这段文字：\n\n")
            append(selectedText)
            if (chapterTitle.isNotBlank()) append("\n\n（章节：$chapterTitle）")
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val explicit = Intent(send).setPackage("com.deepseek.chat")
        val resolved = activity.packageManager.resolveActivity(explicit, 0)
        if (resolved != null) {
            runCatching { activity.startActivity(explicit) }
                .onFailure { activity.startActivity(Intent.createChooser(send, activity.getString(R.string.explain))) }
        } else {
            runCatching { activity.startActivity(Intent.createChooser(send, activity.getString(R.string.explain))) }
                .onFailure {
                    Toast.makeText(activity, "没有找到可用的 DeepSeek 应用", Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun setupDrag() {
        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        binding.assistantHeader.setOnTouchListener { _, event ->
            val params = binding.root.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLeft = params.leftMargin
                    startTop = params.topMargin
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxLeft = (parent.width - binding.root.width).coerceAtLeast(0)
                    val maxTop = (parent.height - binding.root.height).coerceAtLeast(0)
                    params.leftMargin = (startLeft + (event.rawX - downRawX).toInt()).coerceIn(0, maxLeft)
                    params.topMargin = (startTop + (event.rawY - downRawY).toInt()).coerceIn(0, maxTop)
                    binding.root.layoutParams = params
                    true
                }
                else -> false
            }
        }

        var startW = 0
        var startH = 0
        var downX = 0f
        var downY = 0f
        binding.assistantResize.setOnTouchListener { _, event ->
            val params = binding.root.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startW = binding.root.width
                    startH = binding.root.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val minW = dp(220)
                    val minH = dp(220)
                    val maxW = (parent.width - params.leftMargin).coerceAtLeast(minW)
                    val maxH = (parent.height - params.topMargin).coerceAtLeast(minH)
                    params.width = (startW + (event.rawX - downX).toInt()).coerceIn(minW, maxW)
                    params.height = (startH + (event.rawY - downY).toInt()).coerceIn(minH, maxH)
                    binding.root.layoutParams = params
                    true
                }
                else -> false
            }
        }
    }

    fun dismiss() {
        val wasShowing = isShowing
        job?.cancel()
        (binding.root.parent as? FrameLayout)?.removeView(binding.root)
        if (wasShowing) onVisibilityChanged?.invoke(false)
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
