package org.melodist.data.lastfm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.melodist.model.Song

/**
 * Last.fm 上报状态快照，供设置页展示。
 */
data class LastFmStatus(
    val enabled: Boolean = false,
    val authorized: Boolean = false,
    val username: String = "",
    val pendingCount: Int = 0,
    val lastScrobbleAt: Long = 0L,
    val lastError: String = "",
)

/**
 * Last.fm 收听记录上报器。
 *
 * 只负责两件事：曲目进入有效播放时更新「正在播放」，播放会话结束时按 Last.fm
 * 规则决定是否入库。所有网络请求都在后台协程执行，失败则落盘等待补传。
 *
 * 入库规则（Last.fm 官方）：曲目时长不小于 30 秒，且实际播放时长达到曲目时长的
 * 一半，或累计播放达到 4 分钟，满足其一即计为一次收听。
 */
object LastFmScrobbler {
    private val api = LastFmApi()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var store: LastFmScrobbleStore? = null
    private val stateLock = Any()

    private val _status = MutableStateFlow(LastFmStatus())
    val status: StateFlow<LastFmStatus> = _status.asStateFlow()

    private var sessionMid: String? = null
    private var sessionAccumulatedMs: Long = 0L
    private var sessionScrobbled: Boolean = false
    private var sessionStartedAtSec: Long = 0L
    private var nowPlayingMid: String? = null

    /**
     * 初始化存储并尝试补传历史积压记录。
     */
    fun init(context: Context) {
        val appContext = context.applicationContext
        if (store == null) {
            store = LastFmScrobbleStore(appContext)
        }
        refreshStatus()
        flushQueue()
    }

    fun credentials(): LastFmCredentials = store?.credentials() ?: LastFmCredentials()

    fun isEnabled(): Boolean = store?.isEnabled() ?: false

    fun setEnabled(enabled: Boolean) {
        store?.setEnabled(enabled)
        refreshStatus()
    }

    fun refreshStatus() {
        val s = store ?: return
        val creds = s.credentials()
        _status.update {
            it.copy(
                enabled = s.isEnabled(),
                authorized = creds.isAuthorized,
                username = creds.username,
            )
        }
        scope.launch {
            val pending = s.loadQueue().size
            _status.update { it.copy(pendingCount = pending) }
        }
    }

    /**
     * 保存 API 凭据并换取会话密钥。
     */
    suspend fun login(
        apiKey: String,
        apiSecret: String,
        username: String,
        password: String,
    ): LastFmApiResult {
        val s = store ?: return LastFmApiResult(ok = false, error = "上报器尚未初始化")
        val result = api.getMobileSession(apiKey.trim(), apiSecret.trim(), username.trim(), password)
        if (result.ok) {
            s.saveCredentials(
                LastFmCredentials(
                    apiKey = apiKey.trim(),
                    apiSecret = apiSecret.trim(),
                    sessionKey = result.sessionKey,
                    username = username.trim(),
                ),
            )
            refreshStatus()
        }
        return result
    }

    fun logout() {
        store?.clearCredentials()
        refreshStatus()
    }

    /**
     * 曲目进入有效播放（累计 5 秒）时上报「正在播放」。
     */
    fun onNowPlaying(
        context: Context,
        song: Song,
    ) {
        if (store == null) init(context)
        if (!isEnabled()) return
        val artist = resolveArtist(song)
        val track = song.name
        if (artist.isBlank() || track.isBlank()) return

        val shouldSend =
            synchronized(stateLock) {
                if (sessionMid != song.songMid) {
                    sessionMid = song.songMid
                    sessionAccumulatedMs = 0L
                    sessionScrobbled = false
                    sessionStartedAtSec = System.currentTimeMillis() / 1000L
                }
                if (nowPlayingMid == song.songMid) {
                    false
                } else {
                    nowPlayingMid = song.songMid
                    true
                }
            }
        if (!shouldSend) return

        scope.launch {
            val s = store ?: return@launch
            val creds = s.credentials()
            if (!creds.isAuthorized) return@launch
            val result = api.updateNowPlaying(creds, artist, track, song.album, song.durationSeconds)
            if (!result.ok) {
                Log.w(TAG, "updateNowPlaying failed: ${result.error}")
                _status.update { it.copy(lastError = result.error) }
            }
        }
    }

