package com.mxlike.player

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile

/** 条目来源，决定点击后的行为与缩略图可用性。 */
enum class EntryKind { LOCAL_MEDIA, SAF_FILE, SMB }

/** 浏览列表里的一行：本地媒体库、SAF 文件夹里的文件、或 NAS 上的文件/目录。 */
data class Entry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val duration: Long = 0L,
    val modified: Long = 0L,
    val kind: EntryKind = EntryKind.LOCAL_MEDIA,
)

/** 默认隐藏的条目：`.` 开头的隐藏项，以及系统/回收站留下的垃圾文件。 */
private val JUNK_NAMES = setOf("thumbs.db", "desktop.ini")

/**
 * 视频扩展名。类型图标、播放队列、NAS 文件夹封面共用同一份，
 * 免得出现「列表认它是视频、封面却不取帧」这种前后不一致。
 */
internal val VIDEO_EXTS = setOf(
    "mp4", "mkv", "avi", "mov", "m4v", "ts", "m2ts", "mts", "wmv", "flv", "webm",
    "rmvb", "rm", "mpg", "mpeg", "vob", "3gp", "ogv", "asf", "divx", "f4v",
)

internal fun isVideoName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in VIDEO_EXTS

fun isHiddenEntry(rawName: String): Boolean {
    val name = rawName.trimEnd('/')
    if (name.isEmpty()) return false
    if (name.startsWith(".")) return true
    return name.lowercase() in JUNK_NAMES
}

/**
 * 视频所在的目录键：API 29+ 用 `RELATIVE_PATH`（如 `Movies/`），
 * 老系统没有这一列，就退回用 `DATA` 的父目录名（如 `Movies`），统一补成带尾斜杠的形式。
 */
private fun dirKeyOf(relativePath: String?, data: String?): String {
    if (!relativePath.isNullOrBlank()) {
        return relativePath.trim('/').let { if (it.isEmpty()) "" else "$it/" }
    }
    if (data.isNullOrBlank()) return ""
    val cut = data.lastIndexOf('/')
    if (cut <= 0) return ""
    val parent = data.substring(0, cut)
    val tail = parent.substringAfterLast('/')
    return if (tail.isEmpty()) "" else "$tail/"
}

/** 目录列表解析：按行拆、保留大小写（MediaStore 的 RELATIVE_PATH 大小写敏感）。 */
internal fun parseLocalDirs(raw: String): List<String> =
    raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

/** 媒体库里所有「有视频的目录」以及各自的数量，用于让用户挑选扫描范围。 */
fun queryLocalVideoDirs(context: Context): List<Pair<String, Int>> {
    val counts = LinkedHashMap<String, Int>()
    val projection = if (android.os.Build.VERSION.SDK_INT >= 29) {
        arrayOf(MediaStore.Video.Media.RELATIVE_PATH)
    } else {
        arrayOf(MediaStore.Video.Media.DATA)
    }
    val cursor = runCatching {
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            null,
        )
    }.getOrNull() ?: return emptyList()
    cursor.use { c ->
        val col = c.getColumnIndex(projection[0])
        if (col < 0) return emptyList()
        while (c.moveToNext()) {
            val key = if (android.os.Build.VERSION.SDK_INT >= 29) {
                dirKeyOf(c.getString(col), null)
            } else {
                dirKeyOf(null, c.getString(col))
            }
            if (key.isEmpty()) continue
            counts[key] = (counts[key] ?: 0) + 1
        }
    }
    return counts.entries.sortedBy { it.key }.map { it.key to it.value }
}

/**
 * 查询本地视频。
 * @param dirs 只显示这些目录（**含子目录**）里的视频；空 = 全部，保持旧行为
 */
