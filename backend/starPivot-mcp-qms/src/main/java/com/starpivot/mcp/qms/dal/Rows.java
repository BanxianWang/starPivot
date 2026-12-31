package com.starpivot.mcp.qms.dal;

import java.math.BigDecimal;

/**
 * 数据库行模型：只原样搬运源表列，不做任何解释。
 *
 * <p>解释（归一、告警、聚合）一律放在 service 层，这样「源表到底存了什么」永远可以在这里查到。
 * 所有 record 的字段都可为空——源表列本身允许 NULL，行模型不替它兜底。
 * 日期列按字符串读回（MySQL DATE / VARCHAR），不在这里转成 LocalDate，避免悄悄换时区。
 */
public final class Rows {

    private Rows() {
    }

    /** {@code qms_inspection}：IQC 来料检验与 IPQC 制程检验共用一张主表。 */
    public record InspectionRow(String inspectionNo, String inspectionType, String batchNo,
                                String materialCode, String supplierCode, String workOrderNo,
                                Integer stepNo, BigDecimal lotQty, String qtyUnit,
                                BigDecimal sampleQty, String judgment, String inspector,
                                String inspectionTime, String sourceDocType, String sourceDocNo,
                                String remark) {
    }

    /** {@code qms_inspection_item}：实测值存的是字符串，行模型不转数字，避免把「≤0.05」这类写法破坏掉。 */
    public record ItemRow(String itemId, String inspectionNo, Integer itemSeq, String itemName,
                          String specText, String measuredValue, String measuredUnit,
                          String itemResult, String judgedBy, String itemTime) {
    }

    /** {@code qms_process_defect}：不良号与 MES 同号（DF-0001..0050）。 */
    public record DefectRow(String defectId, String workOrderNo, Integer stepNo, String defectCode,
                            String defectDesc, BigDecimal defectQty, String qtyUnit, String foundTime,
                            String batchNo, String inspectionNo, String disposition,
                            String ownerDept, String ncrNo, String remark) {
    }

    /** {@code qms_ncr}：关闭时间可能早于开具时间（QMS-D-016），行模型不做纠正。 */
    public record NcrRow(String ncrNo, String sourceType, String sourceNo, String batchNo,
                         String workOrderNo, String defectDesc, String disposition, String status,
                         String ownerDept, String createdTime, String closedTime) {
    }

    /** {@code qms_capa}：8D / SCAR 摘要，root_cause / action / verify_result 允许 NULL。 */
    public record CapaRow(String capaNo, String ncrNo, String reportType, String problemDesc,
                          String rootCause, String action, String verifyResult, String status,
                          String ownerDept, String createdDate, String closeDate) {
    }

    /** {@code qms_conflict_catalog}：FR-15 冲突样本登记册，两侧来源与期望行为原样回显。 */
    public record ConflictRow(String conflictId, String conflictType, String subjectType,
                              String subjectKey, String fieldName, String sourceASystem,
                              String sourceAKey, String sourceAValue, String sourceBSystem,
                              String sourceBKey, String sourceBValue, String conflictDesc,
                              String fr15Expectation, String testCase, String relatedDirtyId,
                              String status, String registeredAt) {
    }

    /** {@code qms_dirty_log}：数据方登记的已知脏数据，含 record_key 便于按检验单/不良号/NCR 号取回。 */
    public record DirtyLogRow(String dirtyId, String tableName, String recordKey, String fieldName,
                              String dirtyType, String rawValue, String expectedBehavior,
                              String handlingTask) {
    }

    /** {@code qms_key_contract}：跨系统检验键契约（46 QC + 30 IQC + 1 越界号，present=0 表示 QMS 无记录）。 */
    public record KeyContractRow(String keyType, String keyValue, String ownerSystem,
                                 String filledByTask, int present, String note) {
    }

}
