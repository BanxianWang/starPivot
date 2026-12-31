package com.starpivot.mcp.mes.dal;

import java.math.BigDecimal;

/**
 * 数据库行模型。只做「原样搬运」，不做任何润色或默认值填充。
 *
 * <p>可空数值列统一用包装类型 + {@code ResultSet#getObject(col, Class)} 读取，
 * 避免 {@code getInt} 把 NULL 静默变成 0。
 */
public final class Rows {

    private Rows() {
    }

    public record WorkOrderRow(
            String workOrderNo,
            String salesOrderNo,
            String materialCode,
            String materialDescription,
            String routingId,
            BigDecimal planQuantity,
            String quantityUnit,
            String planStartTime,
            String planEndTime,
            String actualStartTime,
            String actualEndTime,
            String status,
            String lineCode,
            Integer priority,
            String remark
    ) {
    }

    public record RoutingRow(
            String routingId,
            String materialCode,
            String version,
            String effectiveFrom,
            String effectiveTo,
            String status
    ) {
    }

    public record RoutingStepRow(
            int stepNo,
            String operationCode,
            String operationName,
            String workCenter,
            BigDecimal standardTimeMinutes,
            BigDecimal setupTimeMinutes,
            Boolean inspectionPoint
    ) {
    }

    public record ReportRow(
            String reportId,
            Integer stepNo,
            BigDecimal reportQuantity,
            String quantityUnit,
            BigDecimal goodQuantity,
            BigDecimal defectQuantity,
            String reportTime,
            String operatorCode,
            String equipmentCode,
            String shift,
            String reportStatus
    ) {
    }

    public record DefectRow(
            String defectId,
            Integer stepNo,
            String defectCode,
            String defectDescription,
            BigDecimal defectQuantity,
            String quantityUnit,
            String foundTime,
            String batchNo,
            String inspectionNo,
            String disposition,
            String ownerDept
    ) {
    }

    public record DirtyLogRow(
            String dirtyId,
            String tableName,
            String recordKey,
            String fieldName,
            String dirtyType,
            String rawValue,
            String expectedBehavior,
            String handlingTask
    ) {
    }

    /**
     * 工单列表行 = 工单主表 {@code mes_work_order} 一行 + 该工单在 {@code mes_dirty_log} 的登记条数。
     *
     * <p>{@code registeredIssueCount} 只统计 {@code record_key} 直接等于工单号的行，
     * 不把该工单报工/不良记录上的登记算进来；0 表示确实没有登记，不是「查不到」。
     */
    public record WorkOrderListRow(
            WorkOrderRow order,
            int registeredIssueCount
    ) {
    }

}
