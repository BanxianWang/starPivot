package com.starpivot.mcp.composite.dto;

import com.starpivot.mcp.composite.dto.CompositeCommonView.CallBudget;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Conflict;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Evidence;
import com.starpivot.mcp.composite.dto.CompositeCommonView.SourceCall;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;

import java.math.BigDecimal;
import java.util.List;

/**
 * 齐套视图（S1）的返回契约。
 *
 * <p>一次调用返回齐套核查需要的全部对齐结果：工单基数、BOM 版本、逐子件的需求量 / 可用量 /
 * 冻结量 / 在检量 / 缺料、在检批次与来料检验结论、单位冲突与数据质量问题、以及每个数值的来源引用。
 * 模型只负责选这个视图并转述结论，不执行 join、不自己算缺口（FR-23）。
 */
public final class KittingView {

    private KittingView() {
    }

    /**
     * @param found       工单是否存在；false 时 components 为空，message 说明原因（不做任何推断）
     * @param verdict     KITTED / SHORT / UNDETERMINED
     * @param verdictText 结论的人读版（可直接转述，但数值仍以结构化字段为准）
     * @param complete    必需依赖是否全部取数成功；false 表示有字段「无法判定」
     * @param undetermined 无法判定的子件与原因（空表示没有）
     */
    public record Result(boolean found, String workOrderNo, String verdict, String verdictText,
                         boolean complete, String message, Head head, List<Component> components,
                         List<Shortage> shortages, List<Conflict> conflicts, List<Warning> warnings,
                         List<String> undetermined, List<String> stockInInspection,
                         String caliber, List<SourceCall> sourceCalls, CallBudget internalCalls,
                         String retrievedAt) {
    }

    /** 工单抬头 + BOM 版本口径（齐套基数从这里来）。 */
    public record Head(String workOrderNo, String materialCode, String materialName, String workOrderStatus,
                       Qty planQuantity, String planStartTime, String actualStartTime,
                       String bomId, String bomVersion, String asOf, boolean bomAmbiguous,
                       String bomSelectionBasis, List<String> bomCandidates) {
    }

    /**
     * 一个数量，永远带单位与来源。
     *
     * @param value  源值（或按公式算出的值）；missing=true 时为 null
     * @param missing 源值缺失（不是 0）
     * @param basis   算出来的数量要写清口径（如「计划 600 PCS × 2 × (1 + 1%)」）
     * @param source  来源：哪个包的哪个工具、哪个字段
     */
    public record Qty(BigDecimal value, String unit, String basis, String source, boolean missing) {
    }

    /**
     * 一个 BOM 子件的齐套明细。
     *
     * @param unitStatus OK（BOM 单位与库存单位一致）/ UNIT_MISMATCH（库存无该单位，未换算）/ NOT_CHECKED
     * @param shortageCause 缺料成因：库存不足 / 冻结 / 在检（可为多项，用「、」连接）
     */
    public record Component(int itemNo, String componentCode, String componentName, String spec,
                            BigDecimal qtyPer, String qtyUnit, BigDecimal scrapRate,
                            Qty required, Qty available, Qty frozen, Qty inInspection, Qty shortage,
                            String shortageCause, String unitStatus,
                            List<UnitGroup> stockUnitGroups, List<BatchInspection> inspections,
                            List<Warning> warnings, List<Evidence> evidence) {
    }

    /** 库存单位分组（原样回显 WMS 的分组，齐套只取与 BOM 单位一致的那一组）。 */
    public record UnitGroup(String unit, BigDecimal available, BigDecimal frozen,
                            BigDecimal inInspection, int stockRowCount, boolean usedForKitting) {
    }

    /**
     * 在检 / 待判定批次的检验结论。
     *
     * @param inspectionState WMS 侧的检验状态（PENDING / NOT_INSPECTED / FAIL / PASS）
     * @param qmsJudgment     QMS 来料检验结论（value 为归一码）；查不到时为 null，不得推断
     * @param note            矛盾或越界的说明
     */
    public record BatchInspection(String batchNo, String inspectionNo, String inspectionState,
                                  BigDecimal inInspectionQty, String unit, String qmsFound,
                                  String qmsJudgment, String qmsJudgmentRaw, String qmsInspectionNo,
                                  String note) {
    }

    /** 缺料清单的一行：只列缺料 > 0 的子件。 */
    public record Shortage(String componentCode, String componentName, BigDecimal required,
                           BigDecimal available, BigDecimal shortage, String unit, String cause) {
    }
}
