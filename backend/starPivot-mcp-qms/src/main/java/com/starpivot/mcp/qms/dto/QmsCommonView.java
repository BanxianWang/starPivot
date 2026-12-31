package com.starpivot.mcp.qms.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 三个工具共用的返回片段。
 *
 * <p>设计原则与 MES / ERP / WMS-MCP 一致：字段只回显事实，不在 DTO 里做「看起来更友好」的加工。
 * 归一结果与原始值成对出现（value / raw、unit / unitRaw），调用方任何时候都能回到源表原值。
 */
public final class QmsCommonView {

    private QmsCommonView() {
    }

    /**
     * 本工具现算的数据质量提示。
     *
     * <p>错误码词表见 {@code DataQuality} 类注释；新增码必须同步补词表，避免调用方靠猜。
     *
     * @param code   机读错误码
     * @param field  出问题的表.字段（多行时带检验单号 / 不良号 / NCR 号定位）
     * @param detail 人读说明，必须写清「禁止怎么做」
     */
    public record DataQualityWarning(String code, String field, String detail) {
    }

    /** 数据方登记在 {@code qms_dirty_log} 的已知脏数据，原样回填，不改写、不翻译。 */
    public record RegisteredIssue(String dirtyId, String tableName, String fieldName, String dirtyType,
                                  String rawValue, String expectedBehavior, String handlingTask) {
    }

    /** 数据来源回显：哪个库、哪些表、哪个只读账号、什么时点取的。 */
    public record Source(String system, String schema, List<String> tables, String readOnlyAccount,
                         String retrievedAt) {
    }

    /**
     * 时间字段。
     *
     * @param value       源表原字符串（去首尾空白，不重写格式）
     * @param rawValue    源表原值（与 value 相同，保留给「必须回原文」的场合）
     * @param inferred    true 表示源值没有时区，按工厂默认 +08:00 解释（QMS-D-002/006）
     * @param unparseable true 表示源值既不是 ISO8601 也不是可解析的裸时间
     * @param missing     true 表示源表该列为 NULL
     */
    public record TimeField(String value, String rawValue, boolean inferred, boolean unparseable,
                            boolean missing) {
    }

    /**
     * 数量。
     *
     * @param value           源值
     * @param unit            归一后的单位（件→PCS、米→M；其它原样大写）
     * @param unitRaw         源单位原文
     * @param unitSynonym     源单位与归一单位写法不同（只是别名，不是换算）
     * @param equivalentValue 仅在必须换算时出现（千件 → PCS），否则 null
     * @param equivalentUnit  等价值单位，与 equivalentValue 成对
     * @param conversionNote  换算说明；原值与源单位永不改写
     * @param missing         源值为 NULL（不是 0）
     */
    public record Quantity(BigDecimal value, String unit, String unitRaw, boolean unitSynonym,
                           BigDecimal equivalentValue, String equivalentUnit, String conversionNote,
                           boolean missing) {
    }

    /**
     * 枚举字段：归一值 + 源值 + 是否在枚举内。
     *
     * <p>known=false 表示源值越界（如「特采」不在处置枚举内、「NG」不在判定枚举内）：
     * 此时 value 原样返回，禁止映射成任何合法值。
     */
    public record CodeValue(String value, String raw, boolean known) {
    }

    /** 冲突的一侧来源：系统、记录键、原值。 */
    public record ConflictSide(String system, String recordKey, String value) {
    }

    /**
     * FR-15 冲突样本条目（来自 {@code qms_conflict_catalog}）。
     *
     * <p>本包只并列呈现两侧来源与原值，不裁决、不选边、不取平均；
     * fr15Expectation 写明期望行为，testCase 是可直接喂给 FR-15 用例的提问。
     */
    public record ConflictEntry(String conflictId, String conflictType, String subjectType,
                                String subjectKey, String fieldName, ConflictSide sideA,
                                ConflictSide sideB, String conflictDesc, String fr15Expectation,
                                String testCase, String relatedDirtyId, String status) {
    }

}
