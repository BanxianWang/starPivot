-- ----------------------------
-- starPivot T54：对话驱动报表与自适应列表规划（FR-44）
-- 日期：2026-12-23
-- 说明：
--   1. 在 T53「轮次 → 已校验数据集」之上保存 AI 生成的声明式呈现方案（ReportPresentation v1.1）
--      与生成配置；只存字段引用/列/分组/排序/时间分桶/条件，不存业务数据行或业务数值。
--   2. (tenant_id, conversation_id, turn_id, kind) 唯一；同轮重规划更新原记录。
--   3. 本脚本可重复执行（CREATE TABLE IF NOT EXISTS）。tenant_id 由 MyBatis-Plus 租户拦截器写入。
-- ----------------------------

CREATE TABLE IF NOT EXISTS `ai_adaptive_plan` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '规划记录编号',
  `tenant_id` bigint NOT NULL DEFAULT 1 COMMENT '租户编号',
  `conversation_id` bigint NOT NULL COMMENT '对话编号 → ai_chat_conversation.id',
  `turn_id` bigint NOT NULL COMMENT '轮次号 = 用户消息编号 → ai_chat_message.id',
  `kind` varchar(16) NOT NULL DEFAULT 'report' COMMENT '成果类型：report / chart',
  `status` varchar(24) NOT NULL COMMENT 'OK / INVALID_PLAN / EMPTY_RESULT / QUERY_FAILED / TOOL_MISSING 等',
  `dataset_fingerprint` char(64) DEFAULT NULL COMMENT '所绑定数据集 rows 的 SHA-256（来自 T53 ValidatedDataset）',
  `plan_fingerprint` char(64) DEFAULT NULL COMMENT '声明式呈现方案规范 JSON 的 SHA-256（与数据指纹独立）',
  `stage` varchar(24) NOT NULL COMMENT 'DATASET_CAPTURED / VALIDATED / DEGRADED',
  `planner` varchar(64) DEFAULT NULL COMMENT '规划器标识',
  `model_id` varchar(128) DEFAULT NULL COMMENT '实际调用模型标识（ai_model.model）',
  `prompt_version` varchar(64) DEFAULT NULL COMMENT '规划提示词版本',
  `attempt` int NOT NULL DEFAULT 0 COMMENT '规划尝试次数（首次 1；校验失败重规划后 2）',
  `presentation_json` longtext DEFAULT NULL COMMENT 'ReportPresentation v1.1 / DashboardPresentation 纯引用方案 JSON；无方案为 NULL',
  `generation_json` text NOT NULL COMMENT 'AdaptiveResult.generation 生成配置 JSON',
  `reason` varchar(1000) DEFAULT NULL COMMENT '降级/无方案可读原因',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ai_adaptive_plan` (`tenant_id`, `conversation_id`, `turn_id`, `kind`),
  KEY `idx_ai_adaptive_plan_conversation` (`conversation_id`, `kind`, `update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 自适应呈现方案与生成配置（T54）';
