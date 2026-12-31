package com.starpivot.mcp.wms.dal;

import java.math.BigDecimal;

/**
 * 数据库行模型：只原样搬运源表列，不做任何解释。
 *
 * <p>解释（归一、告警、聚合）一律放在 service 层，这样「源表到底存了什么」永远可以在这里查到。
 * 所有 record 的字段都可为空——源表列本身允许 NULL，行模型不替它兜底。
 * 日期列按字符串读回（MySQL DATE），不在这里转成 LocalDate，避免悄悄换时区。
 */
public final class Rows {

    private Rows() {
    }

    /** {@code wms_batch} */
    public record BatchRow(String batchNo, String materialCode, String materialType, String supplierCode,
                           String productionDate, String receivedDate, String expiryDate,
                           String inspectionNo, String inspectionState, String sourceDocType,
                           String sourceDocNo, String remark) {
    }

    /** {@code wms_batch_stock}：可用/冻结/在检三列永远独立，行模型不做加总。 */
    public record StockRow(String stockId, String batchNo, String warehouseCode, String locationCode,
                           BigDecimal availableQty, BigDecimal frozenQty, BigDecimal inInspectionQty,
                           String qtyUnit, String stockStatus, String updatedAt) {
    }

    /** {@code wms_batch_history} */
    public record HistoryRow(String recordId, String batchNo, String docType, String docNo, String direction,
                             BigDecimal qty, String qtyUnit, String bizTime, String relatedWorkOrderNo,
                             String relatedOrderNo, String warehouseCode, String locationCode,
                             String operatorCode, String remark) {
    }

    /** {@code wms_freeze_record}：不含物料与数量列，冻结量要回 {@code wms_batch_stock} 查。 */
    public record FreezeRow(String freezeNo, String batchNo, String freezeReason, String freezeTime,
                            String freezeBy, String freezeStatus, String releaseTime, String releaseReason,
                            String relatedDocNo) {
    }

    /** {@code wms_key_contract}：跨系统契约键，目前只有 inspection_iqc（owner=QMS，filled_by_task=T13）。 */
    public record KeyContractRow(String keyType, String keyValue, String ownerSystem, String filledByTask,
                                 String note) {
    }

    /** {@code wms_dirty_log}：数据方登记的已知脏数据，含 record_key 便于按批号/记录号取回。 */
    public record DirtyLogRow(String dirtyId, String tableName, String recordKey, String fieldName,
                              String dirtyType, String rawValue, String expectedBehavior,
                              String handlingTask) {
    }

}
