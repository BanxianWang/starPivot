package com.starpivot.mcp.composite.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.mcp.composite.client.SourceClient;
import com.starpivot.mcp.composite.client.SourceRegistry;
import com.starpivot.mcp.composite.client.SourceUnavailableException;
import com.starpivot.mcp.composite.dto.CompositeCommonView.CallBudget;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Conflict;
import com.starpivot.mcp.composite.dto.CompositeCommonView.SourceCall;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;
import com.starpivot.mcp.composite.dto.CompositeTraceView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 * 批次追溯视图：把一个批次的跨系统行集在一次调用里对齐好（FR-23 / T20）。
 *
 * <p>取数链：WMS 批次质量状态 → WMS 库存 → WMS 出入库履历 → QMS 来料检验 → （履历牵出的）MES 工单
 * → MES 不良 → QMS 制程检验与不良 → QMS 不合格单 → ERP 物料与销售订单。
 * 输出一条按时间排序的行集，每行都标 system/recordType/recordId/sourceTool；join 不在模型侧做。
 */
@Service
public class BatchTraceService {

    private static final Logger log = LoggerFactory.getLogger(BatchTraceService.class);

    private static final int MAX_LINKED_WORK_ORDERS = 5;

    private static final String CALIBER = "口径：批次追溯以 WMS 批次为锚点（批次头 + 出入库履历 + 质量状态），"
            + "经履历里的关联工单号与批次号挂到 MES 工单/不良、QMS 来料与制程检验、NCR；"
            + "同一事实多来源并列（不合并、不裁决），缺失一律 null（不补 0），孤儿批次原样呈现并标注；"
            + "历史/经验类结论不在本视图范围（需 T21 检索层）。";

    private static final String JOIN_NOTE = "跨系统 join 已在服务端完成（批次号/工单号/销售订单号为连接键），"
            + "模型只需按 rows 的顺序转述，不得自行再拼一次 join，也不得用单系统工具重复取数。";

    private final SourceRegistry registry;

    public BatchTraceService(SourceRegistry registry) {
        this.registry = registry;
    }

