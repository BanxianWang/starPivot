package com.starpivot.mcp.composite.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.mcp.composite.client.SourceClient;
import com.starpivot.mcp.composite.client.SourceRegistry;
import com.starpivot.mcp.composite.client.SourceUnavailableException;
import com.starpivot.mcp.composite.dto.CompositeCommonView.CallBudget;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Conflict;
import com.starpivot.mcp.composite.dto.CompositeCommonView.SourceCall;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;
import com.starpivot.mcp.composite.dto.CompositeQualityView;
import com.starpivot.mcp.composite.dto.KittingView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import static com.starpivot.mcp.composite.service.JsonSupport.collectRegisteredIssues;
import static com.starpivot.mcp.composite.service.JsonSupport.collectWarnings;
import static com.starpivot.mcp.composite.service.JsonSupport.decimal;
import static com.starpivot.mcp.composite.service.JsonSupport.norm;
import static com.starpivot.mcp.composite.service.JsonSupport.nz;
import static com.starpivot.mcp.composite.service.JsonSupport.plain;
import static com.starpivot.mcp.composite.service.JsonSupport.qtyUnit;
import static com.starpivot.mcp.composite.service.JsonSupport.qtyValue;
import static com.starpivot.mcp.composite.service.JsonSupport.text;
import static com.starpivot.mcp.composite.service.JsonSupport.timeValue;

/**
 * 工单质量视图：把 S2「做到哪道工序、有没有不良」与质量复盘所需的事实一次对齐（FR-23 / T20）。
 *
 * <p>取数链：MES 工单抬头与进度 → 工艺路线 → 报工序列 → MES 不良 → QMS 制程检验与不良 → NCR/CAPA
 * → 关联批次的来料检验 → ERP 物料。不良按「工序 × 不良代码」对齐成行，MES 与 QMS 两侧数量并列，
 * 不一致时标冲突，不合并、不裁决。
 */
@Service
public class WorkOrderQualityService {

    private static final Logger log = LoggerFactory.getLogger(WorkOrderQualityService.class);

    private static final int MAX_INSPECTED_BATCHES = 6;

    private static final java.util.regex.Pattern WORK_ORDER_NO =
            java.util.regex.Pattern.compile("^WO-\\d{8}-\\d{3}$");

    private static final String CALIBER = "口径：当前工序取「已报工的最大工序号」，工单 progress.currentStepNo 指向的是"
            + "下一道待开工工序，必须单独说明「下一道未开工」，不能当作当前工序；完成比例 = 该工序累计报工 ÷ 计划数量；"
            + "MES 不良登记表与 QMS 制程不良是两套口径，数量并列不合并；处置 PENDING 不归入报废/返工；"
            + "缺失一律 null（不补 0），同一事实多来源不一致时并列并标冲突。";

    private static final String JOIN_NOTE = "跨系统 join 已在服务端完成（工单号 / 批次号 / 工序号 / 不良代码为连接键），"
            + "模型只需按 steps / reportRows / defectRows / inspectionRows 转述，不得自行再拼一次 join。";

    private final SourceRegistry registry;

    public WorkOrderQualityService(SourceRegistry registry) {
        this.registry = registry;
    }

