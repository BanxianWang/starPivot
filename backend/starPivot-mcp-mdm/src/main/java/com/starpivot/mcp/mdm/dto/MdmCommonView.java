package com.starpivot.mcp.mdm.dto;

import java.util.List;

/**
 * 五个工具共用的返回片段。
 *
 * <p>status 词表（新增必须同步这里）：
 * <ul>
 *   <li>{@code RESOLVED} 唯一命中，可直接引用；</li>
 *   <li>{@code CONFLICT} 两值并存（双编码、单位冲突等），必须并列两侧值 + 来源，禁止择一；</li>
 *   <li>{@code NOT_FOUND} 映射源里没有，不得猜测、不得补建、不得取默认值；</li>
 *   <li>{@code OUT_OF_CONTRACT} 在契约里已登记为越界（如 IQC-2026-0099），不得按序号补结论；</li>
 *   <li>{@code INVALID_ARGUMENT} 入参非法（空值等）。</li>
 * </ul>
 */
public final class MdmCommonView {

    private MdmCommonView() {
    }

    /** 数据质量提示：与四个查询包同构，便于上层统一转述。 */
    public record DataQualityWarning(String code, String field, String detail) {
    }

    /** 登记在册的映射冲突（mdm_conflict 原样回填 + 期望行为）。 */
    public record Conflict(String conflictId, String subjectType, String subjectKey, String fieldName,
                           String valueA, String sourceA, String valueB, String sourceB,
                           String expectedBehavior, String status, String note) {
    }

    /** 映射源回显：哪个库、哪张来源表、只读账号、取数时点，以及 sourceId/version。 */
    public record Source(String system, String sourceId, String version, String schema,
                         List<String> tables, String readOnlyAccount, String retrievedAt) {
    }

}
