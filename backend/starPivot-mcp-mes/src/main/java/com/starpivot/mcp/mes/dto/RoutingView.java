package com.starpivot.mcp.mes.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * get_wo_routing 的返回契约：一张工单引用的工艺路线与完整工序清单。
 *
 * <p><b>与 get_work_order 的分工</b>：get_work_order 回答「这张单做到哪了」，只给工序摘要；
 * 本工具回答「这张单按什么路线做」，给全量工序定义（含标准工时与准备工时）与工序级报工概况，
 * 不重复返回工单抬头字段。
 *
 * <p><b>时间口径</b>：所有时间字段均为带偏移的 ISO8601（{@code +08:00}）。若源表原值是不带时区的
 * 裸时间，本工具按工厂默认时区 Asia/Shanghai 补齐，同时把原值放进对应的 {@code *Raw} 字段
 * 并置 {@code *Inferred=true}——推断值可以用于比较，但引用时必须说明「时区为推断」。
 *
 * <p><b>缺失口径</b>：源表为 NULL 的字段一律返回 {@code null}，不补 0、不补空串。
 * 特别是 {@code standardTimeMinutes} 为 null 表示「标准工时未维护」，
 * 任何基于标准工时的产能推算都必须先说这一点。
 */
public final class RoutingView {

    private RoutingView() {
    }

    /** 工单不存在、或工单未关联任何工艺路线时，{@code found} 与 {@code message} 负责说清原因。 */
    public record Result(
            boolean found,
            String workOrderNo,
            String message,
            Routing routing
    ) {
    }

    /**
     * 路线主体与工序清单。
     *
     * <p>{@code effectiveAtPlanStart} 表示工单计划开工时点是否落在路线有效期内：
     * true=有效、false=已过期或尚未生效、null=无法判断（时间缺失或无法解析）。
     */
    public record Routing(
            String workOrderNo,
            String routingId,
            String materialCode,
            String routingVersion,
            String routingStatus,
            String effectiveFrom,
            String effectiveFromRaw,
            boolean effectiveFromInferred,
            String effectiveTo,
            String effectiveToRaw,
            boolean effectiveToInferred,
            String planStartTime,
            String planStartTimeRaw,
            boolean planStartTimeInferred,
            Boolean effectiveAtPlanStart,
            int stepCount,
            BigDecimal totalStandardTimeMinutes,
            BigDecimal totalSetupTimeMinutes,
            int inspectionStepCount,
            List<Step> steps,
            List<WorkOrderView.DataQualityWarning> warnings,
            List<WorkOrderView.RegisteredIssue> registeredIssues,
            WorkOrderView.Source source
    ) {
    }

    /**
     * 单道工序。
     *
     * <p>{@code standardTimeMinutes} 与 {@code setupTimeMinutes} 是源表 DECIMAL 原精度，
     * 单位固定为分钟；null 表示未维护（不是 0 分钟）。
     * {@code inspectionPoint} 为 true 表示该工序是检验点，true/false/null 三态语义不同。
     */
    public record Step(
            int stepNo,
            String operationCode,
            String operationName,
            String workCenter,
            BigDecimal standardTimeMinutes,
            BigDecimal setupTimeMinutes,
            Boolean inspectionPoint,
            int reportCount,
            BigDecimal reportedQuantity,
            String reportedQuantityUnit,
            String progressStatus
    ) {
    }
}
