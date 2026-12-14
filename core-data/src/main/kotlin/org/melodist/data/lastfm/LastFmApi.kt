package org.melodist.data.lastfm

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Last.fm Scrobbling API v2 客户端。
 *
 * 所有请求均使用 POST 表单提交，签名规则为：除 `format`、`callback`、`api_sig`
 * 之外的全部参数按参数名字典序拼接为 `key1value1key2value2...`，末尾追加
 * `api_secret` 后取 MD5，即为 `api_sig`。
 */
class LastFmApi {
    private val client =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

    /**
     * 使用用户名与密码换取会话密钥。
     *
     * 注意：`auth.getMobileSession` 已被 Last.fm 标记为过时，但对移动端仍可用，
     * 相比浏览器授权流程少一次跳转。若后续被停用，改用 `auth.getToken` 流程即可。
     */
    suspend fun getMobileSession(
        apiKey: String,
        apiSecret: String,
        username: String,
        password: String,
    ): LastFmApiResult {
        val params =
            mutableMapOf(
                "method" to "auth.getMobileSession",
                "api_key" to apiKey,
                "username" to username,
                "password" to password,
            )
        val json = call(params, apiSecret) ?: return LastFmApiResult(ok = false, error = "网络请求失败")
        val errorCode = json.optInt("error", 0)
        if (errorCode != 0) {
            return LastFmApiResult(ok = false, error = describeError(errorCode, json.optString("message")))
        }
        val key = json.optJSONObject("session")?.optString("key").orEmpty()
        if (key.isBlank()) {
            return LastFmApiResult(ok = false, error = "未获取到会话密钥")
        }
        return LastFmApiResult(ok = true, sessionKey = key)
    }

    /**
     * 上报当前正在播放的曲目。该请求不产生收听记录，仅更新个人主页状态。
     */
    suspend fun updateNowPlaying(
        credentials: LastFmCredentials,
        artist: String,
        track: String,
        album: String,
        durationSec: Int,
    ): LastFmApiResult {
        val params =
            mutableMapOf(
                "method" to "track.updateNowPlaying",
                "api_key" to credentials.apiKey,
                "sk" to credentials.sessionKey,
                "artist" to artist,
                "track" to track,
            )
        if (album.isNotBlank()) params["album"] = album
        if (durationSec > 0) params["duration"] = durationSec.toString()
        val json = call(params, credentials.apiSecret) ?: return LastFmApiResult(ok = false, error = "网络请求失败")
        val errorCode = json.optInt("error", 0)
        if (errorCode != 0) {
            return LastFmApiResult(ok = false, error = describeError(errorCode, json.optString("message")))
        }
        return LastFmApiResult(ok = true)
    }

    /**
     * 批量上报收听记录。单次最多 50 条，调用方负责分片。
     */
    suspend fun scrobble(
        credentials: LastFmCredentials,
        items: List<PendingScrobble>,
    ): LastFmApiResult {
        if (items.isEmpty()) return LastFmApiResult(ok = true)
        val params =
            mutableMapOf(
                "method" to "track.scrobble",
                "api_key" to credentials.apiKey,
                "sk" to credentials.sessionKey,
            )
        items.forEachIndexed { index, item ->
            params["artist[$index]"] = item.artist
            params["track[$index]"] = item.track
            params["timestamp[$index]"] = item.timestampSec.toString()
            if (item.album.isNotBlank()) params["album[$index]"] = item.album
            if (item.durationSec > 0) params["duration[$index]"] = item.durationSec.toString()
        }
        val json = call(params, credentials.apiSecret) ?: return LastFmApiResult(ok = false, error = "网络请求失败")
        val errorCode = json.optInt("error", 0)
        if (errorCode != 0) {
            return LastFmApiResult(ok = false, error = describeError(errorCode, json.optString("message")))
        }
        val attr = json.optJSONObject("scrobbles")?.optJSONObject("@attr")
        return LastFmApiResult(
            ok = true,
            accepted = attr?.optInt("accepted", 0) ?: 0,
            ignored = attr?.optInt("ignored", 0) ?: 0,
        )
    }

    private suspend fun call(
        params: Map<String, String>,
        apiSecret: String,
    ): JSONObject? =
        withContext(Dispatchers.IO) {
            val signature = signature(params, apiSecret)
            val builder = FormBody.Builder()
            params.forEach { (key, value) -> builder.add(key, value) }
            builder.add("api_sig", signature)
            builder.add("format", "json")
            val request =
                Request
                    .Builder()
                    .url(ENDPOINT)
                    .post(builder.build())
                    .header("User-Agent", USER_AGENT)
                    .build()
            try {
                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (text.isBlank()) {
                        Log.w(TAG, "Last.fm returned empty body for ${params["method"]} (http=${response.code})")
                        return@use null
                    }
                    JSONObject(text)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Last.fm request failed: ${params["method"]}", e)
                null
            }
        }

    private fun signature(
        params: Map<String, String>,
        apiSecret: String,
    ): String {
        val base =
            params
                .toSortedMap()
                .entries
                .joinToString(separator = "") { (key, value) -> key + value } + apiSecret
        return md5(base)
    }

    private fun md5(input: String): String =
        MessageDigest
            .getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }

    private fun describeError(
        code: Int,
        message: String,
    ): String =
        when (code) {
            4 -> "授权失败：账号或密码错误"
            6 -> "参数错误：$message"
            9 -> "会话已失效，请重新登录"
            11 -> "Last.fm 服务暂时不可用"
            16 -> "Last.fm 服务临时故障，稍后重试"
            26 -> "API 密钥已被禁用"
            29 -> "请求过于频繁，已限流"
            else -> "错误 $code：$message"
        }

    private companion object {
        const val ENDPOINT = "https://ws.audioscrobbler.com/2.0/"
        const val TAG = "LastFmApi"
        const val USER_AGENT = "Melodist/2.0.1 (Android)"
    }
}
