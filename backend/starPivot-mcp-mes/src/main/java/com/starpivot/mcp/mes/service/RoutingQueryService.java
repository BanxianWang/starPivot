package com.starpivot.mcp.mes.service;

import com.starpivot.mcp.mes.dal.MesReadOnlyRepository;
import com.starpivot.mcp.mes.dal.Rows;
import com.starpivot.mcp.mes.dto.RoutingView;
import com.starpivot.mcp.mes.dto.WorkOrderView;
import com.starpivot.mcp.mes.support.DataQuality;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 工艺路线与工序清单的组装逻辑。
 *
 * <p>本类只做「读 + 摆事实」：工序定义的每个字段都原样搬运（缺失仍是 null），
 * 数据质量问题全部以 warnings 显式抛出。它<b>不</b>推算产能、<b>不</b>补标准工时、
 * <b>不</b>替用户判断路线该不该用——只把「已失效 / 未到生效日 / 工时未维护」这些事实摆出来。
 */
@Service
public class RoutingQueryService {

    private static final List<String> SOURCE_TABLES = List.of(
            "mes_work_order", "mes_routing", "mes_routing_step", "mes_work_report", "mes_dirty_log");

    private final MesReadOnlyRepository repository;

    public RoutingQueryService(MesReadOnlyRepository repository) {
        this.repository = repository;
    }

