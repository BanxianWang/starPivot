-- ----------------------------
-- starPivot 缺陷修复：ai_chat_message 长回答落库失败（Data too long for column 'content'）
-- 日期：2026-12-25
-- 现象：对话 337「按工序统计近 30 天的不良数量」校验失败后走 T24 / FR-24 降级直出，
--       updateById 写 ai_chat_message.content 抛 MysqlDataTruncation: Data too long for column 'content'，
--       @Transactional 回滚整轮对话（用户消息与助手消息均未落库，审计表只留 FAILED 记录）。
-- 原因：ai_chat_message.content / reasoning_content 为 TEXT（上限 65,535 字节）。
--       降级直出会把本轮全部工具返回渲染为 Markdown 表格，工具调用较多时（该轮 42 次
--       composite_get_wo_quality）输出超过 64KB；而 ai_chat_audit.final_output 已是 LONGTEXT。
-- 修复：content、reasoning_content、web_search_pages 统一放宽为 LONGTEXT（与审计表一致）。
-- 幂等：仅当列类型不是 longtext 时执行 ALTER；可重复执行，不改动已有数据。
-- ----------------------------

SET @sp_msg_content_type = (
  SELECT DATA_TYPE FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ai_chat_message' AND COLUMN_NAME = 'content'
);
SET @sp_msg_ddl = IF(@sp_msg_content_type IS NOT NULL AND @sp_msg_content_type <> 'longtext',
  'ALTER TABLE `ai_chat_message` MODIFY COLUMN `content` longtext CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT ''消息内容''',
  'SELECT 1');
PREPARE sp_msg_stmt FROM @sp_msg_ddl;
EXECUTE sp_msg_stmt;
DEALLOCATE PREPARE sp_msg_stmt;

SET @sp_msg_reasoning_type = (
  SELECT DATA_TYPE FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ai_chat_message' AND COLUMN_NAME = 'reasoning_content'
);
SET @sp_msg_ddl = IF(@sp_msg_reasoning_type IS NOT NULL AND @sp_msg_reasoning_type <> 'longtext',
  'ALTER TABLE `ai_chat_message` MODIFY COLUMN `reasoning_content` longtext CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL COMMENT ''推理内容''',
  'SELECT 1');
PREPARE sp_msg_stmt FROM @sp_msg_ddl;
EXECUTE sp_msg_stmt;
DEALLOCATE PREPARE sp_msg_stmt;

SET @sp_msg_web_type = (
  SELECT DATA_TYPE FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ai_chat_message' AND COLUMN_NAME = 'web_search_pages'
);
SET @sp_msg_ddl = IF(@sp_msg_web_type IS NOT NULL AND @sp_msg_web_type <> 'longtext',
  'ALTER TABLE `ai_chat_message` MODIFY COLUMN `web_search_pages` longtext CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL COMMENT ''联网搜索的网页内容数组''',
  'SELECT 1');
PREPARE sp_msg_stmt FROM @sp_msg_ddl;
EXECUTE sp_msg_stmt;
DEALLOCATE PREPARE sp_msg_stmt;
