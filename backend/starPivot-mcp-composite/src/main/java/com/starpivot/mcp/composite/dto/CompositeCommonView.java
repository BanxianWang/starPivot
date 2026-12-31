package com.starpivot.mcp.composite.dto;

import java.util.List;
import java.util.Map;

/**
 * 复合视图共用的结果片段。
 *
 * <p>三条硬口径与四个查询包一致：缺失一律 null（不补 0）、同一事实多来源并列（不合并、不裁决）、
 * 每个数值都要能回到「哪个包的哪个工具、哪个字段」（来源可追溯）。
 */
public final class CompositeCommonView {

    private CompositeCommonView() {
    }

    /**
     * 一次下游工具调用。
     *
     * @param source    下游短名（mes / erp / wms / qms / mdm）
     * @param tool      工具名
     * @param ok        是否成功（false 时 error 说明原因，对应字段在结果里一律 null）
     * @param elapsedMs 耗时
     * @param error     失败原因（成功时为 null）
     */
    public record SourceCall(String source, String tool, boolean ok, long elapsedMs, String error) {
    }

    /** 本次视图内部一共调了几次下游工具，按来源计数（用于审计，与「模型侧工具调用次数」是两件事）。 */
    public record CallBudget(int totalCalls, Map<String, Integer> bySource) {
    }

    /**
     * 一条数值的来源引用。
     *
     * @param field 下游返回的字段路径，如 {@code material_stock.unitGroups[SET].available}
     * @param tool  取到这个字段的工具名
     */
    public record Evidence(String field, String tool) {
    }

    /** 数据质量提示：错误码 + 出问题的字段 + 人读说明（必须写清「禁止怎么做」）。 */
    public record Warning(String code, String field, String detail) {
    }

    /**
     * 冲突：同一事实的两个来源并列。
     *
     * @param topic   冲突主题（如 UNIT_CONFLICT / INSPECTION_CONTRADICTION）
     * @param subject 冲突对象（物料码 / 批次号）
     * @param sideA   一侧来源与值
     * @param sideB   另一侧来源与值
     * @param action  口径要求调用方怎么做（如「并列呈现，不得换算」）
     */
    public record Conflict(String topic, String subject, String sideA, String sideB, String action) {
    }

    /** 依赖可用性：每个下游包的连接状态，不可用时明确写出来，不静默降级。 */
    public record Dependency(String source, String displayName, String url, boolean enabled,
                             boolean required, boolean reachable, int toolCount, String error) {
    }
}