    public RoutingView.Result getRouting(String rawWorkOrderNo) {
        String workOrderNo = normalize(rawWorkOrderNo);
        if (workOrderNo == null) {
            return new RoutingView.Result(false, null,
                    "workOrderNo 为空。请传入完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。", null);
        }

        Optional<Rows.WorkOrderRow> found = repository.findWorkOrder(workOrderNo);
        if (found.isEmpty()) {
            return new RoutingView.Result(false, workOrderNo,
                    "MES 库中不存在工单号 " + workOrderNo + "。本工具要求完整单号且不支持模糊匹配；"
                            + "请先用 mes_list_work_orders 或 mes_get_work_order 确认单号，不要自行拼接。", null);
        }

        Rows.WorkOrderRow row = found.get();
        if (row.routingId() == null) {
            return new RoutingView.Result(false, workOrderNo,
                    "工单 " + workOrderNo + " 存在，但未关联工艺路线（mes_work_order.routing_id 为 NULL）。"
                            + "没有路线就没有工序清单可返回——这是源数据缺失，不是查询失败，"
                            + "不要据此推断该工单「没有工序」或「已完工」。", null);
        }

        Optional<Rows.RoutingRow> routingOpt = repository.findRouting(row.routingId());
        if (routingOpt.isEmpty()) {
            return new RoutingView.Result(false, workOrderNo,
                    "工单 " + workOrderNo + " 引用的工艺路线 " + row.routingId()
                            + " 在 mes_routing 中不存在，工序口径不可信，本工具不返回任何工序清单。", null);
        }

        List<WorkOrderView.DataQualityWarning> warnings = new ArrayList<>();
        Rows.RoutingRow routing = routingOpt.get();
        List<Rows.RoutingStepRow> steps = repository.listRoutingSteps(routing.routingId());
        List<Rows.ReportRow> reports = repository.listReports(workOrderNo);

        DataQuality.TimeValue planStart = DataQuality.normalizeTime(row.planStartTime());
        DataQuality.TimeValue effectiveFrom = DataQuality.normalizeTime(routing.effectiveFrom());
        DataQuality.TimeValue effectiveTo = DataQuality.normalizeTime(routing.effectiveTo());

        warnIfInferred(planStart, "planStartTime", "工单计划开工时间", warnings);
        warnIfInferred(effectiveFrom, "routing.effectiveFrom", "路线生效时间", warnings);
        warnIfInferred(effectiveTo, "routing.effectiveTo", "路线失效时间", warnings);

        Boolean effectiveAtPlanStart = computeEffectiveAtPlanStart(planStart, effectiveFrom, effectiveTo,
                routing, warnings);

        if ("OBSOLETE".equalsIgnoreCase(routing.status())) {
            warnings.add(DataQuality.warn("STALE_ROUTING", "routing.status",
                    "工单引用的工艺路线 " + routing.routingId() + " " + routing.version() + " 已标记 OBSOLETE"
                            + (routing.effectiveTo() == null ? "" : "（失效于 " + routing.effectiveTo() + "）")
                            + "。按这条路线推工序、工时或产能都会被质疑，引用前必须说明路线已失效。"));
        }
        if (routing.version() == null) {
            warnings.add(DataQuality.warn("MISSING_VALUE", "routing.version",
                    "工艺路线 " + routing.routingId() + " 的版本号为 NULL，无法确认这张工单按哪一版路线执行。"));
        }
        if (steps.isEmpty()) {
            warnings.add(DataQuality.warn("ROUTING_STEPS_MISSING", "mes_routing_step",
                    "工艺路线 " + routing.routingId() + " 下没有任何工序定义（mes_routing_step 查无记录），"
                            + "工序清单为空不是「不需要工序」。"));
        }

        List<RoutingView.Step> stepViews = buildSteps(steps, reports, row.planQuantity(), warnings);
        warnOrphanReports(steps, reports, warnings);
        warnMixedUnits(reports, warnings);

        BigDecimal totalStandard = DataQuality.sumQuantity(
                steps.stream().map(Rows.RoutingStepRow::standardTimeMinutes).toList());
        BigDecimal totalSetup = DataQuality.sumQuantity(
                steps.stream().map(Rows.RoutingStepRow::setupTimeMinutes).toList());
        int inspectionSteps = (int) steps.stream().filter(s -> Boolean.TRUE.equals(s.inspectionPoint())).count();

        List<WorkOrderView.RegisteredIssue> registered = repository.listDirtyLogsByKeys(dirtyKeys(routing, steps))
                .stream()
                .map(RoutingQueryService::toRegisteredIssue)
                .toList();

        RoutingView.Routing detail = new RoutingView.Routing(
                workOrderNo,
                routing.routingId(),
                routing.materialCode(),
                routing.version(),
                routing.status(),
                effectiveFrom.value(), effectiveFrom.rawValue(), effectiveFrom.inferred(),
                effectiveTo.value(), effectiveTo.rawValue(), effectiveTo.inferred(),
                planStart.value(), planStart.rawValue(), planStart.inferred(),
                effectiveAtPlanStart,
                steps.size(),
                totalStandard,
                totalSetup,
                inspectionSteps,
                stepViews,
                warnings,
                registered,
                new WorkOrderView.Source("MES", repository.describeSchema(), SOURCE_TABLES,
                        repository.describeAccount(), OffsetDateTime.now(DataQuality.ZONE).toString()));

        return new RoutingView.Result(true, workOrderNo, null, detail);
    }

    // ------------------------------------------------------------------ 工序

