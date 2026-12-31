package com.starpivot.mcp.composite.dto;

import com.starpivot.mcp.composite.dto.CompositeCommonView.CallBudget;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Conflict;
import com.starpivot.mcp.composite.dto.CompositeCommonView.SourceCall;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;

import java.math.BigDecimal;
import java.util.List;

/**
 * 工单质量视图的返回契约（FR-23 的「工单质量」复合视图，T20）。
 *
 * <p>一次调用返回 S2「做到哪道工序、有没有不良」与质量复盘所需的全部对齐结果：
 * 工单抬头与进度 → 工艺路线 → 报工序列 → MES 不良 → QMS 制程检验与不良 → NCR/CAPA → 关联批次来料检验。
 * 同一事实多来源时并列（mesQty / qmsQty），不合并、不裁决；缺失一律 null。
 */
public final class CompositeQualityView {

    private CompositeQualityView() {
    }

    public record Result(boolean found, String workOrderNo, String message, Head head,
                         List<Step> steps, List<ReportRow> reportRows, List<DefectRow> defectRows,
                         List<InspectionRow> inspectionRows, List<Ncr> ncrs, List<Conflict> conflicts,
                         List<Warning> warnings, List<String> undetermined, List<SourceCall> sourceCalls,
                         CallBudget internalCalls, String joinNote, String caliber, String retrievedAt) {
    }

    /**
     * 工单质量抬头。
     *
     * @param currentStepNo    已报工的最大工序号（本视图口径；不是 MES progress.currentStepNo）
     * @param currentOperation 已报工的最大工序（当前实际做到哪道）
     * @param nextOperation    progress 指向的下一道待开工工序；没有则为 null（不是「已完工」的同义词）
     * @param completionRatio  该工序累计报工 ÷ 计划数量（口径写在 completionBasis）
     * @param mesDefectTotal   仅 MES 不良登记表的合计（不含 QMS）
     * @param qmsDefectTotal   仅 QMS 制程不良的合计（不含 MES）；两者不一致时不得合并
     * @param pendingDispositionCount 处置待定的不良行数（按「工序 × 不良代码」对齐后计数，不重复计 MES 与 QMS）
     */
    public record Head(String workOrderNo, String materialCode, String materialName, String status,
                       KittingView.Qty planQuantity, String planStartTime, String actualStartTime,
                       Integer currentStepNo, String currentOperation, String nextOperation,
                       Integer reportedStepCount, Integer totalStepCount, BigDecimal completionRatio,
                       String completionBasis, BigDecimal mesDefectTotal, BigDecimal qmsDefectTotal,
                       String defectUnit, int pendingDispositionCount) {
    }

    public record Step(int stepNo, String operationCode, String operationName, String workCenter,
                       boolean inspectionPoint, BigDecimal reportedQuantity, String quantityUnit,
                       String reportStatus) {
    }

    public record ReportRow(String reportId, Integer stepNo, String operation, BigDecimal reportQuantity,
                            String quantityUnit, BigDecimal goodQuantity, BigDecimal defectQuantity,
                            String reportTime, String operator, String equipment, String shift,
                            String status) {
    }

    /**
     * 按「工序 × 不良代码」对齐后的一行。
     *
     * @param mesQty  MES 不良登记表在该键下的合计（没有则 null）
     * @param qmsQty  QMS 制程不良在该键下的合计（没有则 null）
     * @param note    两侧数量不一致 / 只有一侧有记录时的说明（不裁决）
     */
    public record DefectRow(Integer stepNo, String defectCode, String defectDescription,
                            BigDecimal mesQty, BigDecimal qmsQty, String unit,
                            List<String> batches, List<String> dispositions, String foundTime,
                            String sourceTools, String note) {
    }

    /** 检验记录：kind=IQC 时 stepNo 为空，kind=IPQC 时带工序号。 */
    public record InspectionRow(String kind, String inspectionNo, Integer stepNo, String batchNo,
                                String judgment, String judgmentRaw, String inspector, String time,
                                String sourceTool) {
    }

    public record Ncr(String ncrNo, String workOrderNo, String batchNo, String disposition,
                      String status, String createdTime, List<String> capas, String sourceTool) {
    }
}
