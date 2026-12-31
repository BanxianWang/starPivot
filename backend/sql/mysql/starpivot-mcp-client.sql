-- ----------------------------
-- starPivot M1.5：MCP 客户端管理
-- 需求来源：项目原始需求说明书 V1.6 第 6.8 节 / MCP 客户端管理需求草案 V0.4
-- 说明：
--   1. 连接信息只保留一段 config_json（MCP 原生 mcpServers 结构），不再拆成多列；
--   2. transport / target 是派生列，仅用于列表展示与检索，由后端解析 config_json 后写入；
--   3. 本脚本可重复执行（IF NOT EXISTS + INSERT IGNORE），执行时间 2026-12-04。
-- ----------------------------

-- ----------------------------
-- Table structure for ai_mcp_client
-- ----------------------------
CREATE TABLE IF NOT EXISTS `ai_mcp_client` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `name` varchar(64) NOT NULL COMMENT '唯一键，mcpServers 的 server 名，[A-Za-z0-9_-]',
  `display_name` varchar(64) DEFAULT NULL COMMENT '展示名，空则用 name',
  `config_json` text NOT NULL COMMENT '连接配置原文（兼容 mcpServers），不拆列',
  `transport` varchar(20) NOT NULL COMMENT '派生：stdio / sse / streamable-http',
  `target` varchar(255) NOT NULL COMMENT '派生：命令首词或 url，供列表展示',
  `enabled` bit(1) NOT NULL DEFAULT b'0' COMMENT '启用态；唯一决定下拉与运行时',
  `status` varchar(16) NOT NULL DEFAULT 'UNTESTED' COMMENT 'UNTESTED/OK/FAILED/DEGRADED/DRAINING',
  `last_test_time` datetime DEFAULT NULL COMMENT '最近一次测试时间',
  `last_test_cost_ms` int DEFAULT NULL COMMENT '最近一次测试耗时',
  `last_error` varchar(2000) DEFAULT NULL COMMENT '最近一次失败原因（分类 + 原文）',
  `tool_count` int DEFAULT NULL COMMENT '工具数量快照',
  `tool_snapshot_json` mediumtext COMMENT '工具清单：name/description/inputSchema',
  `tool_snapshot_time` datetime DEFAULT NULL COMMENT '快照时间',
  `sort` int NOT NULL DEFAULT 0 COMMENT '列表排序',
  `remark` varchar(255) DEFAULT NULL COMMENT '备注',
  `tenant_id` bigint NOT NULL DEFAULT 0 COMMENT '租户编号',
  `creator` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updater` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` bit(1) NOT NULL DEFAULT b'0' COMMENT '是否删除',
  PRIMARY KEY (`id`),
  -- 连接名唯一由应用层校验：逻辑删除是 deleted=1，若加唯一索引，
  -- 同名记录删除两次就会撞键（Duplicate entry ... for key uk_ai_mcp_client_name）
  KEY `idx_ai_mcp_client_name` (`name`, `tenant_id`, `deleted`),
  KEY `idx_ai_mcp_client_enabled` (`enabled`, `deleted`)
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COMMENT = 'AI MCP 客户端';

-- ----------------------------
-- Table structure for ai_chat_role_mcp
-- ----------------------------
CREATE TABLE IF NOT EXISTS `ai_chat_role_mcp` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `role_id` bigint NOT NULL COMMENT '角色编号 → ai_chat_role.id',
  `mcp_client_id` bigint NOT NULL COMMENT 'MCP 客户端编号 → ai_mcp_client.id',
  `sort` int NOT NULL DEFAULT 0 COMMENT '同一角色内的展示顺序',
  `tenant_id` bigint NOT NULL DEFAULT 0 COMMENT '租户编号',
  `creator` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updater` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` bit(1) NOT NULL DEFAULT b'0' COMMENT '是否删除',
  PRIMARY KEY (`id`),
  -- 同理，关联表也只在应用层保证唯一（绑定前先删旧关联）
  KEY `idx_ai_chat_role_mcp` (`role_id`, `mcp_client_id`, `deleted`),
  KEY `idx_ai_chat_role_mcp_client` (`mcp_client_id`)
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COMMENT = 'AI 角色与 MCP 客户端关联';

-- ----------------------------
-- 菜单：AI 大模型 / MCP 客户端（挂在 2758 下，与「AI 对话」同级）
-- ----------------------------
INSERT IGNORE INTO `system_menu`
(`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`, `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
VALUES
(5011, 'MCP 客户端', '', 2, 7, 2758, 'mcp-client', 'ep:connection', 'ai/mcp/index', 'AiMcpClient', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0'),
(5012, 'MCP 客户端查询', 'ai:mcp-client:query', 3, 1, 5011, '', '', '', '', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0'),
(5013, 'MCP 客户端创建', 'ai:mcp-client:create', 3, 2, 5011, '', '', '', '', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0'),
(5014, 'MCP 客户端更新', 'ai:mcp-client:update', 3, 3, 5011, '', '', '', '', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0'),
(5015, 'MCP 客户端删除', 'ai:mcp-client:delete', 3, 4, 5011, '', '', '', '', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0'),
(5016, 'MCP 连接测试', 'ai:mcp-client:test', 3, 5, 5011, '', '', '', '', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0'),
(5017, 'MCP 启停与工具', 'ai:mcp-client:enable', 3, 6, 5011, '', '', '', '', 0, b'1', b'1', b'1', '1', NOW(), '1', NOW(), b'0');

-- ----------------------------
-- 角色授权：把新菜单给「超级管理员」角色（id = 1）
-- ----------------------------
INSERT IGNORE INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 1, id, '1', NOW(), '1', NOW(), b'0', 1 FROM `system_menu` WHERE id BETWEEN 5011 AND 5017;
