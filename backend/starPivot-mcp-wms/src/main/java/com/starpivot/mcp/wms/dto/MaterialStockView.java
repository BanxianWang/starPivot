package com.starpivot.mcp.wms.dto;

import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.Quantity;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.dto.WmsCommonView.Source;
import com.starpivot.mcp.wms.dto.WmsCommonView.TimeField;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code wms_query_material_stock} 的返回结构：把一个物料在 WMS 的全部批次与库存行列出来，
 * 供齐套核查（S1）按物料取数。硬口径：
 * <ol>
 *   <li>available / frozen / inInspection 三列始终分列，取源表原值，不按「在库 - 冻结」推算，也不补 0；</li>
 *   <li>不同单位的数量不跨单位相加：只有全部库存行同单位时 {@code totals} 才可计算，否则给
 *       {@code unitGroups} 分组值，齐套判定必须取与 BOM 一致的单位（WMS-D-011）；</li>
 *   <li>登记为重复行/多库位的批次只标注（{@code multiStockRow} / {@code duplicateRegistered}），
 *       本工具不合并、不取最大值、不替调用方剔除（WMS-D-040）；</li>
 *   <li>矛盾（检验结论 PASS 却在检量 &gt; 0、冻结记录有效而冻结量为 0）只并列陈述，不裁决、不扣减可用量。</li>
 * </ol>
 */
public final class MaterialStockView {

    private MaterialStockView() {
    }

    public record Result(boolean found, String materialCode, String message, Detail detail) {
    }

    public record Detail(String materialCode, int batchCount, int stockRowCount,
                         List<BatchLine> batches, Totals totals, List<UnitGroup> unitGroups,
                         List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues,
                         Source source) {
    }

    /** 一个批次：批次头 + 该批库存行（分条，不合并）+ 冻结记录 + 结构异常标记。 */
    public record BatchLine(String batchNo, String materialCode, String materialType, String supplierCode,
                            String inspectionNo, String inspectionState, String inspectionStateRaw,
                            String stockStatusSummary, boolean multiStockRow, boolean duplicateRegistered,
                            List<StockLine> stocks, List<FreezeLine> freezes) {
    }

    /** 单条库存记录（一个库位一条）。 */
    public record StockLine(String stockId, String warehouseCode, String locationCode,
                            Quantity available, Quantity frozen, Quantity inInspection,
                            String stockStatus, String stockStatusRaw, TimeField updatedAt) {
    }

    /** 冻结记录；数量在库存表的 frozen_qty，本结构不重复数量列。 */
    public record FreezeLine(String freezeNo, String freezeReason, String freezeReasonLanguage,
                             String freezeStatus, boolean effective, TimeField freezeTime,
                             TimeField releaseTime, String relatedDocNo) {
    }

    /**
     * 物料级合计。
     *
     * @param computable   只有「全部库存行同一单位且三个数量都非空」时才为 true；
     *                     为 false 时 available/frozen/inInspection/bookQty 全部为 null，原因见 note
     * @param bookQty      账面在库 = 可用 + 冻结 + 在检（仅用于对账，不是对外可用量）
     * @param duplicateRegisteredBatches 登记为重复行的批次（WMS-D-040），未从任何合计中剔除
     */
    public record Totals(boolean computable, String qtyUnit, Quantity available, Quantity frozen,
                         Quantity inInspection, BigDecimal bookQty, int batchCount, int stockRowCount,
                         List<String> duplicateRegisteredBatches, String note) {
    }

    /** 单一单位下的合计；混单位时按单位分组给出，禁止跨组相加。 */
    public record UnitGroup(String unit, BigDecimal available, BigDecimal frozen,
                            BigDecimal inInspection, BigDecimal bookQty, int stockRowCount,
                            List<String> stockIds) {
    }

}
