package com.starpivot.mcp.wms.dto;

import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.dto.WmsCommonView.Source;
import com.starpivot.mcp.wms.dto.WmsCommonView.TimeField;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code wms_get_batch_history} 的返回结构。
 *
 * <p>履历按 biz_time 升序返回（NULL 排在最后）；summary 只有在全部记录单位一致、数量非空时才计算，
 * 否则 inQty / outQty / netQty 一律 null，并在 note 里说明原因——不做静默换算。
 */
public final class BatchHistoryView {

    private BatchHistoryView() {
    }

    public record Result(boolean found, String batchNo, String message, Detail detail) {
    }

    /**
     * @param batchMissing true 表示 wms_batch 中查不到该批号，但履历里仍有记录（孤儿履历，WMS-D-031）
     */
    public record Detail(String batchNo, String materialCode, boolean batchMissing, int totalRecords,
                         int returnedRecords, Summary summary, List<Line> records,
                         List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues,
                         Source source) {
    }

    /** 汇总永远与明细同口径；不可计算时数值为 null。 */
    public record Summary(BigDecimal inQty, BigDecimal outQty, BigDecimal netQty, String qtyUnit,
                          boolean computable, String note) {
    }

    /**
     * 单条履历。
     *
     * @param docTypeValid 单据类型是否在枚举内；ADJUST 等越界值原样返回且为 false（WMS-D-039）
     * @param equivalentQty 仅千件这类必须换算的记录给出等价值，原值 qty 不变
     */
    public record Line(String recordId, String docType, boolean docTypeValid, String docNo, String direction,
                       BigDecimal qty, String qtyUnit, String qtyUnitRaw, boolean unitSynonym,
                       BigDecimal equivalentQty, String equivalentUnit, String conversionNote,
                       TimeField bizTime, String relatedWorkOrderNo, String relatedOrderNo,
                       String warehouseCode, String locationCode, String operatorCode, String remark) {
    }

}
