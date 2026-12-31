package com.starpivot.mcp.mes.service;

import com.starpivot.mcp.mes.dal.MesReadOnlyRepository;
import com.starpivot.mcp.mes.dal.Rows;
import com.starpivot.mcp.mes.dto.ReportView;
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
import java.util.TreeMap;

/**
 * 报工序列的组装逻辑。
 *
 * <p>逐条报工是原始事实，按工序聚合是回答用的口径，两者一起返回。
 * 本类<b>不做</b>：把缺失数量补 0、把「件」换算成「PCS」的倍数、把 PENDING 报工当成已确认、
 * 把跨工序报工累加成产量。
 */
@Service
public class ReportQueryService {

    private static final List<String> SOURCE_TABLES = List.of(
            "mes_work_order", "mes_routing_step", "mes_work_report", "mes_dirty_log");

    private static final String QUANTITY_SEMANTICS =
            "报工按工序记录，同一批实物会依次经过多道工序重复计报，全工序累加无产出意义；"
                    + "实际产出量请看 get_work_order 的 reporting.latestOperationReportedQuantity"
                    + "（最靠后一道已开工工序的累计报工量）。本工具的数量合计只用于工序内对账。";

    private final MesReadOnlyRepository repository;

    public ReportQueryService(MesReadOnlyRepository repository) {
        this.repository = repository;
    }

