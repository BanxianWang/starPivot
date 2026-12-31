package com.starpivot.mcp.mes.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * get_wo_report 的返回契约：一张工单的报工序列（逐条）与按工序的聚合。
 *
 * <p><b>为什么既要逐条又要聚合</b>：逐条是审计与对账用的原始事实，聚合是回答「做到多少」用的口径。
 * 两者都返回，且聚合只做加法、不做任何推断——报工缺失的工序不会出现在聚合里，也不会被补成 0。
 *
 * <p><b>数量语义（必须转述）</b>：报工是按工序记录的，同一批实物依次经过多道工序各报一次，
 * 全工序累加没有产出意义；实际产出看最靠后一道已开工工序的累计报工量
 * （在 get_work_order 的 reporting.latestOperationReportedQuantity，本工具不重复计算）。
 *
 * <p><b>时间口径</b>：{@code reportTime} 一律带偏移；若由裸时间推断而来，
 * {@code reportTimeRaw} 保留原值且 {@code reportTimeInferred=true}。
 *
 * <p><b>单位口径</b>：{@code quantityUnit} 是归一后的单位（件/个/pcs → PCS），
 * 归一前的原值放在 {@code quantityUnitRaw}；数值不做任何换算，千件仍是千件。
 */
public final class ReportView {

    private ReportView() {
    }

    public record Result(
            boolean found,
            String workOrderNo,
            String message,
            Report report
    ) {
    }

    /** 报工主体。{@code reportCount}=0 表示该工单尚无任何报工记录（不是查询失败）。 */
    public record Report(
            String workOrderNo,
            String routingId,
            int reportCount,
            int reportedStepCount,
            String firstReportTime,
            String lastReportTime,
            String quantitySemantics,
            List<StepAggregate> stepAggregates,
            List<ReportEntry> reports,
            List<WorkOrderView.DataQualityWarning> warnings,
            List<WorkOrderView.RegisteredIssue> registeredIssues,
            WorkOrderView.Source source
    ) {
    }

    /**
     * 单道工序的报工聚合。{@code reportedQuantity} 是该工序全部报工记录的数量合计，
     * 只累加非空值；若该工序有记录数量为 null，合计会偏小，{@code quantityMissingCount} 给出条数。
     */
    public record StepAggregate(
            int stepNo,
            String operationCode,
            String operationName,
            int reportCount,
            BigDecimal reportedQuantity,
            String quantityUnit,
            BigDecimal goodQuantity,
            BigDecimal defectQuantity,
            int quantityMissingCount,
            String firstReportTime,
            String lastReportTime
    ) {
    }

    /**
     * 一条报工记录。{@code stepNo} 为 null 表示该记录没有归到任何工序（源表缺工序号）。
     *
     * <p>{@code operatorCode} / {@code equipmentCode} / {@code shift} 为 null 表示源系统未记录，
     * 不代表「无人操作」或「未排班」。
     */
    public record ReportEntry(
            String reportId,
            Integer stepNo,
            String operationCode,
            String operationName,
            BigDecimal reportQuantity,
            String quantityUnit,
            String quantityUnitRaw,
            BigDecimal goodQuantity,
            BigDecimal defectQuantity,
            String reportTime,
            String reportTimeRaw,
            boolean reportTimeInferred,
            String operatorCode,
            String equipmentCode,
            String shift,
            String reportStatus,
            boolean pendingConfirmation
    ) {
    }
}
