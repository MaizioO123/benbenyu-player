package com.mxlike.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import android.widget.Toast
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** 设置的一级分类。顺序就是顶层列表的顺序：常用的放前面，手势和诊断放后面。 */
private enum class SettingsSection(val title: String, val desc: String) {
    PLAYBACK("播放", "续播、循环、控制条、后台播放"),
    VIDEO("画面", "默认比例、屏幕方向、亮度"),
    AUDIO("音频", "音量增强、直通、音画同步"),
    SUBTITLE("字幕", "默认字幕、字号、颜色、自动加载"),
    COVER("封面与缓存", "NAS 封面、封面缓存、不显示封面的目录"),
    DECODE("解码与网络", "解码方式、缓存"),
    BROWSE("浏览", "隐藏项、播放历史"),
    GESTURE("手势", "横滑、双击、长按"),
    ABOUT("诊断与关于", "诊断日志、版本"),
}

private val SETTINGS_SECTIONS = listOf(
    SettingsSection.PLAYBACK,
    SettingsSection.VIDEO,
    SettingsSection.AUDIO,
    SettingsSection.SUBTITLE,
    SettingsSection.COVER,
    SettingsSection.DECODE,
    SettingsSection.BROWSE,
    SettingsSection.GESTURE,
    SettingsSection.ABOUT,
)

