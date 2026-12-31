-- ----------------------------
-- starPivot T27：会话焦点栈 + 实体规则注册表
-- 需求：原始需求 V1.8 FR-28（会话焦点栈与实体规则注册表）、FR-05（多轮追问与会话上下文）
-- 日期：2026-12-22
-- 说明：
--   1. ai_entity_rule 由各系统声明实体编码规则（MES 工单号 / WMS 批号 / ERP 订单号）。
--      新增一种编码规则只需往本表加一行（或用 /ai/entity-rule/create），不改 Java、不改提示词。
--   2. ai_chat_focus 每个会话每种焦点类型（WORK_ORDER / BATCH / ORDER）一条栈；
--      stack_order 越大越新，栈顶 = 最近提及；first_seen_at / last_seen_at 为时间戳。
--   3. 两表均带 tenant_id（默认 1），走 MyBatis-Plus 租户拦截器。
-- ----------------------------

CREATE TABLE IF NOT EXISTS ai_entity_rule (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '规则编号',
  tenant_id bigint NOT NULL DEFAULT 1 COMMENT '租户编号',
  rule_code varchar(64) NOT NULL COMMENT '规则唯一编码',
  system_code varchar(16) NOT NULL COMMENT '声明系统：MES / WMS / ERP / QMS',
  entity_type varchar(32) NOT NULL COMMENT '焦点类型：WORK_ORDER / BATCH / ORDER',
  entity_label varchar(32) NOT NULL COMMENT '展示名：工单 / 批次 / 订单',
  rule_name varchar(64) NOT NULL COMMENT '规则名称',
  rule_pattern varchar(256) NOT NULL COMMENT 'Java 正则（大小写不敏感；ASCII 字母数字边界由代码校验）',
  priority_no int NOT NULL DEFAULT 100 COMMENT '数字小者优先',
  enabled bit(1) NOT NULL DEFAULT b'1' COMMENT '是否启用',
  description varchar(255) DEFAULT NULL COMMENT '规则说明',
  create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_ai_entity_rule_code (tenant_id, rule_code),
  KEY idx_ai_entity_rule_type (entity_type, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='实体识别规则注册表（FR-28）';

CREATE TABLE IF NOT EXISTS ai_chat_focus (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '焦点记录编号',
  tenant_id bigint NOT NULL DEFAULT 1 COMMENT '租户编号',
  conversation_id bigint NOT NULL COMMENT '会话编号 → ai_chat_conversation.id',
  entity_type varchar(32) NOT NULL COMMENT '焦点类型：WORK_ORDER / BATCH / ORDER',
  entity_label varchar(32) NOT NULL COMMENT '展示名：工单 / 批次 / 订单',
  entity_value varchar(128) NOT NULL COMMENT '归一后的完整实体值（大写）',
  system_code varchar(16) DEFAULT NULL COMMENT '声明该编码规则的系统',
  rule_code varchar(64) DEFAULT NULL COMMENT '命中的规则编码',
  source varchar(16) NOT NULL DEFAULT 'QUESTION' COMMENT '来源：QUESTION 用户本轮明确提及 / TOOL_RESULT 工具返回唯一候选补全',
  first_seen_at datetime(3) NOT NULL COMMENT '首次出现时间',
  last_seen_at datetime(3) NOT NULL COMMENT '最近提及时间（栈顶排序依据）',
  hit_count int NOT NULL DEFAULT 1 COMMENT '累计提及次数',
  stack_order bigint NOT NULL DEFAULT 1 COMMENT '栈位：越大越新（栈顶最大）',
  last_message_id bigint DEFAULT NULL COMMENT '最近一次提及所在的消息编号 → ai_chat_message.id',
  create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (id),
  KEY idx_ai_chat_focus_conv (conversation_id, entity_type, stack_order),
  KEY idx_ai_chat_focus_value (conversation_id, entity_type, entity_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话焦点栈（FR-28）';
