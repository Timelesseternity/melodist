package org.melodist.data.lastfm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Last.fm 账号凭据。
 *
 * @property apiKey 应用 API Key
 * @property apiSecret 应用共享密钥
 * @property sessionKey 授权后获得的会话密钥
 * @property username 已授权的用户名
 */
@Serializable
data class LastFmCredentials(
    val apiKey: String = "",
    val apiSecret: String = "",
    val sessionKey: String = "",
    val username: String = "",
) {
    val isConfigured: Boolean get() = apiKey.isNotBlank() && apiSecret.isNotBlank()

    val isAuthorized: Boolean get() = isConfigured && sessionKey.isNotBlank()
}

/**
 * 待上报的收听记录。
 *
 * @property artist 歌手
 * @property track 曲名
 * @property album 专辑名，可为空
 * @property durationSec 曲目时长（秒），未知时为 0
 * @property timestampSec 播放起始 Unix 时间戳（秒）
 */
@Serializable
data class PendingScrobble(
    @SerialName("artist") val artist: String,
    @SerialName("track") val track: String,
    @SerialName("album") val album: String = "",
    @SerialName("durationSec") val durationSec: Int = 0,
    @SerialName("timestampSec") val timestampSec: Long,
)

/**
 * Last.fm 接口调用结果。
 *
 * @property ok 是否成功
 * @property sessionKey 授权接口返回的会话密钥
 * @property accepted 成功入库的条数
 * @property ignored 被忽略的条数
 * @property error 失败原因
 */
data class LastFmApiResult(
    val ok: Boolean,
    val sessionKey: String = "",
    val accepted: Int = 0,
    val ignored: Int = 0,
    val error: String = "",
)
