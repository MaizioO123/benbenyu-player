package com.mxlike.player

import android.content.BroadcastReceiver
import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.File
import android.provider.OpenableColumns
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.libvlc.util.VLCVideoLayout

data class MediaInfoRow(val label: String, val value: String)

data class AudioTrackInfo(
    val id: Int,
    val name: String,
    val detail: String,
    val isChinese: Boolean,
    val external: Boolean,
)

data class SubtitleTrackInfo(
    val id: Int,
    val name: String,
    val detail: String,
    val isChinese: Boolean,
    val external: Boolean,
)

enum class AspectMode(val label: String) {
    FIT("适应屏幕"),
    CROP("裁剪填满"),
    STRETCH("拉伸铺满"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    ORIGINAL("原始大小"),
}

/**
 * libVLC 封装。所有方法都应在主线程调用。
 *
 * v0.3.4 起：画面比例/解码方式/网络缓冲/循环来自 [AppSettings]；
 * 增加音频焦点处理（来电、别的 App 抢焦点会自动暂停或压低音量）与耳机拔出暂停。
 */
class PlayerEngine(context: Context, private val settings: AppSettings) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var libVlc: LibVLC = createLibVlc()

    var mediaPlayer: MediaPlayer = createMediaPlayer(libVlc)
        private set

    /** 当前 LibVLC 实例对应的配置签名（直通 + 字幕样式）；变了就重建。 */
    private var configSignature: String = ""

    private val prefs = appContext.getSharedPreferences("mxlike", Context.MODE_PRIVATE)
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var speedState by mutableFloatStateOf(1f)

    /** 只读展示用；设置请走 [setSpeed]。 */
    val speed: Float get() = speedState
    var title by mutableStateOf("")
    var hasMedia by mutableStateOf(false)

    /** 轨道表版本号：每次播放/切轨事件自增，让菜单重组刷新。 */
    var tracksVersion by mutableIntStateOf(0)

    /** 当前播放列表（同系列剧集），为空表示单文件播放。 */
    var playlist by mutableStateOf<List<PlaylistItem>>(emptyList())
        private set

    var playlistIndex by mutableIntStateOf(-1)
        private set

    val hasNext: Boolean
        get() = playlistIndex >= 0 && playlistIndex + 1 < playlist.size
    var aspectMode by mutableStateOf(AspectMode.FIT)
    var subtitleDelayMs by mutableLongStateOf(0L)
    var errorMessage by mutableStateOf<String?>(null)

    /** 一次性提示（如"耳机已拔出"），显示后由界面清空。 */
    var notice by mutableStateOf<String?>(null)

    /** 当前是否有蓝牙输出（A2DP / LE Audio），界面用来提示补偿值是否生效。 */
    var bluetoothActive by mutableStateOf(false)
        private set

    private var currentSource: String? = null

    /**
     * 这次播放的 NAS 原始路径（`smb://host/share/dir/file.ext`，不带凭据、未编码）。
     * 「选同目录字幕」靠它去列目录，非 NAS 播放时为 null。
     */
    private var currentSmbPath: String? = null
    /** NAS 会话（凭据 / MRL / 读文件），从本类抽出去见 SmbSession。 */
    private val smb = SmbSession()

    private val smbUser: String get() = smb.user
    private val smbPassword: String get() = smb.password

    /** 直接交给 libVLC 的协议（不做 SMB 那套凭据拼接 / 路径编码）。 */
    private val URL_SCHEMES = setOf(
        "http", "https", "ftp", "sftp", "ftps", "rtsp", "rtsps",
        "udp", "rtp", "mms", "mmsh", "rtmp",
    )


    /** 当前播的是不是 NAS 片源（决定字幕菜单里要不要显示「选本目录字幕」）。 */
    val hasSmbSource: Boolean get() = currentSmbPath != null

    /** 「选同目录字幕」列表里的一项。 */
    data class NearbySubtitle(val name: String, val path: String, val folder: String)

    /**
     * 列出当前 NAS 视频所在目录（以及它下面一层的子目录）里的字幕文件。
     *
     * 阻塞调用，必须在 IO 线程跑。只读一两个目录，不会在 NAS 上乱翻。
     */
    fun listNearbySubtitles(): List<NearbySubtitle> {
        val filePath = currentSmbPath ?: return emptyList()
        val user = smbUser
        val pass = smbPassword
        val cifs = runCatching {
            val base = jcifs.context.BaseContext(jcifs.config.PropertyConfiguration(SmbTimeouts.properties()))
            if (user.isBlank()) base
            else base.withCredentials(jcifs.smb.NtlmPasswordAuthenticator("", user, pass))
        }.getOrNull() ?: return emptyList()

        val result = mutableListOf<NearbySubtitle>()
        val visited = mutableSetOf<String>()

        fun scan(directory: String, depth: Int) {
            val dir = if (directory.endsWith("/")) directory else "$directory/"
            if (!visited.add(dir.lowercase())) return
            val entries = runCatching { listSmbDirectory(dir, cifs) }.getOrNull().orEmpty()
            entries.filter { it.isDir.not() && subtitleLikeName(it.name) }.forEach { entry ->
                result += NearbySubtitle(
                    name = entry.name,
                    path = entry.path,
                    folder = if (depth == 0) "" else dir.trimEnd('/').substringAfterLast('/'),
                )
            }
            if (depth >= 1) return
            entries.filter { it.isDir }
                .sortedBy { it.name.lowercase() }
                .take(6)
                .forEach { sub -> scan(sub.path, depth + 1) }
        }
        scan(filePath.substringBeforeLast('/', missingDelimiterValue = ""), 0)
        Diagnostics.log("Sub", "同目录字幕候选 " + result.size + " 个：" + filePath)
        return result.sortedWith(
            compareByDescending<NearbySubtitle> { chineseSubtitleName(it.name) }.thenBy { it.name.lowercase() }
        )
    }

    /** 挂上一条 NAS 字幕（内部补凭据并编码，和自动挂载走同一条路）。 */
    fun addSmbSubtitle(path: String): Boolean {
        val mrl = smb.subtitleMrl(path)
        return addExternalSubtitle(Uri.parse(mrl))
    }

    private fun subtitleLikeName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in
            setOf("srt", "ass", "ssa", "vtt", "sub", "smi")

    private fun chineseSubtitleName(name: String): Int {
        val n = name.lowercase()
        return when {
            n.contains("简体") || n.contains("简中") || n.contains("chs") || n.contains("sc") -> 3
            n.contains("中文") || n.contains("中字") || n.contains("chinese") -> 2
            n.contains("繁体") || n.contains("cht") || n.contains("tc") -> 1
            else -> 0
        }
    }

    /** 本次是否已经看到过视频输出（Vout 事件）。用来判断"有声没画面"的黑屏。 */
    private var voutSeen = false

    /** 画面还没挂上时先别解码：硬件解码器在无 surface 的情况下初始化会失败（表现为黑屏有声）。 */
    private var pendingPlayAfterAttach = false

    /** HDR 兼容模式：设置里打开，或遇到解码失败后本次会话自动打开。 */
    private var forceSoftDecodeValue by mutableStateOf(false)

    /** 用属性包装一层，切换后 Compose 才会重新组合（按钮文字要跟着变）。 */
    private var forceSoftDecode: Boolean
        get() = forceSoftDecodeValue
        set(value) {
            forceSoftDecodeValue = value
        }

    /** 软解重试的策略状态机（阈值与规则见 PlaybackRecovery，带单测）。 */
    private val recovery = PlaybackRecovery()

    /**
     * 兜底：凭据优先走 `:smb-user`/`:smb-pwd` 媒体选项（不进 MRL，也就不会进日志）。
     * 万一某个环境下这两个选项不生效导致认证失败，出错时用一次"凭据塞回 URL"的老路重试。
     */
    private var smbCredentialsInUrlFallback = false

    /** 软解状态变更计数，Compose 读它来刷新按钮文字。 */

    /** 最近一次 seek 的目标位置与发起时间，用于卡死诊断。 */
    private var lastSeekTargetMs = -1L
    private var lastSeekAtMs = 0L

    /** 心跳里的卡死检测：连续几次心跳位置没动。 */
    private var lastHeartbeatPos = -1L

    /** 时长冻结器（纯逻辑，见 DurationKeeper 及其单测）。 */
    private val durationKeeper = DurationKeeper()


    /**
     * 新媒体是否已经真的开始（收到 Playing）。
     *
     * 切换媒体时 `currentSource` 会先变成新片，但 libVLC 里还是旧片的 position/duration；
     * 这段时间里如果被音频焦点打断（`pauseBySystem()`）或别的路径调 `savePosition()`，
     * 就会把**旧片的位置写进新片的 key**（也会反向污染）。所以没就绪前不存。
     */
    /**
     * **libVLC 里实际加载的源**（不是"用户刚点的那个"）。
     *
     * 切换媒体时 `currentSource` 会先变成新片，但播放器里还是旧片；这段时间里
     * 被音频焦点打断（`pauseBySystem()`）等路径调 `savePosition()`，就会把旧片的位置
     * 写进新片的 key（也会反向污染）。所以存进度一律以这个字段为准，它在
     * `mediaPlayer.media = ...` 之后才更新。
     */
    /** 「VLC 详细日志」开关下，每次播放只抓一次 logcat，避免刷屏。 */
    private var logcatCaptured = false

    private var playerSource: String? = null

    /** 本次媒体是 WMV/ASF 系列吗：这类容器开播后 4 秒要再挂一次外挂字幕才真正生效。 */
    private var currentIsWmvLike = false

    /**
     * 第几次 start()（每次换片/重建都会 +1）。
     *
     * 延迟回调（字幕补选、WMV 二次挂载、后台准备字幕等）在调度时记下这个序号，
     * 执行时发现已经切到别的片子就放弃——否则上一部片的回调会落到新片上。
     */
    private var startSeq = 0

    /** 与 playerSource 配对的 URI（content:// 的进度 key 要用它的显示名+大小）。 */
    private var playerOpenUri: Uri? = null

    /**
     * 切换媒体的保护窗口（毫秒时间戳）。
     *
     * 只要在窗口内就拒绝保存进度：此时播放器里可能还是旧片的 position/length，
     * 而 currentSource/playerSource 已经指向新片——写进去就是"把 A 的进度记到 B 上"，
     * 回头还会反向污染 A（用户看到的就是 A→B→A 之后 A 从头播）。
     */
    private var noSaveUntilMs = 0L

    /** 最后已知的播放位置（heartbeat / seek 更新），用于从 Ended 状态恢复。 */
    private var lastKnownPosMs = 0L

    /** seek 节流状态机（纯逻辑，见 SeekCoalescer 及其单测）。 */
    private val seekCoalescer = SeekCoalescer()

    /** 是否已把节流定时器挂上去（避免重复 post）。 */
    private var seekTimerPosted = false

    /** 节流定时器到点：下发最新目标。 */
    private val seekCoalescerTask = object : Runnable {
        override fun run() {
            seekTimerPosted = false
            if (released) return
            val target = seekCoalescer.fire()
            if (target >= 0) performSeek(target)
        }
    }

    /** EndReached 误报的自动恢复次数，避免死循环。 */
    private var bogusEndCount = 0
    private var stallTicks = 0
    private var stallRecoveryCount = 0

    /** 最近一次 openUri 的 Uri，用于重试时重新打开。 */
    private var lastOpenUri: Uri? = null

    /** 视频视图是否已经真正挂到 libVLC 上（尺寸就绪后才挂）。 */
    private var viewsAttached = false

    /** content:// 必须用文件描述符交给 libVLC，否则打不开。 */
    private var openFd: ParcelFileDescriptor? = null

    /** 本次打开媒体时要自动挂上的外挂字幕（本地 content:// 或带凭据的 smb MRL）。 */
    private var pendingSubtitles: List<String> = emptyList()

    /** 外挂轨道：ES id → 文件名，用于在菜单里标出"外挂"。 */
    private val externalAudioNames = mutableMapOf<Int, String>()
    private val externalSubtitleNames = mutableMapOf<Int, String>()

    /** 每次打开新媒体只自动选一次轨道。 */
    private var trackPreferenceApplied = false

    private val videoStates = VideoStateStore(appContext)

    /** 记住外挂文件的 URI，供下次重播时重新挂载。 */
    private val externalSubtitleUris = mutableListOf<String>()
    private val externalAudioUris = mutableListOf<String>()

    /** 上次保存的音轨/字幕轨选择（id + 名字），轨道就绪后尝试恢复。 */
    private var desiredAudioTrack: Pair<Int, String>? = null
    private var desiredSubtitleTrack: Pair<Int, String>? = null

    /** 本次打开要重新挂载的外挂音轨。 */
    private var pendingAudios: List<String> = emptyList()

    /** 同名自动匹配到的字幕（每次打开媒体前设置）。 */
    private var autoMatchedSubtitles: List<String> = emptyList()

    /** 本次打开恢复的倍速（-1 表示不恢复）。 */
    private var storedSpeed: Float = -1f

    private fun storedSpeedForCurrent(): Float = if (storedSpeed > 0f) storedSpeed else 1f
    private var released = false
    private var pendingResume = 0L

    /**
     * 这次打开媒体时要直接落在的毫秒位置（0 = 从头）。
     *
     * 用 libVLC 的 `:start-time` 选项让解复用器**打开时就定位**，而不是"先播 0 秒再 seek"——
     * 后者就是回前台重建时看到的"先跳到开头再跳回来"。
     */
    private var startAtMs = 0L
    private var resumeApplied = true
    private var resumeOnFocusGain = false
    private var volumeBeforeDuck = -1