@Composable
fun SettingsScreen(settings: AppSettings, recent: RecentStore, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // null = 顶层分类列表；否则显示该分类的细则页
    var section by remember { mutableStateOf<SettingsSection?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var showDirPicker by remember { mutableStateOf(false) }
    var dirOptions by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var showDiag by remember { mutableStateOf(false) }
    BackHandler { if (section != null) section = null else onBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // 吃掉点击，避免穿透到下面的媒体库
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {}
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (section != null) section = null else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(section?.title ?: "设置", fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            if (section == null) {
                SETTINGS_SECTIONS.forEach { s ->
                    item { CategoryRow(s.title, s.desc) { section = s } }
                }
            }
            if (section == SettingsSection.GESTURE) {
            item {
                ChoiceRow(
                    title = "横滑一整屏",
                    options = listOf(60, 90, 120),
                    selected = settings.seekSecondsPerScreen.value,
                    label = { "${it} 秒" },
                    onSelect = { settings.seekSecondsPerScreen.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "左右区域互换",
                    subtitle = "默认左边调亮度、右边调音量",
                    checked = settings.swapGestureSides.value,
                    onChange = { settings.swapGestureSides.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "双击两侧步长",
                    options = listOf(5, 10, 30),
                    selected = settings.doubleTapSeconds.value,
                    label = { "±${it} 秒" },
                    onSelect = { settings.doubleTapSeconds.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "长按加速",
                    options = listOf(1.5f, 2f, 3f),
                    selected = settings.longPressSpeed.value,
                    label = { "%.1fx".format(it) },
                    onSelect = { settings.longPressSpeed.set(it) },
                )
            }

            }
            if (section == SettingsSection.PLAYBACK) {
            item {
                SwitchRow(
                    title = "回到前台自动续播",
                    subtitle = "默认开：切出去会暂停，切回来自动接着播；关掉则需手动点播放",
                    checked = settings.autoResumeOnForeground.value,
                    onChange = { settings.autoResumeOnForeground.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "控制条自动隐藏（MX 默认 2 秒；任何触摸都会重新计时）",
                    options = ControlsHide.entries,
                    selected = settings.controlsHide.value,
                    label = { it.label },
                    onSelect = { settings.controlsHide.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "暂停时保持亮屏",
                    subtitle = "默认关，省电；开启后暂停也不熄屏",
                    checked = settings.keepScreenOnWhenPaused.value,
                    onChange = { settings.keepScreenOnWhenPaused.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "循环播放",
                    options = LoopMode.entries,
                    selected = settings.loopMode.value,
                    label = { it.label },
                    onSelect = { settings.loopMode.set(it) },
                )
            }

            item {
                SwitchRow(
                    title = "HDR 兼容模式",
                    subtitle = "HDR/10bit 片源黑屏时打开：改用软件解码 + RGB 输出，更耗电但兼容性更好",
                    checked = settings.hdrCompat.value,
                    onChange = { settings.hdrCompat.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "快速跳转",
                    subtitle = "拖进度条后直接落到最近关键帧，不等精确解码；更快，但落点可能差几秒",
                    checked = settings.fastSeek.value,
                    onChange = { settings.fastSeek.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "记住每部片子的设置",
                    subtitle = "倍速、比例、字幕偏移、音轨/字幕轨、手动加载的外挂文件，下次打开自动恢复",
                    checked = settings.rememberVideoState.value,
                    onChange = { settings.rememberVideoState.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "记录播放历史",
                    subtitle = "关掉后不再写入新记录，已有记录保留",
                    checked = settings.recordHistory.value,
                    onChange = { settings.recordHistory.set(it) },
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "已有 ${recent.items.size} 条播放记录",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { confirmClearHistory = true }) { Text("清空播放历史") }
                }
            }
            item {
                SwitchRow(
                    title = "切后台继续播放",
                    subtitle = "默认关：保持暂停。打开后后台继续出声，由通知栏控制",
                    checked = settings.backgroundPlayback.value,
                    onChange = { settings.backgroundPlayback.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "切后台自动进小窗",
                    subtitle = "画中画；默认关，播放页右上角也可手动进入",
                    checked = settings.autoEnterPip.value,
                    onChange = { settings.autoEnterPip.set(it) },
                )
            }

            }
            if (section == SettingsSection.VIDEO) {
            item {
                ChoiceRow(
                    title = "默认比例",
                    options = AspectMode.entries,
                    selected = settings.defaultAspect.value,
                    label = { it.label },
                    onSelect = { settings.defaultAspect.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "屏幕方向",
                    options = OrientationMode.entries,
                    selected = settings.screenOrientation.value,
                    label = { it.label },
                    onSelect = { settings.screenOrientation.set(it) },
                )
            }
            item {
                Text(
                    "平板上始终跟随重力：Android 12L+ 不允许应用锁定方向，强制锁定会被系统压成一条窄屏。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            }
            if (section == SettingsSection.COVER) {
            item {
                SwitchRow(
                    title = "NAS 视频封面",
                    subtitle = "为远端视频取帧当缩略图（首次读 NAS 几 MB，之后走缓存）；关掉只显示类型图标。只管文件，不管文件夹",
                    checked = settings.nasThumbnails.value,
                    onChange = { settings.nasThumbnails.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "NAS 文件夹封面",
                    subtitle = "用文件夹里第一个视频的帧当文件夹的图（MX 的做法）；关掉只显示文件夹图标。与上面那个互不影响",
                    checked = settings.nasFolderThumbnails.value,
                    onChange = { settings.nasFolderThumbnails.set(it) },
                )
            }
            item {
                var thumbBytes by remember { mutableLongStateOf(0L) }
                var thumbCount by remember { mutableIntStateOf(0) }
                LaunchedEffect(
                    settings.nasThumbnails.value,
                    settings.nasFolderThumbnails.value,
                ) {
                    thumbBytes = withContext(Dispatchers.IO) { NasThumbnails.cacheSizeBytes(context) }
                    thumbCount = withContext(Dispatchers.IO) { NasThumbnails.cacheCount(context) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "封面缓存 " + "%.1f".format(thumbBytes / 1048576f) + " MB / " + thumbCount + " 张（保留 90 天）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            NasThumbnails.clear(context)
                            thumbBytes = 0L
                            thumbCount = 0
                        },
                        enabled = thumbCount > 0,
                    ) { Text("清理") }
                }
            }
            item {
                var editing by remember { mutableStateOf(false) }
                var draft by remember { mutableStateOf("") }
                val rules = StringSetting.parse(settings.coverBlocklist.value)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("不显示封面的目录", fontSize = 15.sp)
                        Text(
                            if (rules.isEmpty()) {
                                "一行一个文件夹名或路径片段（不区分大小写）。命中就只显示图标，不取帧、不读 NAS；浏览和播放不受影响"
                            } else {
                                "已设 " + rules.size + " 条：" + rules.take(3).joinToString("、") +
                                    (if (rules.size > 3) " …" else "") +
                                    (if (settings.coverBlockSubdirs.value) "（含子目录）" else "（仅当前层级）")
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        draft = settings.coverBlocklist.value
                        editing = true
                    }) { Text("编辑") }
                }
                if (editing) {
                    AlertDialog(
                        onDismissRequest = { editing = false },
                        title = { Text("不显示封面的目录") },
                        text = {
                            Column {
                                Text(
                                    "一行一个，可以写文件夹名或路径片段，不区分大小写；命中的目录和它下面的文件都不取封面。",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = draft,
                                    onValueChange = { draft = it },
                                    modifier = Modifier.fillMaxWidth().height(130.dp),
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    placeholder = { Text("例如：\n私人\npublic/备份", fontSize = 12.sp) },
                                )
                                Spacer(Modifier.height(4.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("同时作用于子目录", fontSize = 14.sp)
                                        Text(
                                            if (settings.coverBlockSubdirs.value) {
                                                "命中目录里的所有内容都不取封面"
                                            } else {
                                                "只屏蔽命中的这一层，进去之后的子目录照常出封面"
                                            },
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = settings.coverBlockSubdirs.value,
                                        onCheckedChange = { settings.coverBlockSubdirs.set(it) },
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                settings.coverBlocklist.set(draft)
                                editing = false
                            }) { Text("保存") }
                        },
                        dismissButton = {
                            TextButton(onClick = { editing = false }) { Text("取消") }
                        },
                    )
                }
            }
            }
            if (section == SettingsSection.VIDEO) {
            item {
                SwitchRow(
                    title = "记住亮度",
                    subtitle = "左半屏上下滑调的亮度会沿用到之后的视频；关掉则每个视频都从系统亮度开始。" +
                        "退出播放页时亮度仍会还给系统",
                    checked = settings.rememberBrightness.value,
                    onChange = {
                        settings.rememberBrightness.set(it)
                        if (!it) settings.savedBrightness.set(-1f)
                    },
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val saved = settings.savedBrightness.value
                    Text(
                        text = if (saved >= 0f) {
                            "当前记忆亮度：${(saved * 100).toInt()}%"
                        } else {
                            "当前记忆亮度：跟随系统"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { settings.savedBrightness.set(-1f) },
                        enabled = saved >= 0f,
                    ) {
                        Text("恢复系统亮度")
                    }
                }
            }

            }
            if (section == SettingsSection.DECODE) {
            item {
                ChoiceRow(
                    title = "解码方式",
                    options = DecoderMode.entries,
                    selected = settings.decoderMode.value,
                    label = { it.label },
                    onSelect = { settings.decoderMode.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "SMB 缓存",
                    options = listOf(500, 1000, 2000),
                    selected = settings.smbCachingMs.value,
                    label = { "${it} 毫秒" },
                    onSelect = { settings.smbCachingMs.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "网络缓冲",
                    options = listOf(500, 1500, 3000),
                    selected = settings.networkCachingMs.value,
                    label = { "${it} ms" },
                    onSelect = { settings.networkCachingMs.set(it) },
                )
            }

            }
            if (section == SettingsSection.AUDIO) {
            item {
                ChoiceRow(
                    title = "音频输出模块",
                    options = listOf("auto", "audiotrack", "opensles"),
                    selected = settings.audioOutputModule.value,
                    label = {
                        when (it) {
                            "audiotrack" -> "AudioTrack"
                            "opensles" -> "OpenSL ES"
                            else -> "自动"
                        }
                    },
                    onSelect = { settings.audioOutputModule.set(it) },
                )
                Text(
                    "默认「自动」。个别设备上 7.1（8 声道）音轨会没声音，" +
                        "可以换成 AudioTrack 或 OpenSL ES 再播一次试试；改完重新打开视频生效。" +
                        "开「音频直通」时建议保持自动——直通要输出模块支持才能协商成功",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                )
            }
            item {
                SwitchRow(
                    title = "音频直通（S/PDIF）",
                    subtitle = "接 HDMI/功放时把 DTS/AC3 原样输出，音质更完整；耳机/蓝牙下请关闭。重新播放后生效",
                    checked = settings.audioPassthrough.value,
                    onChange = { settings.audioPassthrough.set(it) },
                )
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text("音画同步补偿：${settings.audioDelayMs.value} 毫秒", fontSize = 15.sp)
                    Text(
                        "负值让音频提前。蓝牙耳机 AAC / LDAC 常见需要 −200 ~ −350 毫秒；插线或外放时应归零。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "音量增强：" + settings.volumeBoost.value + "%",
                        fontSize = 15.sp,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Slider(
                        value = settings.volumeBoost.value.toFloat(),
                        onValueChange = { settings.volumeBoost.set((it / 10).roundToInt() * 10) },
                        valueRange = 100f..200f,
                        steps = 9,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF29B6F6),
                            activeTrackColor = Color(0xFF29B6F6),
                        ),
                    )
                    Text(
                        "只对解码后的 PCM 生效；直通（S/PDIF）下无效。超过 150% 可能失真",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = settings.audioDelayMs.value.toFloat(),
                        onValueChange = { settings.audioDelayMs.set((it / 10).roundToInt() * 10) },
                        valueRange = -500f..500f,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("仅在蓝牙输出时应用", fontSize = 14.sp)
                            Text(
                                "换回有线/外放时自动按 0 处理（MX 也是这个逻辑）",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.audioDelayOnBluetoothOnly.value,
                            onCheckedChange = { settings.audioDelayOnBluetoothOnly.set(it) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(0, -100, -200, -300, -400).forEach { preset ->
                            TextButton(
                                onClick = { settings.audioDelayMs.set(preset) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(if (preset == 0) "归零" else "$preset 毫秒", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            item {
                SwitchRow(
                    title = "优先中文音轨",
                    subtitle = "打开视频时如果封了中文音轨，自动切过去（之后仍可手动切）",
                    checked = settings.preferChineseAudio.value,
                    onChange = { settings.preferChineseAudio.set(it) },
                )
            }

            }
            if (section == SettingsSection.SUBTITLE) {
            item {
                ChoiceRow(
                    title = "默认字幕",
                    options = SubtitlePreference.entries,
                    selected = settings.subtitlePreference.value,
                    label = { it.label },
                    onSelect = { settings.subtitlePreference.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "字号",
                    options = listOf(12, 16, 20, 24),
                    selected = settings.subtitleSize.value,
                    label = { when (it) { 12 -> "小"; 16 -> "标准"; 20 -> "大"; else -> "特大" } },
                    onSelect = { settings.subtitleSize.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "颜色",
                    options = listOf(0xFFFFFF, 0xFFFF00, 0x00FFFF, 0x00FF00),
                    selected = settings.subtitleColor.value,
                    label = { when (it) { 0xFFFF00 -> "黄"; 0x00FFFF -> "青"; 0x00FF00 -> "绿"; else -> "白" } },
                    onSelect = { settings.subtitleColor.set(it) },
                )
            }
            item {
                ChoiceRow(
                    title = "描边",
                    options = listOf(0, 1, 2, 3),
                    selected = settings.subtitleOutline.value,
                    label = { when (it) { 0 -> "无"; 1 -> "细"; 2 -> "中"; else -> "粗" } },
                    onSelect = { settings.subtitleOutline.set(it) },
                )
            }
            item {
                SwitchRow(
                    title = "自动加载同名字幕",
                    subtitle = "同目录下与视频同名的 .srt/.ass/.ssa/.vtt 会自动挂上（最多 3 个）",
                    checked = settings.autoLoadSubtitle.value,
                    onChange = { settings.autoLoadSubtitle.set(it) },
                )
            }
            item {
                Text(
                    "样式作用于 SRT/VTT 等文本字幕；ASS/SSA 自带样式会覆盖这些设置。改完下次打开视频生效。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            }
            if (section == SettingsSection.BROWSE) {
            item {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text("本地视频目录", fontSize = 15.sp)
                    val dirsText = parseLocalDirs(settings.localVideoDirs.value)
                    Text(
                        text = if (!settings.localVideoDirsChosen.value) "未选择（显示全部）"
                        else if (dirsText.isEmpty()) "未限制（显示全部）"
                        else dirsText.joinToString("、"),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { showDirPicker = true }) {
                        Text("选择目录", fontSize = 13.sp, color = Color(0xFF29B6F6))
                    }
                }
            }
            item {
                SwitchRow(
                    title = "显示隐藏项",
                    subtitle = "开关控制 . 开头的条目与 Thumbs.db",
                    checked = settings.showHidden.value,
                    onChange = { settings.showHidden.set(it) },
                )
            }

            }
            if (section == SettingsSection.ABOUT) {
            item {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Row {
                        TextButton(onClick = { showDiag = true }) {
                            Text("查看诊断日志", fontSize = 13.sp)
                        }
                        TextButton(
                            onClick = {
                                // 分享失败要能看见原因：OEM 分享面板上出现过"点了完全没反应"
                                val result = runCatching { context.startActivity(Diagnostics.shareIntent(context)) }
                                result.onFailure { e ->
                                    Diagnostics.log("Share", "分享失败：" + e.javaClass.simpleName + " " + (e.message ?: ""))
                                    Toast.makeText(
                                        context,
                                        "分享打不开（" + (e.message ?: e.javaClass.simpleName) + "），请用「查看诊断日志」复制",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            },
                        ) {
                            Text("分享诊断日志", fontSize = 13.sp)
                        }
                    }
                    Text(
                        "记录播放过程、解码器与画面输出状态（不含画面和文件内容）。分享打不开时用「查看诊断日志」直接复制全文",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SwitchRow(
                    title = "VLC 详细日志（排障用）",
                    subtitle = "记录音频输出模块、解码器选择等细节，写进应用私有目录；" +
                        "下次打开视频时生效。排查无声/无画面时打开，平时建议关掉",
                    checked = settings.vlcVerbose.value,
                    onChange = { settings.vlcVerbose.set(it) },
                )
            }
            item {
                Text(
                    text = "笨笨鱼player v${BuildConfig.VERSION_NAME} · libVLC 3.6.2",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
            }
        }
    }

    if (showDirPicker) {
        LaunchedEffect(showDirPicker) {
            if (dirOptions.isEmpty()) {
                dirOptions = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    queryLocalVideoDirs(context)
                }
            }
        }
        LocalDirPickerDialog(
            options = dirOptions,
            initialSelected = parseLocalDirs(settings.localVideoDirs.value).toSet(),
            onConfirm = { picked ->
                settings.localVideoDirs.set(picked.joinToString("\n"))
                settings.localVideoDirsChosen.set(true)
                showDirPicker = false
            },
            onDismiss = { showDirPicker = false },
        )
    }

    if (showDiag) {
        val diagFull = remember { Diagnostics.shareText(context) }
        // 关键记录在最前面，所以显示前 4 万字符足够排查；完整内容用「复制全部」
        val diagText = if (diagFull.length > 40000) diagFull.take(40000) + "\n…（显示前 40000 字符，共 " + diagFull.length + "，完整内容请用「复制全部」）" else diagFull
        AlertDialog(
            onDismissRequest = { showDiag = false },
            title = { Text("诊断日志（" + diagFull.length + " 字符）", fontSize = 16.sp) },
            text = {
                Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(diagText, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        runCatching {
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("诊断日志", diagFull))
                        }
                        Toast.makeText(context, "已复制 " + diagFull.length + " 字符", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("复制全部", color = Color(0xFF29B6F6))
                    }
                    TextButton(onClick = {
                        val r = runCatching { context.startActivity(Diagnostics.shareIntent(context)) }
                        r.onFailure { e ->
                            Toast.makeText(context, "分享打不开：" + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                        }
                    }) {
                        Text("分享", color = Color(0xFF29B6F6))
                    }
                    TextButton(onClick = { showDiag = false }) {
                        Text("关闭", color = Color(0xFF29B6F6))
                    }
                }
            },
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("清空播放历史？") },
            text = { Text("只清除记录，不会删除任何文件。") },
            confirmButton = {
                TextButton(onClick = {
                    recent.clear()
                    confirmClearHistory = false
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("取消") }
            },
        )
    }
}

/** 顶层列表里的一行分类：标题 + 一句说明 + 右箭头。 */
@Composable
private fun CategoryRow(title: String, desc: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 16.sp)
            Text(
                text = desc,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            text = "›",
            fontSize = 22.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 15.sp)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(text = title, fontSize = 15.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                FilterChip(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    label = { Text(label(option), fontSize = 12.sp) },
                    // 选中态：比主色 #29B6F6 略深的蓝 + 浅色字。整块填充时纯主色偏刺眼，
                    // 压一档亮度后和深色背景、右侧开关都更协调。
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        labelColor = MaterialTheme.colorScheme.onSurface,
                        selectedContainerColor = Color(0xFF1E93CC),
                        selectedLabelColor = Color(0xFFF2FAFF),
                    ),
                )
            }
        }
    }
}
