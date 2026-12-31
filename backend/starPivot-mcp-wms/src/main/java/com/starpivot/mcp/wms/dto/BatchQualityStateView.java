package com.starpivot.mcp.wms.dto;

import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.dto.WmsCommonView.Source;
import com.starpivot.mcp.wms.dto.WmsCommonView.TimeField;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code wms_get_batch_quality_state} 的返回结构。
 *
 * <p>只回 WMS 侧事实：WMS 记录的检验结论、冻结记录、库存冻结量。QMS 明细（检验项、判定人）要等 T13 的
 * QMS 包上线，本服务不伪造，也不把 WMS 记录的状态当成 QMS 结论。
 */
public final class BatchQualityStateView {

    private BatchQualityStateView() {
    }

    public record Result(boolean found, String batchNo, String message, Detail detail) {
    }

    /**
     * @param frozenQtyComputable false 表示同批多单位或数量缺失，无法给出单一冻结总量；此时 totalFrozenQty 为 null
     * @param contradictions      事实冲突清单（人读），只并列、不裁决
     */
    public record Detail(String batchNo, String materialCode, String inspectionNo,
                         String inspectionState, String inspectionStateRaw, boolean inspectionStateKnown,
                         boolean inspectionNoInContract, String keyContractNote,
                         List<FreezeRecord> freezeRecords, List<StockFrozen> frozenByStock,
                         BigDecimal totalFrozenQty, String frozenQtyUnit, boolean frozenQtyComputable,
                         String frozenQtyNote, List<String> contradictions, List<DataQualityWarning> warnings,
                         List<RegisteredIssue> registeredIssues, Source source) {
    }

    /**
     * 冻结记录。
     *
     * @param effective   ACTIVE 或 PENDING_REVIEW（待审仍占库存）
     * @param statusActive 仅 ACTIVE 为 true；PENDING_REVIEW 不计 ACTIVE 但仍有效
     * @param freezeReason 原文，不翻译；freezeReasonLanguage 说明语言
     */
    public record FreezeRecord(String freezeNo, String freezeReason, String freezeReasonLanguage,
                               TimeField freezeTime, String freezeBy, String freezeStatus,
                               String freezeStatusRaw, boolean effective, boolean statusActive,
                               TimeField releaseTime, String releaseReason, String relatedDocNo) {
    }

    /** 按库存记录列出的冻结量，绝不与可用量合并。 */
    public record StockFrozen(String stockId, String locationCode, BigDecimal frozenQty, String qtyUnit,
                              String stockStatus) {
    }

}
