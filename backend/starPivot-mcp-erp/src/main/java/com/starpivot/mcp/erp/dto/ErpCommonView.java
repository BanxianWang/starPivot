package com.starpivot.mcp.erp.dto;

import com.starpivot.mcp.erp.support.DataQuality;

import java.util.List;

/**
 * 三个 ERP 工具共用的返回契约片段。
 *
 * <p>共用是为了让下游（composite-mcp、Verifier、前端）只认一套字段名：{@code warnings}
 * 永远是本工具现算的数据质量提示，{@code registeredIssues} 永远是数据方登记在
 * {@code erp_dirty_log} 的已知问题，两者不互相替代。
 */
public final class ErpCommonView {

    private ErpCommonView() {
    }

    /**
     * 数据质量提示。
     *
     * @param code   告警码，词表见 {@link DataQuality} 类注释
     * @param field  出问题的字段（源表列名或返回字段名）
     * @param detail 人能看懂的说明，包含「为什么不能直接用」与「应该怎么引用」
     */
    public record DataQualityWarning(String code, String field, String detail) {
    }

    /**
     * 数据方在 {@code erp_dirty_log} 登记的已知问题，原样回显。
     *
     * @param dirtyId          脏数据编号（DT-001 起）
     * @param tableName        出问题的表
     * @param fieldName        出问题的字段
     * @param dirtyType        脏数据类型（missing_value / unit_mixed / dual_code …）
     * @param rawValue         源表原值
     * @param expectedBehavior 数据方要求的处理口径
     * @param handlingTask     承接处理的任务号（T10 / T18 / T26）
     */
    public record RegisteredIssue(String dirtyId, String tableName, String fieldName, String dirtyType,
                                  String rawValue, String expectedBehavior, String handlingTask) {
    }

    /**
     * 来源标注：哪个库、哪些表、哪个只读账号、什么时候取的。
     *
     * <p>这是「来源可追溯」的最小实现：模型给出的每个数都能被这几项钉回到一次真实查询。
     */
    public record Source(String system, String schema, List<String> tables, String readOnlyAccount,
                         String retrievedAt) {
    }

    /**
     * 金额字段的可见性说明。
     *
     * <p>T26 / FR-27：{@code enforced=true} 表示金额字段已经过角色字段权限评估；
     * {@code visible=false} 时 {@code trimmedFields} 列出的字段已从返回 JSON 中整体省略（不是 0、不是 null），
     * {@code note} 说明原因（无权限/默认拒绝），应用基座据此把裁剪行为写入审计。
     * {@code visible=true} 表示当前角色拥有字段组 {@code fieldGroup} 的查看权限。
     */
    public record AmountRestriction(boolean enforced, boolean visible, String fieldGroup, String roleId,
                                    String role, List<String> trimmedFields, String note) {
    }

    /**
     * 时间字段的返回形态：值 + 原值 + 是否推断 + 是否缺失。
     *
     * @param value       归一后的 ISO8601（带偏移）；缺失或无法解析时为原值
     * @param rawValue    仅当 {@code inferred=true} 时非 null，保留源表原始字符串
     * @param inferred    是否由裸时间补时区推断
     * @param unparseable 原值无法解析为时间
     * @param missing     源表该字段为 NULL
     */
    public record TimeField(String value, String rawValue, boolean inferred, boolean unparseable,
                            boolean missing) {

        public static TimeField of(DataQuality.TimeValue timeValue) {
            return new TimeField(timeValue.value(), timeValue.rawValue(), timeValue.inferred(),
                    timeValue.unparseable(), timeValue.missing());
        }
    }

}
