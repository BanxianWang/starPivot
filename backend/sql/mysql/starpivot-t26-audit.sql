-- ----------------------------
-- starPivot T26：审计日志 + 角色字段级权限裁剪
-- 需求：原始需求 V1.8 FR-19（审计日志）、FR-27（角色→工具集→字段级裁剪）
-- 日期：2026-12-22
-- 说明：
--   1. ai_chat_audit 每次「提问 → 工具调用 → 最终输出」一条记录；只存调用元数据与必要摘要，
--      工具返回明细只留字符数、顶层字段名与 240 字预览，不保存完整业务明细。
--   2. ai_chat_role.field_scopes 是「字段组」授权清单（逗号分隔）；缺省 = 默认拒绝。
--      现有授权见 t26_apply_schema.py（角色 1/2/4 获 erp.sales_order.amount；仓库管理员不授权）。
--   3. 本脚本可重复执行：CREATE TABLE IF NOT EXISTS + information_schema 判断后再 ALTER。
-- ----------------------------

CREATE TABLE IF NOT EXISTS `ai_chat_audit` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '审计编号',
  `tenant_id` bigint NOT NULL DEFAULT 1 COMMENT '租户编号（MyBatis-Plus 租户拦截器自动写入/过滤）',
  `conversation_id` bigint DEFAULT NULL COMMENT '对话编号 → ai_chat_conversation.id',
  `user_id` bigint NOT NULL COMMENT '提问者编号 → system_users.id',
  `user_name` varchar(64) DEFAULT NULL COMMENT '提问者昵称快照',
  `role_id` bigint DEFAULT NULL COMMENT 'AI 聊天角色编号 → ai_chat_role.id',
  `role_name` varchar(128) DEFAULT NULL COMMENT 'AI 聊天角色名称快照',
  `question` text NOT NULL COMMENT '提问原文',
  `model` varchar(64) DEFAULT NULL COMMENT '模型标识',
  `tool_names` varchar(1024) DEFAULT NULL COMMENT '调用工具名清单（去重、按首次调用顺序）',
  `tool_calls` longtext COMMENT '调用工具明细 JSON：seq/tool/input/status/elapsedMs/resultChars/resultKeys/resultPreview/error',
  `return_summary` text COMMENT '返回摘要（逐工具：状态、耗时、字符数、顶层字段）',
  `final_output` longtext COMMENT '最终输出（校验/重生成/降级后的答案）；列名不用 output 以免 JSqlParser 误判关键字',
  `verification` text COMMENT '校验结果 JSON：{mode,passed,status,reasons,summary}',
  `trimming` longtext COMMENT '字段裁剪记录 JSON：tool/roleId/roleName/fieldGroup/enforced/visible/trimmedFields/reason',
  `elapsed_ms` bigint DEFAULT NULL COMMENT '请求总耗时（毫秒）',
  `status` varchar(16) NOT NULL DEFAULT 'SUCCESS' COMMENT 'SUCCESS / FAILED',
  `error_message` varchar(1024) DEFAULT NULL COMMENT '失败时的错误摘要',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_ai_chat_audit_tenant` (`tenant_id`),
  KEY `idx_ai_chat_audit_user_time` (`user_id`, `create_time`),
  KEY `idx_ai_chat_audit_role` (`role_id`),
  KEY `idx_ai_chat_audit_conv` (`conversation_id`),
  KEY `idx_ai_chat_audit_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 对话审计（FR-19）';

-- ai_chat_role.field_scopes：字段组授权清单（T26 / FR-27），幂等添加
SET @t26_field_scopes_exists = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ai_chat_role' AND COLUMN_NAME = 'field_scopes'
);
SET @t26_ddl = IF(@t26_field_scopes_exists = 0,
  'ALTER TABLE `ai_chat_role` ADD COLUMN `field_scopes` varchar(512) DEFAULT NULL COMMENT ''字段组授权清单（FR-27）：逗号分隔，如 erp.sales_order.amount；缺省=默认拒绝'' AFTER `mcp_client_names`',
  'SELECT 1');
PREPARE t26_stmt FROM @t26_ddl;
EXECUTE t26_stmt;
DEALLOCATE PREPARE t26_stmt;
