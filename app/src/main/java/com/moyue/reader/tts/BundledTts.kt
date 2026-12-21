package com.moyue.reader.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 完全离线的中文 VITS 朗读引擎（sherpa-onnx）。
 * 不依赖系统 TTS，不联网；音频通过 AudioTrack 边合成边播放，
 * 所有 UI 回调统一切换回主线程，并正确管理音频焦点。
 */
class BundledTts(
    context: Context,
    private val onReady: (Boolean) -> Unit,
    private val onFinished: () -> Unit,
    private val onError: (String) -> Unit,
    private val onFocusLost: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var tts: OfflineTts? = null
    @Volatile
    private var player: AudioTrack? = null
    private val stopRequested = AtomicBoolean(false)
    private var speakerId = 0
    private val generation = AtomicInteger(0)

    @Volatile
    var ready: Boolean = false
        private set

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            stop()
            mainHandler.post { onFocusLost() }
        }
    }

    fun init() {
        Thread({
            runCatching { load() }
                .onFailure {
                    Log.e(TAG, "load failed", it)
                    ready = false
                    mainHandler.post {
                        onReady(false)
                        onError(it.message ?: "内置语音模型加载失败")
                    }
                }
        }, "moyue-tts-loader").start()
    }

    private fun load() {
        val am = appContext.assets
        val vits = OfflineTtsVitsModelConfig().apply {
            model = MODEL
            tokens = TOKENS
            lexicon = LEXICON
            lengthScale = 0.88f
            noiseScale = 0.70f
            noiseScaleW = 0.85f
        }
        val modelConfig = OfflineTtsModelConfig().apply {
            this.vits = vits
            numThreads = 2
            debug = false
        }
        val config = OfflineTtsConfig().apply {
            model = modelConfig
            ruleFsts = RULES
            maxNumSentences = 2
        }
        val engine = OfflineTts(am, config)
        tts = engine
        speakerId = 0
        ready = true
        Log.i(TAG, "loaded: ${engine.sampleRate()} Hz, ${engine.numSpeakers()} speakers")
        mainHandler.post { onReady(true) }
    }

    fun speak(text: String, speed: Float) {
        val engine = tts
        if (!ready || engine == null || text.isBlank()) return
        val clean = normalize(text)
        if (clean.isBlank()) return
        stopInternal()
        stopRequested.set(false)
        requestAudioFocus()
        val current = generation.incrementAndGet()
        Thread({
            synthAndPlay(engine, clean, speed.coerceIn(0.5f, 2.0f), current)
        }, "moyue-tts-speak").start()
    }

    private fun normalize(text: String): String {
        return text
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex(" {2,}"), " ")
            .trim()
    }

    private fun synthAndPlay(engine: OfflineTts, text: String, speed: Float, token: Int) {
        val sampleRate = engine.sampleRate()
        val trackRef = AtomicReference<AudioTrack?>(null)
        val frames = AtomicInteger(0)
        try {
            val callback: (FloatArray) -> Int = fun(samples: FloatArray): Int {
                if (stopRequested.get() || token != generation.get()) return 0
                if (samples.isEmpty()) return 1
                var track = trackRef.get()
                if (track == null) {
                    track = createTrack(sampleRate)
                    if (track == null) return 0
                    trackRef.set(track)
                    player = track
                    track.play()
                }
                val pcm = floatsToPcm16(samples)
                track.write(pcm, 0, pcm.size)
                frames.addAndGet(samples.size)
                return 1
            }
            val audio: GeneratedAudio? = engine.generateWithCallback(text, speakerId, speed, callback)
            val track = trackRef.get()
            if (track != null) {
                drainAndRelease(track, frames.get(), sampleRate)
                if (player === track) player = null
            }
            if (!stopRequested.get() && token == generation.get() && audio != null) {
                mainHandler.post { onFinished() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "speak failed", e)
            trackRef.get()?.let { releaseQuietly(it) }
            player = null
            if (token == generation.get() && !stopRequested.get()) {
                mainHandler.post { onError(e.message ?: "朗读失败") }
            }
        }
    }

    fun stop() {
        generation.incrementAndGet()
        stopRequested.set(true)
        stopInternal()
        abandonAudioFocus()
    }

    private fun stopInternal() {
        val track = player ?: return
        player = null
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
            track.flush()
        }
        releaseQuietly(track)
    }

    fun shutdown() {
        generation.incrementAndGet()
        stopRequested.set(true)
        stopInternal()
        abandonAudioFocus()
        runCatching { tts?.release() }
        tts = null
        ready = false
    }

    private fun requestAudioFocus() {
        runCatching {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req)
        }
    }

    private fun abandonAudioFocus() {
        runCatching {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }

    private fun createTrack(sampleRate: Int): AudioTrack? {
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).let { if (it > 0) it else sampleRate / 2 }
        return runCatching {
            AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
                maxOf(minBuffer, sampleRate / 2),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
        }.getOrNull()
    }

    private fun drainAndRelease(track: AudioTrack, totalFrames: Int, sampleRate: Int) {
        if (totalFrames <= 0) {
            releaseQuietly(track)
            return
        }
        val deadline = System.currentTimeMillis() +
            ((totalFrames.toDouble() / sampleRate) * 1000).toLong() + 1500L
        while (System.currentTimeMillis() < deadline) {
            if (stopRequested.get()) break
            if (track.playbackHeadPosition >= totalFrames) break
            runCatching { Thread.sleep(20) }
        }
        runCatching { track.stop() }
        releaseQuietly(track)
    }

    private fun releaseQuietly(track: AudioTrack) {
        runCatching { track.release() }
    }

    private fun floatsToPcm16(samples: FloatArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = (samples[i] * 32767f).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    companion object {
        private const val TAG = "BundledTts"
        private const val DIR = "tts"
        private const val MODEL = "$DIR/model.onnx"
        private const val TOKENS = "$DIR/tokens.txt"
        private const val LEXICON = "$DIR/lexicon.txt"
        private const val RULES = "$DIR/date.fst,$DIR/number.fst,$DIR/phone.fst,$DIR/new_heteronym.fst"
        const val ENGINE_NAME = "内置离线语音 · fanchen-C"
    }
}