    public CompositeQualityView.Result getWorkOrderQuality(String workOrderNoRaw, boolean includeRouting) {
        Map<String, Map<String, Long>> counterBefore = registry.countersSnapshot();
        List<SourceCall> sourceCalls = Collections.synchronizedList(new ArrayList<>());
        List<Warning> warnings = Collections.synchronizedList(new ArrayList<>());
        List<Conflict> conflicts = Collections.synchronizedList(new ArrayList<>());
        List<String> undetermined = Collections.synchronizedList(new ArrayList<>());

        String workOrderNo = workOrderNoRaw == null ? "" : workOrderNoRaw.trim().toUpperCase();
        if (!WORK_ORDER_NO.matcher(workOrderNo).matches()) {
            return empty(workOrderNo, "工单号必须是完整单号 WO-YYYYMMDD-NNN（如 WO-20261126-001）："
                    + "不支持日期前缀、日期片段或物料名匹配。", sourceCalls, counterBefore);
        }

        // ---------- MES 工单抬头 ----------
        JsonNode workOrder;
        try {
            JsonNode body = callTool("mes", "mes_get_work_order", Map.of("workOrderNo", workOrderNo), sourceCalls);
            if (!body.path("found").asBoolean(false)) {
                return empty(workOrderNo, text(body, "message", "MES 中不存在该工单"), sourceCalls, counterBefore);
            }
            workOrder = body.path("workOrder");
            collectWarnings(workOrder, "mes.work_order", warnings);
        } catch (SourceUnavailableException e) {
            return empty(workOrderNo, "MES-MCP 不可用：" + e.getMessage(), sourceCalls, counterBefore);
        }
        String materialCode = text(workOrder, "materialCode", null);
        BigDecimal planQty = norm(decimal(workOrder, "planQuantity"));
        String planUnit = text(workOrder, "quantityUnit", null);
        String materialName = text(workOrder, "materialDescription", null);

        // ---------- ERP 物料名称 ----------
        if (materialCode != null) {
            try {
                JsonNode material = callTool("erp", "erp_query_material", Map.of("materialCode", materialCode), sourceCalls);
                if (material.path("found").asBoolean(false)) {
                    String name = text(material.path("detail"), "materialName", null);
                    if (name != null) {
                        materialName = name;
                    }
                }
            } catch (SourceUnavailableException e) {
                warnings.add(new Warning("MATERIAL_SOURCE_UNAVAILABLE", "erp.material",
                        "ERP 物料主数据取数失败：" + e.getMessage()));
            }
        }

        // ---------- 工艺路线 ----------
        List<CompositeQualityView.Step> steps = new ArrayList<>();
        if (includeRouting) {
            try {
                JsonNode body = callTool("mes", "mes_get_wo_routing", Map.of("workOrderNo", workOrderNo), sourceCalls);
                if (body.path("found").asBoolean(false)) {
                    JsonNode routing = body.path("routing");
                    collectWarnings(routing, "mes.wo_routing", warnings);
                    for (JsonNode step : routing.path("steps")) {
                        steps.add(new CompositeQualityView.Step(step.path("stepNo").asInt(0),
                                text(step, "operationCode", null), text(step, "operationName", null),
                                text(step, "workCenter", null), step.path("inspectionPoint").asBoolean(false),
                                null, null, null));
                    }
                } else {
                    undetermined.add("MES 工艺路线取不到：" + text(body, "message", "查无"));
                }
            } catch (SourceUnavailableException e) {
                undetermined.add("MES 工艺路线取数失败：" + e.getMessage());
            }
        }

        // ---------- 报工 ----------
        List<CompositeQualityView.ReportRow> reportRows = new ArrayList<>();
        Map<Integer, BigDecimal> reportedByStep = new LinkedHashMap<>();
        Integer maxReportedStep = null;
        String maxReportedOperation = null;
        try {
            JsonNode body = callTool("mes", "mes_get_wo_report", Map.of("workOrderNo", workOrderNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                JsonNode report = body.path("report");
                collectWarnings(report, "mes.wo_report", warnings);
                for (JsonNode entry : report.path("reports")) {
                    BigDecimal qty = decimal(entry, "reportQuantity");
                    Integer stepNo = JsonSupport.intValue(entry, "stepNo");
                    reportRows.add(new CompositeQualityView.ReportRow(text(entry, "reportId", null), stepNo,
                            text(entry, "operationName", null), qty, text(entry, "quantityUnit", null),
                            decimal(entry, "goodQuantity"), decimal(entry, "defectQuantity"),
                            text(entry, "reportTime", null), text(entry, "operatorCode", null),
                            text(entry, "equipmentCode", null), text(entry, "shift", null),
                            text(entry, "reportStatus", null)));
                    if (stepNo != null && qty != null) {
                        reportedByStep.merge(stepNo, qty, BigDecimal::add);
                        if (maxReportedStep == null || stepNo > maxReportedStep) {
                            maxReportedStep = stepNo;
                            maxReportedOperation = text(entry, "operationName", null);
                        }
                    }
                }
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("MES 报工取数失败：" + e.getMessage());
        }
        // 工序清单回填报工量
        if (!steps.isEmpty()) {
            List<CompositeQualityView.Step> filled = new ArrayList<>();
            for (CompositeQualityView.Step step : steps) {
                BigDecimal qty = reportedByStep.get(step.stepNo());
                filled.add(new CompositeQualityView.Step(step.stepNo(), step.operationCode(), step.operationName(),
                        step.workCenter(), step.inspectionPoint(), norm(qty), qty == null ? null : planUnit,
                        qty == null ? "未报工" : "已报工"));
            }
            steps = filled;
        }

        // ---------- MES 不良 ----------
        TreeMap<String, DefectAgg> mesDefects = new TreeMap<>();
        Set<String> batches = new LinkedHashSet<>();
        int pendingDispositions = 0;
        BigDecimal mesDefectTotal = null;
        try {
            JsonNode body = callTool("mes", "mes_get_wo_defect", Map.of("workOrderNo", workOrderNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                JsonNode detail = body.path("detail");
                collectWarnings(detail, "mes.wo_defect", warnings);
                for (JsonNode entry : detail.path("records")) {
                    Integer stepNo = JsonSupport.intValue(entry, "stepNo");
                    String code = text(entry, "defectCode", null);
                    BigDecimal qty = decimal(entry, "defectQuantity");
                    String key = key(stepNo, code);
                    DefectAgg agg = mesDefects.computeIfAbsent(key, k -> new DefectAgg());
                    agg.stepNo = stepNo;
                    agg.code = code;
                    agg.description = text(entry, "defectDescription", null);
                    agg.unit = text(entry, "quantityUnit", null);
                    agg.mesQty = add(agg.mesQty, qty);
                    agg.foundTime = earlier(agg.foundTime, text(entry, "foundTime", null));
                    String batchNo = text(entry, "batchNo", null);
                    if (batchNo != null) {
                        agg.batches.add(batchNo);
                        batches.add(batchNo);
                    }
                    String disposition = text(entry, "disposition", null);
                    if (disposition != null) {
                        agg.dispositions.add(disposition);
                    }
                    if (JsonSupport.boolValue(entry, "dispositionPending")) {
                        pendingDispositions++;
                    }
                    if (qty != null) {
                        mesDefectTotal = add(mesDefectTotal, qty);
                    }
                }
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("MES 不良取数失败：" + e.getMessage());
        }

        // ---------- QMS 制程检验与不良 ----------
        TreeMap<String, DefectAgg> qmsDefects = new TreeMap<>();
        List<CompositeQualityView.InspectionRow> inspectionRows = new ArrayList<>();
        List<CompositeQualityView.Ncr> ncrs = new ArrayList<>();
        BigDecimal qmsDefectTotal = null;
        String qmsUnit = null;
        try {
            JsonNode body = callTool("qms", "qms_get_process_defect", Map.of("workOrderNo", workOrderNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                JsonNode detail = body.path("detail");
                collectWarnings(detail, "qms.process_defect", warnings);
                for (JsonNode step : detail.path("ipqcSteps")) {
                    inspectionRows.add(new CompositeQualityView.InspectionRow("IPQC",
                            text(step, "inspectionNo", null), JsonSupport.intValue(step, "stepNo"),
                            text(step, "batchNo", null), text(step.path("judgment"), "value", null),
                            text(step.path("judgment"), "raw", null), text(step, "inspector", null),
                            timeValue(step.path("inspectionTime")), "qms_get_process_defect"));
                    String batchNo = text(step, "batchNo", null);
                    if (batchNo != null) {
                        batches.add(batchNo);
                    }
                }
                for (JsonNode defect : detail.path("defects")) {
                    Integer stepNo = JsonSupport.intValue(defect, "stepNo");
                    String code = text(defect, "defectCode", null);
                    BigDecimal qty = qtyValue(defect.path("qty"));
                    String key = key(stepNo, code);
                    DefectAgg agg = qmsDefects.computeIfAbsent(key, k -> new DefectAgg());
                    agg.stepNo = stepNo;
                    agg.code = code;
                    agg.description = text(defect, "defectDesc", null);
                    agg.unit = qtyUnit(defect.path("qty"));
                    qmsUnit = qmsUnit == null ? agg.unit : qmsUnit;
                    agg.qmsQty = add(agg.qmsQty, qty);
                    agg.foundTime = earlier(agg.foundTime, timeValue(defect.path("foundTime")));
                    String batchNo = text(defect, "batchNo", null);
                    if (batchNo != null) {
                        agg.batches.add(batchNo);
                        batches.add(batchNo);
                    }
                    String disposition = text(defect.path("disposition"), "value", null);
                    if (disposition != null) {
                        agg.dispositions.add(disposition);
                        if ("PENDING".equalsIgnoreCase(disposition)) {
                            pendingDispositions++;
                        }
                    }
                    if (qty != null) {
                        qmsDefectTotal = add(qmsDefectTotal, qty);
                    }
                }
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("QMS 制程不良取数失败：" + e.getMessage());
        }
        try {
            JsonNode body = callTool("qms", "qms_get_ncr", Map.of("workOrderNo", workOrderNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                for (JsonNode ncr : body.path("detail").path("ncrs")) {
                    List<String> capas = new ArrayList<>();
                    for (JsonNode capa : ncr.path("capas")) {
                        capas.add(text(capa, "capaNo", "?"));
                    }
                    ncrs.add(new CompositeQualityView.Ncr(text(ncr, "ncrNo", null),
                            text(ncr, "workOrderNo", null), text(ncr, "batchNo", null),
                            text(ncr.path("disposition"), "value", null),
                            text(ncr.path("status"), "value", null),
                            timeValue(ncr.path("createdTime")), capas, "qms_get_ncr"));
                    String batchNo = text(ncr, "batchNo", null);
                    if (batchNo != null) {
                        batches.add(batchNo);
                    }
                }
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("QMS 不合格单取数失败：" + e.getMessage());
        }

        // ---------- 关联批次来料检验 ----------
        List<String> batchList = new ArrayList<>(batches);
        for (String batchNo : batchList.subList(0, Math.min(MAX_INSPECTED_BATCHES, batchList.size()))) {
            try {
                JsonNode body = callTool("qms", "qms_get_iqc_result", Map.of("batchNo", batchNo), sourceCalls);
                if (body.path("found").asBoolean(false)) {
                    for (JsonNode inspection : body.path("detail").path("inspections")) {
                        inspectionRows.add(new CompositeQualityView.InspectionRow("IQC",
                                text(inspection, "inspectionNo", null), null, batchNo,
                                text(inspection.path("judgment"), "value", null),
                                text(inspection.path("judgment"), "raw", null),
                                text(inspection, "inspector", null),
                                timeValue(inspection.path("inspectionTime")), "qms_get_iqc_result"));
                    }
                } else {
                    warnings.add(new Warning("IQC_NOT_FOUND", "qms_inspection.batch_no",
                            "批次 " + batchNo + " 在 QMS 没有来料检验记录：不得推断其检验结论"));
                }
            } catch (SourceUnavailableException e) {
                undetermined.add("QMS 来料检验（批次 " + batchNo + "）取数失败：" + e.getMessage());
            }
        }

        // ---------- 不良行集（MES × QMS 对齐） ----------
        Set<String> keys = new java.util.TreeSet<>(mesDefects.keySet());
        keys.addAll(qmsDefects.keySet());
        List<CompositeQualityView.DefectRow> defectRows = new ArrayList<>();
        for (String key : keys) {
            DefectAgg mes = mesDefects.get(key);
            DefectAgg qms = qmsDefects.get(key);
            String note;
            if (mes != null && qms != null && mes.mesQty != null && qms.qmsQty != null
                    && mes.mesQty.compareTo(qms.qmsQty) != 0) {
                note = "MES 与 QMS 数量不一致：两侧并列，不裁决（CFL-012 qty_mismatch）";
                conflicts.add(new Conflict("DEFECT_QTY_MISMATCH", key,
                        "MES " + plain(mes.mesQty) + " " + nz(mes.unit),
                        "QMS " + plain(qms.qmsQty) + " " + nz(qms.unit), "并列呈现，不合并、不取其一"));
            } else if (mes != null && qms == null) {
                note = "只有 MES 登记（QMS 无对应制程不良记录）：不得推断为已整改或已关闭";
            } else if (mes == null && qms != null) {
                note = "只有 QMS 登记（MES 无对应不良记录）：两侧口径不同，不得据此补 MES 记录";
            } else {
                note = "两侧数量一致";
            }
            Set<String> rowBatches = new LinkedHashSet<>();
            Set<String> rowDispositions = new LinkedHashSet<>();
            if (mes != null) {
                rowBatches.addAll(mes.batches);
                rowDispositions.addAll(mes.dispositions);
            }
            if (qms != null) {
                rowBatches.addAll(qms.batches);
                rowDispositions.addAll(qms.dispositions);
            }
            DefectAgg base = mes != null ? mes : qms;
            defectRows.add(new CompositeQualityView.DefectRow(base.stepNo, base.code,
                    firstNonNull(mes == null ? null : mes.description, qms == null ? null : qms.description),
                    mes == null ? null : norm(mes.mesQty), qms == null ? null : norm(qms.qmsQty),
                    mes != null ? mes.unit : qms.unit, new ArrayList<>(rowBatches),
                    new ArrayList<>(rowDispositions),
                    earlier(mes == null ? null : mes.foundTime, qms == null ? null : qms.foundTime),
                    (mes != null ? "mes_get_wo_defect" : "") + (qms != null ? (mes != null ? "+" : "") + "qms_get_process_defect" : ""),
                    note));
        }

        // 来料检验 PASS 与制程报废并列
        for (CompositeQualityView.InspectionRow inspection : inspectionRows) {
            if (!"IQC".equals(inspection.kind()) || !"PASS".equalsIgnoreCase(inspection.judgment())) {
                continue;
            }
            boolean scrap = defectRows.stream().anyMatch(row -> row.batches().contains(inspection.batchNo())
                    && row.dispositions().stream().anyMatch(d -> d != null && (d.contains("报废") || d.contains("SCRAP"))));
            if (scrap) {
                conflicts.add(new Conflict("IQC_PASS_VS_SCRAP", inspection.batchNo(),
                        "来料检验 " + nz(inspection.inspectionNo()) + " 判定 PASS",
                        "同批次制程存在报废处置的不良记录", "两侧并列呈现，不裁决（CFL-010 scope_diff）"));
            }
        }

        // ---------- 抬头 ----------
        JsonNode progress = workOrder.path("progress");
        Integer nextStep = JsonSupport.intValue(progress, "currentStepNo");
        String nextOperation = text(progress, "currentOperationCode", null);
        if (nextStep != null && maxReportedStep != null && nextStep <= maxReportedStep) {
            nextOperation = null;
            nextStep = null;
        }
        BigDecimal completionRatio = null;
        String completionBasis = null;
        BigDecimal latestQty = maxReportedStep == null ? null : reportedByStep.get(maxReportedStep);
        if (latestQty != null && planQty != null && planQty.signum() > 0) {
            completionRatio = norm(latestQty.divide(planQty, 4, RoundingMode.HALF_UP));
            completionBasis = "工序 " + maxReportedStep + " 累计报工 " + plain(latestQty) + " ÷ 计划 " + plain(planQty);
        } else if (planQty == null) {
            completionBasis = "计划数量缺失，完成比例无法计算";
        }
        int pendingRows = 0;
        for (CompositeQualityView.DefectRow row : defectRows) {
            if (row.dispositions().stream().anyMatch(d -> d != null && d.toUpperCase().contains("PENDING"))) {
                pendingRows++;
            }
        }
        pendingDispositions = pendingRows;
        CompositeQualityView.Head head = new CompositeQualityView.Head(workOrderNo, materialCode, materialName,
                text(workOrder, "status", null),
                new KittingView.Qty(planQty, planUnit, "MES 工单计划数量",
                        "mes.work_order.plan_quantity（mes_get_work_order）", planQty == null),
                text(workOrder, "planStartTime", null), text(workOrder, "actualStartTime", null),
                maxReportedStep, maxReportedOperation, nextOperation,
                reportedByStep.size(), steps.isEmpty() ? null : steps.size(), completionRatio, completionBasis,
                norm(mesDefectTotal), norm(qmsDefectTotal),
                qmsUnit != null ? qmsUnit : (defectRows.isEmpty() ? null : defectRows.get(0).unit()),
                pendingDispositions);

        CallBudget budget = registry.budgetBetween(counterBefore, registry.countersSnapshot());
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        log.info("[quality][wo={} steps={} reports={} defectRows={} ncrs={} undetermined={} internalCalls={}]",
                workOrderNo, steps.size(), reportRows.size(), defectRows.size(), ncrs.size(),
                undetermined.size(), budget.totalCalls());
        return new CompositeQualityView.Result(true, workOrderNo, null, head, steps, reportRows, defectRows,
                inspectionRows, ncrs, conflicts, warnings, undetermined, sourceCalls, budget, JOIN_NOTE,
                CALIBER, now);
    }

    // ==================== 辅助 ====================

    private static final class DefectAgg {
        Integer stepNo;
        String code;
        String description;
        String unit;
        BigDecimal mesQty;
        BigDecimal qmsQty;
        String foundTime;
        final Set<String> batches = new LinkedHashSet<>();
        final Set<String> dispositions = new LinkedHashSet<>();
    }

    private static String key(Integer stepNo, String code) {
        return (stepNo == null ? "-" : String.valueOf(stepNo)) + "|" + (code == null ? "-" : code);
    }

    private static BigDecimal add(BigDecimal left, BigDecimal right) {
        if (right == null) {
            return left;
        }
        return left == null ? right : left.add(right);
    }

    private static String earlier(String left, String right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.compareTo(right) <= 0 ? left : right;
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private JsonNode callTool(String sourceKey, String tool, Map<String, Object> arguments,
                              List<SourceCall> sourceCalls) {
        SourceClient client = registry.require(sourceKey);
        long start = System.currentTimeMillis();
        try {
            JsonNode body = client.call(tool, arguments);
            sourceCalls.add(new SourceCall(sourceKey, tool, true, System.currentTimeMillis() - start, null));
            return body;
        } catch (SourceUnavailableException e) {
            sourceCalls.add(new SourceCall(sourceKey, tool, false, System.currentTimeMillis() - start, e.getMessage()));
            throw e;
        }
    }

    private CompositeQualityView.Result empty(String workOrderNo, String message, List<SourceCall> sourceCalls,
                                              Map<String, Map<String, Long>> counterBefore) {
        CallBudget budget = registry.budgetBetween(counterBefore, registry.countersSnapshot());
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return new CompositeQualityView.Result(false, workOrderNo, message, null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), sourceCalls, budget,
                JOIN_NOTE, CALIBER, now);
    }
}