fun queryLocalVideos(context: Context, dirs: List<String> = emptyList()): List<Entry> {
    val result = mutableListOf<Entry>()
    val modern = android.os.Build.VERSION.SDK_INT >= 29
    val projection = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.SIZE,
        MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.DATE_ADDED,
        if (modern) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA,
    )
    val cursor = runCatching {
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            MediaStore.Video.Media.DATE_ADDED + " DESC",
        )
    }.getOrNull() ?: return result

    cursor.use { c ->
        val idColumn = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
        val nameColumn = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
        val sizeColumn = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
        val durationColumn = c.getColumnIndex(MediaStore.Video.Media.DURATION)
        val dateColumn = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
        val dirColumn = c.getColumnIndex(if (modern) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA)
        val wanted = dirs.toSet()
        while (c.moveToNext()) {
            val name = c.getString(nameColumn) ?: "视频"
            if (isHiddenEntry(name)) continue
            // 勾选的目录**包含其子目录**（选 Movies/ 也带出 Movies/TestFolder/）
            if (wanted.isNotEmpty()) {
                val key = if (dirColumn < 0) "" else dirKeyOf(
                    if (modern) c.getString(dirColumn) else null,
                    if (modern) null else c.getString(dirColumn),
                )
                val hit = wanted.any { sel -> key == sel || key.startsWith(sel) }
                if (!hit) continue
            }
            val id = c.getLong(idColumn)
            val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            result.add(
                Entry(
                    name = name,
                    path = uri.toString(),
                    isDir = false,
                    size = c.getLong(sizeColumn),
                    duration = if (durationColumn >= 0) c.getLong(durationColumn) else 0L,
                    modified = if (dateColumn >= 0) c.getLong(dateColumn) * 1000L else 0L,
                    kind = EntryKind.LOCAL_MEDIA,
                )
            )
        }
    }
    return result
}

// ---------- 排序 ----------

enum class SortOrder(val label: String) {
    NAME("名称"),
    DATE("时间"),
    SIZE("大小"),
    DURATION("时长"),
}

fun sortEntries(list: List<Entry>, order: SortOrder, ascending: Boolean): List<Entry> {
    val comparator = when (order) {
        SortOrder.NAME -> compareBy<Entry> { it.name.lowercase() }
        SortOrder.DATE -> compareBy { it.modified }
        SortOrder.SIZE -> compareBy { it.size }
        SortOrder.DURATION -> compareBy { it.duration }
    }
    val sorted = list.sortedWith(comparator)
    return if (ascending) sorted else sorted.reversed()
}

// ---------- SAF 文件夹树 ----------

/**
 * 用 SAF 的「树」URI 浏览本地文件夹。
 *
 * 刻意不用 DocumentFile：`fromSingleUri(...).listFiles()` 在单文档上会抛
 * UnsupportedOperationException，只有树根能列。这里直接走 DocumentsContract，
 * 子目录用 documentId 拼出 childDocuments URI，能一层层进。
 */
class SafBrowser(private val context: Context) {

    fun rootDocumentId(treeUri: Uri): String? = runCatching {
        DocumentsContract.getTreeDocumentId(treeUri)
    }.getOrNull()

    fun list(treeUri: Uri, documentId: String): List<Entry> {
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        }.getOrNull() ?: return emptyList()

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val cursor = runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)
        }.getOrNull() ?: return emptyList()

        val result = mutableListOf<Entry>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (isHiddenEntry(name)) continue
                val mime = c.getString(2) ?: ""
                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val size = if (c.isNull(3)) 0L else c.getLong(3)
                val modified = if (c.isNull(4)) 0L else c.getLong(4)
                val uri = runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                }.getOrNull() ?: continue
                result.add(
                    Entry(
                        name = name,
                        path = uri.toString(),
                        isDir = isDir,
                        size = size,
                        modified = modified,
                        kind = EntryKind.SAF_FILE,
                    )
                )
            }
        }
        return result.sortedWith(
            compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() }
        )
    }

    /** 从 document URI 反解出 documentId，用于进入子目录。 */
    fun documentIdOf(uri: Uri): String? = runCatching {
        DocumentsContract.getDocumentId(uri)
    }.getOrNull()
}

