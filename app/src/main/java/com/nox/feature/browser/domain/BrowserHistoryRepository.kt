package com.nox.feature.browser.domain

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nox.core.datastore.preferencesCorruptionHandler
import com.nox.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class BrowserHistoryEntry(
    val id: String,
    val url: String,
    val title: String,
    val visitedAt: Long
)

private val Context.browserHistoryDataStore by preferencesDataStore(
    name = "browser_history",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 内置浏览器历史记录：访问完成后由 [com.nox.feature.agent.domain.tool.browser.BrowserManager] 写入，
 * 以 JSON 存在独立的 DataStore 文件里，最多保留 [MAX_ENTRIES] 条。
 */
@Singleton
class BrowserHistoryRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {

    private companion object {
        const val TAG = "BrowserHistory"
        const val MAX_ENTRIES = 500
        const val MERGE_WINDOW_MS = 30_000L
        val KEY = stringPreferencesKey("entries_json")
        val SERIALIZER = ListSerializer(BrowserHistoryEntry.serializer())
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _entries = MutableStateFlow<List<BrowserHistoryEntry>>(emptyList())
    val entries: StateFlow<List<BrowserHistoryEntry>> = _entries.asStateFlow()

    init {
        scope.launch {
            mutex.withLock {
                runCatching {
                    val raw = context.browserHistoryDataStore.data.first()[KEY]
                    if (!raw.isNullOrBlank()) {
                        _entries.value = json.decodeFromString(SERIALIZER, raw)
                    }
                }.onFailure {
                    FileLogger.e(TAG, "读取浏览历史失败", it)
                }
            }
        }
    }

    /** 记录一次访问；同一地址在短时间内重复完成（刷新/重定向）只更新原记录，不刷屏。 */
    fun record(url: String, title: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() || cleanUrl == "about:blank") return
        val cleanTitle = title.trim()
        val now = System.currentTimeMillis()
        scope.launch {
            write { current ->
                val latest = current.firstOrNull()
                if (latest != null &&
                    latest.url == cleanUrl &&
                    now - latest.visitedAt <= MERGE_WINDOW_MS
                ) {
                    listOf(latest.copy(title = cleanTitle.ifBlank { latest.title }, visitedAt = now)) +
                        current.drop(1)
                } else {
                    listOf(
                        BrowserHistoryEntry(
                            id = UUID.randomUUID().toString(),
                            url = cleanUrl,
                            title = cleanTitle,
                            visitedAt = now
                        )
                    ) + current
                }
            }
        }
    }

    fun delete(id: String) {
        scope.launch { write { current -> current.filterNot { it.id == id } } }
    }

    fun clear() {
        scope.launch { write { emptyList() } }
    }

    private suspend fun write(transform: (List<BrowserHistoryEntry>) -> List<BrowserHistoryEntry>) {
        mutex.withLock {
            val next = transform(_entries.value).take(MAX_ENTRIES)
            _entries.value = next
            runCatching {
                context.browserHistoryDataStore.edit {
                    it[KEY] = json.encodeToString(SERIALIZER, next)
                }
            }.onFailure {
                FileLogger.e(TAG, "写入浏览历史失败", it)
            }
        }
    }
}