    public ReportView.Result getReport(String rawWorkOrderNo) {
        String workOrderNo = normalize(rawWorkOrderNo);
        if (workOrderNo == null) {
            return new ReportView.Result(false, null,
                    "workOrderNo 为空。请传入完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。", null);
        }

        Optional<Rows.WorkOrderRow> found = repository.findWorkOrder(workOrderNo);
        if (found.isEmpty()) {
            return new ReportView.Result(false, workOrderNo,
                    "MES 库中不存在工单号 " + workOrderNo + "。本工具要求完整单号且不支持模糊匹配；"
                            + "请先用 mes_list_work_orders 或 mes_get_work_order 确认单号，不要自行拼接。", null);
        }

        Rows.WorkOrderRow row = found.get();
        List<WorkOrderView.DataQualityWarning> warnings = new ArrayList<>();
        List<Rows.ReportRow> reports = repository.listReports(workOrderNo);
        List<Rows.RoutingStepRow> steps = row.routingId() == null
                ? List.of() : repository.listRoutingSteps(row.routingId());

        Map<Integer, Rows.RoutingStepRow> stepIndex = new LinkedHashMap<>();
        steps.forEach(s -> stepIndex.put(s.stepNo(), s));

        if (reports.isEmpty()) {
            warnings.add(DataQuality.warn("REPORT_EMPTY", "mes_work_report",
                    "工单 " + workOrderNo + " 在 mes_work_report 中没有任何报工记录。"
                            + "这表示「尚未报工」，不等于「数量为 0」，也不等于「已完工」。"));
        }

        List<ReportView.ReportEntry> entries = new ArrayList<>();
        Set<String> normalizedUnits = new LinkedHashSet<>();
        List<String> naiveIds = new ArrayList<>();
        List<String> unparseableIds = new ArrayList<>();
        List<String> synonymIds = new ArrayList<>();
        List<String> missingOperatorIds = new ArrayList<>();
        List<String> missingEquipmentIds = new ArrayList<>();
        List<String> missingShiftIds = new ArrayList<>();
        List<String> mismatchIds = new ArrayList<>();
        List<String> pendingIds = new ArrayList<>();
        long missingQuantityCount = 0;

        for (Rows.ReportRow report : reports) {
            DataQuality.TimeValue time = DataQuality.normalizeTime(report.reportTime());
            if (time.inferred()) {
                naiveIds.add(report.reportId());
            } else if (time.unparseable()) {
                unparseableIds.add(report.reportId());
            }

            String unit = DataQuality.normalizeUnit(report.quantityUnit());
            if (unit != null) {
                normalizedUnits.add(unit);
            }
            if (DataQuality.isUnitSynonym(report.quantityUnit(), unit)) {
                synonymIds.add(report.reportId());
            }
            if (report.reportQuantity() == null) {
                missingQuantityCount++;
            }
            if (report.operatorCode() == null) {
                missingOperatorIds.add(report.reportId());
            }
            if (report.equipmentCode() == null) {
                missingEquipmentIds.add(report.reportId());
            }
            if (report.shift() == null) {
                missingShiftIds.add(report.reportId());
            }
            if (report.reportQuantity() != null && report.goodQuantity() != null && report.defectQuantity() != null
                    && report.goodQuantity().add(report.defectQuantity())
                    .compareTo(report.reportQuantity()) != 0) {
                mismatchIds.add(report.reportId());
            }
            boolean pending = DataQuality.isPendingStatus(report.reportStatus());
            if (pending) {
                pendingIds.add(report.reportId());
            }

            Rows.RoutingStepRow step = report.stepNo() == null ? null : stepIndex.get(report.stepNo());
            entries.add(new ReportView.ReportEntry(
                    report.reportId(),
                    report.stepNo(),
                    step == null ? null : step.operationCode(),
                    step == null ? null : step.operationName(),
                    report.reportQuantity(),
                    unit,
                    DataQuality.isUnitSynonym(report.quantityUnit(), unit) ? report.quantityUnit() : null,
                    report.goodQuantity(),
                    report.defectQuantity(),
                    time.value(),
                    time.rawValue(),
                    time.inferred(),
                    report.operatorCode(),
                    report.equipmentCode(),
                    report.shift(),
                    report.reportStatus(),
                    pending));
        }

        List<ReportView.StepAggregate> aggregates = buildAggregates(reports, stepIndex);

        addTimeWarnings(naiveIds, unparseableIds, warnings);
        if (missingQuantityCount > 0) {
            warnings.add(DataQuality.warn("REPORT_QTY_MISSING", "mes_work_report.report_qty",
                    "有 " + missingQuantityCount + " 条报工的 report_qty 为 NULL，这些记录未计入任何数量合计"
                            + "（没有按 0 处理，因此合计可能偏小）。"));
        }
        if (!pendingIds.isEmpty()) {
            warnings.add(DataQuality.warn("REPORT_PENDING_CONFIRMATION", "mes_work_report.report_status",
                    "有 " + pendingIds.size() + " 条报工状态为 PENDING（未确认）：" + String.join(", ", pendingIds)
                            + "。其数量可能后续被调整，作为已确认完成量引用前必须说明。"));
        }
        if (normalizedUnits.size() > 1) {
            warnings.add(DataQuality.warn("UNIT_MIXED", "mes_work_report.qty_unit",
                    "本工单报工出现 " + normalizedUnits.size() + " 种计量单位：" + String.join(" / ", normalizedUnits)
                            + "（件/个/pcs 已归一为 PCS）。跨单位相加没有意义，引用合计前必须先分组。"));
        }
        if (!synonymIds.isEmpty()) {
            warnings.add(DataQuality.warn("UNIT_SYNONYM_NORMALIZED", "mes_work_report.qty_unit",
                    "有 " + synonymIds.size() + " 条报工的单位写法是「件/个/pcs」而非 PCS："
                            + String.join(", ", synonymIds) + "。本工具已归一为 PCS，归一前的原值见各条的 "
                            + "quantityUnitRaw；数值本身未做任何换算。"));
        }
        if (!mismatchIds.isEmpty()) {
            warnings.add(DataQuality.warn("QTY_SUM_MISMATCH", "mes_work_report.good_qty+defect_qty",
                    "有 " + mismatchIds.size() + " 条报工的 good_qty + defect_qty ≠ report_qty："
                            + String.join(", ", mismatchIds) + "。差值是源数据冲突，本工具不补齐、不推算，"
                            + "引用完工或良率前必须先说明这条冲突。"));
        }
        addMissingWarnings(missingOperatorIds, missingEquipmentIds, missingShiftIds, warnings);
        addOrphanWarning(reports, stepIndex, warnings);

        // 首末报工时间取自归一后的值，保证同一字段永远是带时区的 ISO8601。
        String first = entries.stream().map(ReportView.ReportEntry::reportTime)
                .filter(t -> t != null && !t.isBlank())
                .min(DataQuality::compareTime).orElse(null);
        String last = entries.stream().map(ReportView.ReportEntry::reportTime)
                .filter(t -> t != null && !t.isBlank())
                .max(DataQuality::compareTime).orElse(null);

        List<WorkOrderView.RegisteredIssue> registered = repository.listDirtyLogsByKeys(
                        reports.stream().map(Rows.ReportRow::reportId).toList())
                .stream()
                .map(ReportQueryService::toRegisteredIssue)
                .toList();

        ReportView.Report detail = new ReportView.Report(
                workOrderNo,
                row.routingId(),
                reports.size(),
                (int) reports.stream().filter(r -> r.stepNo() != null).map(Rows.ReportRow::stepNo).distinct().count(),
                first,
                last,
                QUANTITY_SEMANTICS,
                aggregates,
                entries,
                warnings,
                registered,
                new WorkOrderView.Source("MES", repository.describeSchema(), SOURCE_TABLES,
                        repository.describeAccount(), OffsetDateTime.now(DataQuality.ZONE).toString()));

        return new ReportView.Result(true, workOrderNo, null, detail);
    }

    // ------------------------------------------------------------------ 聚合

    private List<ReportView.StepAggregate> buildAggregates(List<Rows.ReportRow> reports,
                                                           Map<Integer, Rows.RoutingStepRow> stepIndex) {
        TreeMap<Integer, List<Rows.ReportRow>> byStep = new TreeMap<>();
        List<Rows.ReportRow> withoutStep = new ArrayList<>();
        for (Rows.ReportRow report : reports) {
            if (report.stepNo() == null) {
                withoutStep.add(report);
            } else {
                byStep.computeIfAbsent(report.stepNo(), k -> new ArrayList<>()).add(report);
            }
        }

        List<ReportView.StepAggregate> aggregates = new ArrayList<>();
        for (Map.Entry<Integer, List<Rows.ReportRow>> entry : byStep.entrySet()) {
            aggregates.add(aggregate(entry.getKey(), stepIndex.get(entry.getKey()), entry.getValue()));
        }
        if (!withoutStep.isEmpty()) {
            // step_no 为 NULL 的记录单独成组（stepNo 用 -1 表示），不并入任何工序。
            aggregates.add(aggregate(-1, null, withoutStep));
        }
        return aggregates;
    }

