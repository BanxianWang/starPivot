-- ----------------------------
-- starPivot T63：自适应报表/看板导出审计（FR-53 / AC-12）
-- 日期：2026-12-25
-- 说明：
--   1. 每次同步或后台导出（成功与失败）各写一条 ai_adaptive_export_audit；
--      操作人、菜单、会话与轮次、自适应呈现定义、筛选、格式、文件名、数量、结果与耗时均可检索。
--   2. 不保存完整导出文件或二进制内容，仅保存声明式呈现快照与元数据。
--   3. 可重复执行（CREATE TABLE IF NOT EXISTS）；tenant_id 由租户拦截器维护。
-- ----------------------------
CREATE TABLE IF NOT EXISTS `ai_adaptive_export_audit` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '审计编号',
  `tenant_id` bigint NOT NULL DEFAULT 1 COMMENT '租户编号',
  `menu_kind` varchar(16) NOT NULL COMMENT '菜单产物：report / chart',
  `menu_name` varchar(32) NOT NULL COMMENT '菜单名称快照：AI 报表 / AI 图表',
  `user_id` bigint NOT NULL COMMENT '操作人编号 → system_users.id',
  `user_name` varchar(64) DEFAULT NULL COMMENT '操作人昵称快照',
  `conversation_id` bigint DEFAULT NULL COMMENT '会话编号 → ai_chat_conversation.id',
  `turn_id` bigint DEFAULT NULL COMMENT '轮次号（用户消息编号）',
  `export_format` varchar(16) NOT NULL COMMENT '导出格式：XLSX / PDF',
  `trigger_mode` varchar(16) NOT NULL COMMENT '触发方式：SYNC / ASYNC',
  `job_id` varchar(64) DEFAULT NULL COMMENT '后台导出任务编号（同步为 NULL）',
  `file_name` varchar(255) DEFAULT NULL COMMENT '导出文件名',
  `presentation_json` longtext COMMENT '导出时使用的自适应呈现定义快照（ReportPresentation/DashboardPresentation，不含业务行）',
  `filters_json` longtext COMMENT '生效的筛选条件 JSON（report.filters / dashboard.globalFilters）',
  `adjustments_json` longtext COMMENT '看板当前查看态调整：类型覆盖与栅格布局（仅 chart）',
  `sort_json` text COMMENT '报表导出排序覆盖（仅 report）',
  `row_count` int DEFAULT NULL COMMENT '报表导出视图行数（仅 report 成功）',
  `card_count` int DEFAULT NULL COMMENT '看板导出卡片/指标卡数（仅 chart）',
  `page_count` int DEFAULT NULL COMMENT 'PDF 页数（仅 chart 成功）',
  `file_size` bigint DEFAULT NULL COMMENT '导出文件字节数（不保存文件内容）',
  `status` varchar(16) NOT NULL COMMENT '结果：SUCCESS / FAILED',
  `error_message` varchar(1000) DEFAULT NULL COMMENT '失败原因摘要',
  `elapsed_ms` bigint NOT NULL DEFAULT 0 COMMENT '导出耗时（毫秒）',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间（导出结束或拒绝时）',
  PRIMARY KEY (`id`),
  KEY `idx_adaptive_export_audit_user_time` (`user_id`, `create_time`),
  KEY `idx_adaptive_export_audit_menu_time` (`menu_kind`, `create_time`),
  KEY `idx_adaptive_export_audit_conv_turn` (`conversation_id`, `turn_id`),
  KEY `idx_adaptive_export_audit_status` (`status`),
  KEY `idx_adaptive_export_audit_job` (`job_id`),
  KEY `idx_adaptive_export_audit_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 自适应报表/看板导出审计（T63 / FR-53）';