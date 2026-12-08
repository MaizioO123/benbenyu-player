package com.mxlike.player

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.widget.Toast
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Speed
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MxTheme(content: @Composable () -> Unit) {
    // 蓝色主色 + 蓝色容器：不写这些的话，选中态（FilterChip / 开关）会退回 Material3
    // 默认的紫灰调色板（secondaryContainer = #4A4458），跟蓝色主色混搭很怪异。
    val scheme = darkColorScheme(
        primary = Color(0xFF29B6F6),
        onPrimary = Color(0xFF00232E),
        primaryContainer = Color(0xFF0E3A4C),
        onPrimaryContainer = Color(0xFFB9E4F7),
        inversePrimary = Color(0xFF00668A),
        secondary = Color(0xFF29B6F6),
        onSecondary = Color(0xFF00232E),
        secondaryContainer = Color(0xFF0E3A4C),
        onSecondaryContainer = Color(0xFFB9E4F7),
        tertiary = Color(0xFF29B6F6),
        onTertiary = Color(0xFF00232E),
        background = Color.Black,
        onBackground = Color(0xFFE3E8EF),
        surface = Color(0xFF111111),
        onSurface = Color(0xFFE3E8EF),
        surfaceVariant = Color(0xFF1A1F24),
        onSurfaceVariant = Color(0xFF9AA5B1),
        surfaceTint = Color(0xFF29B6F6),
        outline = Color(0xFF3A4147),
        outlineVariant = Color(0xFF262B31),
        error = Color(0xFFFF6B6B),
        onError = Color(0xFF2A0000),
    )
    MaterialTheme(colorScheme = scheme) {
        // 没有 Surface 时 LocalContentColor 默认是黑色，黑底上文字/图标会"消失"
        androidx.compose.material3.Surface(
            color = scheme.background,
            contentColor = scheme.onBackground,
            content = content,
        )
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * 亮度手势的下限。
 *
 * 以前写死 0.05（5%），比很多设备的真实下限高，往暗处拖会顶在 5% 下不去。
 * 0f 表示交给系统的最低背光（不是息屏），MX 那边也是让用户能一直拖到最暗。
 * 注：试过读 config_screenBrightnessSettingMinimumFloat，`TypedValue.getFloat()`
 * 在 float 型 dimen 上拿到的是无效值（实测 raw=-2.0），所以直接放开到 0 更可靠。
 */
private const val MIN_BRIGHTNESS = 0f

/** 屏幕顶部这一条不响应亮度/音量手势，留给系统下拉通知栏（≈状态栏 + 余量）。 */
private val TOP_GESTURE_EXCLUSION = 84.dp

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val total = ms / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

@Composable
fun PlayerScreen(
    engine: PlayerEngine,
    settings: AppSettings,
    inPip: Boolean = false,
    onEnterPip: () -> Unit = {},
    onPickFile: () -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(settings.volumeBoost.value) {
        engine.applyVolumeBoost()
    }
    val recentStore = remember { RecentStore(context) }
    val activity = remember(context) { context.findActivity() }
    val audio = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    val hasMedia = engine.hasMedia
    val speed = engine.speed

    var controlsVisible by remember { mutableStateOf(true) }
    // 最后一次触摸控制条/进度条的时间（elapsedRealtime）。自动隐藏只看它，
    // 不再依赖 Compose 的重组时机——之前按 key 重启计时器时，拖动进度条那几帧
    // 会漏掉重启，导致松手后很快就收起。
    var lastTouchAt by remember { mutableLongStateOf(0L) }
    fun touchControls() {
        lastTouchAt = android.os.SystemClock.elapsedRealtime()
    }
    var isPlaying by remember { mutableStateOf(false) }
    var duration by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }
    var hint by remember { mutableStateOf<String?>(null) }
    var speedBeforePress by remember { mutableFloatStateOf(1f) }
    var longPressActive by remember { mutableStateOf(false) }

    var showNetDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var netUrl by remember { mutableStateOf(engine.lastServer) }
    var netUser by remember { mutableStateOf(engine.lastUser) }
    var netPass by remember { mutableStateOf(engine.savedPassword) }

    var menu by remember { mutableIntStateOf(0) }
    var showInfo by remember { mutableStateOf(false) }
    var showPlaylist by remember { mutableStateOf(false) }

    // 「选同目录字幕（NAS）」：列出当前 NAS 目录里的字幕文件
    val uiScope = rememberCoroutineScope()
    var showNearbySubs by remember { mutableStateOf(false) }
    var nearbySubsLoading by remember { mutableStateOf(false) }
    var nearbySubs by remember { mutableStateOf<List<PlayerEngine.NearbySubtitle>>(emptyList()) }

    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // 忽略
            }
            engine.addExternalSubtitle(uri)
        }
        menu = 0
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // 忽略不支持持久授权的来源
            }
            engine.addExternalAudio(uri)
        }
        menu = 0
    }

    var dragMode by remember { mutableIntStateOf(0) }
    /** 这次拖动从顶部条起手：整段让给系统通知栏 */
    var dragAtTopEdge by remember { mutableStateOf(false) }
    var dragSideLeft by remember { mutableStateOf(true) }
    var brightnessSide by remember { mutableStateOf(true) }
    var totalDx by remember { mutableFloatStateOf(0f) }
    var totalDy by remember { mutableFloatStateOf(0f) }
    var seekStart by remember { mutableLongStateOf(0L) }
    var seekTarget by remember { mutableLongStateOf(0L) }
    var startBrightness by remember { mutableFloatStateOf(0.5f) }
    var startVolume by remember { mutableIntStateOf(0) }
    var startEffective by remember { mutableFloatStateOf(100f) }

    LaunchedEffect(engine) {
        while (true) {
            if (!scrubbing) {
                position = engine.currentPosition()
                duration = engine.duration()
            }
            isPlaying = engine.isPlaying()
            delay(400)
        }
    }

    // 播放中「无操作」到点自动隐藏控制条；暂停、菜单打开、拖动进度条时不隐藏。
    // 计时按 lastTouchAt 判断：任何触摸（含点/拖进度条、点按钮）都会把它推后。
    val hideMs = settings.controlsHide.value.ms
    LaunchedEffect(controlsVisible, isPlaying, menu, scrubbing, hideMs) {
        if (!controlsVisible || !isPlaying || menu != 0 || hideMs <= 0) return@LaunchedEffect
        while (true) {
            delay(150)
            if (scrubbing || menu != 0 || !isPlaying) continue
            val idle = android.os.SystemClock.elapsedRealtime() - lastTouchAt
            if (idle >= hideMs) {
                controlsVisible = false
                Diagnostics.log("UI", "控制条自动隐藏（配置 " + hideMs + "ms，实际空闲 " + idle + "ms）")
                break
            }
        }
    }

    // 控制条刚出现也算一次触摸，从这里开始计时
    LaunchedEffect(controlsVisible) {
        if (controlsVisible) touchControls()
    }

    // 打开任何菜单时保持控制条可见
    LaunchedEffect(menu) {
        if (menu != 0) {
            controlsVisible = true
            touchControls()
        }
    }

    LaunchedEffect(hint) {
        if (hint != null) {
            delay(900)
            hint = null
        }
    }

    LaunchedEffect(settings.audioDelayMs.value, settings.audioDelayOnBluetoothOnly.value) {
        engine.reapplyAudioDelay()
    }

    LaunchedEffect(engine.notice) {
        if (engine.notice != null) {
            delay(1500)
            engine.notice = null
        }
    }

    // 只在该亮屏的时候亮：播放中，或用户开了「暂停时保持亮屏」
    DisposableEffect(isPlaying, settings.keepScreenOnWhenPaused.value) {
        val window = activity?.window
        val keep = isPlaying || settings.keepScreenOnWhenPaused.value
        if (keep) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // 记住亮度：进播放页时套用上次手势调好的亮度（MX 也是所有视频共用一份）
    LaunchedEffect(Unit) {
        val window = activity?.window ?: return@LaunchedEffect
        val saved = settings.savedBrightness.value
        if (settings.rememberBrightness.value && saved in 0f..1f) {
            val lp = window.attributes
            lp.screenBrightness = saved
            window.attributes = lp
            Diagnostics.log("Bright", "应用记忆亮度=" + (saved * 100).toInt() + "%")
        }
    }

    // 离开播放页时把窗口亮度还原给系统（亮度手势只该在播放页生效）。
    // 播放页和列表页在同一个 Activity 里，不还原的话退出去整个 App 都是暗的。
    // MX 在退出时也是这么做的：C4557vs.h(getWindow(), -1.0f)
    DisposableEffect(Unit) {
        val window = activity?.window
        onDispose {
            if (window != null) {
                val before = window.attributes.screenBrightness
                val lp = window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
                Diagnostics.log(
                    "Bright",
                    "退出播放页，窗口亮度 " + before + " → -1（还给系统）",
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {

        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).apply {
                    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            engine.attach(this@apply)
                        }

                        override fun onViewDetachedFromWindow(v: View) {
                            engine.detach()
                        }
                    })
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { engine.onSurfaceResized() },
        )

        // 续播定位还没落定时盖住画面：有些容器忽略 :start-time，会先播片头再补 seek，
        // 用户看到的就是"开头闪一下"。盖 0.2~2 秒比看到片头好。
        if (engine.resumeMask) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black))
        }

        if (hasMedia) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                controlsVisible = !controlsVisible
                                touchControls()
                            },
                            onDoubleTap = { offset ->
                                val w = size.width.toFloat()
                                when {
                                    offset.x < w / 3f -> {
                                        engine.seekTo(engine.currentPosition() - settings.doubleTapSeconds.value * 1000L)
                                        hint = "-${settings.doubleTapSeconds.value} 秒"
                                    }
                                    offset.x > w * 2f / 3f -> {
                                        engine.seekTo(engine.currentPosition() + settings.doubleTapSeconds.value * 1000L)
                                        hint = "+${settings.doubleTapSeconds.value} 秒"
                                    }
                                    else -> {
                                        engine.playPause()
                                        controlsVisible = true
                                        touchControls()
                                    }
                                }
                            },
                            onLongPress = {
                                touchControls()
                                speedBeforePress = engine.speed
                                longPressActive = true
                                engine.setSpeed(settings.longPressSpeed.value)
                                hint = String.format("%.1fx 加速中", settings.longPressSpeed.value)
                            },
                            onPress = {
                                tryAwaitRelease()
                                // 只有真的触发过长按才恢复，否则普通点按会把用户设定的倍速改掉
                                if (longPressActive) {
                                    engine.setSpeed(speedBeforePress)
                                    longPressActive = false
                                }
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                              onDragStart = { offset ->
                                  totalDx = 0f
                                  totalDy = 0f
                                  dragMode = 0
                                  // 从顶部条起手：整段手势让给系统通知栏，不调亮度/音量、也不跳转
                                  val topLimitPx = with(density) { TOP_GESTURE_EXCLUSION.toPx() }
                                                                    dragAtTopEdge = offset.y < topLimitPx
                                  if (dragAtTopEdge) return@detectDragGestures
                                dragSideLeft = offset.x < size.width / 2f
                                brightnessSide = if (settings.swapGestureSides.value) {
                                    !dragSideLeft
                                } else {
                                    dragSideLeft
                                }
                                seekStart = engine.currentPosition()
                                seekTarget = seekStart
                                val current = activity?.window?.attributes?.screenBrightness ?: -1f
                                startBrightness = if (current >= 0f) {
                                    current
                                } else {
                                    val system = runCatching {
                                        Settings.System.getInt(
                                            context.contentResolver,
                                            Settings.System.SCREEN_BRIGHTNESS,
                                        )
                                    }.getOrDefault(128)
                                    (system / 255f).coerceIn(MIN_BRIGHTNESS, 1f)
                                }
                                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                                val maxV = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                startEffective = if (settings.volumeBoost.value > 100 && startVolume >= maxV) {
                                    settings.volumeBoost.value.toFloat()
                                } else {
                                    startVolume * 100f / maxV
                                }
                            },
 onDrag = { change, delta ->
 if (dragAtTopEdge) return@detectDragGestures
 change.consume()
                                totalDx += delta.x
                                totalDy += delta.y
                                if (dragMode == 0 && (abs(totalDx) > 20f || abs(totalDy) > 20f)) {
                                    dragMode = when {
                                        abs(totalDx) > abs(totalDy) -> 1
                                        brightnessSide -> 2
                                        else -> 3
                                    }
                                }
                                when (dragMode) {
                                    1 -> {
                                        val w = size.width.toFloat().coerceAtLeast(1f)
                                        val deltaMs = (totalDx / w) * (settings.seekSecondsPerScreen.value * 1000f)
                                        seekTarget = (seekStart + deltaMs.toLong())
                                            .coerceIn(0L, duration.coerceAtLeast(1L))
                                        hint = "${formatTime(seekTarget)} / ${formatTime(duration)}"
                                    }
                                    2 -> {
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        val value = (startBrightness - totalDy / h)
                                            .coerceIn(MIN_BRIGHTNESS, 1f)
                                        val window = activity?.window
                                        if (window != null) {
                                            val lp = window.attributes
                                            lp.screenBrightness = value
                                            window.attributes = lp
                                            hint = "亮度 ${(value * 100).toInt()}%"
                                        }
                                    }
                                    3 -> {
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        val max = audio
                                            .getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                            .coerceAtLeast(1)
                                        // 0-100 走系统音量，100-200 走音量增强，一条手势覆盖
                                        val target = (startEffective - (totalDy / h) * 200f)
                                            .coerceIn(0f, 200f)
                                        if (target <= 100f) {
                                            val sv = (target / 100f * max).roundToInt().coerceIn(0, max)
                                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, sv, 0)
                                            if (settings.volumeBoost.value != 100) {
                                                settings.volumeBoost.set(100)
                                                engine.applyVolumeBoost()
                                            }
                                        } else {
                                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
                                            val boost = target.roundToInt().coerceIn(100, 200)
                                            if (settings.volumeBoost.value != boost) {
                                                settings.volumeBoost.set(boost)
                                                engine.applyVolumeBoost()
                                            }
                                        }
                                        val shown = target.roundToInt()
                                        hint = if (shown <= 100) {
                                            "音量 ${shown}%"
                                        } else {
                                            "音量 ${shown}%（增强）"
                                        }
                                    }
                                }
                            },
                              onDragEnd = {
                                  dragAtTopEdge = false
                                if (dragMode == 1) engine.seekTo(seekTarget)
                                if (dragMode == 2) {
                                    val final = activity?.window?.attributes?.screenBrightness ?: -1f
                                    if (settings.rememberBrightness.value && final in 0f..1f) {
                                        settings.savedBrightness.set(final)
                                        Diagnostics.log(
                                            "Bright",
                                            "记住亮度=" + (final * 100).toInt() + "%（后续视频沿用）",
                                        )
                                    }
                                    Diagnostics.log(
                                        "Bright",
                                        "拖动结束，窗口亮度=" + final +
                                            "（" + (final * 100).toInt() + "%）",
                                    )
                                }
                                dragMode = 0
                            },
                            onDragCancel = { dragMode = 0; dragAtTopEdge = false },
                        )
                    }
            )
        }

        if (hasMedia && controlsVisible && !inPip) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onPickFile) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "打开文件", tint = Color.White)
                }
                IconButton(onClick = { showNetDialog = true }) {
                    Icon(Icons.Filled.Lan, contentDescription = "网络串流", tint = Color.White)
                }
                Text(
                    text = engine.title,
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = {
                    engine.captureScreenshot { msg ->
                        runCatching { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
                    }
                }) {
                    Icon(Icons.Filled.PhotoCamera, contentDescription = "截图", tint = Color.White)
                }
                IconButton(onClick = { showPlaylist = true }) {
                    Icon(
                        Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = "播放列表",
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { showInfo = true }) {
                    Icon(Icons.Filled.Info, contentDescription = "视频信息", tint = Color.White)
                }
                IconButton(onClick = onEnterPip) {
                    Icon(
                        Icons.Filled.PictureInPictureAlt,
                        contentDescription = "画中画",
                        tint = Color.White,
                    )
                }
                IconButton(onClick = onExit) {
                    Icon(Icons.Filled.Close, contentDescription = "退出", tint = Color.White)
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatTime(position), color = Color.White, fontSize = 12.sp)
                    Slider(
                        value = if (scrubbing) {
                            scrubFraction
                        } else {
                            (position.toFloat() / duration.coerceAtLeast(1L).toFloat())
                                .coerceIn(0f, 1f)
                        },
                        onValueChange = {
                            touchControls()          // 一碰就开始算
                            scrubbing = true
                            scrubFraction = it
                        },
                        onValueChangeFinished = {
                            engine.seekTo((scrubFraction * duration).toLong())
                            scrubbing = false
                            touchControls()          // 松手后再给一整段等待时间
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF29B6F6),
                            activeTrackColor = Color(0xFF29B6F6),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                    )
                    Text(formatTime(duration), color = Color.White, fontSize = 12.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        engine.seekTo(engine.currentPosition() - settings.doubleTapSeconds.value * 1000L)
                    }) {
                        Icon(Icons.Filled.Replay10, contentDescription = "后退 10 秒", tint = Color.White)
                    }
                    IconButton(
                        onClick = { engine.playPause() },
                        modifier = Modifier.size(56.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = "播放/暂停",
                            tint = Color.White,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    IconButton(onClick = { engine.seekTo(engine.currentPosition() + settings.doubleTapSeconds.value * 1000L) }) {
                        Icon(Icons.Filled.Forward10, contentDescription = "前进 10 秒", tint = Color.White)
                    }
                    if (engine.hasNext) {
                        IconButton(onClick = { engine.playNext() }) {
                            Icon(Icons.Filled.SkipNext, contentDescription = "下一集", tint = Color.White)
                        }
                    }
                    IconButton(onClick = { showSpeedDialog = true }) {
                        Icon(Icons.Filled.Speed, contentDescription = "倍速", tint = Color.White)
                    }
                    Text(
                        text = "%.2fx".format(speed),
                        color = Color.White,
                        fontSize = 12.sp,
                    )
                    TextButton(
                        onClick = {
                            val msg = engine.cycleAbLoop()
                            runCatching { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Text(
                            text = if (engine.abActive) "A-B✓" else "A-B",
                            fontSize = 11.sp,
                            color = if (engine.abActive) Color(0xFF29B6F6) else Color.White,
                        )
                    }
                    IconButton(onClick = { menu = 1 }) {
                        Icon(Icons.Filled.AspectRatio, contentDescription = "画面比例", tint = Color.White)
                    }
                    IconButton(onClick = { menu = 2 }) {
                        Icon(Icons.Filled.Audiotrack, contentDescription = "音轨", tint = Color.White)
                    }
                    IconButton(onClick = { menu = 3 }) {
                        Icon(Icons.Filled.Subtitles, contentDescription = "字幕", tint = Color.White)
                    }
                }
            }
        }

        if (!inPip) (hint ?: engine.notice)?.let { text ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (!inPip) engine.errorMessage?.let { message ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp)
                    .background(Color(0xCC7F1D1D), RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(text = message, color = Color.White, fontSize = 13.sp)
            }
        }

        if (!hasMedia) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "MxLike",
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "libVLC 内核 · MX 风格手势 · v${BuildConfig.VERSION_NAME}",
                    color = Color(0xFF9E9E9E),
                    fontSize = 13.sp,
                )
                Spacer(modifier = Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onPickFile) {
                        Text("选择视频")
                    }
                    Button(onClick = { showNetDialog = true }) {
                        Text("网络播放")
                    }
                }
            }
        }

        if (showNetDialog) {
            AlertDialog(
                onDismissRequest = { showNetDialog = false },
                title = { Text("网络播放") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = netUrl,
                            onValueChange = { netUrl = it },
                            label = { Text("地址") },
                            placeholder = { Text("http://192.168.1.10:8080/movie.mkv") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "支持 smb:// · http(s):// · .m3u8 · rtsp:// · ftp:// · sftp:// · mms://\n" +
                                "填视频或直播流的完整地址即可，这里不做目录浏览",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = netUser,
                            onValueChange = { netUser = it },
                            label = { Text("用户名（SMB/HTTP 认证用，可留空）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = netPass,
                            onValueChange = { netPass = it },
                            label = { Text("密码（SMB 会加密记住；HTTP 只用于本次）") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        engine.openNetwork(netUrl, netUser, netPass)
                        showNetDialog = false
                    }) {
                        Text("播放")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showNetDialog = false }) {
                        Text("取消")
                    }
                },
            )
        }

        if (showSpeedDialog) {
            AlertDialog(
                onDismissRequest = { showSpeedDialog = false },
                title = { Text("播放速度") },
                text = {
                    Column {
                        Text(
                            text = "%.2fx".format(engine.speed),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Slider(
                            value = engine.speed.coerceIn(0.25f, 4f),
                            onValueChange = { engine.setSpeed((it * 100).roundToInt() / 100f) },
                            valueRange = 0.25f..4f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFF29B6F6),
                                activeTrackColor = Color(0xFF29B6F6),
                            ),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f).forEach { preset ->
                                TextButton(onClick = { engine.setSpeed(preset) }) {
                                    Text("%.2fx".format(preset), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSpeedDialog = false }) { Text("完成") }
                },
            )
        }

        if (showPlaylist) {
            AlertDialog(
                onDismissRequest = { showPlaylist = false },
                containerColor = Color(0xFF16181D),
                titleContentColor = Color.White,
                textContentColor = Color(0xFFE3E8EF),
                title = { Text("播放列表", fontSize = 18.sp) },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (engine.playlist.size >= 2) {
                            val seriesCount = Playlist.seriesOf(
                                Entry(
                                    name = engine.title,
                                    path = "",
                                    isDir = false,
                                    size = 0L,
                                ),
                                engine.playlist.map {
                                    Entry(name = it.title, path = it.path, isDir = false, size = 0L)
                                },
                            ).size
                            Text(
                                if (seriesCount >= 2) {
                                    "本系列 $seriesCount 集 · 本目录共 ${engine.playlist.size} 个视频"
                                } else {
                                    "本目录共 ${engine.playlist.size} 个视频"
                                },
                                fontSize = 12.sp,
                                color = Color(0xFF8E99A6),
                            )
                            engine.playlist.forEachIndexed { index, item ->
                                val selected = index == engine.playlistIndex
                                Text(
                                    text = (if (selected) "▶ " else "　 ") + "${index + 1}. " + item.title,
                                    fontSize = 13.sp,
                                    color = if (selected) Color(0xFF29B6F6) else Color(0xFFE3E8EF),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showPlaylist = false
                                            engine.playPlaylistIndex(index)
                                        }
                                        .padding(vertical = 6.dp),
                                )
                            }
                        } else {
                            Text(
                                "当前不是系列剧：需要同目录、同名 + 数字后缀（如 EP01/EP02、第01集）",
                                fontSize = 12.sp,
                                color = Color(0xFF8E99A6),
                            )
                        }

                        Spacer(Modifier.height(14.dp))
                        Text("播放历史", fontSize = 12.sp, color = Color(0xFF8E99A6))
                        val history = recentStore.items
                        if (history.isEmpty()) {
                            Text(
                                "还没有播放记录",
                                fontSize = 12.sp,
                                color = Color(0xFF8E99A6),
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        } else {
                            history.forEach { item ->
                                Text(
                                    text = item.name,
                                    fontSize = 13.sp,
                                    color = Color(0xFFE3E8EF),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showPlaylist = false
                                            if (item.kind == EntryKind.SMB) {
                                                if (engine.savedPassword.isNotEmpty()) {
                                                    engine.openNetwork(
                                                        item.path,
                                                        item.smbUser,
                                                        engine.savedPassword,
                                                    )
                                                }
                                            } else {
                                                engine.openUri(Uri.parse(item.path))
                                            }
                                        }
                                        .padding(vertical = 5.dp),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showPlaylist = false }) {
                        Text("关闭", color = Color(0xFF29B6F6))
                    }
                },
            )
        }

        if (showInfo) {
            val rows = engine.mediaInfo()
            AlertDialog(
                onDismissRequest = { showInfo = false },
                containerColor = Color(0xFF16181D),
                titleContentColor = Color.White,
                textContentColor = Color(0xFFE3E8EF),
                title = { Text("视频信息", fontSize = 18.sp) },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        rows.forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = row.label,
                                    fontSize = 12.sp,
                                    color = Color(0xFF8E99A6),
                                    modifier = Modifier.width(76.dp),
                                )
                                Text(text = row.value, fontSize = 12.sp, color = Color(0xFFE3E8EF))
                            }
                        }
                    }
                },
                confirmButton = {
                    Row {
                        TextButton(onClick = {
                            Diagnostics.mark(context, "用户标记：画面异常")
                            Diagnostics.rows(
                                "State",
                                engine.mediaInfo().map { it.label to it.value },
                            )
                            Diagnostics.captureLogcat("画面异常")
                            engine.probeCurrentSource("用户标记")
                            runCatching {
                                Toast.makeText(context, "已写入诊断日志", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Text("记录状态", color = Color(0xFF29B6F6))
                        }
                        TextButton(onClick = {
                            engine.toggleSoftwareDecode()
                            showInfo = false
                        }) {
                            Text(
                                if (engine.isSoftwareDecodeForced) "恢复自动解码" else "改用软解重试",
                                color = Color(0xFF29B6F6),
                            )
                        }
                        TextButton(onClick = { showInfo = false }) {
                            Text("关闭", color = Color(0xFF29B6F6))
                        }
                    }
                },
            )
        }

        if (menu == 1) {
            AlertDialog(
                onDismissRequest = { menu = 0 },
                title = { Text("画面比例") },
                text = {
                    Column {
                        AspectMode.entries.forEach { mode ->
                            TextButton(
                                onClick = {
                                    engine.setAspect(mode)
                                    menu = 0
                                }
                            ) {
                                Text(
                                    if (engine.aspectMode == mode) "✓ ${mode.label}" else mode.label
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { menu = 0 }) { Text("关闭") }
                },
            )
        }

        if (showNearbySubs) {
            AlertDialog(
                onDismissRequest = { showNearbySubs = false },
                title = { Text("选择本目录字幕") },
                text = {
                    when {
                        nearbySubsLoading -> Text("正在读取目录…", fontSize = 13.sp)
                        nearbySubs.isEmpty() -> Text(
                            "这个目录（含下一层子目录）里没有找到字幕文件。\n可以先用「加载外挂字幕文件」从本机挑一个。",
                            fontSize = 13.sp,
                        )
                        else -> LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                            items(nearbySubs) { sub ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { engine.addSmbSubtitle(sub.path); showNearbySubs = false }
                                        .padding(vertical = 8.dp),
                                ) {
                                    Text(sub.name, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (sub.folder.isBlank()) "同目录" else "子目录 " + sub.folder,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showNearbySubs = false }) { Text("关闭") } },
            )
        }

        if (menu == 2) {
            val tracks = remember(engine.tracksVersion) { engine.audioTracks() }
            AlertDialog(
                onDismissRequest = { menu = 0 },
                title = { Text("音轨") },
                text = {
                    Column {
                        if (tracks.isEmpty()) {
                            Text("没有可切换的音轨", fontSize = 12.sp)
                        }
                        // 这里必须用 audioTracks()：之前误用了 subtitleTracks()，
                        // 结果是"音轨"菜单里列出的是字幕文件（.ass），真正的音轨反而看不到
                        tracks.forEach { track ->
                            val selected = engine.currentAudioTrack() == track.id
                            TextButton(
                                onClick = {
                                    engine.setAudioTrack(track.id)
                                    menu = 0
                                }
                            ) {
                                Column {
                                    Text(
                                        text = (if (selected) "✓ " else "") + track.name,
                                        fontSize = 14.sp,
                                    )
                                    if (track.detail.isNotEmpty()) {
                                        Text(
                                            text = track.detail,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                        TextButton(onClick = { audioPicker.launch(arrayOf("audio/*")) }) {
                            Text("加载外挂音轨", fontSize = 13.sp)
                        }
                        HorizontalDivider()
                        val effectiveMs = if (settings.audioDelayOnBluetoothOnly.value && !engine.bluetoothActive) {
                            0
                        } else {
                            settings.audioDelayMs.value
                        }
                        Text(
                            text = "音画同步 ${settings.audioDelayMs.value} 毫秒" +
                                when {
                                    engine.bluetoothActive -> "（蓝牙输出，已生效）"
                                    effectiveMs != settings.audioDelayMs.value -> "（非蓝牙，当前按 0）"
                                    else -> ""
                                },
                            fontSize = 12.sp,
                        )
                        Row {
                            TextButton(onClick = {
                                engine.setAudioDelay(settings.audioDelayMs.value - 50)
                            }) { Text("音频更早 −50", fontSize = 12.sp) }
                            TextButton(onClick = {
                                engine.setAudioDelay(settings.audioDelayMs.value + 50)
                            }) { Text("音频更晚 +50", fontSize = 12.sp) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { menu = 0 }) { Text("关闭") }
                },
            )
        }

        if (menu == 3) {
            // 不用 remember：挂字幕是异步的，缓存住瞬时状态会一直显示旧轨道
            AlertDialog(
                onDismissRequest = { menu = 0 },
                title = { Text("字幕") },
                text = {
                    Column {
                        TextButton(
                            onClick = {
                                engine.setSubtitleTrack(-1)
                                menu = 0
                            }
                        ) { Text("关闭字幕") }
                        engine.subtitleTracks().forEach { track ->
                            val selected = engine.currentSubtitleTrack() == track.id
                            TextButton(
                                onClick = {
                                    engine.setSubtitleTrack(track.id)
                                    menu = 0
                                }
                            ) {
                                Column {
                                    Text(
                                        text = (if (selected) "✓ " else "") + track.name,
                                        fontSize = 14.sp,
                                    )
                                    if (track.detail.isNotEmpty()) {
                                        Text(
                                            text = track.detail,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                        TextButton(onClick = { subtitlePicker.launch(arrayOf("*/*")) }) {
                            Text("加载外挂字幕文件")
                        }
                        if (engine.hasSmbSource) {
                            TextButton(onClick = {
                                menu = 0
                                nearbySubs = emptyList()
                                nearbySubsLoading = true
                                showNearbySubs = true
                                uiScope.launch {
                                    val list = withContext(Dispatchers.IO) { engine.listNearbySubtitles() }
                                    nearbySubs = list
                                    nearbySubsLoading = false
                                }
                            }) {
                                Text("选择本目录字幕（NAS）")
                            }
                        }
                        Row {
                            TextButton(onClick = { engine.changeSubtitleDelay(-500) }) {
                                Text("提前 0.5 秒")
                            }
                            TextButton(onClick = { engine.changeSubtitleDelay(500) }) {
                                Text("延后 0.5 秒")
                            }
                        }
                        Text("当前偏移 ${engine.subtitleDelayMs} 毫秒", fontSize = 11.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { menu = 0 }) { Text("关闭") }
                },
            )
        }
    }
}