-- ----------------------------
-- starPivot T53：右栏自适应成果契约与同源绑定（FR-51 基础）
-- 日期：2026-12-23
-- 说明：
--   1. 一侧是 ai_chat_message 的「用户消息 id = turnId」与其助手回复；
--      另一侧是本轮经 T24/T25 校验后由 verifier dataset 子命令生成的 ValidatedDataset 快照。
--      两者通过 (conversation_id, turn_id) 一一绑定，assistant_message_id 记录本轮回复。
--   2. 只保存本轮实际工具返回归一化后的数据，不引入第二数据链路；不保存模型猜测或生成值。
--   3. 本脚本可重复执行（CREATE TABLE IF NOT EXISTS）。tenant_id 由 MyBatis-Plus 租户拦截器写入。
-- ----------------------------

CREATE TABLE IF NOT EXISTS `ai_adaptive_turn` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '快照编号',
  `tenant_id` bigint NOT NULL DEFAULT 1 COMMENT '租户编号',
  `conversation_id` bigint NOT NULL COMMENT '对话编号 → ai_chat_conversation.id',
  `turn_id` bigint NOT NULL COMMENT '轮次号 = 用户消息编号 → ai_chat_message.id',
  `assistant_message_id` bigint NOT NULL COMMENT '助手回复消息编号 → ai_chat_message.id',
  `user_id` bigint NOT NULL COMMENT '提问者编号 → system_users.id',
  `role_id` bigint DEFAULT NULL COMMENT 'AI 聊天角色编号 → ai_chat_role.id',
  `status` varchar(24) NOT NULL DEFAULT 'OK' COMMENT 'OK / EMPTY_RESULT / QUERY_FAILED / TOOL_MISSING',
  `validation_mode` varchar(24) DEFAULT NULL COMMENT 'FIRST_PASS / REGENERATED_PASS / DEGRADED',
  `dataset_fingerprint` char(64) DEFAULT NULL COMMENT '规范化 rows 的 SHA-256（不含呈现方案/生成配置）',
  `validated_at` datetime NOT NULL COMMENT '数据集快照形成时间（服务端）',
  `dataset_json` longtext NOT NULL COMMENT 'ValidatedDataset v1.0 完整 JSON（rows/fields/rowPointers/sources/missing/conflicts）',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ai_adaptive_turn` (`tenant_id`, `conversation_id`, `turn_id`),
  KEY `idx_ai_adaptive_turn_user` (`user_id`, `create_time`),
  KEY `idx_ai_adaptive_turn_assistant` (`assistant_message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 自适应成果轮次数据集（T53 / FR-51）';
