package com.nox.feature.browser.domain

import com.nox.core.util.FileLogger
import com.nox.feature.agent.domain.tool.browser.BrowserManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * 打开内置浏览器的统一入口。
 *
 * 供插件宿主 API 等非 UI 代码调用：先保证有标签页并开始导航，再通过 [openEvents] 通知宿主把浏览器
 * 面板切到前台。导航不阻塞调用方，页面错误由浏览器面板自行展示。
 */
@Singleton
class BuiltInBrowserLauncher @Inject constructor(
    private val browserManager: BrowserManager
) {

    private companion object {
        const val TAG = "BuiltInBrowserLauncher"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _openEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val openEvents: SharedFlow<Unit> = _openEvents.asSharedFlow()

    /**
     * 打开内置浏览器并可选地加载 [url]。
     *
     * @param newTab 非空 url 时是否新开标签页；标签页已达上限或创建失败时回退到当前标签页。
     * @return 本次打开的标签页 id。
     */
    suspend fun open(url: String? = null, newTab: Boolean = true): String {
        val target = url?.trim().orEmpty()
        val tabId = when {
            target.isEmpty() -> browserManager.getActiveTabId()
            newTab -> runCatching { browserManager.newTab() }.getOrElse { browserManager.getActiveTabId() }
            else -> browserManager.getActiveTabId()
        }
        _openEvents.tryEmit(Unit)
        if (target.isNotEmpty()) {
            scope.launch {
                runCatching { browserManager.navigate(target, tabId) }
                    .onFailure { FileLogger.e(TAG, "内置浏览器导航失败: $target", it) }
            }
        }
        return tabId
    }
}