    /**
     * 播放会话结算：切歌、停止或暂停时由播放器回调。
     *
     * @param playedDurationMs 本次结算片段内累计的实际播放时长
     * @param isPauseFlush 是否由暂停触发。暂停不结束会话，继续播放会继续累计
     */
    fun onPlaybackSettled(
        context: Context,
        song: Song,
        playedDurationMs: Long,
        isPauseFlush: Boolean,
    ) {
        if (store == null) init(context)
        if (!isEnabled()) return
        if (playedDurationMs <= 0L) return
        val artist = resolveArtist(song)
        val track = song.name
        if (artist.isBlank() || track.isBlank()) return

        var pending: PendingScrobble? = null
        synchronized(stateLock) {
            if (sessionMid != song.songMid) {
                sessionMid = song.songMid
                sessionAccumulatedMs = 0L
                sessionScrobbled = false
                sessionStartedAtSec = System.currentTimeMillis() / 1000L - playedDurationMs / 1000L
            }
            sessionAccumulatedMs += playedDurationMs
            val totalMs = sessionAccumulatedMs
            if (!sessionScrobbled && qualifies(song.durationSeconds, totalMs)) {
                sessionScrobbled = true
                val startSec =
                    if (sessionStartedAtSec > 0L) {
                        sessionStartedAtSec
                    } else {
                        System.currentTimeMillis() / 1000L - totalMs / 1000L
                    }
                pending =
                    PendingScrobble(
                        artist = artist,
                        track = track,
                        album = song.album,
                        durationSec = song.durationSeconds,
                        timestampSec = startSec,
                    )
            }
            if (!isPauseFlush) {
                sessionMid = null
                sessionAccumulatedMs = 0L
                sessionScrobbled = false
                sessionStartedAtSec = 0L
                nowPlayingMid = null
            }
        }

        val item = pending ?: return
        scope.launch {
            val s = store ?: return@launch
            s.append(item)
            _status.update { it.copy(pendingCount = it.pendingCount + 1) }
            drainQueue(s)
        }
    }

    /**
     * 尝试把离线队列中的记录补传到 Last.fm。
     */
    fun flushQueue() {
        val s = store ?: return
        scope.launch { drainQueue(s) }
    }

    fun clearPendingQueue() {
        store?.clearQueue()
        _status.update { it.copy(pendingCount = 0) }
    }

    private suspend fun drainQueue(s: LastFmScrobbleStore) {
        val creds = s.credentials()
        if (!creds.isAuthorized) return
        var queue = s.loadQueue()
        var guard = 0
        while (queue.isNotEmpty() && guard < MAX_DRAIN_ROUNDS) {
            guard++
            val batch = queue.take(BATCH_SIZE)
            val result = api.scrobble(creds, batch)
            if (!result.ok) {
                Log.w(TAG, "scrobble failed: ${result.error}")
                _status.update { it.copy(lastError = result.error, pendingCount = queue.size) }
                return
            }
            queue = queue.drop(batch.size)
            s.replaceQueue(queue)
            _status.update {
                it.copy(
                    pendingCount = queue.size,
                    lastScrobbleAt = System.currentTimeMillis(),
                    lastError = "",
                )
            }
        }
    }

    private fun qualifies(
        durationSec: Int,
        playedMs: Long,
    ): Boolean {
        if (durationSec < MIN_TRACK_SECONDS) return false
        val playedSec = playedMs / 1000L
        return playedSec >= durationSec.toLong() / 2L || playedSec >= FULL_COUNT_SECONDS
    }

    private fun resolveArtist(song: Song): String {
        val fromList = song.singerList.firstOrNull { it.name.isNotBlank() }?.name
        if (!fromList.isNullOrBlank()) return fromList.trim()
        return song.singer.substringBefore('/').substringBefore('、').trim()
    }

    private const val TAG = "LastFmScrobbler"
    private const val MIN_TRACK_SECONDS = 30
    private const val FULL_COUNT_SECONDS = 240L
    private const val BATCH_SIZE = 50
    private const val MAX_DRAIN_ROUNDS = 10
}