    private List<RoutingView.Step> buildSteps(List<Rows.RoutingStepRow> steps,
                                              List<Rows.ReportRow> reports,
                                              BigDecimal planQuantity,
                                              List<WorkOrderView.DataQualityWarning> warnings) {
        Map<Integer, List<Rows.ReportRow>> byStep = new LinkedHashMap<>();
        for (Rows.RoutingStepRow step : steps) {
            byStep.put(step.stepNo(), new ArrayList<>());
        }
        for (Rows.ReportRow report : reports) {
            if (report.stepNo() != null && byStep.containsKey(report.stepNo())) {
                byStep.get(report.stepNo()).add(report);
            }
        }

        List<RoutingView.Step> views = new ArrayList<>();
        for (Rows.RoutingStepRow step : steps) {
            if (step.standardTimeMinutes() == null) {
                warnings.add(DataQuality.warn("STANDARD_TIME_MISSING", "mes_routing_step." + step.stepNo(),
                        "工序 " + step.stepNo() + "（" + nullToDash(step.operationCode()) + "）的 standard_time_min 为 NULL，"
                                + "本工具不补 0；任何基于标准工时的产能或交期推算都不成立。"));
            }
            if (step.setupTimeMinutes() == null) {
                warnings.add(DataQuality.warn("SETUP_TIME_MISSING", "mes_routing_step." + step.stepNo(),
                        "工序 " + step.stepNo() + " 的 setup_time_min 为 NULL（换型准备工时未维护），"
                                + "单件工时与换型成本的计算都缺一项。"));
            }
            if (step.operationCode() == null || step.operationName() == null) {
                warnings.add(DataQuality.warn("MISSING_VALUE", "mes_routing_step." + step.stepNo(),
                        "工序 " + step.stepNo() + " 的工序编码或工序名称为 NULL，报工与检验记录将无法按名称对齐。"));
            }
            if (step.workCenter() == null) {
                warnings.add(DataQuality.warn("MISSING_VALUE", "mes_routing_step." + step.stepNo(),
                        "工序 " + step.stepNo() + " 的工作中心为 NULL，无法按工作中心汇总工时或产能。"));
            }
            if (step.inspectionPoint() == null) {
                warnings.add(DataQuality.warn("INSPECTION_FLAG_MISSING", "mes_routing_step." + step.stepNo(),
                        "工序 " + step.stepNo() + " 的 is_inspection 为 NULL，无法判断该工序是否应产生检验记录。"));
            }

            List<Rows.ReportRow> stepReports = byStep.getOrDefault(step.stepNo(), List.of());
            BigDecimal reportedQty = DataQuality.sumQuantity(
                    stepReports.stream().map(Rows.ReportRow::reportQuantity).toList());
            String unit = DataQuality.singleUnit(stepReports.stream()
                    .map(r -> DataQuality.normalizeUnit(r.quantityUnit())).toList());

            views.add(new RoutingView.Step(
                    step.stepNo(), step.operationCode(), step.operationName(), step.workCenter(),
                    step.standardTimeMinutes(), step.setupTimeMinutes(), step.inspectionPoint(),
                    stepReports.size(), reportedQty, unit,
                    progressStatus(stepReports, reportedQty, planQuantity)));
        }
        return views;
    }

    /** 与 get_work_order 相同的工序状态口径：无报工=NOT_STARTED；报满=COMPLETED；计划缺失=UNKNOWN。 */
    private static String progressStatus(List<Rows.ReportRow> reports, BigDecimal reportedQty, BigDecimal plan) {
        if (reports.isEmpty()) {
            return "NOT_STARTED";
        }
        if (plan == null) {
            return "UNKNOWN";
        }
        return reportedQty != null && reportedQty.compareTo(plan) >= 0 ? "COMPLETED" : "REPORTED";
    }

    private void warnOrphanReports(List<Rows.RoutingStepRow> steps, List<Rows.ReportRow> reports,
                                   List<WorkOrderView.DataQualityWarning> warnings) {
        if (steps.isEmpty()) {
            return;
        }
        Set<Integer> stepNos = new LinkedHashSet<>();
        steps.forEach(s -> stepNos.add(s.stepNo()));
        List<String> orphan = reports.stream()
                .filter(r -> r.stepNo() == null || !stepNos.contains(r.stepNo()))
                .map(Rows.ReportRow::reportId)
                .toList();
        if (!orphan.isEmpty()) {
            warnings.add(DataQuality.warn("REPORT_STEP_MISSING", "mes_work_report.step_no",
                    "有 " + orphan.size() + " 条报工记录无法归入本路线任何工序（step_no 为 NULL 或不在路线上）："
                            + String.join(", ", orphan) + "。这部分产量未体现在工序级数量里。"));
        }
    }

    private void warnMixedUnits(List<Rows.ReportRow> reports,
                                List<WorkOrderView.DataQualityWarning> warnings) {
        Set<String> units = new LinkedHashSet<>();
        reports.stream().map(r -> DataQuality.normalizeUnit(r.quantityUnit()))
                .filter(u -> u != null && !u.isBlank()).forEach(units::add);
        if (units.size() > 1) {
            warnings.add(DataQuality.warn("UNIT_MIXED", "mes_work_report.qty_unit",
                    "本工单报工出现 " + units.size() + " 种计量单位：" + String.join(" / ", units)
                            + "（件/个/pcs 已归一为 PCS）。跨单位累加没有意义，引用数量前必须先分组。"));
        }
    }