    private var rememberPasswordState by mutableStateOf(prefs.getBoolean(KEY_REMEMBER_PASSWORD, true))

    /** 是否把 NAS 密码加密保存在本机；设置请走 [setRememberPassword]。 */
    val rememberPassword: Boolean get() = rememberPasswordState

    /** 已保存的密码，仅供界面预填；没保存过就是空串。 */
    var savedPassword by mutableStateOf("")
        private set

    var lastServer by mutableStateOf(prefs.getString(KEY_SERVER, "") ?: "")
    var lastUser by mutableStateOf(prefs.getString(KEY_USER, "") ?: "")

    var videoLayout: VLCVideoLayout? = null
        private set

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlaying()) {
                pause()
                notice = "耳机已断开，已暂停播放"
            }
        }
    }

    private val focusRequest: AudioFocusRequest? = audioManager?.let { am ->
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
            .build()
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = reapplyAudioDelay()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = reapplyAudioDelay()
    }

    init {
        savedPassword = if (rememberPassword) SecureStore.loadPassword(appContext) else ""
        runCatching { audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler) }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    private fun createLibVlc(): LibVLC {
        val options = arrayListOf(
            "--audio-time-stretch",
            "--no-drop-late-frames",
            "--no-skip-frames",
        )
        // HDR/10bit：部分设备硬解会黑屏，兼容模式下改软解 + RGB 输出
        // （普通软解切换走 Media 级选项，见 buildMedia）
        if (settings.hdrCompat.value) {
            options.add("--avcodec-hw=none")
            options.add("--android-display-chroma=RV32")
        } else {
            options.add("--avcodec-hw=any")
        }
        // 直通：把 DTS/AC3/EAC3 原样（IEC61937）送给 HDMI/功放
        if (settings.audioPassthrough.value) {
            options.add("--spdif")
        }
        // 音频输出模块：默认自动；个别设备上 8 声道音轨会没声音，可强制换模块
        when (settings.audioOutputModule.value) {
            "audiotrack" -> options.add("--aout=audiotrack")
            "opensles" -> options.add("--aout=opensles")
        }
        // 直通（IEC61937）能不能成，取决于输出模块是否支持协商；
        // 两个开关同时打开又没声音时，用户很难判断是哪个的问题——先记一条线索。
        if (settings.audioPassthrough.value && settings.audioOutputModule.value != "auto") {
            Diagnostics.log(
                "Audio",
                "直通与自定义输出模块同时启用（模块=" + settings.audioOutputModule.value +
                    "）：若无声请先把「音频输出模块」改回「自动」再试",
            )
        }
        // 字幕样式（作用于文本字幕；ASS/SSA 自带样式会覆盖这些设置）
        options.add("--freetype-rel-fontsize=${settings.subtitleSize.value}")
        options.add("--freetype-color=${settings.subtitleColor.value}")
        if (settings.subtitleOutline.value > 0) {
            options.add("--freetype-outline-thickness=${settings.subtitleOutline.value}")
            options.add("--freetype-outline-color=0x000000")
        } else {
            options.add("--freetype-outline-thickness=0")
        }
        // 本地真实路径下让 VLC 自己找同名字幕（content:// 与 smb:// 由 App 侧匹配）
        options.add("--sub-autodetect-file")
        // 快速跳转：只落到最近关键帧，跳过 seek 后的 preroll 解码（MX 的 fast_seek 就是这个思路）
        if (settings.fastSeek.value) {
            options.add("--input-fast-seek")
        }
        // libVLC 的详细日志会把带凭据的 MRL 原样打出来（含明文密码），平时不开：
        // 调试构建必开；正式版只有用户手动打开「VLC 详细日志」才开，写到应用私有目录，
        // 导出的诊断日志会带脱敏后的内容（Diagnostics 已有出口闸门）。
        // 注意：Android 版 libVLC 不带 FILE logger，--logfile 不生效；
        // 详细日志靠 Diagnostics.captureLogcat() 在播放开始时把 logcat 里 VLC 的行抓下来。
        if (BuildConfig.DEBUG || settings.vlcVerbose.value) {
            options.add("--verbose=2")
        }
        return LibVLC(appContext, options)
    }

    private fun createMediaPlayer(vlc: LibVLC): MediaPlayer =
        MediaPlayer(vlc).also { player ->
            player.setEventListener { event -> handleEvent(event.type) }
        }

    private fun handleEvent(type: Int) {
        tracksVersion++
        when (type) {
            MediaPlayer.Event.Playing -> {
                val seq = startSeq
                // 播放真正开始了才挂外挂字幕：之前 addSlave 会被 libVLC 忽略。
                // 这里立即挂一次；WMV/ASF 在 Playing 的 0 秒挂上去的轨道可能是"半成品"，
                // attachPrepared 会在 4 秒后再挂一次（单纯把首次挂载推迟到 4 秒也不行）。
                runCatching { applyPendingSubtitles() }
                // 排障开关打开时，抓一次 logcat 里的 libVLC 日志（音频输出模块/解码器选择）
                if (settings.vlcVerbose.value && !logcatCaptured) {
                    logcatCaptured = true
                    mainHandler.postDelayed({
                        if (!released && seq == startSeq) runCatching { Diagnostics.captureLogcat("vlc") }
                    }, 3_000)
                }
                Diagnostics.log(
                    "Event",
                    "Playing pos=" + runCatching { mediaPlayer.time }.getOrDefault(-1L) +
                        "ms 最近seek=" + (if (lastSeekTargetMs >= 0) formatDurationMs(lastSeekTargetMs) else "-"),
                )
                applyVolumeBoost()
                armAbTicker()
                applyResumeIfNeeded()
                mainHandler.postDelayed({
                    if (!released && seq == startSeq) applyTrackPreferences()
                }, 600)
                armHeartbeat()
                // 告诉前台服务：开始刷新通知进度
                runCatching { Playback.onPlayStateChanged?.invoke(true) }
            }
            MediaPlayer.Event.Vout -> {
                if (!voutSeen) {
                    voutSeen = true
                    freezeDurationIfReady()
                    Diagnostics.log("Event", "第一次 Vout：视频输出已建立")
                    logTrackSnapshot("Vout")
                }
            }

            MediaPlayer.Event.EndReached -> {
                Diagnostics.log("Event", "EndReached")
                handleEndReached()
            }
            MediaPlayer.Event.EncounteredError -> {
                val seq = startSeq
                Diagnostics.log(
                    "Event",
                    "EncounteredError source=" + maskCredential(currentSource ?: "-") +
                        " pwdLen=" + passwordLengthIn(currentSource ?: "") +
                        " openFd=" + (openFd != null) +
                        " tracks=" + (runCatching { mediaPlayer.videoTracks?.size ?: 0 }.getOrDefault(0)),
                )
                Diagnostics.captureLogcat("解码错误")

                // 兜底：SMB 凭据走媒体选项不生效（认证失败）时，用一次凭据塞回 URL 的老路重试
                val srcNow = currentSource
                if (!smb.urlFallback && smb.user.isNotEmpty() &&
                    srcNow != null && srcNow.startsWith("smb://", ignoreCase = true)
                ) {
                    smb.enableUrlFallback()
                    recovery.requestResumeAt(currentPosition())
                    notice = "SMB 认证方式回退为兼容模式，正在重试"
                    Diagnostics.log("Smb", "认证兜底：凭据改回 URL 重试")
                    mainHandler.postDelayed({
                        if (released || seq != startSeq) return@postDelayed
                        start(srcNow, null)
                    }, 300)
                    return
                }
                val canRetry = recovery.canAutoSoftRetry(settings.hdrCompat.value, forceSoftDecode)
                if (canRetry) {
                    recovery.onAutoSoftRetry(currentPosition())
                    forceSoftDecode = true
                    val uri = lastOpenUri
                    val source = currentSource
                    notice = "画面解码失败，已改用软件解码重试"
                    mainHandler.postDelayed({
                        if (released || seq != startSeq) return@postDelayed
                        if (uri != null) openUri(uri, emptyList())
                        else source?.let { start(it, null) }
                    }, 500)
                } else {
                    errorMessage =
                        "无法播放：文件损坏、编码不支持或网络中断。HDR/10bit 片源可到设置里打开「HDR 兼容模式」"
                }
            }
            else -> Unit
        }
    }

    /**
     * 直通开关是 LibVLC 创建期选项，运行中改不了。
     * 这里在「打开新视频」之前检查一次，需要时整块重建（画布会重新挂载）。
     */
    private fun configSignatureOf(): String = buildString {
        append(settings.audioPassthrough.value).append('|')
        append(settings.subtitleSize.value).append('|')
        append(settings.subtitleColor.value).append('|')
        append(settings.subtitleOutline.value).append('|')
        append(settings.fastSeek.value).append('|')
        append(settings.hdrCompat.value).append('|')
        append(settings.vlcVerbose.value).append('|')
        append(settings.audioOutputModule.value).append('|')
        append(forceSoftDecode)
    }

    private fun ensurePlayerConfig() {
        val want = configSignatureOf()
        if (configSignature.isEmpty()) {
            configSignature = want
            return
        }
        if (want == configSignature) return
        configSignature = want

        // 先存旧媒体的进度，避免重建时丢掉
        savePosition()
        val layout = videoLayout
        val t0 = SystemClock.elapsedRealtime()
        runCatching { mediaPlayer.stop() }
        val t1 = SystemClock.elapsedRealtime()
        runCatching { mediaPlayer.setEventListener(null) }
        if (layout != null) runCatching { mediaPlayer.detachViews() }
        runCatching { mediaPlayer.release() }
        val t2 = SystemClock.elapsedRealtime()
        runCatching { libVlc.release() }
        val t3 = SystemClock.elapsedRealtime()

        libVlc = createLibVlc()
        mediaPlayer = createMediaPlayer(libVlc)
        videoLayout = null
        if (layout != null) attach(layout)
        val t4 = SystemClock.elapsedRealtime()
        applyVolumeBoost()
        notice = "播放设置已更新，下次打开视频时生效"
        Diagnostics.log(
            "Perf",
            "重建解码器：stop=" + (t1 - t0) + "ms release=" + (t2 - t1) +
                "ms libvlc=" + (t3 - t2) + "ms attach=" + (t4 - t3) + "ms 合计=" + (t4 - t0) + "ms",
        )
    }

    /** 设置页调用：只改配置，下次打开视频时重建生效。 */
    fun setAudioPassthrough(enabled: Boolean) {
        if (settings.audioPassthrough.value == enabled) return
        settings.audioPassthrough.set(enabled)
        notice = if (enabled) "音频直通已开启，重新播放后生效" else "音频直通已关闭，重新播放后生效"
    }

    // ---------- 音频焦点 ----------

    private fun requestFocus() {
        val am = audioManager ?: return
        val request = focusRequest ?: return
        runCatching { am.requestAudioFocus(request) }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        val request = focusRequest ?: return
        runCatching { am.abandonAudioFocusRequest(request) }
    }

    private fun onFocusChange(change: Int) {
        if (released) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                if (isPlaying()) pauseBySystem()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = isPlaying()
                if (isPlaying()) pauseBySystem()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> duck()
            AudioManager.AUDIOFOCUS_GAIN -> {
                unduck()
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    play()
                }
            }
        }
    }

    /** 被系统/其他 App 打断时的暂停：不放弃焦点，等 GAIN 回来再续播。 */
    private fun pauseBySystem() {
        mediaPlayer.pause()
        savePosition()
    }

    private fun duck() {
        if (volumeBeforeDuck >= 0) return
        volumeBeforeDuck = mediaPlayer.volume
        mediaPlayer.volume = (volumeBeforeDuck / 4).coerceAtLeast(5)
    }

    private fun unduck() {
        if (volumeBeforeDuck < 0) return
        mediaPlayer.volume = volumeBeforeDuck
        volumeBeforeDuck = -1
    }

    // ---------- 画面挂载 ----------

    fun attach(layout: VLCVideoLayout) {
        if (released) return
        if (videoLayout === layout) {
            maybeAttachViews()
            return
        }
        detach()
        videoLayout = layout
        surfaceHooked = false
        maybeAttachViews()
        // 布局可能还没完成测量（宽度/高度还是 0），post 到下一帧再试一次，并在布局变化时兜底
        layout.post { maybeAttachViews() }
        layout.postDelayed({ maybeAttachViews() }, 300)
        layout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> maybeAttachViews() }
    }

    /** 尺寸为 0 时 attachViews 会让 libVLC 创建立 0x0 的视频输出并永久失败，所以等尺寸就绪再挂。 */
    private fun maybeAttachViews() {
        val layout = videoLayout
        if (layout == null) {
            Diagnostics.log("Attach", "maybeAttachViews: 还没有 layout")
            return
        }
        if (viewsAttached) return
        if (layout.width <= 0 || layout.height <= 0) {
            Diagnostics.log("Attach", "maybeAttachViews: 尺寸未就绪 " + layout.width + "x" + layout.height)
            return
        }
        viewsAttached = true
        Diagnostics.log("Attach", "attachViews " + layout.width + "x" + layout.height)
        mediaPlayer.attachViews(layout, null, true, false)
        hookSurface(layout)
        applyAspect()
        if (pendingPlayAfterAttach) {
            pendingPlayAfterAttach = false
            mediaPlayer.play()
            armVoutWatchdog()
        }
    }

    fun detach() {
        if (released) return
        videoLayout = null
        viewsAttached = false
        runCatching { mediaPlayer.detachViews() }
    }

    // ---------- 视频 surface 生命周期 ----------
    //
    // 弹系统文件选择器（加载外挂字幕/音轨）会把播放页切到后台，SurfaceView 的 surface
    // 会被系统回收；回来时如果只是 play()，libVLC 还指着已销毁的 surface，结果就是
    // 「黑屏但声音正常」。所以 surface 重建后必须重新 attachViews 一次。

    /** surface 是否被回收过（回来后需要重挂）。 */
    private var surfaceLost = false

    /** surface 被回收时是否正在播放，回来后要接着播。 */
    private var wasPlayingOnSurfaceLoss = false

    /** 是否已经给视频 SurfaceView 装过回调（每个 layout 只装一次）。 */
    private var surfaceHooked = false

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val lost = surfaceLost
            Diagnostics.log(
                "Surface",
                "surfaceCreated 画面 surface 建立 之前丢过=" + lost +
                    " viewsAttached=" + viewsAttached +
                    " 待补播=" + wasPlayingOnSurfaceLoss,
            )
            surfaceLost = false
            if (!lost && viewsAttached) {
                // 首次挂载时的 surfaceCreated：不用重挂
                return
            }
            if (wasPlayingOnSurfaceLoss) {
                pendingPlayAfterAttach = true
                wasPlayingOnSurfaceLoss = false
            }
            // surface 被回收后重建：这是新对象，libVLC 手里的旧 surface 已失效，必须重挂
            mainHandler.post { reattachVideo("surfaceCreated", force = true) }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            Diagnostics.log("Surface", "surfaceChanged " + width + "x" + height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceLost = true
            viewsAttached = false
            wasPlayingOnSurfaceLoss = runCatching { mediaPlayer.isPlaying }.getOrDefault(false)
            // 照 MX 的做法：销毁的当下就解绑，别让 libVLC 攥着已经废掉的 surface
            // 等回到前台再解绑；解绑后重绑时 vout 才是全新初始化的。
            val t0 = SystemClock.elapsedRealtime()
            runCatching { mediaPlayer.detachViews() }
            Diagnostics.log(
                "Surface",
                "surfaceDestroyed（surface 被系统回收，当时在播放=" + wasPlayingOnSurfaceLoss +
                    "，已立即解绑 " + (SystemClock.elapsedRealtime() - t0) + "ms）",
            )
        }
    }

    private fun hookSurface(layout: VLCVideoLayout) {
        if (surfaceHooked) return
        val surfaceView = findSurfaceView(layout) ?: return
        surfaceHooked = true
        runCatching { surfaceView.holder.addCallback(surfaceCallback) }
        Diagnostics.log("Surface", "已监听视频 surface 生命周期")
    }

    private fun findSurfaceView(root: View): SurfaceView? {
        if (root is SurfaceView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findSurfaceView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /**
     * 重新把画面挂到 libVLC 上。[force] 为真时无条件重挂（surface 换了对象）。
     * 非强制时只在确实没挂上时动手，避免每次回前台都闪一下黑。
     */
    fun reattachVideo(reason: String, force: Boolean = false) {
        if (released) return
        val layout = videoLayout ?: return
        if (!force && !surfaceLost && viewsAttached) return
        if (layout.width <= 0 || layout.height <= 0) return
        Diagnostics.log(
            "Surface",
            "重挂画面 reason=" + reason + " 尺寸=" + layout.width + "x" + layout.height +
                " surfaceLost=" + surfaceLost,
        )
        if (viewsAttached) runCatching { mediaPlayer.detachViews() }
        viewsAttached = false
        surfaceLost = false
        // 挂完要接着播的情况先记下来：maybeAttachViews 里会清掉 pendingPlayAfterAttach
        val willResumePlayback = pendingPlayAfterAttach
        maybeAttachViews()
        // 暂停时 VLC 不会主动往新 surface 推帧，回来仍是黑的；
        // 把位置重设一次，逼它解出当前位置的画面（MX 是靠重绑后重置解码器做到这点）。
        if (!willResumePlayback && viewsAttached && hasMedia &&
            !runCatching { mediaPlayer.isPlaying }.getOrDefault(false)
        ) {
            val pos = currentPosition()
            Diagnostics.log("Surface", "暂停中重挂，重设位置以刷新画面 pos=" + pos)
            runCatching { mediaPlayer.time = pos }
        }
    }

    /**
     * 从文件选择器 / 设置 / 后台回来：先把画面修好，再恢复播放。
     * 顺序反了就是「黑屏有声音」——之前加载外挂字幕返回后黑屏就是这个原因。
     */
        /** 回前台主动重建 SMB 播放是否已排队（避免重复）。 */
    private var foregroundRebuildScheduled = false

    /** 排队中的重建任务（只用于去重/排查，不主动取消）。 */
    private var foregroundRebuildTask: Runnable? = null

    /** 本次回到前台的时刻：用来判断"跳转是不是回前台之后发生的"。 */
    private var foregroundAtMs = 0L

    /**
     * 方案 A：回前台时主动重建 SMB 播放。
     *
     * 依据真机日志：切后台期间系统会掐断 libVLC 持有的 SMB 连接
     * （`smb2_service failed … Software caused connection abort(103)` / `STATUS_CANCELLED`），
     * 而 libVLC 不会重连；之后用户快进就会读到死连接，被解复用器当成文件结束（`(eof?)`）→ 假 EndReached。
     * 主动重建一次（1~2 秒，可预期）比"看几秒后随便一次快进就炸出中断"更好。
     */
    private fun scheduleForegroundSmbRebuild() {
        val src = currentSource ?: return
        if (!src.startsWith("smb://", ignoreCase = true)) return
        val pos = currentPosition()
        if (pos < 2_000L) return
        if (foregroundRebuildScheduled) return
        val seq = startSeq
        foregroundRebuildScheduled = true
        val task = Runnable {
            foregroundRebuildScheduled = false
            if (released || seq != startSeq) return@Runnable
            val s = currentSource ?: return@Runnable
            if (!s.startsWith("smb://", ignoreCase = true)) return@Runnable
            val now = SystemClock.elapsedRealtime()
            val sinceSeek = if (lastSeekAtMs > 0L) now - lastSeekAtMs else Long.MAX_VALUE
            // 只认"回到前台之后"发生过的跳转（切后台之前拖的进度条不算）。
            val seekAfterForeground = lastSeekAtMs > foregroundAtMs && foregroundAtMs > 0L
            // 用户在回前台后自己拖过进度条：重建必须落在"他要的位置"。
            // 用 currentPosition() 会读到 seek 生效前的旧值，表现就是"闪到目标画面又跳回后台前"。
            // 只要有跳转就重建，不跳过：切后台掐断 SMB 连接是"静默"的，
            // 位置看着在走也不能证明还能读数据；漏掉重建会退化成"卡住/播放键没反应"。
            // 唯一的差别是位置用"跳转目标"，避免用旧值把人拽回后台前。
            if (seekAfterForeground && lastSeekTargetMs >= 2_000L) {
                val target = lastSeekTargetMs
                Diagnostics.log(
                    "Recover",
                    "回前台重建（按跳转目标）：目标=" + formatDurationMs(target) +
                        " 当前=" + formatDurationMs(currentPosition()),
                )
                recovery.requestResumeAt(target)
                start(s, null)
                return@Runnable
            }
            // 用户正在拖动：让用户操作先走，别抢
            if (sinceSeek < 800L) return@Runnable
            val p = currentPosition()
            if (p < 2_000L) return@Runnable
            Diagnostics.log("Recover", "回前台主动重建 SMB 播放：pos=" + formatDurationMs(p))
            recovery.requestResumeAt(p)
            start(s, null)
        }
        foregroundRebuildTask = task
        mainHandler.postDelayed(task, 1_500)
    }

    fun onReturnToForeground(shouldPlay: Boolean) {
        if (released) return
        foregroundAtMs = SystemClock.elapsedRealtime()
        Diagnostics.log(
            "Surface",
            "回前台 shouldPlay=" + shouldPlay +
                " surfaceLost=" + surfaceLost +
                " viewsAttached=" + viewsAttached +
                " playing=" + runCatching { mediaPlayer.isPlaying }.getOrDefault(false),
        )
        if (!surfaceLost && viewsAttached) {
            if (shouldPlay) {
                pendingPlayAfterAttach = false
                requestFocus()
                mediaPlayer.play()
                armVoutWatchdog()
                scheduleForegroundSmbRebuild()
            }
            return
        }
        // 要让 maybeAttachViews 挂完就自动补播
        pendingPlayAfterAttach = shouldPlay
        // surface 可能还在重建，先让 surfaceCreated 回调去重挂，这里再兜两次
        mainHandler.postDelayed({ reattachVideo("回前台+250ms") }, 250)
        mainHandler.postDelayed({ reattachVideo("回前台+900ms") }, 900)
        if (shouldPlay) scheduleForegroundSmbRebuild()
    }

    /** 窗口尺寸变化后（旋转、分屏）重新套用比例。 */
    fun onSurfaceResized() {
        if (released || videoLayout == null) return
        maybeAttachViews()
        applyAspect()
    }

    // ---------- 打开媒体 ----------

    /** A-B 循环：aPoint < 0 表示未启用；bPoint > aPoint 且 > 0 表示已生效。 */
    var abA by mutableLongStateOf(-1L)
        private set
    var abB by mutableLongStateOf(-1L)
        private set

    val abActive: Boolean
        get() = abA >= 0 && abB > abA

    /** 当前是否在用软件解码（设置里的 HDR 兼容模式，或本次会话已回退）。 */
    val isSoftwareDecodeForced: Boolean
        get() = forceSoftDecode || settings.hdrCompat.value

    /** 播放页一键切换软解/自动解码（保留进度重开，不等同于重建解码器）。 */
    fun toggleSoftwareDecode() {
        if (released) return
        // 重开媒体仍要 stop() 旧流，主线程偶尔会顿一下；这期间的重复点击会被排队，
        // 顿完一起涌进来就会连开好几次媒体。短时间内的重复请求直接丢掉。
        val now = SystemClock.elapsedRealtime()
        val target = recovery.toggleManualSoft(now, forceSoftDecode, currentPosition())
        if (target == null) {
            Diagnostics.log("Decode", "忽略重复软解切换（1 秒内）")
            return
        }
        forceSoftDecode = target
        Diagnostics.log("Decode", "用户切换软解 -> forceSoft=" + forceSoftDecode)
        notice = if (forceSoftDecode) "正在改用软件解码…" else "正在恢复自动解码…"
        val seq = startSeq
        val uri = lastOpenUri
        val source = currentSource
        mainHandler.postDelayed({
            if (released || seq != startSeq) return@postDelayed
            if (uri != null) openUri(uri, emptyList())
            else source?.let { start(it, null) }
        }, 200)
    }

    /** 截图：PixelCopy 抓画面，失败时用 MediaMetadataRetriever 兜底。 */
    fun captureScreenshot(onDone: (String) -> Unit) {
        val pos = currentPosition()
        Screenshots.capture(appContext, videoLayout, lastOpenUri, pos, title, onDone)
    }

    /** 音量增强：libVLC 支持 0–200，直通模式下不生效。 */
    fun applyVolumeBoost() {
        val percent = settings.volumeBoost.value.coerceIn(0, 200)
        runCatching {
            mediaPlayer.volume = percent
            Diagnostics.log("Vol", "音量增强 = " + percent + "%")
        }
    }

    /** A-B 循环三态：设 A → 设 B 生效 → 清除。 */
    fun cycleAbLoop(): String {
        val pos = currentPosition()
        Diagnostics.log("AB", "cycle 触发 pos=" + pos + " abA=" + abA + " abB=" + abB)
        return when {
            abA < 0 -> {
                abA = pos
                abB = -1L
                "已设 A 点：" + formatDurationMs(pos) + "，再点一次设 B 点"
            }
            abB < 0 -> {
                if (pos <= abA + 500) {
                    "B 点必须在 A 点之后"
                } else {
                    abB = pos
                    armAbTicker()
                    "已启用 A-B 循环：" + formatDurationMs(abA) + " – " + formatDurationMs(abB)
                }
            }
            else -> {
                clearAbLoop()
                "已取消 A-B 循环"
            }
        }
    }

    fun clearAbLoop() {
        if (abA >= 0 || abB >= 0) {
            Diagnostics.log("AB", "清除 A-B（调用方：" + Thread.currentThread().stackTrace.getOrNull(3)?.methodName + "）")
        }
        abA = -1L
        abB = -1L
        mainHandler.removeCallbacks(abTicker)
    }

    private fun enforceAbLoop() {
        if (!abActive) return
        val pos = currentPosition()
        if (pos >= abB) {
            Diagnostics.log("AB", "到达 B 点 " + pos + "ms，回到 A 点 " + abA + "ms")
            seekTo(abA)
        }
    }

    /** 打开媒体前设置播放列表（同系列），index 为当前条目。 */
    fun setPlaylist(items: List<PlaylistItem>, index: Int) {
        playlist = items
        playlistIndex = if (index in items.indices) index else -1
    }

    fun clearPlaylist() {
        playlist = emptyList()
        playlistIndex = -1
    }

    /** 播放列表里的第 index 个。 */
    fun playPlaylistIndex(index: Int) {
        if (released) return
        val item = playlist.getOrNull(index) ?: return
        playlistIndex = index
        if (item.isSmb) {
            openNetwork(item.path, item.smbUser, savedPassword, item.subtitles)
        } else {
            openUri(Uri.parse(item.path), item.subtitles.map { Uri.parse(it) })
        }
    }

    /** 播下一集；没有下一集返回 false。 */
    fun playNext(): Boolean {
        if (!hasNext) return false
        playPlaylistIndex(playlistIndex + 1)
        return true
    }

    fun openUri(uri: Uri, subtitles: List<Uri> = emptyList()) {
        currentSmbPath = null       // 本地片源时字幕菜单不显示「选同目录字幕（NAS）」
        openUriWithSubtitles(uri, subtitles.map { it.toString() })
    }

    private fun openUriWithSubtitles(uri: Uri, subtitles: List<String>) {
        lastOpenUri = uri
        Diagnostics.log("Open", "openUri " + displayNameOf(uri.toString(), uri) + " subs=" + subtitles.size)
        // 同名自动匹配的排前面，历史手动加载的排后面，start() 里会与记住的列表合并
        autoMatchedSubtitles = subtitles
        // 用户主动打开本地/SAF 文件：续播时同样要遮罩（之前漏了这条，只有网络播放传了）
        start(uri.toString(), uri, maskResume = true)
    }

    /**
     * 播放网络地址。
     *
     * 两条路：
     * - `smb://`：走 SMB 那套（补凭据进 URL、编码路径、记住 NAS 密码、允许同目录字幕）。
     * - `http/https/ftp/sftp/rtsp/...`：**原样**交给 libVLC，不再二次编码（以前统一过 encodePath，
     *   会把地址里的 `%20` 编成 `%2520`，签名链接/中文名直接 404）；账号密码走媒体选项，
     *   不碰 NAS 存的那份密码。
     */
    fun openNetwork(
        input: String,
        user: String,
        password: String,
        subtitles: List<String> = emptyList(),
    ) {
        if (released) return
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return
        val scheme = runCatching { Uri.parse(trimmed).scheme?.lowercase() }.getOrNull()
        val isSmb = scheme == "smb"
        if (!isSmb && scheme !in URL_SCHEMES) {
            errorMessage = "地址要以 smb:// 或 http:// 开头；也支持 ftp / sftp / rtsp / .m3u8 等"
            return
        }
        // 记下原始路径与凭据：字幕菜单的「选同目录字幕」要用它们去列目录 / 补凭据
        currentSmbPath = if (isSmb) trimmed else null
        smb.setCredentials(user, password)
        // 凭据统一塞进 URL 的 authority 段：libVLC 的 HTTP 访问会把 userinfo 转成
        // Authorization 头（实测 :http-user / :http-pwd 那两个媒体选项不生效）。
        // SMB 还要额外做一次路径编码（给 VLC 的 MRL 用），其它协议**不能**再编码，
        // 否则地址里的 %20 会变成 %2520。
        val mrl = if (isSmb) {
            // 凭据默认不进 MRL（避免出现在任何日志/诊断里），改用 :smb-user/:smb-pwd
            smb.playbackMrl(trimmed)
        } else {
            withCredentials(trimmed, user.trim(), password)
        }
        // 失败排查用：只记用户名和密码长度，不记密码本身
        Diagnostics.log(
            "Open",
            "openNetwork user=" + user.trim() +
                " pwdLen=" + password.length +
                " subs=" + subtitles.size +
                " mrl=" + maskCredential(mrl),
        )
        // 只有 SMB 才把用户名/密码记到 NAS 那套设置里；
        // 播一个 HTTP 流不该覆盖掉 NAS 里存的密码。
        if (isSmb) {
            lastUser = user.trim()
            prefs.edit()
                .putString(KEY_USER, user.trim())
                .apply()
            if (rememberPassword) {
                SecureStore.savePassword(appContext, password)
                savedPassword = password
            }
        }
        autoMatchedSubtitles = if (isSmb) {
            subtitles.map { path -> smb.subtitleMrl(path) }
        } else {
            emptyList()
        }
        // 用户主动打开：续播时用黑底盖住定位过程（内部重建不盖，避免回前台多黑几秒）
        start(mrl, null, maskResume = true)
    }

    /**
     * 连接 NAS 成功时也记下密码。
     *
     * 以前只有播放 smb 视频（[openNetwork]）时才存密码，结果是：先用新密码连上、
     * 但没有播过片，重启后读到的还是旧密码，于是"连接成功、列举却 Access denied"。
     */
    fun rememberNasPassword(user: String, password: String) {
        lastUser = user.trim()
        prefs.edit().putString(KEY_USER, user.trim()).apply()
        if (rememberPassword && password.isNotEmpty()) {
            SecureStore.savePassword(appContext, password)
            savedPassword = password
        }
    }

    /** 记住密码开关；关掉时立即清除已保存的密码。 */
    fun setRememberPassword(value: Boolean) {
        rememberPasswordState = value
        prefs.edit().putBoolean(KEY_REMEMBER_PASSWORD, value).apply()
        if (!value) {
            SecureStore.clearPassword(appContext)
            savedPassword = ""
        } else if (savedPassword.isEmpty()) {
            savedPassword = SecureStore.loadPassword(appContext)
        }
    }

    fun clearSavedPassword() {
        SecureStore.clearPassword(appContext)
        savedPassword = ""
    }

    private fun start(source: String, uri: Uri?, maskResume: Boolean = false) {
        if (released) return
        startSeq++
        val seq = startSeq
        hideResumeMask("切换媒体")
        val tCall = SystemClock.elapsedRealtime()
        ensurePlayerConfig()
        savePosition()
        persistVideoState()
        // 从这一刻起 0.8 秒内禁止保存：期间播放器里可能还是旧片的数据
        noSaveUntilMs = SystemClock.elapsedRealtime() + 800L
        logcatCaptured = false
        val tStop = SystemClock.elapsedRealtime()
        mediaPlayer.stop()
        val stopCost = SystemClock.elapsedRealtime() - tStop
        if (stopCost >= 200) {
            Diagnostics.log("Perf", "stop() 阻塞 " + stopCost + "ms（主线程）")
        }
        val cfgCost = tStop - tCall
        if (cfgCost >= 200) {
            Diagnostics.log("Perf", "ensurePlayerConfig 用了 " + cfgCost + "ms（主线程）")
        }
        errorMessage = null
        currentSource = source
        hasMedia = true
        title = displayNameOf(source, uri)
        subtitleDelayMs = 0L
        aspectMode = settings.defaultAspect.value
        pendingSubtitles =
            if (settings.autoLoadSubtitle.value) autoMatchedSubtitles else emptyList()
        pendingAudios = emptyList()
        desiredAudioTrack = null
        desiredSubtitleTrack = null
        storedSpeed = -1f
        externalSubtitleUris.clear()
        externalAudioUris.clear()

        val stored = if (settings.rememberVideoState.value) videoStates.load(source) else null
        if (stored != null) {
            runCatching { AspectMode.valueOf(stored.aspect) }.getOrNull()?.let { aspectMode = it }
            subtitleDelayMs = stored.subtitleDelayMs
            storedSpeed = stored.speed
            if (stored.audioTrackId >= 0) {
                desiredAudioTrack = stored.audioTrackId to stored.audioTrackName
            }
            desiredSubtitleTrack = stored.subtitleTrackId to stored.subtitleTrackName
            pendingAudios = stored.externalAudios
            // 同名自动匹配的优先，其后补上上次手动加载的
            // 自动匹配的和上次手动加载的可能是同一个文件（两个字符串编码方式不同），
            // 按"解码后的文件名"去重，否则字幕菜单里会出现两条一模一样的轨道。
            pendingSubtitles = (pendingSubtitles + stored.externalSubtitles)
                .distinctBy { decodedFileNameOf(it) }
        }
        val primaryKey = positionKey(source, uri)
        val legacyKey = key(source)
        currentIsWmvLike = displayNameOf(source, uri).lowercase().let {
            it.endsWith(".wmv") || it.endsWith(".asf")
        }
        resumeMaskRequested = maskResume
        pendingResume = prefs.getLong(primaryKey, 0L).takeIf { it > 0L }
            ?: prefs.getLong(legacyKey, 0L)
        Diagnostics.log(
            "Resume",
            "读取进度 key=" + primaryKey + " legacy=" + legacyKey + " → " + formatDurationMs(pendingResume),
        )
        val retryAt = recovery.takeResumeMs()
        if (retryAt >= 0) pendingResume = retryAt
        trackPreferenceApplied = false
        recovery.resetForNewMedia()
        voutSeen = false
        stallTicks = 0
        stallRecoveryCount = 0
        lastHeartbeatPos = -1L
        lastSeekTargetMs = -1L
        durationKeeper.reset()
        resolveAuthoritativeDuration(source)
        lastKnownPosMs = 0L
        bogusEndCount = 0
        seekCoalescer.reset()
        seekTimerPosted = false
        mainHandler.removeCallbacks(seekCoalescerTask)
        clearAbLoop()
        mainHandler.removeCallbacks(heartbeat)
        externalAudioNames.clear()
        externalSubtitleNames.clear()
        resumeApplied = pendingResume <= RESUME_THRESHOLD_MS
        startAtMs = if (pendingResume > RESUME_THRESHOLD_MS) pendingResume else 0L

        Diagnostics.log(
            "Start",
            "source=" + maskCredential(source) +
                " scheme=" + source.substringBefore(':', "?") +
                " pwdLen=" + passwordLengthIn(source) +
                " openFd=" + (openFd != null) +
                " decoder=" + settings.decoderMode.value +
                " hdrCompat=" + settings.hdrCompat.value +
                " forceSoft=" + forceSoftDecode +
                " viewsAttached=" + viewsAttached +
                " layout=" + (videoLayout?.let { it.width.toString() + "x" + it.height } ?: "null"),
        )
        val media = buildMedia(source, uri)
        mediaPlayer.media = media
        playerSource = source
        playerOpenUri = lastOpenUri
        media.release()

        // 注意：不要在这里挂外挂字幕——libVLC 在 play 之前 addSlave 会返回 true 但不生效，
        // 必须等 Playing 事件（见 handleEvent）
        setSpeed(storedSpeedForCurrent())
        if (subtitleDelayMs != 0L) {
            mediaPlayer.spuDelay = subtitleDelayMs * 1000L
        }
        applyAspect()
        applyAudioDelay()
        requestFocus()
        applyVolumeBoost()
        playWhenViewReady()
        mainHandler.postDelayed({
            if (!released && seq == startSeq) logTrackSnapshot("打开媒体 2.5s 后")
        }, 2500)
    }

    /**
     * 首帧前必须已经有视频 surface，否则 MediaCodec 硬件解码初始化失败会一直黑屏（音频正常）。
     * 画面还没就绪时先挂起播放，attachViews 完成后再补播；最多等 600ms，避免布局异常时卡死。
     */
    private fun playWhenViewReady() {
        val seq = startSeq
        val layout = videoLayout
        Diagnostics.log(
            "Play",
            "playWhenViewReady viewsAttached=" + viewsAttached +
                " layout=" + (layout?.let { it.width.toString() + "x" + it.height } ?: "null"),
        )
        if (viewsAttached) {
            pendingPlayAfterAttach = false
            Diagnostics.log("Play", "画面已就绪，立即 play()")
            mediaPlayer.play()
            armVoutWatchdog()
            return
        }
        // layout 为 null 说明 PlayerScreen 还没把 VideoLayout 交进来，同样要等，
        // 否则 MediaCodec 在没有 surface 的情况下初始化会失败（黑屏有声）。
        pendingPlayAfterAttach = true
        Diagnostics.log("Play", "画面未就绪，挂起播放，等 attach")
        maybeAttachViews()
        if (layout != null) layout.post { if (!released && seq == startSeq) deliverPendingPlay() }
        mainHandler.postDelayed({ if (!released && seq == startSeq) deliverPendingPlay() }, 120)
        mainHandler.postDelayed({ if (!released && seq == startSeq) deliverPendingPlay() }, 400)
        mainHandler.postDelayed({ if (!released && seq == startSeq) deliverPendingPlay(force = true) }, 1500)
    }

    /**
     * 黑屏看门狗：开始播放 5 秒后如果还没有任何视频输出（Vout），但媒体确实有视频轨，
     * 说明硬件解码器初始化成功却出不了画面，自动切软解重试一次。
     */
    private fun armVoutWatchdog() {
        val seq = startSeq
        mainHandler.postDelayed({
            if (released || seq != startSeq) return@postDelayed
            if (voutSeen || !recovery.canAutoSoftRetry(settings.hdrCompat.value, forceSoftDecode)) return@postDelayed
            val hasVideo = runCatching { mediaPlayer.videoTracks?.isNotEmpty() == true }.getOrDefault(false)
            if (!hasVideo || !mediaPlayer.isPlaying) return@postDelayed
            Diagnostics.log("Watchdog", "5 秒内没有 Vout，切软解重试")
            recovery.onAutoSoftRetry(currentPosition())
            forceSoftDecode = true
            notice = "画面没有输出，已改用软件解码重试"
            val uri = lastOpenUri
            val source = currentSource
            mainHandler.postDelayed({
                if (released || seq != startSeq) return@postDelayed
                if (uri != null) openUri(uri, emptyList()) else source?.let { start(it, null) }
            }, 300)
        }, 5000)
    }

    private fun deliverPendingPlay(force: Boolean = false) {
        if (!pendingPlayAfterAttach) return
        maybeAttachViews()
        if (viewsAttached || force) {
            pendingPlayAfterAttach = false
            Diagnostics.log("Play", "补播 force=" + force + " viewsAttached=" + viewsAttached)
            mediaPlayer.play()
            armVoutWatchdog()
        }
    }

    /** 音画同步：负值让音频提前，用来抵消蓝牙耳机（AAC/LDAC）的链路延迟。 */
    fun setAudioDelay(ms: Int) {
        settings.audioDelayMs.set(ms.coerceIn(-500, 500))
        applyAudioDelay()
    }

    /** 设置页改了开关/数值、或蓝牙设备增删时重新算一次。 */
    fun reapplyAudioDelay() {
        applyAudioDelay()
    }

    private fun isBluetoothOutputActive(): Boolean {
        val am = audioManager ?: return false
        val devices = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrDefault(emptyArray())
        return devices.any { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= 31 && (
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
    }

    private fun effectiveAudioDelayMs(): Int {
        val configured = settings.audioDelayMs.value
        if (!settings.audioDelayOnBluetoothOnly.value) return configured
        return if (isBluetoothOutputActive()) configured else 0
    }

    private fun applyAudioDelay() {
        if (released) return
        bluetoothActive = isBluetoothOutputActive()
        mediaPlayer.audioDelay = effectiveAudioDelayMs() * 1000L
    }

    /** content:// 的显示名（MediaStore 里是真实的文件名）。 */
    private fun displayNameOf(source: String, uri: Uri?): String {
        val target = uri ?: runCatching { Uri.parse(source) }.getOrNull()
        if (target != null && target.scheme == "content") {
            val name = runCatching {
                appContext.contentResolver.query(
                    target, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
                )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
            if (!name.isNullOrBlank()) return name
        }
        return target?.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "视频"
    }

    /**
     * 把字幕变成 libVLC 能直接读的本地 UTF-8 文件。
     *
     * 两个坑一起处理：
     * 1. `addSlave` 不认 `content://`，所以要落成本地文件；
     * 2. libVLC 默认按 UTF-8 解字幕，GBK/GB18030/Big5 编码的 .srt 会整片乱码（实测《海盗电台》
     *    的简体是 GB18030、繁体是 Big5）。这里先自己判编码转成 UTF-8 再喂给它。
     */
    private fun subtitlePathFor(uriString: String): String? {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        val bytes = when (uri.scheme?.lowercase()) {
            "content" -> runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            "smb" -> smb.readBytes(uriString)
            "file" -> runCatching { File(uri.path ?: return null).readBytes() }.getOrNull()
            null -> runCatching { File(uriString).readBytes() }.getOrNull()
            else -> return uriString      // http 之类原样交给 libVLC
        } ?: return null
        if (bytes.isEmpty()) return null
        Diagnostics.log("Sub", "字幕字节 " + bytes.size + "，开始判定编码")
        val ext = uriString.substringAfterLast('/').substringAfterLast('.', "srt").lowercase().take(5)
        val dir = File(appContext.cacheDir, "subs").apply { mkdirs() }
        val out = File(dir, Integer.toHexString(bytes.contentHashCode()) + "-" + bytes.size + "." + ext)
        if (!out.exists() || out.length() == 0L) {
            val utf8 = SubtitleText.toUtf8(bytes) ?: return null
            runCatching { out.writeBytes(utf8) }.getOrNull()
        }
        if (out.length() == 0L) return null
        // 字幕缓存也有上限：否则每看过一部带外挂字幕的片就多一个文件，只增不减
        runCatching { trimSubtitleCache() }
        return android.net.Uri.fromFile(out).toString()
    }

    /**
     * 清理 cache/subs：超过 30 天没动过的删掉；总量超过 50 MB 时按最久未用删到上限以内。
     *
     * 这些文件是"挂字幕时转成 UTF-8 的副本"，同名同内容按内容哈希复用，不会重复存；
     * 但看过的片越多文件越多，所以和封面缓存一样需要 TTL + 上限。
     */
    private fun trimSubtitleCache() {
        val dir = File(appContext.cacheDir, "subs")
        val files = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        var total = 0L
        val alive = ArrayList<File>(files.size)
        for (f in files) {
            if (now - f.lastModified() > SUBTITLE_CACHE_TTL_MS) {
                f.delete()
                continue
            }
            total += f.length()
            alive.add(f)
        }
        if (total <= SUBTITLE_CACHE_MAX_BYTES) return
        alive.sortBy { it.lastModified() }
        for (f in alive) {
            if (total <= SUBTITLE_CACHE_MAX_BYTES) break
            total -= f.length()
            f.delete()
        }
    }


    /**
     * 记住 NAS 地址——**只记用户在登录页填的那个地址**。
     *
     * 以前这里会被「当前浏览到的目录」反复覆盖：进到深层目录、杀进程、重开，
     * 登录页地址就变成那个深层目录；直接连接后根目录也变成它，连"上一层"都点不动。
     * 现在浏览过程完全不碰这个值，只有连接成功时才写一次。
     */
    fun rememberNasAddress(address: String) {
        val trimmed = address.trimEnd('/')
        if (trimmed.isEmpty()) return
        lastServer = trimmed
        prefs.edit().putString(KEY_SERVER, trimmed).apply()
    }

    private fun closeOpenFd() {
        runCatching { openFd?.close() }
        openFd = null
    }

    private fun buildMedia(source: String, uri: Uri?): Media {
        val target = uri ?: Uri.parse(source)
        closeOpenFd()
        val media = if (target.scheme == "content") {
            // MediaStore / SAF 的 content:// 只能用 fd 打开
            val pfd = runCatching { appContext.contentResolver.openFileDescriptor(target, "r") }.getOrNull()
            openFd = pfd
            if (pfd != null) Media(libVlc, pfd.fileDescriptor) else Media(libVlc, target)
        } else {
            Media(libVlc, target)
        }
        media.setHWDecoderEnabled(settings.decoderMode.value == DecoderMode.AUTO, false)
        // AVI 的针对性处理（实测症状：卡顿、拖动后画面不动但声音继续）：
        // 1) 这类片源多为 XviD/DivX（MPEG-4 Part 2），多数 Android 设备没有可用的硬件解码器，
        //    硬解失败/花屏就表现为卡顿；MPEG-4 Part 2 软解很轻，直接走软解更稳。
          // 2) AVI 索引缺失/损坏时，VLC 自带的 avi 模块 seek 会直接读到 EOF（画面停住、声音继续）；
          //    改用 ffmpeg 的 avformat 解复用器（MX 用的就是它），它会重建/扫描索引，跳转正常。
        // 按显示名判断：content:// 的 URL 里没有扩展名，直接看 source 会漏掉本地 AVI
        val isAvi = displayNameOf(source, uri).endsWith(".avi", ignoreCase = true)
        if (isAvi) {
            media.setHWDecoderEnabled(false, false)
            media.addOption(":demux=avformat")
            Diagnostics.log("Media", "AVI 片源：强制软解 + 使用 avformat 解复用器")
        }
        // .ts / .m2ts / .mts 也强制走 avformat 解复用器：
        // 实测有"后缀写 .ts、实际是 MP4（ftypmp42）"的片源，libVLC 按后缀选 mpegts 解复用器
        // 会解不出来 —— 表现是时长未知（0:00）、进度条失效、点快进直接跳到末尾。
        // avformat 按内容识别容器，MP4 和真 TS 都能处理，真 TS 的 seek 也走它的字节估算。
        val name = displayNameOf(source, uri)
        val isTsLike = name.endsWith(".ts", ignoreCase = true) ||
            name.endsWith(".m2ts", ignoreCase = true) ||
            name.endsWith(".mts", ignoreCase = true)
        if (isTsLike) {
            media.addOption(":demux=avformat")
            Diagnostics.log("Media", "TS 类片源：使用 avformat 解复用器（按内容识别容器）")
        }
        if (!source.startsWith("content://") && !source.startsWith("file://")) {
            media.addOption(":network-caching=${settings.networkCachingMs.value}")
        }
        if (source.startsWith("smb://", ignoreCase = true)) {
            // SMB 单独一份缓存：seek 后要重新填充的量，直接决定"跳转完多久出画面"
            media.addOption(":smb-caching=${settings.smbCachingMs.value}")
            // 凭据走媒体选项（libVLC 3.6 支持 smb-user/smb-pwd）；兜底见 SmbSession.urlFallback
            smb.applyMediaOptions(media)
            smb.credentialLog()?.let { Diagnostics.log("Smb", "凭据走媒体选项 " + it) }
        }
        if (startAtMs > 0) {
            // 打开即定位：避免"先出 0 秒的画面再跳到目标位置"的可见跳转
            media.addOption(":start-time=" + String.format(java.util.Locale.US, "%.3f", startAtMs / 1000.0))
            Diagnostics.log("Resume", "打开即定位 start-time=" + formatDurationMs(startAtMs))
        }
        return media
    }

    /** 从 0 重新播放当前媒体（循环、或用户要求从头播放）。 */
    fun restartFromBeginning() {
        if (released) return
        val source = currentSource ?: return
        pendingResume = 0L
        resumeApplied = true
        mediaPlayer.stop()
        val media = buildMedia(source, null)
        mediaPlayer.media = media
        playerSource = source
        playerOpenUri = lastOpenUri
        media.release()
        applyAspect()
        applyAudioDelay()
        requestFocus()
        mediaPlayer.play()
    }

    /** 把候选的同名字幕挂上去（只挂第一个为选中，其余作为可切换轨道）。 */
    /**
     * 把候选字幕挂上去。
     *
     * 字幕要先落成本地 UTF-8 文件（见 [subtitlePathFor]），而 NAS 字幕要读网络——
     * 这里必须避开主线程，否则直接 NetworkOnMainThreadException。纯本地文件走同步快路，
     * 其余丢到后台线程处理，完了再回主线程挂载。
     */
    private fun applyPendingSubtitles() {
        val seq = startSeq
        val subtitles = pendingSubtitles
        val audios = pendingAudios
        pendingSubtitles = emptyList()
        pendingAudios = emptyList()
        if (subtitles.isEmpty() && audios.isEmpty()) return
        val needsIo = (subtitles + audios).any { needsBackgroundPrepare(it) }
        if (!needsIo) {
            attachPrepared(subtitles, audios, subtitles.mapNotNull { subtitlePathFor(it) })
            return
        }
        Thread({
            val resolved = subtitles.mapNotNull { path ->
                runCatching { subtitlePathFor(path) }.getOrNull()
            }
            mainHandler.post {
                if (released) return@post
                if (seq != startSeq) {
                    Diagnostics.log("Sub", "丢弃上一部片的字幕准备结果（已切到别的片子）")
                    return@post
                }
                attachPrepared(subtitles, audios, resolved)
            }
        }, "subtitle-prep").start()
    }

    /** 这几种来源要读磁盘/网络，不能在主线程做。 */
    private fun needsBackgroundPrepare(uriString: String): Boolean {
        val scheme = runCatching { Uri.parse(uriString).scheme?.lowercase() }.getOrNull()
        return scheme == "smb" || scheme == "content" || scheme == null || scheme == "file"
    }

    private fun attachPrepared(
        subtitles: List<String>,
        audios: List<String>,
        resolved: List<String>,
    ) {
        if (released) return
        val seq = startSeq
        if (audios.isNotEmpty()) {
            audios.forEach { path ->
                runCatching {
                    mediaPlayer.addSlave(IMedia.Slave.Type.Audio, Uri.parse(path), false)
                }
            }
            externalAudioUris.clear()
            externalAudioUris.addAll(audios)
        }
        if (subtitles.isEmpty()) return
        val before = mediaPlayer.spuTracks?.map { it.id }?.toSet() ?: emptySet()
        Diagnostics.log("Sub", "挂载候选 " + subtitles.size + " 条，可解析 " + resolved.size + " 条")
        resolved.forEachIndexed { index, path ->
            val added = runCatching {
                mediaPlayer.addSlave(
                    IMedia.Slave.Type.Subtitle,
                    Uri.parse(path),
                    index == 0,
                )
            }.getOrDefault(false)
            Diagnostics.log("Sub", "挂字幕[" + index + "] ok=" + added + " " + path.substringAfterLast('/'))
        }
        scheduleExternalMark(
            isAudio = false,
            before = before,
            names = subtitles.map { path -> decodedFileNameOf(path) },
        )
        ensureExternalSpuSelected(before)
        // WMV/ASF 的坑：开播瞬间挂上去的轨道是"半成品"——轨道列表里有、也能被选中，
        // 但解码器不出画面（手动晚点选就正常）。实测必须再 addSlave 一次才真正生效，
        // 单纯把第一次挂载推迟到 4 秒也不行（第 7 集验证过）。
        if (currentIsWmvLike) {
            mainHandler.postDelayed({
                if (released) return@postDelayed
                if (seq != startSeq) {
                    Diagnostics.log("Sub", "WMV 二次挂载跳过：已切到别的片子")
                    return@postDelayed
                }
                resolved.forEach { path ->
                    val ok = runCatching {
                        mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(path), true)
                    }.getOrDefault(false)
                    Diagnostics.log("Sub", "WMV 二次挂载 ok=" + ok + " " + path.substringAfterLast('/'))
                }
            }, 4_000)
        }

    }

    /**
     * 兜底：把刚挂上的外挂字幕显式选中。
     *
     * WMV/ASF 这类容器在"刚开播"时，`addSlave(select = true)` 会返回 true、轨道也确实加进了列表，
     * 但 libVLC 不会真的切到它（`spuTrack` 仍是 -1）——表现就是"字幕识别到了却不显示"，
     * 手动在菜单里再选一次就正常（那时播放器已经跑了几秒）。
     *
     * 这里在 0.8 / 2.5 / 5 / 9 秒各查一次：只要新轨道在就显式 setSpuTrack。
     * 若用户事先明确关掉了字幕（desiredSubtitleTrack 为 -1），不抢用户的选择。
     */
    private fun ensureExternalSpuSelected(before: Set<Int>) {
        val seq = startSeq
        // 只有"上次明确关掉了字幕"才不干预（记住的轨道 id = -1）。
        // 注意不能因为 desiredSubtitleTrack 非空就跳过：那多半是上次手动选的外挂轨，
        // 而 applyTrackPreferences 在 600ms 跑的时候外挂轨还没挂上，匹配必然落空。
        if (desiredSubtitleTrack?.first == -1) return
        // WMV/ASF 上 spuTrack 会被"接受但不出画面"：刚开播时设一次不够，
        // 解码器就绪前设置等于没设。这里多次重试，每次都把目标轨重新 set 一遍。
        for (delayMs in longArrayOf(800L, 2_500L, 5_000L, 9_000L)) {
            mainHandler.postDelayed({
                if (released || seq != startSeq || desiredSubtitleTrack?.first == -1) return@postDelayed
                runCatching {
                    val tracks = mediaPlayer.spuTracks ?: return@runCatching
                    // spuTracks 里含 id = -1 的 "Disable" 项，不能当成外挂轨
                    val added = tracks.filter { it.id >= 0 && it.id !in before }
                    if (added.isEmpty()) return@runCatching
                    // 选**最后**挂上的那条：WMV 上第一条是半成品，后挂的才真正出画面
                    val target = added.last().id
                    val current = mediaPlayer.spuTrack
                    mediaPlayer.spuTrack = target
                    Diagnostics.log(
                        "Sub",
                        "补选外挂字幕 id=" + target + " 当前=" + current +
                            " 结果=" + mediaPlayer.spuTrack + " 候选=" + added.map { it.id } +
                            " @" + delayMs + "ms",
                    )
                }
            }, delayMs)
        }
    }

    private fun handleEndReached() {
        val pos = currentPosition()
        val total = duration()
        val premature = durationKeeper.looksPremature(pos, 60_000L)
        // 离结尾还差一分钟以上就报 EndReached，几乎肯定是误报（SMB + MP4 上 length 会乱跳）。
        // 这时不能当成"播完"：既不能清进度、跳下一集，也不能让播放器停在 Ended 状态
        // （Ended 下 play() 是空操作，用户按播放键会毫无反应）。按"播放中断"重开回到原位置。
        if (total > 0 && pos > 0 && premature) {
            val st = runCatching { mediaPlayer.playerState }.getOrDefault(-1)
            val rawLen = runCatching { mediaPlayer.length }.getOrDefault(-1L)
            val playing = runCatching { mediaPlayer.isPlaying }.getOrDefault(false)
            Diagnostics.log(
                "Event",
                "EndReached 误报：pos=" + pos + "ms / 总长 " + total + "ms（libVLC 报价 " + rawLen +
                    "）state=" + st + " isPlaying=" + playing +
                    "，按中断处理（第 " + (bogusEndCount + 1) + " 次）",
            )
            // —— 取证：这一刻网络/NAS 通不通？libVLC 那边发生了什么？ ——
            currentSource?.let { SmbProbe.probe(it, "假 EOF") }
            Diagnostics.captureLogcat("假 EOF")
            val source = currentSource
            if (source != null && bogusEndCount < 1) {
                bogusEndCount++
                recovery.requestResumeAt(pos)
                notice = "播放中断，正在回到原位置"
                start(source, null)
            } else if (errorMessage == null) {
                errorMessage = "播放反复中断：这里可能是读取问题，试试「改用软解重试」或稍后再点播放"
            }
            return
        }
        clearPosition()
        val seq = startSeq
        val mode = settings.loopMode.value
        when {
            mode == LoopMode.SINGLE ->
                mainHandler.postDelayed({
                    if (!released && seq == startSeq) restartFromBeginning()
                }, 200)

            hasNext ->
                mainHandler.postDelayed({
                    if (!released && seq == startSeq) playNext()
                }, 300)

            mode == LoopMode.LIST && playlist.isNotEmpty() ->
                mainHandler.postDelayed({
                    if (!released && seq == startSeq) playPlaylistIndex(0)
                }, 300)

            else -> Unit
        }
    }

        /**
     * 续播定位还没落定。
     *
     * 有些容器会忽略 `:start-time`（日志里是「start-time 未生效，补一次 seek」），
     * libVLC 先从 0 开始播，我们 1 秒后才补 seek —— 用户会看到"先播片头、再跳"。
     * 这期间用黑底盖住画面，等定位落定（或最多 2 秒）再撤。
     */
    var resumeMask by mutableStateOf(false)
        private set

    private var resumeMaskTask: Runnable? = null

    private fun showResumeMask() {
        val seq = startSeq
        resumeMaskTask?.let { mainHandler.removeCallbacks(it) }
        resumeMask = true
        val task = Runnable {
            if (released || seq != startSeq) return@Runnable
            resumeMask = false
            resumeApplied = true
            pendingResume = 0L
            Diagnostics.log("Resume", "续播遮罩撤销（超时兜底）")
        }
        resumeMaskTask = task
        mainHandler.postDelayed(task, 2_500)
    }

    private fun hideResumeMask(reason: String) {
        resumeMaskTask?.let { mainHandler.removeCallbacks(it) }
        resumeMaskTask = null
        if (resumeMask) {
            resumeMask = false
            Diagnostics.log("Resume", "续播遮罩撤销（" + reason + "）")
        }
    }

    /** 本次 start 是否来自"用户主动打开"（决定续播时要不要盖黑底）。 */
    private var resumeMaskRequested = false

    private fun applyResumeIfNeeded() {
        if (resumeApplied) return
        val seq = startSeq
        val resume = pendingResume
        if (startAtMs > 0) {
            // 已经用 :start-time 直接打开了；某些容器会忽略该选项，这里做一次校正。
            // 目标固定成本次的 resume（不要读之后可能变化的 pendingResume），
            // 遮罩只在"确实落到目标附近"时撤——否则会把片头那一帧露出来。
            val target = resume
            if (resumeMaskRequested) showResumeMask()
            // 每 250ms 看一次，落定就撤遮罩（比按固定时间点猜快，也不会盖住正确画面）；
            // 600ms 还没定位说明 :start-time 被忽略了，补一次 seek；2.5 秒兜底。
            val startedAt = SystemClock.elapsedRealtime()
            var seekSent = false
            val poll = object : Runnable {
                override fun run() {
                    if (released || seq != startSeq || resumeApplied) return
                    val now = rawPosition()
                    val landed = now > 0 && kotlin.math.abs(now - target) <= 2_000L
                    if (landed) {
                        hideResumeMask("已落到 " + formatDurationMs(now))
                        resumeApplied = true
                        pendingResume = 0L
                        return
                    }
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    if (!seekSent && elapsed >= 600L && now > 0) {
                        Diagnostics.log("Resume", "start-time 未生效，补一次 seek：现在 " + formatDurationMs(now))
                        mediaPlayer.time = target
                        seekSent = true
                        // 补 seek 之后给它一点时间
                        mainHandler.postDelayed(this, 250L)
                        return
                    }
                    if (elapsed < 2_500L) mainHandler.postDelayed(this, 250L)
                }
            }
            mainHandler.postDelayed(poll, 250L)
            return
        }
        var attempts = 0
        val task = object : Runnable {
            override fun run() {
                if (released || seq != startSeq || resumeApplied) return
                // 用 duration()（取见过的最大值）：SMB 上 length 会先报小再变大，
                // 直接用 mediaPlayer.length 可能永远满足不了 length > resume，续播就落空。
                val length = duration()
                if (length > resume) {
                    mediaPlayer.time = resume
                    resumeApplied = true
                    hideResumeMask("补 seek 完成")
                } else if (attempts++ < 20) {
                    mainHandler.postDelayed(this, 300)
                } else {
                    resumeApplied = true
                }
            }
        }
        mainHandler.postDelayed(task, 300)
    }

    // 地址拼装/编码的实现在 SmbUrl（纯逻辑，有单测覆盖历史 bug）
    private fun withCredentials(input: String, user: String, password: String): String =
        SmbUrl.withCredentials(input, user, password)

    // ---------- 画面比例 ----------

    fun setAspect(mode: AspectMode) {
        aspectMode = mode
        applyAspect()
    }

    private fun applyAspect() {
        if (released || videoLayout == null) return
        val scaleType = when (aspectMode) {
            AspectMode.FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
            AspectMode.CROP -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
            AspectMode.STRETCH -> MediaPlayer.ScaleType.SURFACE_FILL
            AspectMode.RATIO_16_9 -> MediaPlayer.ScaleType.SURFACE_16_9
            AspectMode.RATIO_4_3 -> MediaPlayer.ScaleType.SURFACE_4_3
            AspectMode.ORIGINAL -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
        }
        // 用 MediaPlayer 的 ScaleType 而不是自己算 aspectRatio 字符串：
        // libVLC 的 VideoHelper 会在布局变化（旋转/分屏）后按 ScaleType 重新套用，
        // 直接 setAspectRatio 会被它在 onLayoutChange 里覆盖回 BEST_FIT。
        mediaPlayer.videoScale = scaleType
    }

    // ---------- 音轨 / 字幕 ----------

    fun audioTracks(): List<AudioTrackInfo> = audioTracksDetailed()

    fun audioTracksDetailed(): List<AudioTrackInfo> {
        if (released) return emptyList()
        val descriptions = mediaPlayer.audioTracks ?: return emptyList()
        val meta = mediaTrackMap()
          // 同一个外挂音轨被挂两次时按"外挂名 : 原生名"去重；不能查外挂字幕表（复制粘贴错）
          // 之前误用 externalSubtitleNames，会把音轨当字幕处理
          val unique = descriptions.distinctBy { desc -> externalAudioNames[desc.id] ?: desc.name }
        return unique.map { desc ->
            val track = meta[desc.id]
            val language = languageLabel(track?.language ?: "")
            val codec = track?.codec?.uppercase()?.takeIf { it.isNotBlank() } ?: ""
            val channels = (track as? IMedia.AudioTrack)?.channels ?: 0
            val detail = listOfNotNull(
                language.takeIf { it.isNotEmpty() },
                codec.takeIf { it.isNotEmpty() },
                if (channels > 0) "${channels}声道" else null,
            ).joinToString(" · ")
            AudioTrackInfo(
                id = desc.id,
                name = desc.name,
                detail = detail,
                isChinese = isChineseTrack(track?.language ?: "", desc.name),
                external = externalAudioNames.containsKey(desc.id),
            )
        }
    }

    fun currentAudioTrack(): Int = mediaPlayer.audioTrack

    fun setAudioTrack(id: Int) {
        if (released) return
        mediaPlayer.audioTrack = id
    }

    fun subtitleTracks(): List<SubtitleTrackInfo> = subtitleTracksDetailed()

    fun subtitleTracksDetailed(): List<SubtitleTrackInfo> {
        if (released) return emptyList()
        val descriptions = mediaPlayer.spuTracks ?: return emptyList()
        Diagnostics.log(
            "Sub",
            "轨道列表 " + descriptions.joinToString(" | ") { it.id.toString() + ":" + it.name },
        )
        val meta = mediaTrackMap()
        // 同一个字幕文件被挂两次时（自动匹配 + 记忆里的手动加载），libVLC 会给出两条完全
        // 相同的轨道；这里按显示名去重，菜单里只留一条。
        // 去重保留**最后一条**：WMV 上会挂两遍，前一条是"半成品"，后一条才真正出画面
        val unique = descriptions.reversed()
            .distinctBy { desc -> externalSubtitleNames[desc.id] ?: desc.name }
            .reversed()
        return unique.map { desc ->
            val track = meta[desc.id]
            val language = languageLabel(track?.language ?: "")
            val codec = track?.codec?.uppercase()?.takeIf { it.isNotBlank() } ?: ""
            val externalName = externalSubtitleNames[desc.id]
            // 外挂轨：libVLC 给的名字是 "Track 1 - [cache/subs/xxx]"，既丑又暴露缓存路径，
            // 直接用我们记下的原始文件名当标题；内封轨保留 libVLC 的语言名。
            val displayName = externalName ?: desc.name
            val detail = listOfNotNull(
                language.takeIf { it.isNotEmpty() },
                codec.takeIf { it.isNotEmpty() },
            ).joinToString(" · ").ifEmpty { if (externalName != null) "外挂字幕" else "" }
            SubtitleTrackInfo(
                id = desc.id,
                name = displayName,
                detail = detail,
                isChinese = isChineseTrack(track?.language ?: "", displayName),
                external = externalName != null,
            )
        }
    }

    /** 播放信息面板的数据：容器、视频/音频参数、当前轨道与解码方式。 */
    fun mediaInfo(): List<MediaInfoRow> {
        if (released) return emptyList()
        val tracks = runCatching {
            val media = mediaPlayer.media ?: return@runCatching emptyList()
            (0 until media.trackCount).mapNotNull { media.getTrack(it) }
        }.getOrDefault(emptyList())

        val video = tracks.filterIsInstance<IMedia.VideoTrack>().firstOrNull()
        val audio = tracks.filterIsInstance<IMedia.AudioTrack>().firstOrNull()
        val rows = mutableListOf<MediaInfoRow>()
        val source = currentSource.orEmpty()

        val kind = when {
            source.startsWith("smb://", ignoreCase = true) -> "NAS（SMB）"
            source.startsWith("content://", ignoreCase = true) -> "本地"
            source.startsWith("rtsp", ignoreCase = true) -> "网络（RTSP）"
            source.startsWith("ftp", ignoreCase = true) || source.startsWith("sftp", ignoreCase = true) -> "网络（FTP）"
            source.startsWith("http", ignoreCase = true) -> "网络（HTTP）"
            source.contains("://") -> "网络（" + source.substringBefore("://").uppercase() + "）"
            else -> "文件"
        }
        val name = title.ifBlank { source.substringAfterLast('/') }
        rows += MediaInfoRow("文件", name)
        rows += MediaInfoRow("来源", kind)
        rows += MediaInfoRow(
            "容器",
            name.substringAfterLast('.', "").uppercase().ifBlank { "未知" },
        )
        rows += MediaInfoRow(
            "时长",
            formatDurationMs(mediaPlayer.length) + " · 当前 " + formatDurationMs(mediaPlayer.time),
        )

        if (video != null) {
            val fps = if (video.frameRateDen > 0) {
                video.frameRateNum.toFloat() / video.frameRateDen
            } else 0f
            val bitrate = if (video.bitrate > 0) " · ${video.bitrate / 1000} kbps" else ""
            val fpsText = if (fps > 0f) " · " + String.format("%.3f", fps) + " fps" else ""
            rows += MediaInfoRow(
                "视频",
                video.codec.uppercase() + " · " + video.width + "×" + video.height + fpsText + bitrate,
            )
        } else {
            rows += MediaInfoRow("视频", "无视频轨")
        }

        if (audio != null) {
            val bitrate = if (audio.bitrate > 0) " · ${audio.bitrate / 1000} kbps" else ""
            rows += MediaInfoRow(
                "音频",
                audio.codec.uppercase() + " · " + audio.channels + " 声道 · " +
                    audio.rate + " Hz" + bitrate,
            )
        } else {
            rows += MediaInfoRow("音频", "无音频轨")
        }

        val current = currentSubtitleTrack()
        val subtitleText = if (current == -1) {
            "关闭" + if (externalSubtitleNames.isNotEmpty()) "（外挂 ${externalSubtitleNames.size} 条可选）" else ""
        } else {
            subtitleTracksDetailed().firstOrNull { it.id == current }?.let {
                if (it.external) it.name + "（外挂）" else it.name
            } ?: "未知"
        }
        rows += MediaInfoRow("字幕", subtitleText)

        val decoder = when (settings.decoderMode.value) {
            DecoderMode.AUTO -> "自动（硬解优先）"
            DecoderMode.SOFTWARE -> "仅软解"
        } + if (forceSoftDecode) " · 本次已软解回退" else ""
        rows += MediaInfoRow("解码", decoder)
        rows += MediaInfoRow(
            "音频输出",
            if (settings.audioPassthrough.value) "直通（S/PDIF）" else "PCM",
        )
        rows += MediaInfoRow(
            "轨道数",
            "视频 ${tracks.count { it is IMedia.VideoTrack }}" +
                " · 音频 ${tracks.count { it is IMedia.AudioTrack }}" +
                " · 字幕 ${(mediaPlayer.spuTracks?.size ?: 1) - 1}",
        )
        return rows
    }

    /** 播放中每 5 秒记一次状态：位置在走但没 Vout 就是"有声无画"。 */
    private val abTicker = object : Runnable {
        override fun run() {
            if (released) return
            enforceAbLoop()
            if (abActive) mainHandler.postDelayed(this, 400)
        }
    }

    private fun armAbTicker() {
        mainHandler.removeCallbacks(abTicker)
        mainHandler.postDelayed(abTicker, 400)
    }

    /** 心跳：每 5 秒记一次状态，同时做卡死检测（seek 后位置不动）。 */
    private val heartbeat = object : Runnable {
        override fun run() {
            if (released) return
            if (!mediaPlayer.isPlaying) return
            val pos = runCatching { mediaPlayer.time }.getOrDefault(0L)
            if (!durationKeeper.isFrozen) freezeDurationIfReady()
            val stalled = pos > 0L && pos == lastHeartbeatPos
            lastHeartbeatPos = pos
            if (pos > 0L) lastKnownPosMs = pos
            Diagnostics.log(
                "Tick",
                "pos=" + pos + "ms playing=true voutSeen=" + voutSeen +
                    " stalled=" + stalled +
                    " videoTracks=" + (runCatching { mediaPlayer.videoTracks?.size ?: 0 }.getOrDefault(0)) +
                    " audioTracks=" + (runCatching { mediaPlayer.audioTracks?.size ?: 0 }.getOrDefault(0)),
            )
            if (stalled) {
                stallTicks++
                onStall(pos)
            } else {
                stallTicks = 0
            }
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    private fun armHeartbeat() {
        mainHandler.removeCallbacks(heartbeat)
        mainHandler.postDelayed(heartbeat, HEARTBEAT_INTERVAL_MS)
    }

    /**
     * 卡死检测：位置一个心跳周期都没动，说明解码/读取卡住了（拖动进度条后最常见）。
     * 先等两个心跳（给 SMB 缓冲留时间），还不动就自动重跳，最多两次，再不行提示用户。
     */
    private fun onStall(pos: Long) {
        val state = runCatching { mediaPlayer.playerState }.getOrDefault(-1)
        val now = runCatching { mediaPlayer.time }.getOrDefault(-1L)
        val len = runCatching { mediaPlayer.length }.getOrDefault(-1L)
        val playing = runCatching { mediaPlayer.isPlaying }.getOrDefault(false)
        Diagnostics.log(
            "Stall",
            "位置没动 " + pos + "ms（连续 " + stallTicks + " 次心跳）" +
                "state=" + state + " time=" + now + " length=" + len + " isPlaying=" + playing +
                " voutSeen=" + voutSeen +
                " 视频轨=" + (runCatching { mediaPlayer.videoTracks?.size ?: 0 }.getOrDefault(0)) +
                " 最近 seek=" + (if (lastSeekTargetMs >= 0) formatDurationMs(lastSeekTargetMs) else "-") +
                " 距今 " + (SystemClock.elapsedRealtime() - lastSeekAtMs) + "ms" +
                " 已恢复 " + stallRecoveryCount + " 次",
        )
        if (stallTicks == 1) {
            // 取证：位置第一次不动时，用我们自己的 jcifs 探一下同一个文件，判断是网络还是 libVLC
            currentSource?.let { SmbProbe.probe(it, "卡死") }
        }
        if (stallTicks < 2) return
        if (stallRecoveryCount >= 2) {
            if (errorMessage == null) errorMessage = "画面卡住了：可以试试「改用软解重试」或重新打开视频"
            if (stallTicks == 2) Diagnostics.captureLogcat("卡死")
            return
        }
        stallRecoveryCount++
        val target = pos + 2000L
        notice = "画面卡住了，正在自动重跳"
        Diagnostics.log("Stall", "自动恢复：重跳到 " + target + "ms")
        lastHeartbeatPos = -1L
        stallTicks = 0
        runCatching { mediaPlayer.time = target }
    }

    private fun logTrackSnapshot(reason: String) {
        val rows = runCatching { mediaInfo() }.getOrDefault(emptyList())
        if (rows.isEmpty()) return
        Diagnostics.log("Tracks", "---- " + reason + " ----")
        rows.forEach { row -> Diagnostics.log("Tracks", row.label + " = " + row.value) }
    }

    private fun formatDurationMs(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val sec = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec)
        else String.format("%02d:%02d", m, sec)
    }

    /** 媒体自带的轨道元数据（id → Track），只在解析完成后可用。 */
    private fun mediaTrackMap(): Map<Int, IMedia.Track> {
        val media = mediaPlayer.media ?: return emptyMap()
        return runCatching {
            val count = media.trackCount
            (0 until count).mapNotNull { index -> media.getTrack(index) }
                .associateBy { it.id }
        }.getOrDefault(emptyMap())
    }

    private fun languageLabel(language: String): String {
        val value = language.lowercase()
        return when {
            value.startsWith("zh") || value.startsWith("chi") || value.startsWith("zho") -> "中文"
            value.startsWith("en") || value.startsWith("eng") -> "英语"
            value.startsWith("ja") || value.startsWith("jpn") -> "日语"
            value.startsWith("ko") || value.startsWith("kor") -> "韩语"
            value == "und" || value.isBlank() -> ""
            else -> language
        }
    }

    private fun isChineseTrack(language: String, description: String): Boolean {
        val value = language.lowercase()
        if (value.startsWith("zh") || value.startsWith("chi") || value.startsWith("zho")) return true
        val text = description.lowercase()
        return listOf("中文", "简体", "繁体", "国语", "粤语", "chinese", "简中", "繁中").any { text.contains(it) }
    }

    /** 打开视频后按语言偏好选一次轨道；用户之后手动切的不受影响。 */
    private fun applyTrackPreferences(attempt: Int = 0) {
        if (released || trackPreferenceApplied) return
        val seq = startSeq
        val audioReady = audioTracksDetailed().isNotEmpty()
        if (!audioReady && attempt < 4) {
            // 轨道表可能比 Playing 事件晚一点才就绪，最多再等 2.8 秒
            mainHandler.postDelayed({
                if (!released && seq == startSeq) applyTrackPreferences(attempt + 1)
            }, 700)
            return
        }
        trackPreferenceApplied = true

        val storedAudio = desiredAudioTrack
        if (storedAudio != null) {
            val tracks = audioTracksDetailed()
            val match = tracks.firstOrNull { it.id == storedAudio.first }
                ?: tracks.firstOrNull { it.name == storedAudio.second }
            if (match != null && match.id != currentAudioTrack()) setAudioTrack(match.id)
        } else if (settings.preferChineseAudio.value) {
            val chinese = audioTracksDetailed().firstOrNull { it.isChinese && !it.external }
            if (chinese != null && chinese.id != currentAudioTrack()) setAudioTrack(chinese.id)
        }

        val subtitles = subtitleTracksDetailed()
        // 自动加载/手动加载的外挂字幕优先，不再按偏好覆盖
        val externalSelected = subtitles.any { it.external && it.id == currentSubtitleTrack() }

        val storedSubtitle = desiredSubtitleTrack
        if (storedSubtitle != null && !externalSelected) {
            if (storedSubtitle.first == -1) {
                if (currentSubtitleTrack() != -1) setSubtitleTrack(-1)
                return
            }
            val match = subtitles.firstOrNull { it.id == storedSubtitle.first }
                ?: subtitles.firstOrNull { it.name == storedSubtitle.second }
            if (match != null && match.id != currentSubtitleTrack()) setSubtitleTrack(match.id)
            return
        }
        if (externalSelected) return

        when (settings.subtitlePreference.value) {
            SubtitlePreference.OFF -> if (currentSubtitleTrack() != -1) setSubtitleTrack(-1)
            SubtitlePreference.CHINESE -> {
                val chinese = subtitles.firstOrNull { it.isChinese }
                if (chinese != null) {
                    if (chinese.id != currentSubtitleTrack()) setSubtitleTrack(chinese.id)
                } else if (subtitles.isEmpty() && currentSubtitleTrack() != -1) {
                    setSubtitleTrack(-1)
                }
            }
            SubtitlePreference.FIRST -> subtitles.firstOrNull()?.let {
                if (it.id != currentSubtitleTrack()) setSubtitleTrack(it.id)
            }
        }
    }

    fun currentSubtitleTrack(): Int = mediaPlayer.spuTrack

    fun setSubtitleTrack(id: Int) {
        if (released) return
        mediaPlayer.spuTrack = id
    }

    /** 挂一个外挂音轨并立即切过去；失败返回 false。 */
    fun addExternalAudio(uri: Uri): Boolean {
        if (released) return false
        val before = mediaPlayer.audioTracks?.map { it.id }?.toSet() ?: emptySet()
        val ok = runCatching {
            mediaPlayer.addSlave(IMedia.Slave.Type.Audio, uri, true)
        }.getOrDefault(false)
        if (!ok) {
            errorMessage = "外挂音轨加载失败（格式不支持或文件无法读取）"
            return false
        }
        if (!externalAudioUris.contains(uri.toString())) externalAudioUris.add(uri.toString())
        scheduleExternalMark(isAudio = true, before = before, names = listOf(fileNameOf(uri)))
        return true
    }

    private fun fileNameOf(uri: Uri): String =
        runCatching { uri.lastPathSegment?.substringAfterLast('/') }.getOrNull()
            ?.let { Uri.decode(it) }
            ?: "外挂文件"

    /** MRL 的最后一段是百分号编码的，显示前要解回来（中文/括号/空格都会编码）。 */
    private fun decodedFileNameOf(raw: String): String = SmbUrl.decodedFileName(raw)

    /** 加了外挂轨道后 AS 是异步出现的，延迟一点比对 id 差值来打"外挂"标记。 */
    private fun scheduleExternalMark(isAudio: Boolean, before: Set<Int>, names: List<String>) {
        val seq = startSeq
        mainHandler.postDelayed({
            if (released || seq != startSeq) return@postDelayed
            val after = (if (isAudio) mediaPlayer.audioTracks else mediaPlayer.spuTracks)
                ?.map { it.id }?.toSet() ?: return@postDelayed
            val newIds = (after - before).sorted()
            val target = if (isAudio) externalAudioNames else externalSubtitleNames
            newIds.forEachIndexed { index, id ->
                target[id] = names.getOrElse(index) { names.firstOrNull() ?: "外挂文件" }
            }
        }, 500)
    }

    /** 返回是否成功挂上外挂字幕。 */
    /**
     * 挂一条外挂字幕。返回是否“已受理”——真正挂上是在后台线程转码完之后，
     * 失败会走 [errorMessage] 弹提示，所以这里是乐观返回。
     */
    fun addExternalSubtitle(uri: Uri): Boolean {
        if (released) return false
        val seq = startSeq
        val raw = uri.toString()
        Thread({
            val realPath = runCatching { subtitlePathFor(raw) }.getOrNull()
            mainHandler.post {
                if (released) return@post
                if (seq != startSeq) {
                    Diagnostics.log("Sub", "丢弃上一部片的手动字幕（已切到别的片子）")
                    return@post
                }
                attachSingleSubtitle(raw, uri, realPath)
            }
        }, "subtitle-prep").start()
        return true
    }

    private fun attachSingleSubtitle(raw: String, uri: Uri, realPath: String?) {
        if (released) return
        val before = mediaPlayer.spuTracks?.map { it.id }?.toSet() ?: emptySet()
        val ok = runCatching {
            mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(realPath ?: raw), true)
        }.getOrDefault(false)
        Diagnostics.log("Sub", "手动挂字幕 ok=" + ok + " " + raw.substringAfterLast('/'))
        if (!ok) {
            errorMessage = "外挂字幕加载失败（可尝试换一个文件格式，如 .srt/.ass）"
            return
        }
        if (!externalSubtitleUris.contains(raw)) externalSubtitleUris.add(raw)
        scheduleExternalMark(isAudio = false, before = before, names = listOf(fileNameOf(uri)))
    }

    fun changeSubtitleDelay(deltaMs: Long) {
        if (released) return
        subtitleDelayMs += deltaMs
        mediaPlayer.spuDelay = subtitleDelayMs * 1000L
    }

    fun resetSubtitleDelay() {
        if (released) return
        subtitleDelayMs = 0L
        mediaPlayer.spuDelay = 0L
    }

    // ---------- 播放控制 ----------

    fun setSpeed(value: Float) {
        if (released) return
        val clamped = value.coerceIn(0.25f, 4f)
        speedState = clamped
        mediaPlayer.rate = clamped
    }

    /** 播放器真实位置：内部判断（定位是否生效、是否卡住）必须用它，不能用被遮罩覆盖的 [currentPosition]。 */
    private fun rawPosition(): Long = if (released) 0L else mediaPlayer.time.coerceAtLeast(0L)

    fun currentPosition(): Long {
        if (released) return 0L
        val raw = mediaPlayer.time.coerceAtLeast(0L)
        // 续播定位还没落定（遮罩还盖着）时，libVLC 的 time 还是 0；
        // 直接返回续播目标，避免控制条先显示 00:00 再跳到 00:29。
        if (resumeMask && pendingResume > 0L) return pendingResume
        return raw
    }

    fun duration(): Long {
        if (released) return 0L
        val raw = runCatching { mediaPlayer.length }.getOrDefault(0L).coerceAtLeast(0L)
        if (!durationKeeper.isFrozen && voutSeen) freezeDurationIfReady()
        if (durationKeeper.shouldLogMismatch(raw)) {
            Diagnostics.log(
                "Duration",
                "libVLC 报价 " + formatDurationMs(raw) + " 与冻结值 " + formatDurationMs(durationKeeper.frozenMs) + " 相差超过 10%",
            )
        }
        return durationKeeper.effective(raw)
    }

    /** 读缓存的时长（上次播放时冻结下来的值），命中就不再依赖 libVLC。 */
    private fun resolveAuthoritativeDuration(source: String) {
        val cached = prefs.getLong(durationKey(source), 0L)
        if (durationKeeper.adoptCached(cached)) {
            Diagnostics.log("Duration", "用缓存时长 " + formatDurationMs(cached))
        }
    }

    /**
     * 冻结时长：取 libVLC **解析完成之后**报的值（Vout 那一刻它已经把 moov 读完了），
     * 之后不再采用它的报价。libVLC 在拿不到索引时会报 0 而不是报个假值，所以首值可信。
     */
    private fun freezeDurationIfReady() {
        val raw = runCatching { mediaPlayer.length }.getOrDefault(0L)
        if (durationKeeper.freezeIfReady(raw, voutSeen)) {
            persistDuration(raw)
            Diagnostics.log("Duration", "冻结时长 " + formatDurationMs(raw) + "（来源：libVLC 解析完成后的值）")
        }
    }

    private fun durationKey(source: String): String = "dur_" + key(source)

    private fun persistDuration(ms: Long) {
        if (ms <= 0) return
        val source = currentSource ?: return
        prefs.edit().putLong(durationKey(source), ms).apply()
    }

    fun isPlaying(): Boolean = !released && mediaPlayer.isPlaying

    fun isReleased(): Boolean = released

    /** 恢复播放（拿焦点后 play）。 */
    fun play() {
        if (released) return
        requestFocus()
        val state = runCatching { mediaPlayer.playerState }.getOrNull()
        if (state == IMedia.State.Ended) {
            // libVLC 停在 Ended 状态时 play() 是空操作，用户会觉得"卡住了、点不动"。
            // 这里改成重开当前媒体：正常播完的从头来，中途被打断的回到原位置。
            val source = currentSource
            val total = duration()
            val nearEnd = total > 0 && lastKnownPosMs >= total - 5_000
            val resumeAt = if (!nearEnd && lastKnownPosMs > 0) lastKnownPosMs else 0L
            Diagnostics.log(
                "Play",
                "Ended 状态点播放：重开并定位到 " + formatDurationMs(resumeAt) +
                    "（最后位置 " + formatDurationMs(lastKnownPosMs) + " / 总长 " + formatDurationMs(total) + "）",
            )
            if (source != null) {
                recovery.requestResumeAt(resumeAt)
                start(source, null)
                return
            }
        }
        mediaPlayer.play()
    }

    fun playPause() {
        if (released) return
        if (mediaPlayer.isPlaying) pause() else play()
    }

    /**
     * 跳转。**高频请求会合并**：250ms 内连续来多个目标时只下发最后一个。
     *
     * 为什么需要：SMB 上的大 MP4（moov 在尾部）连续下 seek 时，输入层某次读取失败会被
     * 解复用器当成"读到末尾"，直接抛 EndReached，播放器进 Ended 状态后再点播放没反应。
     * MX Player 里也有同样的补丁，它的日志原文是
     * "Ignore frequent seek request because it may make MediaPlayer get stupid."（200ms 内丢弃）。
     * 我们是"合并"而不是"丢弃"：连点快进的最终落点仍然准确。
     */
    fun seekTo(ms: Long) {
        if (released) return
        val target = ms.coerceIn(0L, duration().let { if (it > 0) it else Long.MAX_VALUE })
        lastSeekTargetMs = target
        lastKnownPosMs = target
        val now = SystemClock.elapsedRealtime()
        if (seekCoalescer.offer(target, now)) {
            mainHandler.removeCallbacks(seekCoalescerTask)
            performSeek(target)
            return
        }
        // 已排队：只有定时器还没挂时才挂一次（节流，不重置计时）
        if (seekCoalescer.isTimerArmed && !seekTimerPosted) {
            seekTimerPosted = true
            mainHandler.postDelayed(seekCoalescerTask, seekCoalescer.windowMs)
        }
    }

    /** 真正把 seek 交给 libVLC。 */
    private fun performSeek(target: Long) {
        if (released) return
        val from = currentPosition()
        val merged = seekCoalescer.takeCoalescedCount()
        Diagnostics.log(
            "Seek",
            "跳到 " + formatDurationMs(target) + "（原 " + formatDurationMs(from) + "）pos=" + target +
                if (merged > 1) "  合并 $merged 次请求" else "",
        )
        lastSeekAtMs = SystemClock.elapsedRealtime()
        seekCoalescer.markIssued(lastSeekAtMs)
        lastHeartbeatPos = -1L
        stallTicks = 0
        runCatching { mediaPlayer.time = target }
    }

    /** 诊断包用：手动触发一次旁路探测（用户点「记录状态」时调用）。 */
    fun probeCurrentSource(note: String) {
        if (released) return
        val src = currentSource ?: return
        SmbProbe.probe(src, note)
    }

    fun savePosition() {
        if (released) return
        if (SystemClock.elapsedRealtime() < noSaveUntilMs) {
            Diagnostics.log("Resume", "跳过保存：媒体切换保护窗口内")
            return
        }
        // 用"播放器里实际加载的源"，而不是用户刚点的那个
        val source = playerSource ?: return
        val position = currentPosition()
        if (position <= POSITION_MIN_VALID_MS) return
        val key = key(source)
        val primaryKey = positionKey(source, playerOpenUri)
        Diagnostics.log("Resume", "保存候选 source=" + source.takeLast(20) + " pos=" + formatDurationMs(currentPosition()) + " 总长=" + formatDurationMs(duration()))
        val length = duration()
        // 「看完」的判定不能固定 30 秒：40 秒的短片看到 10 秒就会被当成看完、进度被清掉
        // （短本地片每次从头开始就是这个原因）。改成 3%，夹在 5 秒 ~ 30 秒之间。
        val nearEnd = if (length > 0) {
            (length / 100 * 3).coerceIn(POSITION_NEAR_END_MIN_MS, POSITION_NEAR_END_MS)
        } else {
            POSITION_NEAR_END_MS
        }
        val finished = length > 0 && position > length - nearEnd
        Diagnostics.log(
            "Resume",
            "保存进度 key=" + primaryKey + " pos=" + formatDurationMs(position) +
                " 总长=" + formatDurationMs(length) + " nearEnd=" + formatDurationMs(nearEnd) +
                (if (finished) " → 判定看完，清除" else " → 写入"),
        )
        if (finished) {
            prefs.edit().remove(primaryKey).remove(key).apply()
        } else {
            prefs.edit().putLong(primaryKey, position).putLong(key, position).apply()
        }
    }

    /** 把当前播放设置写进 VideoStateStore（换片/暂停/退出时调用）。 */
    fun persistVideoState() {
        if (released || !settings.rememberVideoState.value) return
        val source = currentSource ?: return
        if (!hasMedia) return
        val audioName = audioTracksDetailed().firstOrNull { it.id == currentAudioTrack() }?.name ?: ""
        val subtitleName =
            subtitleTracksDetailed().firstOrNull { it.id == currentSubtitleTrack() }?.name ?: ""
        videoStates.save(
            source,
            VideoState(
                speed = speed,
                aspect = aspectMode.name,
                subtitleDelayMs = subtitleDelayMs,
                audioTrackId = currentAudioTrack(),
                audioTrackName = audioName,
                subtitleTrackId = currentSubtitleTrack(),
                subtitleTrackName = subtitleName,
                externalSubtitles = externalSubtitleUris.toList(),
                externalAudios = externalAudioUris.toList(),
            ),
        )
    }

    private fun clearPosition() {
        val source = currentSource ?: return
        prefs.edit().remove(key(source)).apply()
        resumeApplied = true
        pendingResume = 0L
    }

    /** 用户主动暂停：存进度并放弃音频焦点。 */
    fun pause() {
        if (released) return
        mediaPlayer.pause()
        // 暂停时让前台服务停掉每秒的进度刷新（省电）
        runCatching { Playback.onPlayStateChanged?.invoke(false) }
        savePosition()
        persistVideoState()
        abandonFocus()
    }

    fun release() {
        if (released) return
        savePosition()
        persistVideoState()
        closeOpenFd()
        released = true
        abandonFocus()
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
        runCatching { mediaPlayer.stop() }
        runCatching { mediaPlayer.detachViews() }
        videoLayout = null
        runCatching { mediaPlayer.setEventListener(null) }
        runCatching { mediaPlayer.release() }
        runCatching { libVlc.release() }
    }

    /** 把 MRL 里的密码换成 ***，日志才能直接外发。 */
    private fun maskCredential(text: String): String =
        text.replace(Regex("(://[^:/@]*:)([^@/]*)(@)"), "$1***$3")

    /** MRL 里密码段的长度：只用来判断"这次到底带没带密码"。 */
    private fun passwordLengthIn(text: String): Int =
        Regex("://[^:/@]*:([^@/]*)@").find(text)?.groupValues?.get(1)?.length ?: 0

    private fun key(source: String): String = "pos_" + source.hashCode()

    /**
     * 进度 key。
     *
     * 同一个本地文件可能有两个 URI 形式：媒体库（`content://media/...`）和
     * SAF「打开文件」（`content://com.android.providers...`）。用 `source.hashCode()`
     * 当 key 时两者对不上，于是「从本地视频看了一半、下次从打开文件进去」就会从头播。
     *
     * 这里对 content:// 统一用「显示名 + 大小」当身份，其它（smb/file）仍用 source。
     */
    private fun positionKey(source: String, uri: Uri?): String {
        val target = uri ?: runCatching { Uri.parse(source) }.getOrNull()
        if (target != null && target.scheme == "content") {
            val name = runCatching { displayNameOf(source, target) }.getOrNull()
            val size = runCatching {
                appContext.contentResolver.query(
                    target, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null,
                )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L }
            }.getOrNull() ?: -1L
            if (!name.isNullOrBlank() && size > 0) return "pos_c_" + (name + ":" + size).hashCode()
        }
        return key(source)
    }

    private companion object {
        const val KEY_SERVER = "last_server"
        const val KEY_USER = "last_user"
        const val KEY_REMEMBER_PASSWORD = "remember_password"
        const val RESUME_THRESHOLD_MS = 5_000L

    /** 字幕缓存上限与有效期（cache/subs）。 */
    private const val SUBTITLE_CACHE_MAX_BYTES = 50L * 1024 * 1024
    private const val SUBTITLE_CACHE_TTL_MS = 30L * 24 * 3600 * 1000
        const val POSITION_MIN_VALID_MS = 3_000L
        const val POSITION_NEAR_END_MS = 30_000L

        /** 「看完」判定的下限：短片按 3% 算，但不低于这个值。 */
        const val POSITION_NEAR_END_MIN_MS = 5_000L
        const val HEARTBEAT_INTERVAL_MS = 5_000L
    }
}
