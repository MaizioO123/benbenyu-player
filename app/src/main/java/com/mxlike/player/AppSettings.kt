package com.mxlike.player

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

/** 循环方式。列表循环目前等价于单个循环——还没有播放列表（v0.5）。 */
enum class LoopMode(val label: String) {
    OFF("关闭"),
    SINGLE("单个循环"),
    LIST("列表循环"),
}

enum class OrientationMode(val label: String) {
    SENSOR("跟随重力"),
    LANDSCAPE("锁定横屏"),
    PORTRAIT("锁定竖屏"),
}

enum class SubtitlePreference(val label: String) {
    OFF("关闭字幕"),
    CHINESE("中文优先"),
    FIRST("第一条"),
}

/**
 * 控制条自动隐藏的等待时间。MX 那边默认 2 秒、可在 1~60 秒之间调，
 * 我们给几个常用档，默认 3 秒（比 MX 松一点）。
 */
enum class ControlsHide(val label: String, val ms: Int) {
    S2("2 秒", 2000),
    S3("3 秒", 3000),
    S5("5 秒", 5000),
    S10("10 秒", 10000),
    NEVER("不自动隐藏", 0),
}

enum class DecoderMode(val label: String) {
    AUTO("自动（硬解优先）"),
    SOFTWARE("仅软解"),
}

