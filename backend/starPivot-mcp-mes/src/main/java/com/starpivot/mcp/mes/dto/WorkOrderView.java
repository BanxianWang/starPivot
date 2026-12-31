package com.starpivot.mcp.mes.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * get_work_order 的返回契约。
 *
 * <p><b>字段缺失语义（硬约束）</b>：源表某字段为 NULL 时，这里对应字段一律返回 {@code null}，
 * 严禁用 {@code 0}、{@code ""}、{@code "N/A"} 之类的占位值填补。调用方看到 {@code null}
 * 的唯一正确解读是「该值在源系统中未记录」，不得当作 0 参与运算或判断。
 *
 * <p><b>数值与单位</b>：所有数量均为源表原值（DECIMAL 原精度），单位随值以字符串返回，
 * 不做任何换算。单位可能为 PCS / 件 / 千件，换算前必须核对 {@code quantityUnit}。
 */
public final class WorkOrderView {

    private WorkOrderView() {
    }

    /**
     * 工具最外层返回。工单不存在时不抛异常，返回 {@code found=false} + {@code message}，
     * 便于模型区分「查无此单」与「查询失败」。
     */
    public record Result(
            boolean found,
            String workOrderNo,
            String message,
            Detail workOrder
    ) {
    }

    /** 工单主体。除 {@code warnings}/{@code registeredIssues}/{@code source} 外，任何字段都可能是 null。 */
    public record Detail(
            String workOrderNo,
            String salesOrderNo,
            String materialCode,
            String materialDescription,
            BigDecimal planQuantity,
            String quantityUnit,
            String status,
            String lineCode,
            Integer priority,
            String remark,
            String planStartTime,
            String planEndTime,
            String actualStartTime,
            String actualEndTime,
            BigDecimal completedQuantity,
            String completedQuantityBasis,
            Routing routing,
            Progress progress,
            Reporting reporting,
            Defects defects,
            List<DataQualityWarning> warnings,
            List<RegisteredIssue> registeredIssues,
            Source source
    ) {
    }

    /** 工单引用的工艺路线。路线可能已失效（status=OBSOLETE），这会直接导致工序口径不可信。 */
    public record Routing(
            String routingId,
            String materialCode,
            String version,
            String status,
            String effectiveFrom,
            String effectiveTo,
            Boolean effectiveAtPlanStart
    ) {
    }

    /** 工序进度。工序清单来自工艺路线，报工数量来自 mes_work_report。 */
    public record Progress(
            int totalOperations,
            int reportedOperations,
            int completedOperations,
            Double operationCompletionRatio,
            Integer currentStepNo,
            String currentOperationCode,
            String currentOperationName,
            List<OperationProgress> operations
    ) {
    }

    /**
     * 单道工序的报工聚合。{@code progressStatus} 取值：
     * NOT_STARTED / REPORTED / COMPLETED；无法归类时为 UNKNOWN。
     */
    public record OperationProgress(
            int stepNo,
            String operationCode,
            String operationName,
            String workCenter,
            Boolean inspectionPoint,
            BigDecimal reportedQuantity,
            String quantityUnit,
            BigDecimal goodQuantity,
            BigDecimal defectQuantity,
            int reportCount,
            String firstReportTime,
            String lastReportTime,
            String progressStatus
    ) {
    }

    /**
     * 报工汇总。注意：报工是<b>按工序</b>记录的，同一批实物会依次经过多道工序各报一次，
     * 因此「全工序累加」没有产出意义。代表产出量的是
     * {@code latestOperationReportedQuantity}（最靠后一道已开工工序的累计报工量）。
     */
    public record Reporting(
            int reportCount,
            int reportedOperationCount,
            BigDecimal latestOperationReportedQuantity,
            Integer latestReportedStepNo,
            List<String> quantityUnits,
            String firstReportTime,
            String lastReportTime,
            String quantitySemantics
    ) {
    }

    /** 不良汇总。只做概况，明细留给 D6 的 get_defect_records。 */
    public record Defects(
            int defectRecordCount,
            BigDecimal defectQuantity,
            String quantityUnit,
            int pendingDispositionCount,
            List<String> dispositions,
            List<String> defectCodes
    ) {
    }

    /** 运行时检测到的数据质量问题（代码按规则现算，不依赖任何登记表）。 */
    public record DataQualityWarning(
            String code,
            String field,
            String detail
    ) {
    }

    /** mes_dirty_log 中针对本工单（含其报工/不良记录）的人工登记项，属「已登记的已知问题」。 */
    public record RegisteredIssue(
            String dirtyId,
            String tableName,
            String fieldName,
            String dirtyType,
            String rawValue,
            String expectedBehavior,
            String handlingTask
    ) {
    }

    /** 本次查询的来源信息，便于回答时标注口径与时间点。 */
    public record Source(
            String system,
            String schema,
            List<String> tables,
            String readOnlyAccount,
            String retrievedAt
    ) {
    }

}
