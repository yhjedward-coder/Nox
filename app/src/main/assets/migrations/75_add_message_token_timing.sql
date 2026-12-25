-- 首 token 延迟（毫秒）：请求发出到首个可见内容到达。
-- 0 表示未知（旧消息、非流式调用，或该次请求没记录到）。
ALTER TABLE agent_messages ADD COLUMN firstTokenLatencyMs INTEGER NOT NULL DEFAULT 0;

-- 生成速度（tok/s × 1000，整数存）：避免浮点列跨版本精度差异。
-- 用 102 tok/s 举例存 102000；0 表示未知。
ALTER TABLE agent_messages ADD COLUMN generationSpeedMilli INTEGER NOT NULL DEFAULT 0;

-- 合并上游时的存量库对账（2026-12-25）：
-- fork 已发布版（v1.0.42~44）数据库在 version 70，已有 contextStartAt 与上面
-- 两列计时列，但没有上游 69/70 号的 isUserInterjection / headersMillis。
-- 它升级到 75 时 Room 走 70→71→72→73→74→75，跳过 69/70，这两列永远补不上，
-- 最终 schema 校验会失败；故在此补齐。FileMigration 对 ADD COLUMN 做存在性
-- 检查，上游存量库（已有这两列）执行到这里会自动跳过，不会重复加列报错。
ALTER TABLE agent_messages ADD COLUMN isUserInterjection INTEGER NOT NULL DEFAULT 0;
ALTER TABLE llm_call_records ADD COLUMN headersMillis INTEGER;