/**
 * 设置项都放在 SharedPreferences("mxlike_settings") 里，同时用 Compose State 镜像一份，
 * 这样界面改了立刻反映到播放器，不需要重启页面。
 */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("mxlike_settings", Context.MODE_PRIVATE)

    /** 横滑一整屏对应的秒数。 */
    val seekSecondsPerScreen = IntSetting(prefs, "seek_seconds_per_screen", 90)

    /** 左右半屏功能互换：默认左亮度、右音量。 */
    val swapGestureSides = BoolSetting(prefs, "swap_gesture_sides", false)

    /** 双击左右两侧的快进/快退步长（秒）。 */
    val doubleTapSeconds = IntSetting(prefs, "double_tap_seconds", 10)

    /** 长按加速的倍速。 */
    val longPressSpeed = FloatSetting(prefs, "long_press_speed", 2.0f)

    /** 从后台回到前台是否自动续播。 */
    val autoResumeOnForeground = BoolSetting(prefs, "auto_resume_on_foreground", true)

    /** 暂停时是否继续保持亮屏（默认关，省电）。 */
    val keepScreenOnWhenPaused = BoolSetting(prefs, "keep_screen_on_when_paused", false)

    /** 控制条自动隐藏的等待时间；默认 3 秒。 */
    val controlsHide = EnumSetting(prefs, "controls_hide", ControlsHide.entries.toList(), ControlsHide.S3)

    val loopMode = EnumSetting(prefs, "loop_mode", LoopMode.entries.toList(), LoopMode.OFF)

    val defaultAspect = EnumSetting(prefs, "default_aspect", AspectMode.entries.toList(), AspectMode.FIT)

    val screenOrientation =
        EnumSetting(prefs, "screen_orientation", OrientationMode.entries.toList(), OrientationMode.SENSOR)

    val decoderMode = EnumSetting(prefs, "decoder_mode", DecoderMode.entries.toList(), DecoderMode.AUTO)

    /** 音量增强：100–200%，libVLC 支持到 200（直通模式下无效）。 */
    val volumeBoost = IntSetting(prefs, "volume_boost", 100)

    /** HDR / 10bit 兼容模式：软件解码 + RGB 输出，HDR 片源黑屏时打开。 */
    val hdrCompat = BoolSetting(prefs, "hdr_compat", false)

    /** NAS 视频封面：进目录时为远端视频生成缩略图（首次会读 NAS 几 MB，之后走缓存）。 */
    val nasThumbnails = BoolSetting(prefs, "nas_thumbnails", true)

    /** NAS 文件夹封面：用文件夹里第一个视频的帧当文件夹的图（会多读一层目录）。 */
    val nasFolderThumbnails = BoolSetting(prefs, "nas_folder_thumbnails", true)

    /**
     * 不显示封面的目录：一行一个文件夹名或路径片段，大小写不敏感。
     * 命中的目录/文件不取帧、不读 NAS，只显示文件夹或类型图标（浏览和播放不受影响）。
     */
    val coverBlocklist = StringSetting(prefs, "cover_blocklist", "")

    /** 上面的规则要不要连子目录一起屏蔽；默认只作用命中的那一层。 */
    val coverBlockSubdirs = BoolSetting(prefs, "cover_block_subdirs", false)

    /** 记住亮度：手势调过之后，后面的视频沿用同一个亮度（MX 的行为）。 */
    val rememberBrightness = BoolSetting(prefs, "remember_brightness", true)

    /** 上次手势调到的窗口亮度（0~1）；-1 表示没调过、跟随系统。 */
    val savedBrightness = FloatSetting(prefs, "saved_brightness", -1f)

    /** 快速跳转：跳到最近关键帧，不等 preroll（更大更快，跳转点可能差几秒）。 */
    val fastSeek = BoolSetting(prefs, "fast_seek", true)

    /** SMB 专用缓存，毫秒；越小 seek 后填充越快，但越容易卡。 */
    val smbCachingMs = IntSetting(prefs, "smb_caching_ms", 1000)

    /** 网络缓冲，毫秒。 */
    val networkCachingMs = IntSetting(prefs, "network_caching_ms", 1500)

    /** 音频直通（S/PDIF / IEC61937）：把 DTS/AC3 原样送给 HDMI/功放。默认关。 */
    val audioPassthrough = BoolSetting(prefs, "audio_passthrough", false)

    /** 音画同步补偿（毫秒）。负值 = 音频提前，用于抵消蓝牙耳机延迟。 */
    val audioDelayMs = IntSetting(prefs, "audio_delay_ms", 0)

    /** 只在蓝牙输出时应用上面的补偿（换回有线/外放自动归零）。 */
    val audioDelayOnBluetoothOnly = BoolSetting(prefs, "audio_delay_bt_only", true)

    /** 字幕字号（对应 VLC freetype-rel-fontsize：12/16/20/26）。 */
    val subtitleSize = IntSetting(prefs, "subtitle_size", 16)

    /** 字幕颜色（RGB 十进制，如 0xFFFFFF = 16777215）。 */
    val subtitleColor = IntSetting(prefs, "subtitle_color", 0xFFFFFF)

    /** 字幕描边粗细（0=无，1=细，2=中，3=粗）。 */
    val subtitleOutline = IntSetting(prefs, "subtitle_outline", 2)

    /** 有中文音轨时优先用中文。 */
    val preferChineseAudio = BoolSetting(prefs, "prefer_chinese_audio", true)

    /** 按视频记住播放设置（倍速/比例/字幕偏移/音轨/字幕轨/外挂文件）。 */
    val rememberVideoState = BoolSetting(prefs, "remember_video_state", true)

    /** 字幕默认选哪条（关闭 / 中文优先 / 第一条）。 */
    val subtitlePreference = EnumSetting(
        prefs,
        "subtitle_preference",
        SubtitlePreference.entries.toList(),
        SubtitlePreference.CHINESE,
    )

    /** 打开视频时自动加载同名字幕（.srt/.ass/.ssa/.vtt/.sub）。 */
    val autoLoadSubtitle = BoolSetting(prefs, "auto_load_subtitle", true)

    /** 是否显示 `.` 开头与 Thumbs.db 之类的条目。 */
    val showHidden = BoolSetting(prefs, "show_hidden", false)

    /** 是否记录最近播放。关掉后不再写入新记录，已有记录保留。 */
    val recordHistory = BoolSetting(prefs, "record_history", true)

    /** 切后台是否继续播放。默认关（保持"切后台暂停"），由通知栏可手动恢复。 */
    val backgroundPlayback = BoolSetting(prefs, "background_playback", false)

    /** 切后台是否自动进画中画小窗。默认关。 */
    val autoEnterPip = BoolSetting(prefs, "auto_enter_pip", false)
}

