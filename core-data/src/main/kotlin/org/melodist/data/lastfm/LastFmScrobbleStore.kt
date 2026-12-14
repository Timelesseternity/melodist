package org.melodist.data.lastfm

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Last.fm 凭据与离线待上报队列的本地存储。
 *
 * 队列落盘为 JSON 文件，用于断网或接口故障时暂存收听记录，待网络恢复后补传。
 */
class LastFmScrobbleStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val queueFile: File = File(context.applicationContext.filesDir, QUEUE_FILE_NAME)
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val serializer = ListSerializer(PendingScrobble.serializer())
    private val lock = Any()

    fun credentials(): LastFmCredentials =
        LastFmCredentials(
            apiKey = prefs.getString(KEY_API_KEY, "").orEmpty(),
            apiSecret = prefs.getString(KEY_API_SECRET, "").orEmpty(),
            sessionKey = prefs.getString(KEY_SESSION, "").orEmpty(),
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
        )

    fun saveCredentials(credentials: LastFmCredentials) {
        prefs
            .edit()
            .putString(KEY_API_KEY, credentials.apiKey)
            .putString(KEY_API_SECRET, credentials.apiSecret)
            .putString(KEY_SESSION, credentials.sessionKey)
            .putString(KEY_USERNAME, credentials.username)
            .apply()
    }

    fun clearCredentials() {
        prefs
            .edit()
            .remove(KEY_SESSION)
            .remove(KEY_USERNAME)
            .apply()
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    suspend fun loadQueue(): List<PendingScrobble> =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (!queueFile.exists() || queueFile.length() == 0L) return@synchronized emptyList()
                try {
                    val text = queueFile.readText(Charsets.UTF_8)
                    json.decodeFromString(serializer, text)
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }

    suspend fun append(item: PendingScrobble) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val current = readQueueUnlocked()
                val cutoff = System.currentTimeMillis() / 1000L - MAX_AGE_SECONDS
                val merged =
                    (current + item)
                        .filter { it.timestampSec >= cutoff }
                        .takeLast(MAX_QUEUE_SIZE)
                writeQueueUnlocked(merged)
            }
        }
    }

    suspend fun replaceQueue(items: List<PendingScrobble>) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                writeQueueUnlocked(items.takeLast(MAX_QUEUE_SIZE))
            }
        }
    }

    fun clearQueue() {
        synchronized(lock) {
            try {
                if (queueFile.exists()) queueFile.delete()
            } catch (_: Exception) {
                // 忽略清理失败
            }
        }
    }

    private fun readQueueUnlocked(): List<PendingScrobble> {
        if (!queueFile.exists() || queueFile.length() == 0L) return emptyList()
        return try {
            json.decodeFromString(serializer, queueFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeQueueUnlocked(items: List<PendingScrobble>) {
        try {
            if (items.isEmpty()) {
                if (queueFile.exists()) queueFile.delete()
                return
            }
            queueFile.writeText(json.encodeToString(serializer, items), Charsets.UTF_8)
        } catch (_: Exception) {
            // 忽略写入失败，下个周期重试
        }
    }

    private companion object {
        const val PREFS_NAME = "melodist_lastfm"
        const val QUEUE_FILE_NAME = "lastfm_pending_scrobbles.json"
        const val KEY_API_KEY = "api_key"
        const val KEY_API_SECRET = "api_secret"
        const val KEY_SESSION = "session_key"
        const val KEY_USERNAME = "username"
        const val KEY_ENABLED = "scrobble_enabled"

        /** Last.fm 仅接受 14 天内的收听记录。 */
        const val MAX_AGE_SECONDS = 14L * 24 * 60 * 60
        const val MAX_QUEUE_SIZE = 500
    }
}
