package com.starpivot.mcp.mes.service;

import com.starpivot.mcp.mes.dal.MesReadOnlyRepository;
import com.starpivot.mcp.mes.dal.Rows;
import com.starpivot.mcp.mes.dto.WorkOrderView;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 工单查询的领域组装逻辑。
 *
 * <p>本类只做三件事：读、聚合、把数据质量问题显式暴露出来。
 * <b>绝不做</b>：补默认值、单位换算、时间重写、状态推断修正。
 */
@Service
public class WorkOrderQueryService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Set<String> PENDING_DISPOSITIONS = Set.of("PENDING", "待处理");
    private static final Set<String> PENDING_REPORT_STATUS = Set.of("PENDING", "待确认");

    private static final String QUANTITY_SEMANTICS =
            "报工按工序记录，同一批实物会依次经过多道工序重复计报，全工序累加无产出意义；"
                    + "实际产出量请以 latestOperationReportedQuantity（最靠后一道已开工工序的累计报工量）为准。";

    private static final List<String> SOURCE_TABLES = List.of(
            "mes_work_order", "mes_routing", "mes_routing_step",
            "mes_work_report", "mes_defect_record", "mes_dirty_log", "mock_key_contract");

    private final MesReadOnlyRepository repository;

    public WorkOrderQueryService(MesReadOnlyRepository repository) {
        this.repository = repository;
    }

    // ------------------------------------------------------------------ 入口

    public WorkOrderView.Result getWorkOrder(String rawWorkOrderNo) {
        String workOrderNo = normalize(rawWorkOrderNo);
        if (workOrderNo == null) {
            return new WorkOrderView.Result(false, null,
                    "workOrderNo 为空。请传入完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。", null);
        }

        Optional<Rows.WorkOrderRow> found = repository.findWorkOrder(workOrderNo);
        if (found.isEmpty()) {
            return new WorkOrderView.Result(false, workOrderNo,
                    "MES 库中不存在工单号 " + workOrderNo + "。本工具要求完整单号且不支持模糊匹配；"
                            + "若只有日期或物料，请改调 mes_list_work_orders 先取到完整单号，不要自行拼接。", null);
        }

        Rows.WorkOrderRow row = found.get();
        List<WorkOrderView.DataQualityWarning> warnings = new ArrayList<>();

        WorkOrderView.Routing routing = buildRouting(row, warnings);
        List<Rows.RoutingStepRow> steps = repository.listRoutingSteps(row.routingId());
        List<Rows.ReportRow> reports = repository.listReports(workOrderNo);
        List<Rows.DefectRow> defects = repository.listDefects(workOrderNo);

        WorkOrderView.Progress progress = buildProgress(row, steps, reports, warnings);
        WorkOrderView.Reporting reporting = buildReporting(reports, warnings);
        WorkOrderView.Defects defectView = buildDefects(defects, warnings);

        // 需求要求返回「完工数量」，但 mes_work_order 没有这一列。
        // 只能由报工聚合派生：取最靠后一道已开工工序的累计报工量，并把口径写进返回值，
        // 避免下游把它当成源表字段。
        BigDecimal completedQuantity = reporting.latestOperationReportedQuantity();
        String completedQuantityBasis = reporting.latestReportedStepNo() == null ? null
                : "派生值（非源表字段）：取 step_no=" + reporting.latestReportedStepNo()
                  + " 这道最靠后已开工工序的累计报工量；mes_work_order 本身无完工数量列。";

        collectWorkOrderLevelWarnings(row, routing, steps, reports, defects, warnings);
        List<WorkOrderView.RegisteredIssue> registered = repository.listDirtyLogs(workOrderNo).stream()
                .map(WorkOrderQueryService::toRegisteredIssue)
                .toList();

        WorkOrderView.Detail detail = new WorkOrderView.Detail(
                row.workOrderNo(),
                row.salesOrderNo(),
                row.materialCode(),
                row.materialDescription(),
                row.planQuantity(),
                row.quantityUnit(),
                row.status(),
                row.lineCode(),
                row.priority(),
                row.remark(),
                row.planStartTime(),
                row.planEndTime(),
                row.actualStartTime(),
                row.actualEndTime(),
                completedQuantity,
                completedQuantityBasis,
                routing,
                progress,
                reporting,
                defectView,
                warnings,
                registered,
                new WorkOrderView.Source("MES", repository.describeSchema(), SOURCE_TABLES,
                        repository.describeAccount(), OffsetDateTime.now(ZONE).toString()));

        return new WorkOrderView.Result(true, workOrderNo, null, detail);
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        // 工单号在 MES 中大小写无意义，统一按大写查询；除此之外不做任何改写。
        return trimmed.toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------- 工艺路线

    private WorkOrderView.Routing buildRouting(Rows.WorkOrderRow row,
                                               List<WorkOrderView.DataQualityWarning> warnings) {
        if (row.routingId() == null) {
            warnings.add(warn("MISSING_ROUTING", "routingId",
                    "工单未关联工艺路线（routing_id 为 NULL），无法判断工序构成，progress 为空。"));
            return null;
        }
        Optional<Rows.RoutingRow> routingRow = repository.findRouting(row.routingId());
        if (routingRow.isEmpty()) {
            warnings.add(warn("MISSING_ROUTING", "routingId",
                    "工单引用的工艺路线 " + row.routingId() + " 在 mes_routing 中不存在，工序口径不可信。"));
            return null;
        }
        Rows.RoutingRow r = routingRow.get();
        Boolean effectiveAtPlanStart = computeEffectiveAtPlanStart(r, row.planStartTime(), warnings);
        if ("OBSOLETE".equalsIgnoreCase(r.status())) {
            warnings.add(warn("STALE_ROUTING", "routing.status",
                    "工单引用的工艺路线 " + r.routingId() + " " + r.version() + " 已标记 OBSOLETE"
                            + (r.effectiveTo() == null ? "" : "（失效于 " + r.effectiveTo() + "）")
                            + "，按路线推工序与工时会被质疑，回答时必须说明该路线已失效。"));
        }
        return new WorkOrderView.Routing(r.routingId(), r.materialCode(), r.version(), r.status(),
                r.effectiveFrom(), r.effectiveTo(), effectiveAtPlanStart);
    }

    /**
     * 计划开工时点是否落在路线有效期内。任何一侧时间无法解析时返回 null，
     * 表示「无法判断」而不是「未生效」。
     */
    private Boolean computeEffectiveAtPlanStart(Rows.RoutingRow routing, String planStartTime,
                                                List<WorkOrderView.DataQualityWarning> warnings) {
        OffsetDateTime planStart = parseTime(planStartTime);
        if (planStartTime != null && !hasExplicitOffset(planStartTime)) {
            warnings.add(warn("NAIVE_TIMEZONE", "planStartTime",
                    "计划开工时间原值 \"" + planStartTime + "\" 不是带时区的 ISO8601，"
                            + "无法与路线有效期比较，effectiveAtPlanStart 返回 null。该值不能直接用于时长计算。"));
            return null;
        }
        if (planStart == null) {
            return null;
        }
        OffsetDateTime from = parseTime(routing.effectiveFrom());
        OffsetDateTime to = parseTime(routing.effectiveTo());
        boolean rangeNaive = (routing.effectiveFrom() != null && !hasExplicitOffset(routing.effectiveFrom()))
                || (routing.effectiveTo() != null && !hasExplicitOffset(routing.effectiveTo()));
        if (routing.effectiveFrom() == null || from == null || rangeNaive) {
            warnings.add(warn("NAIVE_TIMEZONE", "routing.effectiveFrom",
                    "路线有效期原值不是带时区的 ISO8601（from=" + routing.effectiveFrom()
                            + ", to=" + routing.effectiveTo() + "），无法判断计划开工时点是否在有效期内。"));
            return null;
        }
        if (planStart.isBefore(from)) {
            return false;
        }
        return to == null || planStart.isBefore(to);
    }

    // --------------------------------------------------------------- 工序进度

    private WorkOrderView.Progress buildProgress(Rows.WorkOrderRow row,
                                                 List<Rows.RoutingStepRow> steps,
                                                 List<Rows.ReportRow> reports,
                                                 List<WorkOrderView.DataQualityWarning> warnings) {
        Map<Integer, List<Rows.ReportRow>> byStep = new LinkedHashMap<>();
        for (Rows.RoutingStepRow step : steps) {
            byStep.put(step.stepNo(), new ArrayList<>());
        }
        List<String> orphanReports = new ArrayList<>();
        for (Rows.ReportRow report : reports) {
            Integer stepNo = report.stepNo();
            if (stepNo == null) {
                orphanReports.add(report.reportId());
                continue;
            }
            List<Rows.ReportRow> bucket = byStep.get(stepNo);
            if (bucket == null) {
                orphanReports.add(report.reportId());
                continue;
            }
            bucket.add(report);
        }
        if (!orphanReports.isEmpty()) {
            warnings.add(warn("REPORT_STEP_MISSING", "mes_work_report.step_no",
                    "有 " + orphanReports.size() + " 条报工记录无法归入任何工序（step_no 为 NULL 或不在路线上）："
                            + String.join(", ", orphanReports) + "。这部分数量未计入工序进度。"));
        }

        List<WorkOrderView.OperationProgress> operations = new ArrayList<>();
        int reportedOps = 0;
        int completedOps = 0;
        Integer currentStepNo = null;
        String currentCode = null;
        String currentName = null;

        BigDecimal plan = row.planQuantity();
        for (Rows.RoutingStepRow step : steps) {
            List<Rows.ReportRow> stepReports = byStep.getOrDefault(step.stepNo(), List.of());
            BigDecimal reportedQty = sumQuantity(stepReports.stream().map(Rows.ReportRow::reportQuantity).toList());
            BigDecimal goodQty = sumQuantity(stepReports.stream().map(Rows.ReportRow::goodQuantity).toList());
            BigDecimal defectQty = sumQuantity(stepReports.stream().map(Rows.ReportRow::defectQuantity).toList());
            String unit = singleUnit(stepReports.stream().map(Rows.ReportRow::quantityUnit).toList());

            String progressStatus;
            if (stepReports.isEmpty()) {
                progressStatus = "NOT_STARTED";
            } else if (plan != null && reportedQty != null && reportedQty.compareTo(plan) >= 0) {
                progressStatus = "COMPLETED";
            } else if (plan == null) {
                progressStatus = "UNKNOWN";
            } else {
                progressStatus = "REPORTED";
            }

            if (!stepReports.isEmpty()) {
                reportedOps++;
            }
            if ("COMPLETED".equals(progressStatus)) {
                completedOps++;
            }
            if (currentStepNo == null && !"COMPLETED".equals(progressStatus)) {
                currentStepNo = step.stepNo();
                currentCode = step.operationCode();
                currentName = step.operationName();
            }

            operations.add(new WorkOrderView.OperationProgress(
                    step.stepNo(), step.operationCode(), step.operationName(), step.workCenter(),
                    step.inspectionPoint(),
                    reportedQty, unit, goodQty, defectQty, stepReports.size(),
                    earliest(stepReports), latest(stepReports),
                    progressStatus));
        }

        Double ratio = steps.isEmpty() ? null
                : BigDecimal.valueOf(completedOps)
                        .divide(BigDecimal.valueOf(steps.size()), 4, RoundingMode.HALF_UP)
                        .doubleValue();

        return new WorkOrderView.Progress(steps.size(), reportedOps, completedOps, ratio,
                currentStepNo, currentCode, currentName, operations);
    }

    // --------------------------------------------------------------- 报工汇总

    private WorkOrderView.Reporting buildReporting(List<Rows.ReportRow> reports,
                                                   List<WorkOrderView.DataQualityWarning> warnings) {
        if (reports.isEmpty()) {
            return new WorkOrderView.Reporting(0, 0, null, null, List.of(), null, null, QUANTITY_SEMANTICS);
        }

        // 以「最靠后的已开工工序」的累计报工量代表产出，避免跨工序重复累加。
        TreeMap<Integer, List<Rows.ReportRow>> byStep = new TreeMap<>();
        for (Rows.ReportRow report : reports) {
            if (report.stepNo() != null) {
                byStep.computeIfAbsent(report.stepNo(), k -> new ArrayList<>()).add(report);
            }
        }
        Integer latestStepNo = byStep.isEmpty() ? null : byStep.lastKey();
        BigDecimal latestQty = latestStepNo == null ? null
                : sumQuantity(byStep.get(latestStepNo).stream().map(Rows.ReportRow::reportQuantity).toList());

        long missingQtyCount = reports.stream().filter(r -> r.reportQuantity() == null).count();
        if (missingQtyCount > 0) {
            warnings.add(warn("REPORT_QTY_MISSING", "mes_work_report.report_qty",
                    "有 " + missingQtyCount + " 条报工的 report_qty 为 NULL，"
                            + "这些记录未计入任何数量合计（没有按 0 处理，合计因此可能偏小）。"));
        }

        long pending = reports.stream()
                .filter(r -> r.reportStatus() != null
                        && PENDING_REPORT_STATUS.contains(r.reportStatus().toUpperCase(Locale.ROOT)))
                .count();
        if (pending > 0) {
            warnings.add(warn("REPORT_PENDING_CONFIRMATION", "mes_work_report.report_status",
                    "有 " + pending + " 条报工状态为 PENDING（未确认），其数量可能后续被调整，作为已完成量引用前需说明。"));
        }

        Set<String> units = new LinkedHashSet<>();
        reports.stream().map(Rows.ReportRow::quantityUnit).filter(u -> u != null && !u.isBlank()).forEach(units::add);
        if (units.size() > 1) {
            warnings.add(warn("UNIT_MIXED", "mes_work_report.qty_unit",
                    "本工单报工出现 " + units.size() + " 种计量单位：" + String.join(" / ", units)
                            + "。直接相加会得到无意义的数字，引用前必须先按单位分组。"));
        }

        List<String> naiveReportIds = reports.stream()
                .filter(r -> r.reportTime() != null && !hasExplicitOffset(r.reportTime()))
                .map(Rows.ReportRow::reportId)
                .toList();
        if (!naiveReportIds.isEmpty()) {
            warnings.add(warn("NAIVE_TIMEZONE", "mes_work_report.report_time",
                    "有 " + naiveReportIds.size() + " 条报工时间不带时区或格式非 ISO8601（"
                            + String.join(", ", naiveReportIds) + "），已按原样返回；"
                            + "这些时间在计算节拍、停机时长或与其它系统比对前，必须先补 +08:00。"));
        }

        return new WorkOrderView.Reporting(
                reports.size(),
                byStep.size(),
                latestQty,
                latestStepNo,
                List.copyOf(units),
                earliest(reports),
                latest(reports),
                QUANTITY_SEMANTICS);
    }

    // ----------------------------------------------------------------- 不良

    private WorkOrderView.Defects buildDefects(List<Rows.DefectRow> defects,
                                               List<WorkOrderView.DataQualityWarning> warnings) {
        if (defects.isEmpty()) {
            return new WorkOrderView.Defects(0, null, null, 0, List.of(), List.of());
        }
        BigDecimal total = sumQuantity(defects.stream().map(Rows.DefectRow::defectQuantity).toList());
        Set<String> units = new LinkedHashSet<>();
        defects.stream().map(Rows.DefectRow::quantityUnit).filter(u -> u != null && !u.isBlank()).forEach(units::add);
        if (units.size() > 1) {
            warnings.add(warn("UNIT_MIXED", "mes_defect_record.qty_unit",
                    "不良记录出现 " + units.size() + " 种计量单位：" + String.join(" / ", units) + "，不良数量合计不可直接相加。"));
        }

        Set<String> dispositions = new LinkedHashSet<>();
        defects.stream().map(Rows.DefectRow::disposition).filter(d -> d != null && !d.isBlank()).forEach(dispositions::add);
        int pendingDisposition = (int) defects.stream()
                .filter(d -> d.disposition() != null && PENDING_DISPOSITIONS.contains(d.disposition().toUpperCase(Locale.ROOT)))
                .count();
        if (pendingDisposition > 0) {
            warnings.add(warn("DISPOSITION_PENDING", "mes_defect_record.disposition",
                    "有 " + pendingDisposition + " 条不良尚未给出处置结论（disposition=PENDING），"
                            + "这些不良是否计入报废/返工尚未确定。"));
        }
        if (dispositions.stream().anyMatch(d -> !d.matches("^[A-Za-z_]+$"))) {
            warnings.add(warn("ZH_EN_MIXED", "mes_defect_record.disposition",
                    "处置结论中英文混用（" + String.join(" / ", dispositions) + "），聚合时需先归一。"));
        }

        Set<String> codes = new LinkedHashSet<>();
        defects.stream().map(Rows.DefectRow::defectCode).filter(c -> c != null).forEach(codes::add);

        return new WorkOrderView.Defects(defects.size(), total,
                units.size() == 1 ? units.iterator().next() : null,
                pendingDisposition,
                List.copyOf(dispositions),
                List.copyOf(codes));
    }

    // ------------------------------------------------------- 工单级一致性校验

    private void collectWorkOrderLevelWarnings(Rows.WorkOrderRow row,
                                               WorkOrderView.Routing routing,
                                               List<Rows.RoutingStepRow> steps,
                                               List<Rows.ReportRow> reports,
                                               List<Rows.DefectRow> defects,
                                               List<WorkOrderView.DataQualityWarning> warnings) {
        if (row.planQuantity() == null) {
            warnings.add(warn("MISSING_VALUE", "planQuantity",
                    "计划数量为 NULL（qty_unit=" + row.quantityUnit() + "），无法判断完成率；"
                            + "本工具不会用 0 代替，operationCompletionRatio 相关推断一律不可用。"));
        }
        if (row.quantityUnit() == null) {
            warnings.add(warn("MISSING_VALUE", "quantityUnit",
                    "计量单位为 NULL，任何数量都不能直接报给用户而不加说明。"));
        }
        if (row.status() == null) {
            warnings.add(warn("MISSING_VALUE", "status", "工单状态为 NULL，无法判断工单处于哪个阶段。"));
        }
        if (row.routingId() != null && steps.isEmpty()) {
            warnings.add(warn("ROUTING_STEPS_MISSING", "mes_routing_step",
                    "工艺路线 " + row.routingId() + " 下没有任何工序定义，progress.operations 为空。"));
        }

        for (String field : List.of("planStartTime", "planEndTime", "actualStartTime", "actualEndTime")) {
            String raw = switch (field) {
                case "planStartTime" -> row.planStartTime();
                case "planEndTime" -> row.planEndTime();
                case "actualStartTime" -> row.actualStartTime();
                default -> row.actualEndTime();
            };
            if (raw != null && !hasExplicitOffset(raw)) {
                boolean already = warnings.stream()
                        .anyMatch(w -> "NAIVE_TIMEZONE".equals(w.code()) && field.equals(w.field()));
                if (!already) {
                    warnings.add(warn("NAIVE_TIMEZONE", field,
                            "时间原值 \"" + raw + "\" 不带时区（或格式非 ISO8601），已按原样返回；"
                                    + "与其它时间做差或跨系统比对前，必须补上 +08:00 再计算。"));
                }
            }
        }

        if ("CLOSED".equalsIgnoreCase(row.status()) && row.actualEndTime() == null) {
            warnings.add(warn("MISSING_VALUE", "actualEndTime",
                    "工单状态已是 CLOSED，但实际完工时间为 NULL，说明完工环节未回填，不能据此计算实际周期。"));
        }
        if (("CREATED".equalsIgnoreCase(row.status()) || "RELEASED".equalsIgnoreCase(row.status()))
                && row.actualStartTime() != null) {
            warnings.add(warn("STATUS_CONFLICT", "status",
                    "工单状态为 " + row.status() + " 却已有实际开工时间 " + row.actualStartTime()
                            + "，状态与现场事实矛盾，引用状态前需人工确认。"));
        }
        if (!reports.isEmpty() && ("CREATED".equalsIgnoreCase(row.status()) || "RELEASED".equalsIgnoreCase(row.status()))) {
            warnings.add(warn("STATUS_CONFLICT", "status",
                    "工单状态为 " + row.status() + " 但已存在 " + reports.size() + " 条报工记录，状态明显滞后于现场。"));
        }

        // 逐条报工：良品 + 不良 是否等于报工总量
        for (Rows.ReportRow report : reports) {
            if (report.reportQuantity() == null || report.goodQuantity() == null || report.defectQuantity() == null) {
                continue;
            }
            if (report.goodQuantity().add(report.defectQuantity()).compareTo(report.reportQuantity()) != 0) {
                warnings.add(warn("QTY_SUM_MISMATCH", "mes_work_report." + report.reportId(),
                        "报工 " + report.reportId() + " 的 good_qty(" + report.goodQuantity().toPlainString()
                                + ") + defect_qty(" + report.defectQuantity().toPlainString()
                                + ") ≠ report_qty(" + report.reportQuantity().toPlainString() + ")。"));
            }
        }

        detectDualMaterialCode(row.materialCode(), warnings);
    }

    /**
     * 双编码检测：物料号去掉尾部字母后，若在物料契约表中存在同名基码，说明同一物料被两个编码同时使用。
     */
    private void detectDualMaterialCode(String materialCode,
                                        List<WorkOrderView.DataQualityWarning> warnings) {
        if (materialCode == null || materialCode.length() < 2) {
            return;
        }
        char last = materialCode.charAt(materialCode.length() - 1);
        if (last < 'A' || last > 'Z') {
            return;
        }
        String base = materialCode.substring(0, materialCode.length() - 1);
        if (repository.listContractMaterialCodes().stream().anyMatch(base::equals)) {
            warnings.add(warn("DUAL_CODE", "materialCode",
                    "物料编码 " + materialCode + " 与其基码 " + base + " 在物料契约表中同时存在，"
                            + "属同一物料双编码；跨系统按编码关联时需两个都匹配，否则会漏单。"));
        }
    }

    // ------------------------------------------------------------- 时间与数值

    /**
     * 原值是否自带时区偏移（+08:00 / Z）。这是判定「裸时间」的唯一依据——
     * 不能用「能不能解析」来判断，因为解析器会把裸时间按 +08 兜底解释。
     */
    private static boolean hasExplicitOffset(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return false;
        }
        try {
            OffsetDateTime.parse(value);
            return true;
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    /** 解析带时区或裸时间；裸时间按 Asia/Shanghai 解释。无法解析返回 null（不猜）。 */
    private static OffsetDateTime parseTime(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException ignored) {
            // 继续尝试无时区格式
        }
        try {
            return LocalDateTime.parse(value.replace(' ', 'T')).atZone(ZONE).toOffsetDateTime();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String earliest(List<Rows.ReportRow> reports) {
        return reports.stream().map(Rows.ReportRow::reportTime)
                .filter(t -> t != null && !t.isBlank())
                .min(WorkOrderQueryService::compareTime)
                .orElse(null);
    }

    private static String latest(List<Rows.ReportRow> reports) {
        return reports.stream().map(Rows.ReportRow::reportTime)
                .filter(t -> t != null && !t.isBlank())
                .max(WorkOrderQueryService::compareTime)
                .orElse(null);
    }

    /** 能解析就按时刻比，解析不了退回字符串比较；原值原样返回，不重写格式。 */
    private static int compareTime(String a, String b) {
        OffsetDateTime ta = parseTime(a);
        OffsetDateTime tb = parseTime(b);
        if (ta != null && tb != null) {
            return ta.compareTo(tb);
        }
        return a.compareTo(b);
    }

    /** 全部为 NULL 时返回 null（不返回 0）。部分为 NULL 时只累加非空值。 */
    private static BigDecimal sumQuantity(List<BigDecimal> values) {
        BigDecimal total = null;
        for (BigDecimal value : values) {
            if (value == null) {
                continue;
            }
            total = total == null ? value : total.add(value);
        }
        return total;
    }

    private static String singleUnit(List<String> units) {
        Set<String> distinct = new LinkedHashSet<>();
        units.stream().filter(u -> u != null && !u.isBlank()).forEach(distinct::add);
        return distinct.size() == 1 ? distinct.iterator().next() : null;
    }

    private static WorkOrderView.DataQualityWarning warn(String code, String field, String detail) {
        return new WorkOrderView.DataQualityWarning(code, field, detail);
    }

    private static WorkOrderView.RegisteredIssue toRegisteredIssue(Rows.DirtyLogRow row) {
        return new WorkOrderView.RegisteredIssue(row.dirtyId(), row.tableName(), row.fieldName(),
                row.dirtyType(), row.rawValue(), row.expectedBehavior(), row.handlingTask());
    }

}
