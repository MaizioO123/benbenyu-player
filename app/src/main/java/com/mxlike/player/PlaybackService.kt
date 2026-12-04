package com.mxlike.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat

/** 播放引擎的全局持有者：Activity 创建，Service 借用；Activity 销毁时置空。 */
object Playback {
    var engine: PlayerEngine? = null

    /** 用户在后台（通知栏/锁屏）主动暂停过：回到前台时不要自动续播。 */
    var pausedByUserInBackground = false
}

/**
 * 前台媒体服务：只负责 MediaSession（通知栏 / 锁屏 / 耳机线控）与前台通知。
 *
 * 引擎仍然由 Activity 持有——这是刻意的简化：
 * 「切后台继续播放」默认是关的，所以不需要真正的后台引擎；只要系统不杀进程，
 * 通知栏就能控制当前播放。代价是进程被回收后无法从通知恢复播放（会在报告里注明）。
 */
class PlaybackService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var session: MediaSessionCompat? = null
    private var lastSignature: String = ""

    private val ticker = object : Runnable {
        override fun run() {
            updateSessionState()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        session = MediaSessionCompat(this, "MxLikePlayback").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    Playback.engine?.play()
                    updateSessionState()
                }

                override fun onPause() {
                    Playback.pausedByUserInBackground = true
                    Playback.engine?.pause()
                    updateSessionState()
                }

                override fun onSeekTo(pos: Long) {
                    Playback.engine?.seekTo(pos)
                    updateSessionState()
                }

                override fun onFastForward() {
                    Playback.engine?.let { it.seekTo(it.currentPosition() + 10_000L) }
                    updateSessionState()
                }

                override fun onRewind() {
                    Playback.engine?.let { it.seekTo(it.currentPosition() - 10_000L) }
                    updateSessionState()
                }

                override fun onStop() {
                    Playback.engine?.pause()
                    updateSessionState()
                }
            })
            isActive = true
        }
        handler.post(ticker)
    }


    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    private fun currentEngine(): PlayerEngine? = Playback.engine?.takeIf { !it.isReleased() }

    private fun updateSessionState() {
        val engine = currentEngine() ?: return
        val playing = engine.isPlaying()
        val position = engine.currentPosition()
        val duration = engine.duration()

        val state = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_SEEK_TO or
                    PlaybackStateCompat.ACTION_FAST_FORWARD or
                    PlaybackStateCompat.ACTION_REWIND
            )
            .setState(
                if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                position,
                engine.speed,
            )
            .build()
        session?.setPlaybackState(state)
        session?.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, engine.title)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                .build()
        )

        // 只在内容变化时重建通知，避免每秒刷一次
        val signature = "$playing|${engine.title}|$position|$duration"
        if (signature != lastSignature) {
            lastSignature = signature
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val engine = currentEngine()
        val playing = engine?.isPlaying() == true
        val title = engine?.title?.takeIf { it.isNotBlank() } ?: "MxLike"
        val duration = engine?.duration() ?: 0L
        val position = engine?.currentPosition() ?: 0L

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_play)
            .setContentTitle(title)
            .setContentText(if (duration > 0) "${formatDuration(position)} / ${formatDuration(duration)}" else "")
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .addAction(
                if (playing) R.drawable.ic_stat_pause else R.drawable.ic_stat_play,
                if (playing) "暂停" else "播放",
                serviceAction(ACTION_TOGGLE),
            )
            .addAction(R.drawable.ic_stat_rewind, "后退 10 秒", serviceAction(ACTION_REWIND))
            .addAction(R.drawable.ic_stat_forward, "前进 10 秒", serviceAction(ACTION_FORWARD))

        builder.setStyle(
            MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0, 1, 2)
        )
        return builder.build()
    }

    private fun serviceAction(action: String): PendingIntent = PendingIntent.getService(
        this,
        action.hashCode(),
        Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "播放控制", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                description = "媒体播放控制"
            }
        )
    }

    /** 按钮点击走这里（不经 MediaSession，少一层状态耦合）。 */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        when (intent?.action) {
            ACTION_TOGGLE -> {
                currentEngine()?.let {
                    if (it.isPlaying()) {
                        Playback.pausedByUserInBackground = true
                        it.pause()
                    } else {
                        Playback.pausedByUserInBackground = false
                        it.play()
                    }
                }
            }
            ACTION_REWIND -> currentEngine()?.let { it.seekTo(it.currentPosition() - 10_000L) }
            ACTION_FORWARD -> currentEngine()?.let { it.seekTo(it.currentPosition() + 10_000L) }
            else -> Unit
        }
        updateSessionState()
        return START_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_TOGGLE = "com.mxlike.player.TOGGLE"
        private const val ACTION_REWIND = "com.mxlike.player.REWIND"
        private const val ACTION_FORWARD = "com.mxlike.player.FORWARD"

        fun ensureRunning(context: Context) {
            val intent = Intent(context, PlaybackService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                runCatching { context.startService(intent) }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
        }
    }
}