/** 记忆上次选过的文件夹树 URI。 */
class FolderPrefs(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("mxlike_folders", Context.MODE_PRIVATE)

    var treeUri: String?
        get() = prefs.getString(KEY_TREE, null)
        set(value) {
            prefs.edit().putString(KEY_TREE, value).apply()
        }

    private companion object {
        const val KEY_TREE = "saf_tree_uri"
    }
}

// ---------- SMB ----------

/**
 * 列举一个 SMB 目录（[dirUrl] 可以不带结尾 `/`）。
 *
 * 抽成顶层函数是因为文件夹封面也要列举:取「目录里第一个视频」时不能为了拿个子项
 * 就新建一整个 [SmbBrowser]（那样会另开一条 SMB 会话，认证信息也不在里面）。
 */
@Throws(Exception::class)
fun listSmbDirectory(
    dirUrl: String,
    cifs: CIFSContext,
    includeHidden: Boolean = false,
): List<Entry> {
    val base = if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/"
    // 计时：分辨"目录查询本身慢"还是"逐项取属性是 N+1"
    val t0 = System.currentTimeMillis()
    val children = SmbFile(base, cifs).listFiles()
    val t1 = System.currentTimeMillis()
    val entries = children
        .filter { includeHidden || !isHiddenEntry(it.name) }
        .map { file ->
            val name = file.name.trimEnd('/')
            Entry(
                name = name,
                // 用父目录 + 文件名拼路径：SmbFile.getPath() 的语义在各版本间不一致
                path = base + name,
                isDir = file.isDirectory,
                size = if (file.isDirectory) 0L else file.length(),
                modified = runCatching { file.lastModified() }.getOrDefault(0L),
                kind = EntryKind.SMB,
            )
        }
        .sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })
    val t2 = System.currentTimeMillis()
    Diagnostics.log(
        "Smb",
        "列举 " + entries.size + " 项 listFiles=" + (t1 - t0) + "ms attrs=" + (t2 - t1) + "ms",
    )
    return entries
}

/** 用 jcifs-ng 只做目录列举；实际播放仍交给 libVLC 自带的 SMB 模块。 */
class SmbBrowser {

    private var cifsContext: CIFSContext? = null

    /** 连接失败时给界面看的原因；null 表示没出错。 */
    var lastError: String? = null
        private set

    /** 建立 SMB 上下文。返回 null 表示成功，否则返回错误文本（不抛异常，避免拖垮界面）。 */
    fun connect(user: String, password: String): String? {
        lastError = null
        return try {
            // 超时统一走 SmbTimeouts：空 Properties 会用 jcifs 默认的 35s/60s，连不上要等半天
            val started = System.currentTimeMillis()
            val base = BaseContext(PropertyConfiguration(SmbTimeouts.properties()))
            cifsContext = if (user.isBlank()) {
                base
            } else {
                base.withCredentials(NtlmPasswordAuthenticator("", user, password))
            }
            Diagnostics.log("Smb", "connect 完成 " + (System.currentTimeMillis() - started) + "ms")
            null
        } catch (t: Throwable) {
            cifsContext = null
            val message = "SMB 组件初始化失败（${t.javaClass.simpleName}）：${t.message ?: "未知原因"}"
            lastError = message
            message
        }
    }

    /** 缩略图取帧要复用同一个 SMB 会话（凭据、连接池都在里面）。 */
    fun cifs(): CIFSContext? = cifsContext

    fun disconnect() {
        cifsContext = null
    }

    @Throws(Exception::class)
    fun list(url: String, includeHidden: Boolean = false): List<Entry> {
        val context = cifsContext ?: throw IllegalStateException("尚未连接")
        return listSmbDirectory(url, context, includeHidden)
    }

    fun parentOf(url: String): String? {
        val trimmed = url.trimEnd('/')
        val index = trimmed.lastIndexOf('/')
        if (index <= "smb://".length) return null
        return trimmed.substring(0, index)
    }
}

// ---------- 展示 ----------

fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1 -> "%.2f GB".format(gb)
        mb >= 1 -> "%.0f MB".format(mb)
        else -> "%.0f KB".format(kb)
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0L) return ""
    val total = ms / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