class IntSetting(
    private val prefs: SharedPreferences,
    private val key: String,
    default: Int,
) {
    private val state = mutableIntStateOf(prefs.getInt(key, default))
    val value: Int get() = state.intValue

    fun set(value: Int) {
        if (state.intValue == value) return
        state.intValue = value
        prefs.edit().putInt(key, value).apply()
    }
}

/**
 * 「不显示封面的目录」的匹配逻辑——界面和取帧队列共用这一份，避免两边判断不一致。
 *
 * - 默认（仅当前层级）：只看条目**自己的名字**，或路径正好以规则结尾（用来指向某一层，
 *   比如 `sth/1`）。这样屏蔽了 `EVA` 只影响 EVA 这张卡片，进去之后的子目录照常出图。
 * - 打开「包含子目录」：整条路径包含规则就算，命中目录下的所有内容都不取图。
 */
object CoverBlock {
    fun isBlocked(entry: Entry, rules: List<String>, includeSubdirs: Boolean): Boolean {
        if (rules.isEmpty()) return false
        val name = entry.name.lowercase()
        val path = entry.path.trimEnd('/').lowercase()
        return rules.any { rule ->
            if (includeSubdirs) {
                path.contains(rule)
            } else {
                // 只看这一层：名字命中，或路径正好以规则结尾（`sth/1` 这种指向某一层的写法）
                matchesToken(name, rule) || endsWithToken(path, rule)
            }
        }
    }

    /**
     * 词的匹配：中文规则直接按「包含」算（`私人` 要能命中 `私人收藏`）；
     * 纯英文/数字规则要求前后不是字母数字——否则 `eva` 会把 `Evangelion` 也屏蔽掉。
     */
    private fun matchesToken(hay: String, rule: String): Boolean {
        if (hay == rule) return true
        if (rule.any { it.code > 0x2E80 }) return hay.contains(rule)
        var i = hay.indexOf(rule)
        while (i >= 0) {
            val beforeOk = i == 0 || !hay[i - 1].isLetterOrDigit()
            val end = i + rule.length
            val afterOk = end >= hay.length || !hay[end].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            i = hay.indexOf(rule, i + 1)
        }
        return false
    }

    private fun endsWithToken(hay: String, rule: String): Boolean {
        if (!hay.endsWith(rule)) return false
        val start = hay.length - rule.length
        return start == 0 || !hay[start - 1].isLetterOrDigit() || hay[start - 1] == '/'
    }
}

class StringSetting(
    private val prefs: SharedPreferences,
    private val key: String,
    default: String,
) {
    private val state = mutableStateOf(prefs.getString(key, default) ?: default)
    val value: String get() = state.value

    fun set(value: String) {
        if (state.value == value) return
        state.value = value
        prefs.edit().putString(key, value).apply()
    }

    companion object {
        /** 把多行 / 逗号分隔的配置拆成规则列表（小写、去空）。 */
        fun parse(raw: String): List<String> =
            raw.split('\n', ',', '，', ';', '；')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
    }
}

class FloatSetting(
    private val prefs: SharedPreferences,
    private val key: String,
    default: Float,
) {
    private val state = mutableFloatStateOf(prefs.getFloat(key, default))
    val value: Float get() = state.floatValue

    fun set(value: Float) {
        if (state.floatValue == value) return
        state.floatValue = value
        prefs.edit().putFloat(key, value).apply()
    }
}

class BoolSetting(
    private val prefs: SharedPreferences,
    private val key: String,
    default: Boolean,
) {
    private val state = mutableStateOf(prefs.getBoolean(key, default))
    val value: Boolean get() = state.value

    fun set(value: Boolean) {
        if (state.value == value) return
        state.value = value
        prefs.edit().putBoolean(key, value).apply()
    }
}

class EnumSetting<T : Enum<T>>(
    private val prefs: SharedPreferences,
    private val key: String,
    private val all: List<T>,
    default: T,
) {
    private val state = mutableIntStateOf(prefs.getInt(key, default.ordinal))
    val value: T get() = all.getOrElse(state.intValue) { all.first() }

    fun set(value: T) {
        if (state.intValue == value.ordinal) return
        state.intValue = value.ordinal
        prefs.edit().putInt(key, value.ordinal).apply()
    }
}
