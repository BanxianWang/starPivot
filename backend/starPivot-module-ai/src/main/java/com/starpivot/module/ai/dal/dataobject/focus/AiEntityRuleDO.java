package com.starpivot.module.ai.dal.dataobject.focus;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 实体识别规则（T27 / FR-28 实体规则注册表）。
 *
 * <p>每一行是一条由某个业务系统声明的编码规则：system_code 说明哪个系统声明（MES/WMS/ERP/QMS），
 * entity_type 说明它归属的焦点类型（WORK_ORDER / BATCH / ORDER），pattern 为 Java 正则。
 * 新增一种编码规则只需往本表加一行（或调管理接口 /ai/entity-rule/create），不改 Java、不改提示词。
 * 识别时每次读取当前启用的规则（不缓存），新增规则即时生效。
 */
@TableName("ai_entity_rule")
@Data
public class AiEntityRuleDO {

    @TableId
    private Long id;

    /** 规则唯一编码，同一租户内唯一 */
    private String ruleCode;

    /** 声明该规则的系统：MES / WMS / ERP / QMS */
    private String systemCode;

    /** 焦点类型：WORK_ORDER（工单）/ BATCH（批次）/ ORDER（订单） */
    private String entityType;

    /** 焦点类型的展示名：工单 / 批次 / 订单 */
    private String entityLabel;

    /** 规则名称 */
    private String ruleName;

    /** Java 正则（大小写不敏感匹配；ASCII 字母数字边界由代码校验）。列名 rule_pattern：避开 SQL 关键字风险 */
    private String rulePattern;

    /** 数字小者优先（仅影响同一位置多规则命中时的展示顺序）。列名 priority_no：避开 SQL 关键字风险 */
    private Integer priorityNo;

    /** 是否启用 */
    private Boolean enabled;

    /** 规则说明 */
    private String description;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
