package com.mxlike.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 每部片子记住的播放状态（对应 MX 的 VideoStates 表）。 */
data class VideoState(
    val speed: Float = 1f,
    val aspect: String = "FIT",
    val subtitleDelayMs: Long = 0L,
    val audioTrackId: Int = -1,
    val audioTrackName: String = "",
    val subtitleTrackId: Int = -1,
    val subtitleTrackName: String = "",
    val externalSubtitles: List<String> = emptyList(),
    val externalAudios: List<String> = emptyList(),
    val updatedAt: Long = 0L,
)

/**
 * 按播放源（content:// 或 smb:// 字符串）记住播放状态。
 *
 * 存一个 JSON 对象到 SharedPreferences，写的时候顺手裁掉最旧的条目（最多 [MAX_ENTRIES] 部）。
 * 不存密码；SMB 的外挂字幕/音轨只存路径，重播时凭据由引擎自己拼。
 */
class VideoStateStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("mxlike_video_states", Context.MODE_PRIVATE)

    fun load(source: String): VideoState? {
        val all = readAll()
        val obj = all.optJSONObject(keyOf(source)) ?: return null
        return VideoState(
            speed = obj.optDouble("speed", 1.0).toFloat().coerceIn(0.25f, 4f),
            aspect = obj.optString("aspect", "FIT"),
            subtitleDelayMs = obj.optLong("subDelay", 0L),
            audioTrackId = obj.optInt("aId", -1),
            audioTrackName = obj.optString("aName", ""),
            subtitleTrackId = obj.optInt("sId", -1),
            subtitleTrackName = obj.optString("sName", ""),
            externalSubtitles = obj.optJSONArray("extSub")?.toStringList() ?: emptyList(),
            externalAudios = obj.optJSONArray("extAudio")?.toStringList() ?: emptyList(),
            updatedAt = obj.optLong("at", 0L),
        )
    }

    fun save(source: String, state: VideoState) {
        val all = readAll()
        val obj = JSONObject()
            .put("speed", state.speed.toDouble())
            .put("aspect", state.aspect)
            .put("subDelay", state.subtitleDelayMs)
            .put("aId", state.audioTrackId)
            .put("aName", state.audioTrackName)
            .put("sId", state.subtitleTrackId)
            .put("sName", state.subtitleTrackName)
            .put("extSub", JSONArray(state.externalSubtitles))
            .put("extAudio", JSONArray(state.externalAudios))
            .put("at", System.currentTimeMillis())
        all.put(keyOf(source), obj)

        // 条目过多时按 updatedAt 裁掉最旧的
        if (all.length() > MAX_ENTRIES) {
            val keys = all.keys().asSequence().toList()
            keys.sortedBy { all.optJSONObject(it)?.optLong("at", 0L) ?: 0L }
                .take(all.length() - MAX_ENTRIES)
                .forEach { all.remove(it) }
        }
        prefs.edit().putString(KEY, all.toString()).apply()
    }

    fun clearAll() {
        prefs.edit().remove(KEY).apply()
    }

    private fun readAll(): JSONObject {
        val raw = prefs.getString(KEY, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun keyOf(source: String): String = source.hashCode().toUInt().toString(16)

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { runCatching { optString(it) }.getOrNull() }

    private companion object {
        const val KEY = "states"
        const val MAX_ENTRIES = 150
    }
}
