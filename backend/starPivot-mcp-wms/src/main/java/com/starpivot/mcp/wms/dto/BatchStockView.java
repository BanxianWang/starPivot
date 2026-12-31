package com.starpivot.mcp.wms.dto;

import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.Quantity;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.dto.WmsCommonView.Source;
import com.starpivot.mcp.wms.dto.WmsCommonView.TimeField;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code wms_get_batch_stock} 的返回结构。
 *
 * <p>硬口径：可用量（available）、冻结量（frozen）、在检量（inInspection）一律分列，各自独立成字段，
 * 不提供合并后的「总量」，也不在服务端做「在库 - 冻结 = 可用」的推算。
 */
public final class BatchStockView {

    private BatchStockView() {
    }

    public record Result(boolean found, String batchNo, String message, Detail detail) {
    }

    public record Detail(Batch batch, List<StockLine> stocks, int stockRowCount, boolean multipleStockRows,
                         LedgerCheck ledgerCheck, List<DataQualityWarning> warnings,
                         List<RegisteredIssue> registeredIssues, Source source) {
    }

    /** 批次主数据。日期为源表原始 YYYY-MM-DD 字符串，缺失为 null。 */
    public record Batch(String batchNo, String materialCode, String materialType, String supplierCode,
                        String productionDate, String receivedDate, String expiryDate,
                        String inspectionNo, String inspectionState, String inspectionStateRaw,
                        String sourceDocType, String sourceDocNo, String remark) {
    }

    /** 单条库存记录（一个库位一条）。同批多条时逐条返回，不合并。 */
    public record StockLine(String stockId, String warehouseCode, String locationCode,
                            Quantity available, Quantity frozen, Quantity inInspection,
                            String stockStatus, String stockStatusRaw, TimeField updatedAt) {
    }

    /**
     * 库存表与履历的核对结果，只做「说明」，不修改任何数量。
     *
     * <p>computable=false 时所有数值为 null：常见原因是没有库存行、同批多条库存行（禁止合并）、
     * 数量为 NULL（禁止推算）或多单位（禁止相加）。consistent=false 时以履历汇总为准（WMS-D-027/028）。
     */
    public record LedgerCheck(boolean computable, BigDecimal inQty, BigDecimal outQty, BigDecimal netQty,
                              BigDecimal bookQty, String qtyUnit, boolean consistent, String note) {
    }

}
