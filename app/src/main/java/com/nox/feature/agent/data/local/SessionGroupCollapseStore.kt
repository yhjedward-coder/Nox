package com.nox.feature.agent.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 会话抽屉里「按时间分组折叠」的状态持久化。
 *
 * 存的是折叠集合（默认空 = 全部展开），键是分组标识（`pinned` / `today` /
 * `yesterday` / `7d` / `30d` / `yyyy-MM` 等 groupKey），不是列表下标——会话增减时下标会
 * 错位到另一组。
 *
 * 用 SharedPreferences 而不是 rememberSaveable：后者只在配置变更与系统回收
 * 进程时通过 savedInstanceState 恢复，用户主动关掉 App 再打开就丢了。
 *
 * fork 与上游各自实现过同一功能：prefs 文件同名（`session_group_collapse`），
 * 但键名不同（fork: `collapsed_group_keys`，上游: `collapsed_groups`）。
 * 读时取两键并集、写时两键同写，任一边的存量折叠状态都不丢，用户展开后
 * 也不会被另一旧键复活。抽屉侧若直接读写 prefs，也须遵循同一双键策略。
 *
 * 接口兼容两边调用方：构造器可直传 Context（fork 用法），也可由 Hilt 注入
 * （上游用法）；[collapsedGroupKeys] 与 [collapsed] 等价。
 */
@Singleton
class SessionGroupCollapseStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读已折叠的分组 key 集合（双键并集）；从未保存过时返回空集（全部展开）。 */
    fun collapsedGroupKeys(): Set<String> =
        (prefs.getStringSet(KEY_FORK, null)?.toSet() ?: emptySet()) +
            (prefs.getStringSet(KEY_UPSTREAM, null)?.toSet() ?: emptySet())

    /** [collapsedGroupKeys] 的上游命名别名。 */
    fun collapsed(): Set<String> = collapsedGroupKeys()

    /**
     * 保存折叠状态：双键同写同一份副本。
     * 传新集合副本写入：SharedPreferences 禁止复用已存实例。
     * 空集合也要写（用户可能把所有组都展开了）。
     */
    fun save(collapsedGroupKeys: Set<String>) {
        prefs.edit()
            .putStringSet(KEY_FORK, HashSet(collapsedGroupKeys))
            .putStringSet(KEY_UPSTREAM, HashSet(collapsedGroupKeys))
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "session_group_collapse"
        const val KEY_FORK = "collapsed_group_keys"
        const val KEY_UPSTREAM = "collapsed_groups"
    }
}
