package com.nox.feature.agent.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.nox.feature.agent.data.local.dao.AgentMessageDao
import com.nox.feature.agent.data.local.dao.ChatSessionDao
import com.nox.feature.agent.data.local.dao.CheckpointDao
import com.nox.feature.agent.data.local.dao.LlmCallRecordDao
import com.nox.feature.agent.data.local.dao.RootGrantDao
import com.nox.feature.agent.data.local.dao.TodoItemDao
import com.nox.feature.agent.data.local.dao.ToolExecutionRecordDao
import com.nox.feature.agent.data.local.entity.AgentMessageEntity
import com.nox.feature.agent.data.local.entity.ChatSessionEntity
import com.nox.feature.agent.data.local.entity.CheckpointEntity
import com.nox.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.nox.feature.agent.data.local.entity.LlmCallRecordEntity
import com.nox.feature.agent.data.local.entity.RootGrantEntity
import com.nox.feature.agent.data.local.entity.TodoItemEntity
import com.nox.feature.agent.data.local.entity.ToolExecutionRecordEntity
import com.nox.feature.backup.data.local.dao.BackupTargetDao
import com.nox.feature.backup.data.local.entity.BackupTargetEntity
import com.nox.feature.settings.data.local.dao.AIProviderDao
import com.nox.feature.settings.data.local.entity.AIProviderEntity
import com.nox.feature.workspace.data.local.dao.RemoteConnectionDao
import com.nox.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.nox.feature.workspace.data.local.entity.RemoteMountEntity

@Database(
    entities = [AgentMessageEntity::class, ChatSessionEntity::class, AIProviderEntity::class, RemoteConnectionEntity::class, RemoteMountEntity::class, TodoItemEntity::class, CheckpointEntity::class, CheckpointFileSnapshotEntity::class, LlmCallRecordEntity::class, ToolExecutionRecordEntity::class, BackupTargetEntity::class, RootGrantEntity::class],
    version = AgentDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun agentMessageDao(): AgentMessageDao
    abstract fun chatSessionDao(): ChatSessionDao
    abstract fun aiProviderDao(): AIProviderDao
    abstract fun remoteConnectionDao(): RemoteConnectionDao
    abstract fun todoItemDao(): TodoItemDao
    abstract fun checkpointDao(): CheckpointDao
    abstract fun llmCallRecordDao(): LlmCallRecordDao
    abstract fun toolExecutionRecordDao(): ToolExecutionRecordDao
    abstract fun backupTargetDao(): BackupTargetDao
    abstract fun rootGrantDao(): RootGrantDao

    companion object {
        // 69~74 为上游迁移（插话标识/headers 耗时/推理 token/工具执行记录/
        // 消息调用耗时/上下文起点）；75 为 fork 的消息首 token 与生成速度列
        // （原 fork 70 号，与上游 70 号撞号，合并时顺延到 75）。
        const val SCHEMA_VERSION = 75

        /** 数据库文件名（落在 `databases/` 下，另有 Room 默认 WAL 模式产生的 `-wal`/`-shm`）。 */
        const val DATABASE_NAME = "nox_agent_db"
    }
}
