package com.moyue.reader.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.moyue.reader.R
import com.moyue.reader.ReaderActivity

/**
 * 轻量前台朗读服务：
 * 在锁屏与通知栏提供暂停/继续/停止控制，并防止息屏听书时系统强杀后台进程。
 */
class TtsService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                actionListener?.onTogglePause()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                actionListener?.onStopTts()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "墨阅朗读" }
                val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
                val playing = intent.getBooleanExtra(EXTRA_PLAYING, true)
                val bookId = intent.getStringExtra(EXTRA_BOOK_ID).orEmpty()
                ensureChannel()
                val notification = buildNotification(title, subtitle, playing, bookId)
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIF_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        )
                    } else {
                        startForeground(NOTIF_ID, notification)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    internal fun updateNotificationInPlace(title: String, subtitle: String, playing: Boolean, bookId: String) {
        ensureChannel()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            nm.notify(NOTIF_ID, buildNotification(title, subtitle, playing, bookId))
        }
    }

    override fun onDestroy() {
        if (runningInstance === this) runningInstance = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "墨阅语音朗读",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "听书播放状态与锁屏快捷控制"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        title: String,
        subtitle: String,
        playing: Boolean,
        bookId: String
    ): Notification {
        val openIntent = Intent(this, ReaderActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (bookId.isNotBlank()) putExtra("bookId", bookId)
        }
        val contentPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePi = PendingIntent.getService(
            this, 1,
            Intent(this, TtsService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 2,
            Intent(this, TtsService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tts)
            .setContentTitle(title)
            .setContentText(subtitle.ifBlank { if (playing) "正在朗读…" else "已暂停" })
            .setContentIntent(contentPi)
            .setOngoing(playing)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (playing) "暂停" else "继续",
                togglePi
            )
            .addAction(R.drawable.ic_stop, "停止", stopPi)
            .build()
    }

    interface ActionListener {
        fun onTogglePause()
        fun onStopTts()
    }

    companion object {
        private const val CHANNEL_ID = "moyue_tts_channel"
        private const val NOTIF_ID = 4102
        const val ACTION_UPDATE = "com.moyue.reader.tts.UPDATE"
        const val ACTION_TOGGLE = "com.moyue.reader.tts.TOGGLE"
        const val ACTION_STOP = "com.moyue.reader.tts.STOP"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUBTITLE = "subtitle"
        const val EXTRA_PLAYING = "playing"
        const val EXTRA_BOOK_ID = "bookId"

        @Volatile
        var actionListener: ActionListener? = null

        @Volatile
        private var runningInstance: TtsService? = null

        fun update(context: Context, title: String, subtitle: String, playing: Boolean, bookId: String) {
            val existing = runningInstance
            if (existing != null) {
                existing.updateNotificationInPlace(title.ifBlank { "墨阅朗读" }, subtitle, playing, bookId)
                return
            }
            runCatching {
                val intent = Intent(context, TtsService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_SUBTITLE, subtitle)
                    putExtra(EXTRA_PLAYING, playing)
                    putExtra(EXTRA_BOOK_ID, bookId)
                }
                context.startForegroundService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, TtsService::class.java))
            }
        }
    }
}
