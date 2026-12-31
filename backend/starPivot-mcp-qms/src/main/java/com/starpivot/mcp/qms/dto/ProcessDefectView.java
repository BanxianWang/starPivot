package com.starpivot.mcp.qms.dto;

import com.starpivot.mcp.qms.dto.QmsCommonView.CodeValue;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictEntry;
import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.Quantity;
import com.starpivot.mcp.qms.dto.QmsCommonView.RegisteredIssue;
import com.starpivot.mcp.qms.dto.QmsCommonView.Source;
import com.starpivot.mcp.qms.dto.QmsCommonView.TimeField;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code qms_get_process_defect} 的返回结构。
 *
 * <p>硬口径：不良数量缺失返回 null，不补 0、不进汇总；处置枚举外的值（「特采」）原样返回并标 known=false；
 * 同工单的 IPQC 工序判定与不良逐条并列，便于上层区分「来料 PASS / 制程 FAIL」这种范围差异。
 */
public final class ProcessDefectView {

    private ProcessDefectView() {
    }

    public record Result(boolean found, String workOrderNo, String message, Detail detail) {
    }

    public record Detail(String workOrderNo, Integer stepNo, List<Defect> defects, int defectCount,
                         DefectQtySummary defectQtySummary, List<InspectionStep> ipqcSteps,
                         List<LinkedNcr> linkedNcrs, List<DataQualityWarning> warnings,
                         List<RegisteredIssue> registeredIssues, List<ConflictEntry> conflicts,
                         Source source) {
    }

    /** 一条制程不良。defectId 与 MES 同号（DF-0001..0050）。 */
    public record Defect(String defectId, Integer stepNo, String defectCode, String defectDesc,
                         Quantity qty, CodeValue disposition, String ownerDept, TimeField foundTime,
                         String batchNo, String inspectionNo, String ncrNo, String remark) {
    }

    /**
     * 不良数量汇总。
     *
     * <p>只有「全部数量非空且单位一致或可换算到同一单位」时才计算；否则 computable=false、
     * totalQty 为 null，并说明原因，禁止部分相加。
     */
    public record DefectQtySummary(boolean computable, BigDecimal totalQty, String unit,
                                   boolean mixedUnits, boolean hasMissingQty, String note) {
    }

    /** 同工单的制程检验单（按工序），用于对照不良与工序判定。 */
    public record InspectionStep(Integer stepNo, String inspectionNo, String batchNo, CodeValue judgment,
                                 String inspector, TimeField inspectionTime, String materialCode) {
    }

    /** 不良关联的不合格品单：只带关键字段，完整 NCR 用 qms_get_ncr 查。 */
    public record LinkedNcr(String ncrNo, CodeValue disposition, CodeValue status, String ownerDept,
                            TimeField createdTime, TimeField closedTime) {
    }

}
