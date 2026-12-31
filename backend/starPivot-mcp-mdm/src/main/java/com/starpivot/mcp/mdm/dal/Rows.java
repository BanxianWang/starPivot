package com.starpivot.mcp.mdm.dal;

import java.math.BigDecimal;

/**
 * 只读行模型：原样搬运映射源表的列，不做归一（归一与判定在 service 层）。
 * 所有字段都可为空——映射源本身允许 NULL，行模型不替它兜底。
 */
public final class Rows {

    private Rows() {
    }

    /** {@code mdm_source}：映射源标识与版本，四个查询包与 mdm 包都读这一行。 */
    public record SourceRow(String sourceId, String version, String builtAt, int tableCount, String note) {
    }

    /** {@code mdm_material}：canonical 编码/单位 + 双编码登记。 */
    public record MaterialRow(String materialCode, String materialName, String canonicalUnit, String status,
                              String aliasOf, String sourceSystem, String sourceKey, String note) {
    }

    /** {@code mdm_unit}：CANONICAL / ALIAS / CONVERSION。 */
    public record UnitRow(String unitRaw, String canonicalUnit, String kind, BigDecimal factor,
                          String sourceSystem, String sourceKey, String note) {
    }

    /** {@code mdm_material_unit_conflict}：同一物料在两系统单位不一致的登记。 */
    public record MaterialUnitConflictRow(String materialCode, String unitCanonical, String unitObserved,
                                          String sourceCanonical, String sourceObserved, String expectedBehavior) {
    }

    /** {@code mdm_batch_format}：批号格式登记（REGULAR / UNFORMATTED）。 */
    public record BatchFormatRow(String batchNo, String materialCode, String formatStatus,
                                 String sourceSystem, String sourceKey, String note) {
    }

    /** {@code mdm_inspection_contract}：检验单契约（IN_CONTRACT / OUT_OF_CONTRACT）。 */
    public record ContractRow(String inspectionNo, String keyType, String ownerSystem, String batchNo,
                              String contractStatus, int present, String note) {
    }

    /** {@code mdm_conflict}：登记在册的映射冲突（两值 + 两来源 + 期望行为）。 */
    public record ConflictRow(String conflictId, String subjectType, String subjectKey, String fieldName,
                              String valueA, String sourceA, String valueB, String sourceB,
                              String expectedBehavior, String status, String note) {
    }

}
