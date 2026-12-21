package com.moyue.reader.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class TtsController(
    context: Context,
    private val onReady: (Boolean) -> Unit,
    private val onFinished: () -> Unit
) : TextToSpeech.OnInitListener {

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private var pendingText: String? = null
    private var pendingSpeed = 1.0f
    private var lastUtterance: String? = null

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        val engine = tts
        if (ready && engine != null) {
            val result = engine.setLanguage(Locale.CHINA)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.getDefault())
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    if (utteranceId != null && utteranceId == lastUtterance) {
                        main.post { onFinished() }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId != null && utteranceId == lastUtterance) {
                        main.post { onFinished() }
                    }
                }
            })
            pendingText?.let {
                val speed = pendingSpeed
                pendingText = null
                speak(it, speed)
            }
        }
        main.post { onReady(ready) }
    }

    fun isReady(): Boolean = ready

    fun speak(text: String, speed: Float) {
        if (!ready) {
            pendingText = text
            pendingSpeed = speed
            return
        }
        val engine = tts ?: return
        engine.stop()
        val chunks = split(text)
        if (chunks.isEmpty()) {
            onFinished()
            return
        }
        engine.setSpeechRate(speed.coerceIn(0.5f, 2.2f))
        lastUtterance = "moyue-${System.currentTimeMillis()}-${chunks.size - 1}"
        for ((index, chunk) in chunks.withIndex()) {
            val id = if (index == chunks.size - 1) lastUtterance!! else "moyue-part-$index-${System.currentTimeMillis()}"
            engine.speak(chunk, TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    fun stop() {
        pendingText = null
        lastUtterance = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun split(text: String): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()
        val max = 2800
        if (clean.length <= max) return listOf(clean)
        val out = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = minOf(clean.length, start + max)
            if (end < clean.length) {
                val boundary = clean.lastIndexOfAny(charArrayOf('。', '！', '？', '.', '!', '?', '；', ';', '\n'), end)
                if (boundary > start + max / 2) end = boundary + 1
            }
            out.add(clean.substring(start, end).trim())
            start = end
        }
        return out.filter { it.isNotBlank() }
    }
}
