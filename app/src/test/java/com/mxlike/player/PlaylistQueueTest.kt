package com.mxlike.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放队列只应包含视频文件：种子、nfo、字幕都不能混进去。 */
class PlaylistQueueTest {

    private fun entry(name: String, dir: Boolean = false, kind: EntryKind = EntryKind.SMB) =
        Entry(name = name, path = "smb://nas/movie/$name", isDir = dir, size = 0L, kind = kind)

    @Test
    fun `folderQueue 排除种子和杂项文件`() {
        val all = listOf(
            entry("Movie.2019.mkv"),
            entry("Movie.2019.nfo"),
            entry("Movie.2019.torrent"),
            entry("Movie.2019.srt"),
            entry("readme.txt"),
            entry("Movie.CD2.mkv"),
        )
        val queue = Playlist.folderQueue(all[0], all)
        assertEquals(listOf("Movie.2019.mkv", "Movie.CD2.mkv"), queue.map { it.name })
    }

    @Test
    fun `folderQueue 按自然序且只留视频`() {
        val all = listOf(
            entry("Show.EP10.mkv"),
            entry("Show.EP2.mkv"),
            entry("Show.EP9.torrent"),
            entry("Show.EP1.mkv"),
        )
        val queue = Playlist.folderQueue(all[2 - 1], all)
        assertEquals(listOf("Show.EP1.mkv", "Show.EP2.mkv", "Show.EP10.mkv"), queue.map { it.name })
    }

    @Test
    fun `只有一条视频时不出队列`() {
        val only = entry("Single.mkv")
        val all = listOf(only, entry("Single.torrent"), entry("Single.srt"))
        assertTrue(Playlist.folderQueue(only, all).isEmpty())
    }

    @Test
    fun `不同来源不混进同一个队列`() {
        val smb = entry("A.mkv")
        val all = listOf(smb, entry("B.mkv", kind = EntryKind.LOCAL_MEDIA))
        assertTrue(Playlist.folderQueue(smb, all).isEmpty())
    }

    @Test
    fun `seriesOf 也排除非视频文件`() {
        val current = entry("Show.EP01.mkv")
        val all = listOf(current, entry("Show.EP02.mkv"), entry("Show.EP03.torrent"))
        assertEquals(listOf("Show.EP01.mkv", "Show.EP02.mkv"), Playlist.seriesOf(current, all).map { it.name })
    }
}
