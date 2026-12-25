package com.nox.core.db

import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nox.core.util.FileLogger

class FileMigration(
    val version: Int,
    val scriptName: String,
    val sqlStatements: List<String>
) : Migration(version - 1, version) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // 整段迁移包在事务里：任一条语句失败整体回滚，避免留半迁移状态
        db.beginTransaction()
        try {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS migration_history (" +
                        "version INTEGER PRIMARY KEY, " +
                        "script_name TEXT, " +
                        "executed_at INTEGER)"
            )
            for (sql in sqlStatements) {
                // ADD COLUMN 幂等：fork 与上游迁移撞号合并后（69/70 号两边内容不同），
                // 存量库可能已经有目标列（如 fork 版已有 contextStartAt、计时列），
                // 重复 ALTER 会抛 duplicate column 让整段迁移失败、App 起不来。
                // 执行前查 PRAGMA table_info，已存在的列直接跳过。
                val addColumn = ADD_COLUMN_REGEX.find(sql)
                if (addColumn != null) {
                    val table = addColumn.groupValues[1].trim('`', '"', '[', ']')
                    val column = addColumn.groupValues[2].trim('`', '"', '[', ']')
                    if (columnExists(db, table, column)) {
                        FileLogger.i(
                            "MigrationLoader",
                            "Skip existing column $table.$column in $scriptName"
                        )
                        continue
                    }
                }
                db.execSQL(sql)
            }
            db.execSQL(
                // OR REPLACE：非正常降级（旧版 fallbackToDestructiveMigration 只 DROP Room 实体表、
                // 按旧 schema 重建并把 user_version 置回旧值，migration_history 不是实体表因而留存）
                // 会让同一版本被重放，普通 INSERT 撞 version 主键。记录以最后一次执行为准。
                "INSERT OR REPLACE INTO migration_history (version, script_name, executed_at) VALUES (?, ?, ?)",
                arrayOf<Any>(version, scriptName, System.currentTimeMillis())
            )
            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            FileLogger.e("MigrationLoader", "Migration failed: $scriptName", t)
            throw t
        } finally {
            db.endTransaction()
        }
        FileLogger.i("MigrationLoader", "Applied migration: $scriptName")
    }

    private fun columnExists(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex).equals(column, ignoreCase = true)) return true
            }
        }
        return false
    }

    private companion object {
        val ADD_COLUMN_REGEX = Regex(
            """ALTER\s+TABLE\s+([`\w"\[\]]+)\s+ADD\s+COLUMN\s+([`\w"\[\]]+)""",
            RegexOption.IGNORE_CASE
        )
    }
}

object MigrationLoader {
    fun loadMigrations(context: Context): Array<Migration> {
        val assetManager = context.assets
        val migrationsDir = "migrations"
        val files = runCatching { assetManager.list(migrationsDir) }.getOrNull() ?: emptyArray()
        
        val migrations = mutableListOf<Migration>()
        
        // File format: {version}_{description}.sql, e.g., "7_add_workspace_path.sql"
        for (fileName in files) {
            if (!fileName.endsWith(".sql")) continue
            
            val versionStr = fileName.substringBefore('_')
            val version = versionStr.toIntOrNull() ?: continue
            
            val sqlContent = runCatching {
                assetManager.open("$migrationsDir/$fileName").bufferedReader().use { it.readText() }
            }.getOrNull() ?: continue
            
            val statements = SqlScriptSplitter.split(sqlContent)
            
            migrations.add(FileMigration(version, fileName, statements))
        }
        
        return migrations.toTypedArray()
    }
}
