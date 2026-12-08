package com.mxlike.player

import java.util.Properties

/**
 * SMB 客户端的超时参数。
 *
 * 以前 [NasBrowser.connect] 用的是**空 Properties**，等于走 jcifs 默认值
 * （`connTimeout` 35 秒、`responseTimeout` 60 秒），连不上时还会按 share/目录重试，
 * 于是"点了连接、放着半天才报失败"。
 *
 * 这里统一给一份：TCP 连接 5 秒、响应/读 8 秒。和 [SmbProbe] 用的值保持一致。
 */
internal object SmbTimeouts {

    /** TCP 建连超时（毫秒）。 */
    const val CONNECT_MS = 5_000

    /** 一次请求等响应的上限（毫秒）。读目录/读文件都用它。 */
    const val RESPONSE_MS = 8_000

    fun properties(): Properties = Properties().apply {
        setProperty("jcifs.smb.client.connTimeout", CONNECT_MS.toString())
        setProperty("jcifs.smb.client.responseTimeout", RESPONSE_MS.toString())
        setProperty("jcifs.smb.client.soTimeout", RESPONSE_MS.toString())
    }
}