    // -------------------------------------------------------------- 有效期判断

    private Boolean computeEffectiveAtPlanStart(DataQuality.TimeValue planStart,
                                                DataQuality.TimeValue from,
                                                DataQuality.TimeValue to,
                                                Rows.RoutingRow routing,
                                                List<WorkOrderView.DataQualityWarning> warnings) {
        if (planStart.missing() || planStart.unparseable()) {
            warnings.add(DataQuality.warn("EFFECTIVE_CHECK_UNAVAILABLE", "planStartTime",
                    "工单计划开工时间为 NULL 或无法解析，无法判断该工单是否落在路线有效期内，"
                            + "effectiveAtPlanStart 返回 null（表示「无法判断」，不是「有效」也不是「失效」）。"));
            return null;
        }
        if (from.missing() || from.unparseable()) {
            warnings.add(DataQuality.warn("EFFECTIVE_CHECK_UNAVAILABLE", "routing.effectiveFrom",
                    "路线 " + routing.routingId() + " 的生效时间为 NULL 或无法解析，有效期起点不明，"
                            + "effectiveAtPlanStart 返回 null。"));
            return null;
        }
        OffsetDateTime plan = DataQuality.parseTime(planStart.value());
        OffsetDateTime start = DataQuality.parseTime(from.value());
        OffsetDateTime end = to.missing() ? null : DataQuality.parseTime(to.value());
        if (plan == null || start == null) {
            return null;
        }
        if (plan.isBefore(start)) {
            warnings.add(DataQuality.warn("ROUTING_NOT_EFFECTIVE_YET", "routing.effectiveFrom",
                    "工单计划开工时间 " + planStart.value() + " 早于路线生效时间 " + from.value()
                            + "，这张工单按当前路线执行在时间上不成立。"));
            return false;
        }
        if (end != null && !plan.isBefore(end)) {
            warnings.add(DataQuality.warn("ROUTING_EXPIRED", "routing.effectiveTo",
                    "工单计划开工时间 " + planStart.value() + " 晚于路线失效时间 " + to.value()
                            + "，这张工单引用的是已过期路线。"));
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------- 杂项

    private void warnIfInferred(DataQuality.TimeValue value, String field, String label,
                                List<WorkOrderView.DataQualityWarning> warnings) {
        if (value.inferred()) {
            warnings.add(DataQuality.warn("NAIVE_TIMEZONE", field,
                    label + " 原值 " + value.rawValue() + " 不带时区，已按工厂默认 +08:00 归一为 "
                            + value.value() + " 并在响应中标注 inferred=true；该时区是推断值，"
                            + "跨系统比对前建议向源系统确认。"));
        } else if (value.unparseable()) {
            warnings.add(DataQuality.warn("TIME_UNPARSEABLE", field,
                    label + " 原值 " + value.rawValue() + " 无法解析为 ISO8601 时间，已原样返回，"
                            + "本工具不对它做任何时间运算。"));
        }
    }

    private static List<String> dirtyKeys(Rows.RoutingRow routing, List<Rows.RoutingStepRow> steps) {
        List<String> keys = new ArrayList<>();
        keys.add(routing.routingId());
        for (Rows.RoutingStepRow step : steps) {
            if (step.operationCode() != null) {
                keys.add(routing.routingId() + "/" + step.operationCode());
            }
        }
        return keys;
    }

    private static WorkOrderView.RegisteredIssue toRegisteredIssue(Rows.DirtyLogRow row) {
        return new WorkOrderView.RegisteredIssue(row.dirtyId(), row.tableName(), row.fieldName(),
                row.dirtyType(), row.rawValue(), row.expectedBehavior(), row.handlingTask());
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private static String nullToDash(String value) {
        return value == null ? "—" : value;
    }
}
