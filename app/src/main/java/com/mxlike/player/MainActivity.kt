package com.mxlike.player

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : ComponentActivity() {

    private lateinit var settings: AppSettings
    private lateinit var engine: PlayerEngine
    private var inPlayer by mutableStateOf(false)
    private var inPip by mutableStateOf(false)
    private var wasPlayingWhenStopped = false

    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // 忽略不支持持久授权的来源
            }
            startPlayback { engine.openUri(uri) }
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        settings = AppSettings(this)
        Diagnostics.init(this)
        Diagnostics.rows(
            "Settings",
            listOf(
                "decoder" to settings.decoderMode.value.toString(),
                "hdrCompat" to settings.hdrCompat.value.toString(),
                "audioPassthrough" to settings.audioPassthrough.value.toString(),
                "fastSeek" to settings.fastSeek.value.toString(),
                "rememberVideoState" to settings.rememberVideoState.value.toString(),
                "loop" to settings.loopMode.value.toString(),
                "autoLoadSubtitle" to settings.autoLoadSubtitle.value.toString(),
                "screenOrientation" to settings.screenOrientation.value.toString(),
            ),
        )
        engine = PlayerEngine(this, settings)
        Playback.engine = engine

        intent?.data?.let { uri ->
            engine.openUri(uri)
            inPlayer = true
        }

        setContent {
            MxTheme {
                LaunchedEffect(settings.screenOrientation.value) {
                    // Android 12L+ 大屏不允许应用强制方向：请求固定方向会被 letterbox 成一条窄屏，
                    // 所以平板上始终跟随重力，只在手机（sw < 600dp）上应用「锁定横屏/竖屏」。
                    val isLargeScreen = resources.configuration.smallestScreenWidthDp >= 600
                    requestedOrientation = when {
                        isLargeScreen -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                        settings.screenOrientation.value == OrientationMode.SENSOR ->
                            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                        settings.screenOrientation.value == OrientationMode.LANDSCAPE ->
                            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }

                LaunchedEffect(settings.autoEnterPip.value) {
                    runCatching { setPictureInPictureParams(pipParams()) }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    BrowserScreen(
                        engine = engine,
                        settings = settings,
                        onPickFile = { pickVideo.launch(arrayOf("video/*")) },
                        onPlayLocal = { uri, subtitles ->
                            startPlayback { engine.openUri(uri, subtitles) }
                        },
                        onPlaySmb = { url, user, pass, subtitles ->
                            startPlayback { engine.openNetwork(url, user, pass, subtitles) }
                        },
                    )
                    if (inPlayer) {
                        BackHandler {
                            engine.pause()
                            inPlayer = false
                        }
                        PlayerScreen(
                            engine = engine,
                            settings = settings,
                            inPip = inPip,
                            onEnterPip = { enterPip() },
                            onPickFile = { pickVideo.launch(arrayOf("video/*")) },
                            onExit = {
                                engine.pause()
                                inPlayer = false
                            },
                        )
                    }
                }
            }
        }
    }

    private fun startPlayback(action: () -> Unit) {
        action()
        inPlayer = true
        PlaybackService.ensureRunning(this)
        requestNotificationPermissionIfNeeded()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { uri -> startPlayback { engine.openUri(uri) } }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onStart() {
        super.onStart()
        val userPaused = Playback.pausedByUserInBackground
        val shouldPlay = wasPlayingWhenStopped && settings.autoResumeOnForeground.value && !userPaused
        // 从文件选择器/设置/后台回来：surface 可能已被系统回收，先重挂画面再播，
        // 顺序反了就是「黑屏有声音」（加载外挂字幕返回后黑屏就是这个）
        engine.onReturnToForeground(shouldPlay)
        wasPlayingWhenStopped = false
        Playback.pausedByUserInBackground = false
    }

    private fun hideSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onStop() {
        wasPlayingWhenStopped = engine.isPlaying()
        // 默认关：切后台就暂停（保持旧行为）；打开「切后台继续播放」则交给通知栏控制
        if (!settings.backgroundPlayback.value) {
            engine.pause()
        }
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        Playback.engine = null
        engine.release()
        PlaybackService.stop(this)
    }

    // ---------- 画中画 ----------

    private fun pipParams(): PictureInPictureParams {
        val view = window.decorView
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setSourceRectHint(android.graphics.Rect(0, 0, view.width, view.height))
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(settings.autoEnterPip.value)
        }
        return builder.build()
    }

    private fun enterPip() {
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    /** 按 Home / 切走时：开了「自动进小窗」且正在播放，就进 PiP。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (settings.autoEnterPip.value && inPlayer && !inPip && engine.isPlaying()) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }
}