    private ReportView.StepAggregate aggregate(Integer stepNo, Rows.RoutingStepRow step,
                                               List<Rows.ReportRow> reports) {
        BigDecimal reported = DataQuality.sumQuantity(
                reports.stream().map(Rows.ReportRow::reportQuantity).toList());
        BigDecimal good = DataQuality.sumQuantity(reports.stream().map(Rows.ReportRow::goodQuantity).toList());
        BigDecimal defect = DataQuality.sumQuantity(reports.stream().map(Rows.ReportRow::defectQuantity).toList());
        String unit = DataQuality.singleUnit(reports.stream()
                .map(r -> DataQuality.normalizeUnit(r.quantityUnit())).toList());
        int missingQty = (int) reports.stream().filter(r -> r.reportQuantity() == null).count();

        String first = reports.stream().map(r -> DataQuality.normalizeTime(r.reportTime()).value())
                .filter(t -> t != null && !t.isBlank()).min(DataQuality::compareTime).orElse(null);
        String last = reports.stream().map(r -> DataQuality.normalizeTime(r.reportTime()).value())
                .filter(t -> t != null && !t.isBlank()).max(DataQuality::compareTime).orElse(null);

        return new ReportView.StepAggregate(
                stepNo,
                step == null ? null : step.operationCode(),
                step == null ? null : step.operationName(),
                reports.size(),
                reported,
                unit,
                good,
                defect,
                missingQty,
                first,
                last);
    }

    // ------------------------------------------------------------------ 告警

    private void addTimeWarnings(List<String> naiveIds, List<String> unparseableIds,
                                 List<WorkOrderView.DataQualityWarning> warnings) {
        if (!naiveIds.isEmpty()) {
            warnings.add(DataQuality.warn("NAIVE_TIMEZONE", "mes_work_report.report_time",
                    "有 " + naiveIds.size() + " 条报工时间不带时区：" + String.join(", ", naiveIds)
                            + "。这些时间已按工厂默认 +08:00 归一为带时区的 ISO8601，"
                            + "推断前的原值见各条的 reportTimeRaw 且 reportTimeInferred=true——"
                            + "该时区是推断值，不是源系统声明。"));
        }
        if (!unparseableIds.isEmpty()) {
            warnings.add(DataQuality.warn("TIME_UNPARSEABLE", "mes_work_report.report_time",
                    "有 " + unparseableIds.size() + " 条报工时间无法解析为 ISO8601：" + String.join(", ", unparseableIds)
                            + "。这些值已原样返回，不能参与任何时间运算。"));
        }
    }

    private void addMissingWarnings(List<String> operatorIds, List<String> equipmentIds, List<String> shiftIds,
                                    List<WorkOrderView.DataQualityWarning> warnings) {
        if (!operatorIds.isEmpty()) {
            warnings.add(DataQuality.warn("MISSING_VALUE", "mes_work_report.operator_code",
                    "有 " + operatorIds.size() + " 条报工未记录操作工（operator_code 为 NULL）："
                            + String.join(", ", operatorIds) + "。缺失表示「源系统未记录」，"
                            + "不能推断为「无人操作」或「由他人代录」。"));
        }
        if (!equipmentIds.isEmpty()) {
            warnings.add(DataQuality.warn("MISSING_VALUE", "mes_work_report.equipment_code",
                    "有 " + equipmentIds.size() + " 条报工未记录设备/工位（equipment_code 为 NULL）："
                            + String.join(", ", equipmentIds) + "，无法按设备汇总产出。"));
        }
        if (!shiftIds.isEmpty()) {
            warnings.add(DataQuality.warn("MISSING_VALUE", "mes_work_report.shift",
                    "有 " + shiftIds.size() + " 条报工未记录班次（shift 为 NULL）："
                            + String.join(", ", shiftIds) + "，无法做班次对比。"));
        }
    }

    private void addOrphanWarning(List<Rows.ReportRow> reports, Map<Integer, Rows.RoutingStepRow> stepIndex,
                                  List<WorkOrderView.DataQualityWarning> warnings) {
        List<String> orphan = reports.stream()
                .filter(r -> r.stepNo() != null && !stepIndex.containsKey(r.stepNo()))
                .map(Rows.ReportRow::reportId)
                .toList();
        if (!orphan.isEmpty()) {
            warnings.add(DataQuality.warn("REPORT_STEP_MISSING", "mes_work_report.step_no",
                    "有 " + orphan.size() + " 条报工的工序号不在本工单路线上：" + String.join(", ", orphan)
                            + "。这些记录在 stepAggregates 里仍单独列出，但对应的工序名称无法解析。"));
        }
    }

    // ------------------------------------------------------------------- 杂项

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
}
