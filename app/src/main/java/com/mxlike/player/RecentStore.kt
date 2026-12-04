package com.mxlike.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

data class RecentItem(
    val name: String,
    val path: String,
    val kind: EntryKind,
    val smbUser: String = "",
    val playedAt: Long = 0L,
)

/**
 * 最近播放：只记名字/路径/来源/时间，不记密码。
 * SMB 条目重播时用当前保存的密码（设置里「记住密码」开着才有）。
 */
class RecentStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("mxlike_recent", Context.MODE_PRIVATE)

    var items by mutableStateOf(load())
        private set

    fun record(entry: Entry, smbUser: String = "") {
        if (entry.isDir) return
        val item = RecentItem(
            name = entry.name,
            path = entry.path,
            kind = entry.kind,
            smbUser = smbUser,
            playedAt = System.currentTimeMillis(),
        )
        val next = (listOf(item) + items.filterNot { it.path == item.path }).take(MAX_ITEMS)
        items = next
        persist(next)
    }

    /** 删掉一条最近播放记录。 */
    fun remove(path: String) {
        val next = items.filterNot { it.path == path }
        if (next.size == items.size) return
        items = next
        persist(next)
    }

    fun clear() {
        items = emptyList()
        prefs.edit().remove(KEY).apply()
    }

    private fun persist(list: List<RecentItem>) {
        val array = JSONArray()
        list.forEach { item ->
            array.put(
                JSONObject()
                    .put("name", item.name)
                    .put("path", item.path)
                    .put("kind", item.kind.name)
                    .put("user", item.smbUser)
                    .put("at", item.playedAt)
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private fun load(): List<RecentItem> = runCatching {
        val raw = prefs.getString(KEY, null)
        if (raw.isNullOrEmpty()) return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            RecentItem(
                name = obj.optString("name"),
                path = obj.optString("path"),
                kind = runCatching { EntryKind.valueOf(obj.optString("kind")) }
                    .getOrDefault(EntryKind.LOCAL_MEDIA),
                smbUser = obj.optString("user"),
                playedAt = obj.optLong("at"),
            )
        }
    }.getOrDefault(emptyList())

    private companion object {
        const val KEY = "recent_items"
        const val MAX_ITEMS = 20
    }
}