    public CompositeTraceView.Result getBatchTrace(String batchNoRaw, boolean includeLinkedWorkOrders) {
        Map<String, Map<String, Long>> counterBefore = registry.countersSnapshot();
        List<SourceCall> sourceCalls = Collections.synchronizedList(new ArrayList<>());
        List<Warning> warnings = Collections.synchronizedList(new ArrayList<>());
        List<Conflict> conflicts = Collections.synchronizedList(new ArrayList<>());
        List<String> undetermined = Collections.synchronizedList(new ArrayList<>());

        String batchNo = batchNoRaw == null ? "" : batchNoRaw.trim().toUpperCase();
        if (batchNo.isEmpty()) {
            return empty("", "批次号必填（完整批次号，如 B20261116002；异形批号原样传入，如 2026-1116-001）",
                    sourceCalls, counterBefore);
        }

        // ---------- WMS：质量状态 / 库存 / 履历 ----------
        JsonNode quality = null;
        JsonNode stock = null;
        JsonNode history = null;
        boolean anyFound = false;
        try {
            JsonNode body = callTool("wms", "wms_get_batch_quality_state", Map.of("batchNo", batchNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                quality = body.path("detail");
                anyFound = true;
                collectWarnings(quality, "wms.batch_quality_state", warnings);
                collectRegisteredIssues(quality, "wms.batch_quality_state", warnings);
            } else {
                warnings.add(new Warning("WMS_QUALITY_NOT_FOUND", "wms_batch",
                        "WMS 没有批次 " + batchNo + " 的质量状态记录：不得据此判断批次不存在（库存/履历可能仍有记录）"));
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("WMS 质量状态取数失败：" + e.getMessage());
        }
        try {
            JsonNode body = callTool("wms", "wms_get_batch_stock", Map.of("batchNo", batchNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                stock = body.path("detail");
                anyFound = true;
                collectWarnings(stock, "wms.batch_stock", warnings);
                collectRegisteredIssues(stock, "wms.batch_stock", warnings);
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("WMS 库存取数失败：" + e.getMessage());
        }
        try {
            JsonNode body = callTool("wms", "wms_get_batch_history", argsOf("batchNo", batchNo, "limit", 200), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                history = body.path("detail");
                anyFound = true;
                collectWarnings(history, "wms.batch_history", warnings);
                collectRegisteredIssues(history, "wms.batch_history", warnings);
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("WMS 履历取数失败：" + e.getMessage());
        }

        if (!anyFound) {
            return empty(batchNo, "WMS 中查不到批次 " + batchNo + " 的任何记录（质量状态 / 库存 / 履历均未命中）："
                    + "不猜测它属于哪个工单或哪张检验单；请核对批次号是否完整。", sourceCalls, counterBefore);
        }

        JsonNode stockBatch = stock == null ? null : stock.path("batch");
        String materialCode = firstNonNull(text(quality, "materialCode", null),
                text(stockBatch, "materialCode", null), text(history, "materialCode", null));
        String materialName = null;
        if (materialCode != null) {
            try {
                JsonNode material = callTool("erp", "erp_query_material", Map.of("materialCode", materialCode), sourceCalls);
                if (material.path("found").asBoolean(false)) {
                    materialName = text(material.path("detail"), "materialName", null);
                } else {
                    warnings.add(new Warning("MATERIAL_NOT_FOUND", "erp_material.material_code",
                            "ERP 物料主数据查不到 " + materialCode + "：名称缺失，不得推断"));
                }
            } catch (SourceUnavailableException e) {
                warnings.add(new Warning("MATERIAL_SOURCE_UNAVAILABLE", "erp.material",
                        "ERP 物料主数据取数失败：" + e.getMessage()));
            }
        }

        // ---------- QMS：来料检验 / 不合格单（按批次） ----------
        JsonNode iqc = null;
        try {
            JsonNode body = callTool("qms", "qms_get_iqc_result", Map.of("batchNo", batchNo), sourceCalls);
            if (body.path("found").asBoolean(false)) {
                iqc = body.path("detail");
                collectWarnings(iqc, "qms.iqc", warnings);
            }
        } catch (SourceUnavailableException e) {
            undetermined.add("QMS 来料检验取数失败：" + e.getMessage());
        }
        List<CompositeTraceView.Ncr> ncrs = new ArrayList<>();
        try {
            JsonNode body = callTool("qms", "qms_get_ncr", Map.of("batchNo", batchNo), sourceCalls);
            collectNcrs(body, ncrs, "qms_get_ncr");
        } catch (SourceUnavailableException e) {
            undetermined.add("QMS 不合格单（按批次）取数失败：" + e.getMessage());
        }

        // ---------- 履历牵出的工单：MES 抬头 / 不良，QMS 制程不良 / NCR ----------
        List<String> linkedWorkOrders = new ArrayList<>();
        List<CompositeTraceView.TraceRow> ipqcRows = new ArrayList<>();
        List<CompositeTraceView.WorkOrderLink> workOrderLinks = new ArrayList<>();
        Set<String> salesOrders = new LinkedHashSet<>();
        if (history != null) {
            for (JsonNode line : history.path("records")) {
                String related = text(line, "relatedWorkOrderNo", null);
                if (related != null && !linkedWorkOrders.contains(related)) {
                    linkedWorkOrders.add(related);
                }
                String orderNo = text(line, "relatedOrderNo", null);
                if (orderNo != null && orderNo.toUpperCase().startsWith("SO-")) {
                    salesOrders.add(orderNo);
                }
            }
        }
        if (!includeLinkedWorkOrders) {
            linkedWorkOrders = List.of();
        }
        for (String workOrderNo : linkedWorkOrders.subList(0, Math.min(MAX_LINKED_WORK_ORDERS, linkedWorkOrders.size()))) {
            JsonNode woDetail = null;
            try {
                JsonNode body = callTool("mes", "mes_get_work_order", Map.of("workOrderNo", workOrderNo), sourceCalls);
                if (body.path("found").asBoolean(false)) {
                    woDetail = body.path("workOrder");
                    collectWarnings(woDetail, "mes.work_order[" + workOrderNo + "]", warnings);
                    String soNo = text(woDetail, "salesOrderNo", null);
                    if (soNo != null) {
                        salesOrders.add(soNo);
                    }
                } else {
                    undetermined.add("履历引用的工单 " + workOrderNo + " 在 MES 查不到（引用断裂，不补建）");
                }
            } catch (SourceUnavailableException e) {
                undetermined.add("MES 工单 " + workOrderNo + " 取数失败：" + e.getMessage());
            }
            if (woDetail != null) {
                JsonNode progress = woDetail.path("progress");
                workOrderLinks.add(new CompositeTraceView.WorkOrderLink(workOrderNo,
                        text(woDetail, "materialCode", null), decimal(woDetail, "planQuantity"),
                        text(woDetail, "quantityUnit", null), text(woDetail, "status", null),
                        text(progress, "currentOperationCode", null),
                        "已报工 " + nz(text(progress, "reportedOperations", null)) + "/"
                                + nz(text(progress, "totalOperations", null)) + " 道工序",
                        "mes_get_work_order"));
            }
            // MES 不良：只保留与本批次相关的行
            try {
                JsonNode body = callTool("mes", "mes_get_wo_defect", Map.of("workOrderNo", workOrderNo), sourceCalls);
                if (body.path("found").asBoolean(false)) {
                    for (JsonNode entry : body.path("detail").path("entries")) {
                        if (batchNo.equalsIgnoreCase(text(entry, "batchNo", ""))) {
                            ipqcRows.add(new CompositeTraceView.TraceRow(0, text(entry, "foundTime", null),
                                    "MES", "DEFECT", text(entry, "defectId", null), batchNo, workOrderNo, null,
                                    null, decimal(entry, "defectQuantity"), text(entry, "quantityUnit", null),
                                    text(entry, "disposition", null),
                                    "不良 " + nz(text(entry, "defectCode", null)) + " "
                                            + nz(text(entry, "defectDescription", null))
                                            + "（工序 " + nz(text(entry, "operationName", null)) + "）",
                                    "mes_get_wo_defect"));
                        }
                    }
                }
            } catch (SourceUnavailableException e) {
                undetermined.add("MES 不良（工单 " + workOrderNo + "）取数失败：" + e.getMessage());
            }
            // QMS 制程检验与不良：只保留与本批次相关的行
            try {
                JsonNode body = callTool("qms", "qms_get_process_defect", Map.of("workOrderNo", workOrderNo), sourceCalls);
                if (body.path("found").asBoolean(false)) {
                    JsonNode detail = body.path("detail");
                    for (JsonNode step : detail.path("inspectionSteps")) {
                        if (batchNo.equalsIgnoreCase(text(step, "batchNo", ""))) {
                            ipqcRows.add(new CompositeTraceView.TraceRow(0, timeValue(step.path("inspectionTime")),
                                    "QMS", "IPQC", text(step, "inspectionNo", null), batchNo, workOrderNo, null,
                                    null, null, null, text(step.path("judgment"), "value", null),
                                    "制程检验判定 " + nz(text(step.path("judgment"), "raw", null)),
                                    "qms_get_process_defect"));
                        }
                    }
                    for (JsonNode defect : detail.path("defects")) {
                        if (batchNo.equalsIgnoreCase(text(defect, "batchNo", ""))) {
                            ipqcRows.add(new CompositeTraceView.TraceRow(0, timeValue(defect.path("foundTime")),
                                    "QMS", "PROCESS_DEFECT", text(defect, "defectId", null), batchNo, workOrderNo,
                                    null, null, qtyValue(defect.path("qty")), qtyUnit(defect.path("qty")),
                                    text(defect.path("disposition"), "value", null),
                                    "制程不良 " + nz(text(defect, "defectCode", null)) + " "
                                            + nz(text(defect, "defectDesc", null)),
                                    "qms_get_process_defect"));
                        }
                    }
                }
            } catch (SourceUnavailableException e) {
                undetermined.add("QMS 制程不良（工单 " + workOrderNo + "）取数失败：" + e.getMessage());
            }
            try {
                JsonNode body = callTool("qms", "qms_get_ncr", Map.of("workOrderNo", workOrderNo), sourceCalls);
                collectNcrs(body, ncrs, "qms_get_ncr");
            } catch (SourceUnavailableException e) {
                undetermined.add("QMS 不合格单（工单 " + workOrderNo + "）取数失败：" + e.getMessage());
            }
        }

        // ---------- ERP 销售订单 ----------
        List<String> salesOrderList = new ArrayList<>(salesOrders);
        for (String soNo : salesOrderList.subList(0, Math.min(2, salesOrderList.size()))) {
            try {
                JsonNode body = callTool("erp", "erp_query_sales_order", Map.of("soNo", soNo), sourceCalls);
                if (!body.path("found").asBoolean(false)) {
                    undetermined.add("销售订单 " + soNo + " 在 ERP 查不到（引用断裂，不补建）");
                }
            } catch (SourceUnavailableException e) {
                undetermined.add("ERP 销售订单 " + soNo + " 取数失败：" + e.getMessage());
            }
        }

        // ---------- 行集 ----------
        List<CompositeTraceView.TraceRow> rows = new ArrayList<>();
        if (history != null) {
            for (JsonNode line : history.path("records")) {
                rows.add(new CompositeTraceView.TraceRow(0, timeValue(line.path("bizTime")),
                        "WMS", text(line, "docType", "HISTORY"), text(line, "recordId", null), batchNo,
                        text(line, "relatedWorkOrderNo", null), text(line, "relatedOrderNo", null),
                        text(line, "direction", null), decimal(line, "qty"), text(line, "qtyUnit", null),
                        text(line, "docType", null),
                        "单据 " + nz(text(line, "docNo", null)) + "（" + nz(text(line, "direction", null))
                                + "），仓库 " + nz(text(line, "warehouseCode", null)),
                        "wms_get_batch_history"));
            }
        }
        if (iqc != null) {
            for (JsonNode inspection : iqc.path("inspections")) {
                rows.add(new CompositeTraceView.TraceRow(0, timeValue(inspection.path("inspectionTime")),
                        "QMS", "IQC", text(inspection, "inspectionNo", null), batchNo, null, null, null,
                        null, null, text(inspection.path("judgment"), "value", null),
                        "来料检验 " + nz(text(inspection, "inspectionNo", null)) + " 判定 "
                                + nz(text(inspection.path("judgment"), "raw", null))
                                + "，检验员 " + nz(text(inspection, "inspector", null)),
                        "qms_get_iqc_result"));
            }
        }
        for (CompositeTraceView.Ncr ncr : ncrs) {
            rows.add(new CompositeTraceView.TraceRow(0, ncr.createdTime(), "QMS", "NCR", ncr.ncrNo(), batchNo,
                    ncr.workOrderNo(), null, null, null, null, ncr.status(),
                    "不合格单处置 " + nz(ncr.disposition()) + "，CAPA " + ncr.capas(), "qms_get_ncr"));
        }
        rows.addAll(ipqcRows);
        rows.sort((left, right) -> {
            String a = left.time();
            String b = right.time();
            if (a == null && b == null) {
                return 0;
            }
            if (a == null) {
                return 1;
            }
            if (b == null) {
                return -1;
            }
            return a.compareTo(b);
        });
        List<CompositeTraceView.TraceRow> ordered = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            CompositeTraceView.TraceRow row = rows.get(i);
            ordered.add(new CompositeTraceView.TraceRow(i + 1, row.time(), row.system(), row.recordType(),
                    row.recordId(), row.batchNo(), row.workOrderNo(), row.orderNo(), row.direction(),
                    row.qty(), row.unit(), row.status(), row.detail(), row.sourceTool()));
        }

        // ---------- 冲突与质量状态 ----------
        if (quality != null) {
            for (JsonNode contradiction : quality.path("contradictions")) {
                conflicts.add(new Conflict("WMS_CONTRADICTION", batchNo, "WMS 质量状态矛盾",
                        contradiction.asText(), "并列陈述，不裁决、不据此修改库存或检验状态"));
            }
        }
        String iqcJudgment = iqc == null ? null
                : text(iqc.path("inspections").path(0).path("judgment"), "value", null);
        if ("PASS".equals(iqcJudgment) && !ncrs.isEmpty()) {
            conflicts.add(new Conflict("IQC_PASS_VS_NCR", batchNo,
                    "来料检验结论 PASS（" + nz(text(iqc.path("inspections").path(0), "inspectionNo", null)) + "）",
                    "存在不合格单 " + ncrs.stream().map(CompositeTraceView.Ncr::ncrNo).toList(),
                    "两侧并列呈现，不裁决（可能是不同检验阶段或范围差异，CFL-010）"));
        }

        // ---------- 抬头 ----------
        JsonNode summary = history == null ? null : history.path("summary");
        String firstMovement = null;
        String lastMovement = null;
        for (CompositeTraceView.TraceRow row : ordered) {
            if (row.time() != null && "WMS".equals(row.system())) {
                if (firstMovement == null) {
                    firstMovement = row.time();
                }
                lastMovement = row.time();
            }
        }
        CompositeTraceView.Head head = new CompositeTraceView.Head(batchNo, materialCode, materialName,
                firstNonNull(text(quality, "inspectionNo", null), text(stockBatch, "inspectionNo", null)),
                firstNonNull(text(quality, "inspectionState", null), text(stockBatch, "inspectionState", null)),
                qualityStateNote(quality), norm(decimal(summary, "inQty")),
                norm(decimal(summary, "outQty")), text(summary, "qtyUnit", null), firstMovement,
                lastMovement, ordered.size(), linkedWorkOrders.size());

        List<CompositeTraceView.Inspection> inspections = new ArrayList<>();
        if (iqc != null) {
            for (JsonNode inspection : iqc.path("inspections")) {
                inspections.add(new CompositeTraceView.Inspection("IQC",
                        text(inspection, "inspectionNo", null), null, batchNo,
                        text(inspection.path("judgment"), "value", null),
                        text(inspection.path("judgment"), "raw", null),
                        text(inspection, "inspector", null),
                        timeValue(inspection.path("inspectionTime")), "qms_get_iqc_result"));
            }
        }
        for (CompositeTraceView.TraceRow row : ordered) {
            if ("QMS".equals(row.system()) && "IPQC".equals(row.recordType())) {
                inspections.add(new CompositeTraceView.Inspection("IPQC", row.recordId(), null, batchNo,
                        row.status(), row.status(), null, row.time(), "qms_get_process_defect"));
            }
        }

        CallBudget budget = registry.budgetBetween(counterBefore, registry.countersSnapshot());
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        CompositeTraceView.Links links = new CompositeTraceView.Links(workOrderLinks, salesOrderList,
                inspections.stream().map(CompositeTraceView.Inspection::inspectionNo).filter(java.util.Objects::nonNull)
                        .distinct().toList(),
                ncrs.stream().map(CompositeTraceView.Ncr::ncrNo).toList());
        log.info("[trace][batch={} rows={} workOrders={} ncrs={} undetermined={} internalCalls={}]",
                batchNo, ordered.size(), workOrderLinks.size(), ncrs.size(), undetermined.size(), budget.totalCalls());
        return new CompositeTraceView.Result(true, batchNo, null, head, ordered, links, inspections, ncrs,
                conflicts, warnings, undetermined, sourceCalls, budget, JOIN_NOTE, CALIBER, now);
    }

    // ==================== 辅助 ====================

    private void collectNcrs(JsonNode body, List<CompositeTraceView.Ncr> target, String tool) {
        if (body == null || !body.path("found").asBoolean(false)) {
            return;
        }
        for (JsonNode ncr : body.path("detail").path("ncrs")) {
            List<String> capas = new ArrayList<>();
            for (JsonNode capa : ncr.path("capas")) {
                capas.add(text(capa, "capaNo", "?"));
            }
            CompositeTraceView.Ncr item = new CompositeTraceView.Ncr(text(ncr, "ncrNo", null),
                    text(ncr, "workOrderNo", null), text(ncr, "batchNo", null),
                    text(ncr.path("disposition"), "value", null), text(ncr.path("status"), "value", null),
                    timeValue(ncr.path("createdTime")), capas, tool);
            boolean exists = target.stream().anyMatch(existing -> java.util.Objects.equals(existing.ncrNo(), item.ncrNo()));
            if (!exists) {
                target.add(item);
            }
        }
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

    private static Map<String, Object> argsOf(String key, Object value, String key2, Object value2) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put(key, value);
        args.put(key2, value2);
        return args;
    }

    /** 质量状态的人读说明：优先列出 WMS 给出的矛盾项，没有矛盾时用冻结口径说明。 */
    private static String qualityStateNote(JsonNode quality) {
        if (quality == null) {
            return null;
        }
        List<String> contradictions = new ArrayList<>();
        for (JsonNode item : quality.path("contradictions")) {
            contradictions.add(item.asText());
        }
        if (!contradictions.isEmpty()) {
            return "WMS 质量状态矛盾：" + String.join("；", contradictions);
        }
        return text(quality, "frozenQtyNote", null);
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private CompositeTraceView.Result empty(String batchNo, String message, List<SourceCall> sourceCalls,
                                           Map<String, Map<String, Long>> counterBefore) {
        CallBudget budget = registry.budgetBetween(counterBefore, registry.countersSnapshot());
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return new CompositeTraceView.Result(false, batchNo, message, null, List.of(), null, List.of(),
                List.of(), List.of(), List.of(), List.of(), sourceCalls, budget, JOIN_NOTE, CALIBER, now);
    }
}
