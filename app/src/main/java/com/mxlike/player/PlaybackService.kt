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

    /**
     * 播放状态变化（开始/暂停/停止）时通知前台服务。
     * 服务用它来开关"每秒刷新通知进度"的 ticker——暂停时不空跑，恢复时立刻续上。
     * 由 [PlaybackService] 在 onCreate 注册、onDestroy 置空；不注册时是空操作。
     */
    @Volatile
    var onPlayStateChanged: ((Boolean) -> Unit)? = null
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
    private var tickerRunning = false

    /**
     * 刷新通知栏进度：播放中每秒一次，暂停时放慢到每 5 秒一次。
     *
     * 不再「暂停就完全停掉」——试过那种写法，但从暂停恢复的瞬间 `isPlaying()`
     * 还没变 true，ticker 会立刻自己停掉、再也不醒，通知进度就卡住了。
     * 现在保持常驻、只降频：暂停时唤醒次数降到 1/5，通知也永远是对的。
     */
    private val ticker = object : Runnable {
        override fun run() {
                val engine = currentEngine()
            if (engine == null) {
                tickerRunning = false
                return
            }
            updateSessionState()
            tickerRunning = true
            handler.postDelayed(this, if (engine.isPlaying()) 1000L else 5000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // 引擎一开始播放 / 暂停就立刻刷一次通知；ticker 本体常驻、只降频
        Playback.onPlayStateChanged = { ensureTicker() }
        session = MediaSessionCompat(this, "MxLikePlayback").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    Playback.engine?.play()
                    ensureTicker()
                    updateSessionState()
                }

                override fun onPause() {
                    Playback.pausedByUserInBackground = true
                    Playback.engine?.pause()
                    updateSessionState()
                    stopTicker()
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
        ensureTicker()
    }


    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Playback.onPlayStateChanged = null
        handler.removeCallbacks(ticker)
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    private fun currentEngine(): PlayerEngine? = Playback.engine?.takeIf { !it.isReleased() }

    /** 暂停/停止时停掉 ticker，避免每秒空跑。 */
    private fun stopTicker() {
        tickerRunning = false
        handler.removeCallbacks(ticker)
    }

    /** 需要刷新进度时把 ticker 挂起来；重复调用无副作用。 */
    private fun ensureTicker() {
        if (tickerRunning) return
        tickerRunning = true
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }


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
                        ensureTicker()
                    }
                }
            }
            ACTION_REWIND -> currentEngine()?.let { it.seekTo(it.currentPosition() - 10_000L) }
            ACTION_FORWARD -> currentEngine()?.let { it.seekTo(it.currentPosition() + 10_000L) }
            else -> Unit
        }
        // 只要引擎还在就先把 ticker 踢一下：ticker 自己会在非播放状态停止，
        // 这样「UI 里点暂停→再点播放」也能把进度刷新重新挂起来。
        if (currentEngine() != null) ensureTicker()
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