package com.mxlike.player

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material3.Text
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.HorizontalDivider
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android 13 起用 READ_MEDIA_VIDEO；14 起还允许"仅选择部分视频"的授权。 */
private fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasMediaPermission(context: Context): Boolean {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    return when {
        Build.VERSION.SDK_INT >= 34 ->
            granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> granted(Manifest.permission.READ_MEDIA_VIDEO)
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

@Composable
fun BrowserScreen(
    engine: PlayerEngine,
    settings: AppSettings,
    onPickFile: () -> Unit,
    onPlayLocal: (Uri, List<Uri>) -> Unit,
    onPlaySmb: (String, String, String, List<String>) -> Unit,
) {
    val context = LocalContext.current
    // 进程被回收后也要记住：Tab、列表模式、排序
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showNetDialog by remember { mutableStateOf(false) }
    // ---- 滚动位置：切目录、切 Tab 后都要留在原处 ----
    val localGridState = rememberLazyGridState()
    val localListState = rememberLazyListState()
    val folderGridState = rememberLazyGridState()
    val folderListState = rememberLazyListState()
    val nasGridState = rememberLazyGridState()
    val nasListState = rememberLazyListState()
    /** 目录 → 首个可见项索引（NAS 用 URL，文件夹用 docId 作 key） */
    val nasScrollMemory = remember { mutableStateMapOf<String, Int>() }
    val folderScrollMemory = remember { mutableStateMapOf<String, Int>() }



    var netUrl by remember { mutableStateOf("") }
    var netUser by remember { mutableStateOf("") }
    var netPass by remember { mutableStateOf("") }
    var confirmClearRecent by remember { mutableStateOf(false) }
    val recent = remember { RecentStore(context) }
    val folderPrefs = remember { FolderPrefs(context) }
    val saf = remember { SafBrowser(context) }

    var gridMode by rememberSaveable { mutableStateOf(true) }
    var sortOrder by rememberSaveable { mutableStateOf(SortOrder.DATE) }
    var ascending by rememberSaveable { mutableStateOf(false) }

    // ---------- 本地媒体库 ----------
    var hasPermission by remember { mutableStateOf(hasMediaPermission(context)) }
    var localVideos by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var localLoaded by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { hasPermission = hasMediaPermission(context) }

// 本地视频的目录范围：首次进入弹选择器；之后按设置过滤
    var localDirPicker by remember { mutableStateOf(false) }
    var localDirOptions by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var localReloadTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(hasPermission, localReloadTick, settings.localVideoDirs.value, settings.localVideoDirsChosen.value) {
        if (hasPermission) {
            val chosenDirs =
                if (settings.localVideoDirsChosen.value) parseLocalDirs(settings.localVideoDirs.value)
                else emptyList()
            localVideos = withContext(Dispatchers.IO) { queryLocalVideos(context, chosenDirs) }
            if (!settings.localVideoDirsChosen.value) {
                localDirOptions = withContext(Dispatchers.IO) { queryLocalVideoDirs(context) }
                if (localDirOptions.isNotEmpty()) localDirPicker = true
            }
        }
        localLoaded = true
    }

    if (localDirPicker) {
        LocalDirPickerDialog(
            options = localDirOptions,
            initialSelected = parseLocalDirs(settings.localVideoDirs.value).toSet(),
            onConfirm = { picked ->
                settings.localVideoDirs.set(picked.joinToString("\n"))
                settings.localVideoDirsChosen.set(true)
                localDirPicker = false
                localReloadTick++
            },
            onDismiss = {
                // 直接关掉也算选过：保持"全部"，不每次进来都弹
                settings.localVideoDirsChosen.set(true)
                localDirPicker = false
            },
        )
    }

    // ---------- SAF 文件夹 ----------
    var treeUri by remember { mutableStateOf(folderPrefs.treeUri) }
    var folderDocId by remember {
        mutableStateOf(
            folderPrefs.treeUri?.let { raw ->
                runCatching { saf.rootDocumentId(Uri.parse(raw)) }.getOrNull()
            }
        )
    }
    var folderTrail by remember { mutableStateOf<List<String>>(emptyList()) }
    var folderEntries by remember { mutableStateOf<List<Entry>>(emptyList()) }
    /** folderEntries 属于哪个 docId */
    var folderEntriesKey by remember { mutableStateOf("") }
    var folderLoading by remember { mutableStateOf(false) }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val text = uri.toString()
            folderPrefs.treeUri = text
            treeUri = text
            folderDocId = saf.rootDocumentId(uri)
            folderTrail = emptyList()
        }
    }

    LaunchedEffect(treeUri, folderDocId) {
        val tree = treeUri?.let { Uri.parse(it) } ?: return@LaunchedEffect
        val docId = folderDocId ?: return@LaunchedEffect
        folderLoading = true
        folderEntries = withContext(Dispatchers.IO) { saf.list(tree, docId) }
        folderEntriesKey = docId
        folderLoading = false
    }

    // ---------- NAS ----------
    val browser = remember { SmbBrowser() }
    val nasScope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(engine.lastServer) }
    var user by remember { mutableStateOf(engine.lastUser) }
    var password by remember { mutableStateOf(engine.savedPassword) }
    var connected by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf("") }
    var nasRoot by remember { mutableStateOf("") }
    var nasEntries by remember { mutableStateOf<List<Entry>>(emptyList()) }
    /** nasEntries 属于哪个目录（避免恢复时列表里还是上一个目录的内容） */
    var nasEntriesUrl by remember { mutableStateOf("") }

    // 断开连接 = 一次新的会话：清掉记住的位置，重连后从第一行开始（这是预期行为，不是 bug）
    LaunchedEffect(connected) {
        if (!connected) {
            nasScrollMemory.clear()
            runCatching { nasGridState.scrollToItem(0) }
            runCatching { nasListState.scrollToItem(0) }
        }
    }

    // ---- 列表滚动位置：按目录记录，切目录/切 Tab 后恢复 ----
    // 记录用 snapshotFlow（持续观察），恢复在条目加载后做——用状态索引当 key 是记不到的
    // 先恢复、再开始记录：否则新列表还没测量时会把 0 记回记忆，恢复就永远落在第一行
    LaunchedEffect(nasEntriesUrl, gridMode, nasEntries.size) {
        if (nasEntriesUrl.isEmpty() || nasEntries.isEmpty()) return@LaunchedEffect
        val remembered = nasScrollMemory[nasEntriesUrl]
        if (remembered != null) {
            val target = remembered.coerceIn(0, nasEntries.size - 1)
            if (gridMode) nasGridState.scrollToItem(target) else nasListState.scrollToItem(target)
            Diagnostics.log("Scroll", "恢复 url=" + nasEntriesUrl + " target=" + target + " size=" + nasEntries.size)
            kotlinx.coroutines.delay(150)
        }
        snapshotFlow {
            val state = if (gridMode) nasGridState else nasListState
            (if (gridMode) nasGridState.isScrollInProgress else nasListState.isScrollInProgress) to
                (if (gridMode) nasGridState.firstVisibleItemIndex else nasListState.firstVisibleItemIndex)
        }
            .collect { (scrolling, idx) ->
                if (nasEntries.isNotEmpty()) {
                    nasScrollMemory[nasEntriesUrl] = idx
                }
                // 滚动中停掉封面生成（省电、不抢带宽）；停下 300ms 后补"当前可见窗口"
                NasThumbnails.setPaused(scrolling)
                if (!scrolling && nasEntries.isNotEmpty()) {
                    kotlinx.coroutines.delay(300)
                    val visible = runCatching {
                        if (gridMode) {
                            val info = nasGridState.layoutInfo
                            val first = info.visibleItemsInfo.firstOrNull()?.index ?: 0
                            val last = info.visibleItemsInfo.lastOrNull()?.index ?: first
                            first..last
                        } else {
                            val info = nasListState.layoutInfo
                            val first = info.visibleItemsInfo.firstOrNull()?.index ?: 0
                            val last = info.visibleItemsInfo.lastOrNull()?.index ?: first
                            first..last
                        }
                    }.getOrNull()
                    if (visible != null) {
                        val from = (visible.first - NasThumbnails.WARM_WINDOW / 2).coerceAtLeast(0)
                        val to = (visible.last + NasThumbnails.WARM_WINDOW / 2).coerceIn(0, nasEntries.size - 1)
                        withContext(Dispatchers.IO) {
                            NasThumbnails.warmUp(context, nasEntries, browser.cifs(), window = from..to)
                        }
                    }
                }
            }
    }

    LaunchedEffect(folderEntriesKey, gridMode, folderEntries.size) {
        if (folderEntriesKey.isEmpty() || folderEntries.isEmpty()) return@LaunchedEffect
        val remembered = folderScrollMemory[folderEntriesKey]
        if (remembered != null) {
            val target = remembered.coerceIn(0, folderEntries.size - 1)
            if (gridMode) folderGridState.scrollToItem(target) else folderListState.scrollToItem(target)
            Diagnostics.log("Scroll", "恢复(文件夹) key=" + folderEntriesKey.takeLast(12) + " target=" + target)
            kotlinx.coroutines.delay(150)
        }
        snapshotFlow { if (gridMode) folderGridState.firstVisibleItemIndex else folderListState.firstVisibleItemIndex }
            .collect { idx -> if (folderEntries.isNotEmpty()) folderScrollMemory[folderEntriesKey] = idx }
    }

    var nasError by remember { mutableStateOf<String?>(null) }
    var nasLoading by remember { mutableStateOf(false) }
    val showHidden = settings.showHidden

    // 「不显示封面的目录」规则：设置一改就推给取帧队列，立刻生效
    val coverBlocklist = settings.coverBlocklist.value
    val coverBlockSubdirs = settings.coverBlockSubdirs.value
    LaunchedEffect(coverBlocklist, coverBlockSubdirs) {
        NasThumbnails.setBlockedRules(coverBlocklist, coverBlockSubdirs)
    }

    LaunchedEffect(connected, currentUrl, showHidden.value) {
        if (!connected || currentUrl.isBlank()) return@LaunchedEffect
        nasLoading = true
        nasError = null
        val result = withContext(Dispatchers.IO) {
            runCatching { browser.list(currentUrl, includeHidden = showHidden.value) }
        }
        result
            .onSuccess {
                nasEntries = it
                nasEntriesUrl = currentUrl
                // 注意：浏览不写登录页地址——地址只由「连接」写入，见 rememberNasAddress
                // 整目录排进后台预热：可见项仍然优先，其余慢慢补，下次进来就是缓存
                // 两个开关各自独立：开哪个就预热哪一类，都关就不读 NAS
                val wantFiles = settings.nasThumbnails.value
                val wantDirs = settings.nasFolderThumbnails.value
                if (wantFiles || wantDirs) {
                    val warm = when {
                        wantFiles && wantDirs -> it
                        wantFiles -> it.filter { e -> !e.isDir }
                        else -> it.filter { e -> e.isDir }
                    }
                    // 只排首屏这一小段（窗口化），其余等滚动停下再补：省电，也不抢列举/滚动的带宽
                    withContext(Dispatchers.IO) {
                        NasThumbnails.warmUp(context, warm, browser.cifs(), window = 0 until NasThumbnails.WARM_WINDOW)
                    }
                }
            }
            .onFailure {
                nasEntries = emptyList()
                val message = smbErrorMessage(it)
                nasError = message
                // 认证失败说明存着的密码不对：清掉，免得下次重连又踩同一个坑
                if (message.startsWith("认证失败")) {
                    engine.clearSavedPassword()
                    password = ""
                }
            }
        nasLoading = false
    }

    // ---------- 返回：只在"能往上走"的时候拦截；到根目录就交回系统（退出 App） ----------
    val folderCanGoUp = tab == 1 && folderTrail.isNotEmpty()
    val nasCanGoUp = tab == 2 && connected && nasRoot.isNotEmpty() &&
        currentUrl.trimEnd('/').length > nasRoot.length &&
        currentUrl.trimEnd('/').startsWith(nasRoot)
    Diagnostics.log("Nav", "BackHandler 状态 tab=" + tab + " connected=" + connected + " current=" + currentUrl + " root=" + nasRoot + " nasCanGoUp=" + nasCanGoUp)
    BackHandler(enabled = showHistory || folderCanGoUp || nasCanGoUp) {
        when {
            showHistory -> showHistory = false
            folderCanGoUp -> {
                folderDocId = folderTrail.last()
                folderTrail = folderTrail.dropLast(1)
            }
            nasCanGoUp -> {
                val parent = browser.parentOf(currentUrl)
                Diagnostics.log(
                    "Nav",
                    "NAS 返回：current=" + currentUrl + " parent=" + parent + " root=" + nasRoot,
                )
                if (parent != null && parent.trimEnd('/').length >= nasRoot.length) {
                    currentUrl = "$parent/"
                }
            }
        }
    }

    // ---------- 播放 ----------
    fun playEntry(entry: Entry, all: List<Entry> = emptyList(), smbUser: String = "") {
        if (entry.isDir) return
        if (settings.recordHistory.value) recent.record(entry, smbUser)
        val subs = subtitleCandidates(entry, all)
        // 像 MX 一样：整个目录作为播放队列，播完自动下一个
        val queue = Playlist.folderQueue(entry, all)
        if (queue.size >= 2) {
            engine.setPlaylist(
                Playlist.toItems(queue, smbUser) { item ->
                    subtitleCandidates(item, all).map { it.path }
                },
                queue.indexOf(entry),
            )
        } else {
            engine.clearPlaylist()
        }
        when (entry.kind) {
            EntryKind.SMB -> {
                onPlaySmb(
                entry.path, smbUser, password,
                subs.filter { it.kind == EntryKind.SMB }.map { it.path },
                )
            }
            else -> onPlayLocal(
                Uri.parse(entry.path),
                subs.filter { it.kind != EntryKind.SMB }.map { Uri.parse(it.path) },
            )
        }
    }

    fun replayRecent(item: RecentItem) {
        engine.clearPlaylist()
        when (item.kind) {
            EntryKind.SMB -> {
                val saved = engine.savedPassword
                if (saved.isNotEmpty()) {
                    onPlaySmb(item.path, item.smbUser, saved, emptyList())
                } else {
                    tab = 2
                    nasError = "该片在 NAS 上，且没有保存密码；请先在 NAS 页连接一次"
                }
            }
            else -> onPlayLocal(Uri.parse(item.path), emptyList())
        }
    }

    // 网络播放：只填地址（不做目录浏览）。SMB 也能在这里填，等价于直接播一个路径。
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
                            "填视频或直播流的完整地址即可；用户名密码只在 SMB/HTTP 认证时有用",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = netUser,
                        onValueChange = { netUser = it },
                        label = { Text("用户名（可留空）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = netPass,
                        onValueChange = { netPass = it },
                        label = { Text("密码（可留空）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = netUrl.trim()
                    if (url.isNotEmpty()) {
                        showNetDialog = false
                        onPlaySmb(url, netUser.trim(), netPass, emptyList())
                    }
                }) { Text("播放") }
            },
            dismissButton = {
                TextButton(onClick = { showNetDialog = false }) { Text("取消") }
            },
        )
    }

    if (showHistory) {
        HistoryScreen(
            items = recent.items,
            onPlay = { item ->
                showHistory = false
                replayRecent(item)
            },
            onDelete = { recent.remove(it.path) },
            onClear = { recent.clear() },
            onBack = { showHistory = false },
        )
        return
    }

    // targetSdk 36 起强制 edge-to-edge：根容器要自己避开状态栏/导航栏（播放页是沉浸式，inset 为 0 不受影响）
    Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "笨笨鱼player", fontSize = 22.sp, modifier = Modifier.weight(1f))
            IconButton(onClick = { showHistory = true }) {
                Icon(Icons.Filled.History, contentDescription = "播放历史")
            }
            IconButton(onClick = { showNetDialog = true }) {
                Icon(Icons.Filled.Lan, contentDescription = "网络播放")
            }
            TextButton(onClick = onPickFile) { Text("打开文件") }
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Filled.Settings, contentDescription = "设置")
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }) {
                Text("本地视频", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = tab == 1, onClick = { tab = 1 }) {
                Text("文件夹", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = tab == 2, onClick = { tab = 2 }) {
                Text("NAS", modifier = Modifier.padding(12.dp))
            }
        }

        when (tab) {
            0 -> {
                if (!hasPermission) {
                    LocalNotice(
                        title = "需要读取视频的权限",
                        detail = "授予后才能列出本机视频；也可以直接用「打开文件」选择单个文件，或切到「文件夹」用 SAF 浏览。",
                        actionText = "授予权限",
                        onAction = { permissionLauncher.launch(mediaPermissions()) },
                        secondaryText = "打开文件",
                        onSecondary = onPickFile,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        RecentStrip(
                            items = recent.items,
                            onPlay = ::replayRecent,
                            onDelete = { recent.remove(it.path) },
                            onClear = { confirmClearRecent = true },
                            onShowAll = { showHistory = true },
                        )
                        LibraryToolbar(
                            count = localVideos.size,
                            gridMode = gridMode,
                            onToggleMode = { gridMode = !gridMode },
                            sortOrder = sortOrder,
                            ascending = ascending,
                            onSortChange = { sortOrder = it },
                            onToggleAscending = { ascending = !ascending },
                        )
                        Box(modifier = Modifier.weight(1f)) {
                        when {
                            !localLoaded -> ProgressBox()
                            localVideos.isEmpty() -> LocalNotice(
                                title = "没有找到本地视频",
                                detail = "媒体库里没有视频，或只授权了部分。",
                                actionText = "打开文件",
                                onAction = onPickFile,
                                secondaryText = "重新扫描",
                                onSecondary = {
                                    hasPermission = hasMediaPermission(context)
                                    localLoaded = false
                                },
                            )
                            else -> {
                                val shown = sortEntries(localVideos, sortOrder, ascending)
                                EntryCollection(
                                    entries = shown,
                                    gridMode = gridMode,
                                    gridState = localGridState,
                                    listState = localListState,
                                    onClick = { playEntry(it, shown) },
                                )
                            }
                        }
                        }
                    }
                }
            }

            1 -> {
                if (treeUri == null) {
                    LocalNotice(
                        title = "还没选择文件夹",
                        detail = "选一个文件夹后，可以像文件管理器一样逐级浏览，不需要媒体库权限。",
                        actionText = "选择文件夹",
                        onAction = { treePicker.launch(null) },
                        secondaryText = "打开单个文件",
                        onSecondary = onPickFile,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    folderTrail.lastOrNull()?.let { parent ->
                                        folderDocId = parent
                                        folderTrail = folderTrail.dropLast(1)
                                    }
                                },
                                enabled = folderTrail.isNotEmpty(),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上级目录")
                            }
                            Text(
                                text = folderTrail.size.let { "第 ${it + 1} 层" },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { gridMode = !gridMode }) {
                                Icon(
                                    if (gridMode) Icons.AutoMirrored.Filled.List else Icons.Filled.GridView,
                                    contentDescription = if (gridMode) "切换列表" else "切换网格",
                                )
                            }
                            TextButton(onClick = { treePicker.launch(null) }) { Text("换文件夹") }
                        }
                        if (folderLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Box(modifier = Modifier.weight(1f)) {
                        EntryCollection(
                            entries = folderEntries,
                            gridMode = gridMode,
                            gridState = folderGridState,
                            listState = folderListState,
                            showThumb = true,
                            onClick = { entry ->
                                if (entry.isDir) {
                                    val nextId = saf.documentIdOf(Uri.parse(entry.path))
                                    if (nextId != null) {
                                        folderDocId?.let { folderTrail = folderTrail + it }
                                        folderDocId = nextId
                                    }
                                } else {
                                    playEntry(entry, folderEntries)
                                }
                            },
                        )
                        }
                    }
                }
            }

            else -> {
                if (!connected) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    ) {
                        Text("填写 NAS 地址，例如 smb://192.168.1.10/video", fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it },
                            label = { Text("地址") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = user,
                            onValueChange = { user = it },
                            label = { Text("用户名（可留空）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("密码") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (engine.savedPassword.isNotEmpty()) {
                            Text(
                                text = "已从本机加密存储恢复密码",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("记住密码", fontSize = 14.sp)
                                Text(
                                    "Android Keystore 加密保存在本机；换设备、清数据后需重输",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = engine.rememberPassword,
                                onCheckedChange = {
                                    engine.setRememberPassword(it)
                                    if (!it) password = ""
                                },
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (serverUrl.isBlank()) {
                                    nasError = "地址不能为空"
                                } else {
                                    nasScope.launch {
                                        nasLoading = true
                                        // SMB 连接是网络操作，必须在 IO 线程
                                        val connectError = withContext(Dispatchers.IO) {
                                            runCatching { browser.connect(user, password) }
                                                .getOrElse {
                                                    "SMB 组件初始化失败（${it.javaClass.simpleName}）：${it.message ?: "未知原因"}"
                                                }
                                        }
                                        nasLoading = false
                                        if (connectError != null) {
                                            connected = false
                                            nasRoot = ""
                                            nasError = connectError
                                        } else {
                                            connected = true
                                            nasError = null
                                            engine.rememberNasPassword(user, password)
                                            // 地址固定成用户填的这个：浏览过程不再改它
                                            engine.rememberNasAddress(serverUrl)
                                            currentUrl =
                                                if (serverUrl.endsWith("/")) serverUrl else "$serverUrl/"
                                            nasRoot = currentUrl.trimEnd('/')
                                            Diagnostics.log("Smb", "SMB 上下文已建立（未验证网络），根 = " + nasRoot)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("连接")
                        }
                        nasError?.let {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("错误：$it", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    val parent = browser.parentOf(currentUrl)
                                    if (parent != null && parent.trimEnd('/').length >= nasRoot.length) {
                                        currentUrl = "$parent/"
                                    }
                                },
                                enabled = nasCanGoUp,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上级目录")
                            }
                            Text(
                                text = currentUrl,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { gridMode = !gridMode }) {
                                Icon(
                                    if (gridMode) Icons.AutoMirrored.Filled.List else Icons.Filled.GridView,
                                    contentDescription = if (gridMode) "切换列表" else "切换网格",
                                )
                            }
                            TextButton(onClick = {
                                settings.showHidden.set(!showHidden.value)
                            }) {
                                Text(if (showHidden.value) "✓ 显示隐藏项" else "显示隐藏项", fontSize = 12.sp)
                            }
                            TextButton(onClick = {
                                browser.disconnect()
                                NasThumbnails.cancelWarmUp()
                                connected = false
                                nasEntries = emptyList()
                            }) {
                                Text("断开")
                            }
                        }

                        if (nasLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        nasError?.let {
                            Text(
                                text = "错误：$it",
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }

                        Box(modifier = Modifier.weight(1f)) {
                        EntryCollection(
                            entries = nasEntries,
                            gridMode = gridMode,
                            gridState = nasGridState,
                            listState = nasListState,
                            showThumb = true,
                            browser = browser,
                            nasThumb = settings.nasThumbnails.value,
                            nasFolderThumb = settings.nasFolderThumbnails.value,
                            blocklist = coverBlocklist,
                            blockSubdirs = coverBlockSubdirs,
                            onClick = { entry ->
                                if (entry.isDir) {
                                    currentUrl =
                                        if (entry.path.endsWith("/")) entry.path else "${entry.path}/"
                                } else {
                                    playEntry(entry, nasEntries, user)
                                }
                            },
                        )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearRecent) {
        AlertDialog(
            onDismissRequest = { confirmClearRecent = false },
            title = { Text("清空播放历史？") },
            text = { Text("只清除记录，不会删除任何文件。") },
            confirmButton = {
                TextButton(onClick = {
                    recent.clear()
                    confirmClearRecent = false
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearRecent = false }) { Text("取消") }
            },
        )
    }

    if (showSettings) {
        SettingsScreen(settings = settings, recent = recent, onBack = { showSettings = false })
    }
}

// ---------- 组件 ----------

@Composable
private fun ProgressBox() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun RecentStrip(
    items: List<RecentItem>,
    onPlay: (RecentItem) -> Unit,
    onDelete: (RecentItem) -> Unit,
    onClear: () -> Unit,
    onShowAll: () -> Unit,
) {
    if (items.isEmpty()) return
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("最近播放", fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = onShowAll) { Text("全部", fontSize = 11.sp) }
            TextButton(onClick = onClear) { Text("清空", fontSize = 11.sp) }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items.take(12)) { item ->
                Box(modifier = Modifier.width(152.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPlay(item) }
                            .padding(8.dp),
                    ) {
                        Text(
                            text = item.name,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 18.dp),
                        )
                        Text(
                            text = when (item.kind) {
                                EntryKind.SMB -> "NAS"
                                EntryKind.SAF_FILE -> "文件夹"
                                EntryKind.LOCAL_MEDIA -> "本地"
                            },
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { onDelete(item) },
                        modifier = Modifier.align(Alignment.TopEnd).size(26.dp),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "删除这条记录",
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun LibraryToolbar(
    count: Int,
    gridMode: Boolean,
    onToggleMode: () -> Unit,
    sortOrder: SortOrder,
    ascending: Boolean,
    onSortChange: (SortOrder) -> Unit,
    onToggleAscending: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$count 个视频", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { menuOpen = true }) {
                Text("${sortOrder.label}${if (ascending) "↑" else "↓"}", fontSize = 12.sp)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                SortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(order.label, fontSize = 13.sp) },
                        onClick = {
                            onSortChange(order)
                            menuOpen = false
                        },
                    )
                }
            }
        }
        IconButton(onClick = onToggleAscending) {
            Text(if (ascending) "↑" else "↓", fontSize = 15.sp)
        }
        IconButton(onClick = onToggleMode) {
            Icon(
                if (gridMode) Icons.AutoMirrored.Filled.List else Icons.Filled.GridView,
                contentDescription = if (gridMode) "切换列表" else "切换网格",
            )
        }
    }
}

@Composable
private fun EntryCollection(
    entries: List<Entry>,
    gridMode: Boolean,
    showThumb: Boolean = true,
    browser: SmbBrowser? = null,
    nasThumb: Boolean = true,
    nasFolderThumb: Boolean = true,
    /** 「不显示封面的目录」规则原文：作为参数传进来，规则一改这一列就会重组 */
    blocklist: String = "",
    /** 规则是否连子目录一起屏蔽 */
    blockSubdirs: Boolean = false,
    /** 外部传入的滚动状态：切目录/切 Tab 后要能恢复位置 */
    gridState: LazyGridState,
    listState: LazyListState,
    onClick: (Entry) -> Unit,
) {
    val blockRules = remember(blocklist) { StringSetting.parse(blocklist) }
    fun isBlocked(entry: Entry): Boolean = CoverBlock.isBlocked(entry, blockRules, blockSubdirs)
    if (entries.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("这里是空的", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    if (gridMode) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(176.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(entries) { entry ->
                EntryCard(
                    entry = entry,
                    showThumb = showThumb,
                    browser = browser,
                    nasThumb = nasThumb,
                    nasFolderThumb = nasFolderThumb,
                    blocked = isBlocked(entry),
                    onClick = { onClick(entry) },
                )
            }
        }
    } else {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(vertical = 4.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(entries) { entry ->
                EntryRow(
                    entry = entry,
                    showThumb = showThumb,
                    browser = browser,
                    nasThumb = nasThumb,
                    nasFolderThumb = nasFolderThumb,
                    blocked = isBlocked(entry),
                    onClick = { onClick(entry) },
                )
            }
        }
    }
}

@Composable
private fun EntryCard(
    entry: Entry,
    showThumb: Boolean,
    browser: SmbBrowser? = null,
    nasThumb: Boolean = true,
    nasFolderThumb: Boolean = true,
    blocked: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF14181D))
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        val visual = entryVisual(entry)
        // 文件夹只有 NAS 才有封面（本地/SAF 目录取帧代价太大，不值得）
        val remoteEnabled = (if (entry.isDir) nasFolderThumb else nasThumb) && !blocked
        val showImage = showThumb && !blocked && (!entry.isDir || (entry.kind == EntryKind.SMB && remoteEnabled))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(visual.background)
                .border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (showImage) {
                EntryThumb(
                    entry = entry,
                    browser = browser,
                    remoteEnabled = remoteEnabled,
                    modifier = Modifier.fillMaxSize(),
                    fallbackIcon = visual.icon,
                    fallbackTint = visual.tint,
                    iconSize = if (entry.isDir) 88.dp else 76.dp,
                    badgeSize = 16.dp,
                )
            } else {
                Icon(
                    imageVector = visual.icon,
                    contentDescription = null,
                    modifier = Modifier.size(if (entry.isDir) 88.dp else 76.dp),
                    tint = visual.tint,
                )
            }
            if (entry.duration > 0) {
                Text(
                    text = formatDuration(entry.duration),
                    fontSize = 10.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = entry.name,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = entryMeta(entry)
        if (meta.isNotEmpty()) {
            Text(meta, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EntryRow(
    entry: Entry,
    showThumb: Boolean,
    browser: SmbBrowser? = null,
    nasThumb: Boolean = true,
    nasFolderThumb: Boolean = true,
    blocked: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val visual = entryVisual(entry)
        val remoteEnabled = (if (entry.isDir) nasFolderThumb else nasThumb) && !blocked
        val showImage = showThumb && !blocked && (!entry.isDir || (entry.kind == EntryKind.SMB && remoteEnabled))
        Box(
            modifier = Modifier
                .size(width = 96.dp, height = 54.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(visual.background)
                .border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (showImage) {
                EntryThumb(
                    entry = entry,
                    browser = browser,
                    remoteEnabled = remoteEnabled,
                    modifier = Modifier.fillMaxSize(),
                    fallbackIcon = visual.icon,
                    fallbackTint = visual.tint,
                    iconSize = if (entry.isDir) 48.dp else 44.dp,
                    badgeSize = 10.dp,
                )
            } else {
                Icon(
                    imageVector = visual.icon,
                    contentDescription = null,
                    modifier = Modifier.size(if (entry.isDir) 48.dp else 44.dp),
                    tint = visual.tint,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = entryMeta(entry)
            if (meta.isNotEmpty()) {
                Text(meta, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}


/** 列表里没有缩略图时用的图标：按扩展名分类，颜色区分类型（参考桌面文件管理器的做法）。 */
private data class EntryVisual(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val tint: Color,
    val background: Color,
)

private val AUDIO_EXTS = setOf("mp3", "flac", "aac", "m4a", "ogg", "opus", "wav", "wma", "ape", "dts", "ac3", "eac3", "mka")
private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "tif", "tiff")
private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso")

private fun entryVisual(entry: Entry): EntryVisual {
    if (entry.isDir) {
        return EntryVisual(Icons.Filled.Folder, Color(0xFF7FB3D5), Color(0xFF16202B))
    }
    return when (entry.name.substringAfterLast('.', "").lowercase()) {
        in VIDEO_EXTS -> EntryVisual(Icons.Filled.Movie, Color(0xFFB39DDB), Color(0xFF1D1A2B))
        in SUBTITLE_EXTS -> EntryVisual(Icons.Filled.Subtitles, Color(0xFFF0C67C), Color(0xFF2A2216))
        in AUDIO_EXTS -> EntryVisual(Icons.Filled.MusicNote, Color(0xFF8FCB7C), Color(0xFF19241A))
        in IMAGE_EXTS -> EntryVisual(Icons.Filled.Image, Color(0xFFF29BB4), Color(0xFF2A1A20))
        in ARCHIVE_EXTS -> EntryVisual(Icons.Filled.FolderZip, Color(0xFFE8B96A), Color(0xFF2A2317))
        else -> EntryVisual(Icons.Filled.InsertDriveFile, Color(0xFF8E99A6), Color(0xFF161C24))
    }
}


/**
 * 把 jcifs 抛出来的英文异常翻译成人话。
 *
 * 最常见的是密码不对：服务端回 `SmbAuthException: Access is denied`，但此时连接本身
 * 是"成功"的（上下文建起来了），用户只看到 Access is denied，不知道要去改密码。
 */
private fun smbErrorMessage(error: Throwable): String {
    val raw = error.message ?: error.javaClass.simpleName
    val text = raw.lowercase()
    return when {
        error is jcifs.smb.SmbAuthException ||
            "access is denied" in text || "logon failure" in text || "logon_failure" in text ->
            "认证失败：用户名或密码不对（如果之前保存过密码，清掉重新输入）"
        "unknown host" in text || "failed to connect" in text ||
            "timeout" in text || "timed out" in text || "network is unreachable" in text ->
            "连接不上：检查地址和网络（$raw）"
        "not found" in text || "cannot find" in text || "no such" in text ->
            "路径不存在或已被移动（$raw）"
        "sharing violation" in text || "being used" in text ->
            "文件正被占用（$raw）"
        else -> raw
    }
}

private val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt", "sub", "smi")

/**
 * 同目录下的外挂字幕。
 *
 * 不要求「一字不差」——字幕站/压制组的命名通常是 `视频名.chs.ass`、`视频名.简体&英文.ass`、
 * `视频名.zh-CN.srt`。以前用严格相等，实测 614 个 NAS 视频里只有 37 个能自动挂上；
 * 放宽成「视频主名 + 分隔符 + 后缀」后能多覆盖 19 个。
 *
 * 规则：字幕主名等于视频主名，或以视频主名开头且紧跟分隔符（`. _ - 空格 [ (`）。
 * 中文/简体优先，最多 3 条。
 */
private fun subtitleCandidates(entry: Entry, all: List<Entry>): List<Entry> {
    val base = entry.name.substringBeforeLast('.', entry.name).lowercase()
    if (base.isEmpty()) return emptyList()
    val matched = all.filter { candidate ->
        if (candidate.isDir || candidate.path == entry.path || candidate.kind != entry.kind) return@filter false
        SubtitleMatch.isMatch(entry.name, candidate.name)
    }
    if (matched.size <= 3) return matched
    return matched
        .sortedByDescending { SubtitleMatch.chineseScore(it.name) }
        .take(3)
}

private fun entryMeta(entry: Entry): String {
    val parts = mutableListOf<String>()
    if (entry.isDir) parts.add("文件夹")
    val size = formatSize(entry.size)
    if (size.isNotEmpty()) parts.add(size)
    val duration = formatDuration(entry.duration)
    if (duration.isNotEmpty()) parts.add(duration)
    return parts.joinToString(" · ")
}

/**
 * 列表里的缩略图。
 *
 * - 本地 / SAF：走系统 `ContentResolver.loadThumbnail`（[ThumbCache]）
 * - NAS(SMB)：走 [NasThumbnails]（jcifs 随机读 + MediaMetadataRetriever 取帧），
 *   视频取自己的帧，文件夹取里面第一个视频的帧；
 *   没取到或没打开开关就显示类型图标
 */
@Composable
private fun EntryThumb(
    entry: Entry,
    browser: SmbBrowser?,
    remoteEnabled: Boolean,
    modifier: Modifier,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Filled.Movie,
    fallbackTint: Color = Color(0xFF6B7684),
    iconSize: androidx.compose.ui.unit.Dp = 24.dp,
    badgeSize: androidx.compose.ui.unit.Dp = 14.dp,
) {
    val context = LocalContext.current
    val path = entry.path
    val isSmb = entry.kind == EntryKind.SMB

    var bitmap by remember(path, remoteEnabled) {
        mutableStateOf(
            when {
                // 开关关掉就连缓存也不显示：文案说的是「只显示类型图标」，得说到做到
                isSmb && !remoteEnabled -> null
                isSmb -> NasThumbnails.cached(context, entry)?.asImageBitmap()
                else -> ThumbCache.get(path)
            }
        )
    }
    LaunchedEffect(path, remoteEnabled) {
        if (bitmap != null) return@LaunchedEffect
        if (isSmb) {
            if (!remoteEnabled) return@LaunchedEffect
            // 字幕/iso/torrent 这类没有帧可取，别白排一次请求
            if (!entry.isDir && !isVideoName(entry.name)) return@LaunchedEffect
            // load() 是挂起的：排队在后台工位里做，卡片滚走就自动作废，不用在这里重试
            bitmap = NasThumbnails.load(context, entry, browser?.cifs())?.asImageBitmap()
        } else {
            bitmap = withContext(Dispatchers.IO) { ThumbCache.load(context, path) }
        }
    }
    val image = bitmap
    if (image != null) {
        Box(modifier = modifier) {
            Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            // 文件夹封面右下角压一个小文件夹角标：否则一眼看不出这是目录还是视频
            if (entry.isDir) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .background(Color(0xB3000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 3.dp, vertical = 2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(badgeSize),
                        tint = Color(0xFFA8CCEA),
                    )
                }
            }
        }
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                modifier = Modifier.size(iconSize),
                tint = fallbackTint,
            )
        }
    }
}

private object ThumbCache {
    private val cache = LruCache<String, ImageBitmap>(96)

    fun get(path: String): ImageBitmap? = cache.get(path)

    fun load(context: Context, path: String): ImageBitmap? {
        cache.get(path)?.let { return it }
        if (Build.VERSION.SDK_INT < 29) return null
        val bitmap = runCatching {
            context.contentResolver.loadThumbnail(
                Uri.parse(path),
                android.util.Size(320, 180),
                null,
            )
        }.getOrNull() ?: return null
        val image = bitmap.asImageBitmap()
        cache.put(path, image)
        return image
    }
}

@Composable
private fun LocalNotice(
    title: String,
    detail: String,
    actionText: String,
    onAction: () -> Unit,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Filled.Movie,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(text = title, fontSize = 16.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onAction) { Text(actionText) }
            if (secondaryText != null && onSecondary != null) {
                OutlinedButton(onClick = onSecondary) { Text(secondaryText) }
            }
        }
    }
}


@Composable
private fun HistoryScreen(
    items: List<RecentItem>,
    onPlay: (RecentItem) -> Unit,
    onDelete: (RecentItem) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("播放历史", fontSize = 18.sp)
            Spacer(Modifier.width(10.dp))
            Text(
                "${items.size} 条",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (items.isNotEmpty()) {
                TextButton(onClick = { confirmClear = true }) { Text("清空", fontSize = 12.sp) }
            }
        }

        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "还没有播放记录",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return
        }

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items, key = { it.path }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlay(item) }
                        .padding(start = 20.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            fontSize = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val source = when (item.kind) {
                            EntryKind.SMB -> "NAS"
                            EntryKind.SAF_FILE -> "文件夹"
                            EntryKind.LOCAL_MEDIA -> "本地"
                        }
                        val whenText = if (item.playedAt > 0) " · " + formatter.format(Date(item.playedAt)) else ""
                        Text(
                            text = source + whenText,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { onDelete(item) }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "删除这条记录",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空播放历史？") },
            text = { Text("只清除记录，不会删除任何文件。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClear()
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}