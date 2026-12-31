package com.starpivot.mcp.composite.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.mcp.composite.client.SourceClient;
import com.starpivot.mcp.composite.client.SourceRegistry;
import com.starpivot.mcp.composite.client.SourceUnavailableException;
import com.starpivot.mcp.composite.config.CompositeProperties;
import com.starpivot.mcp.composite.dto.CompositeCommonView.CallBudget;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Conflict;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Evidence;
import com.starpivot.mcp.composite.dto.CompositeCommonView.SourceCall;
import com.starpivot.mcp.composite.dto.CompositeCommonView.Warning;
import com.starpivot.mcp.composite.dto.KittingView;
import jakarta.annotation.PreDestroy;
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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 齐套视图：把 S1「工单齐套吗、哪些料还在检验中」的服务端取数与口径计算一次做完（FR-23）。
 *
 * <p>口径唯一来源是 {@code 文档/AI文档/starPivot齐套口径说明_V1.0.md} §1–2，本类不另立一套：
 * <ul>
 *   <li>取数链：MES 工单 → ERP BOM → ERP 物料 → WMS 库存 → QMS 来料检验（缺一不可）；</li>
 *   <li>需求量 = 计划数量 × BOM 单位用量 × (1 + 损耗率/100)；损耗率缺失时只给「下限」；</li>
 *   <li>可用量取 WMS {@code available_qty} 源值，不按「在库 − 冻结 − 在检」推算、不补 0；</li>
 *   <li>不跨单位相加：只取与 BOM 单位一致的那一组库存，另一单位并列列出并标冲突；</li>
 *   <li>缺料 = max(0, 需求量 − 可用量)；冲突/矛盾只并列、不裁决。</li>
 * </ul>
 */
@Service
public class KittingViewService {

    private static final Logger log = LoggerFactory.getLogger(KittingViewService.class);

    private static final Pattern WORK_ORDER_NO = Pattern.compile("^WO-\\d{8}-\\d{3}$");

    private static final String CALIBER = "口径：starPivot齐套口径说明_V1.0 §1–2。"
            + "需求量 = 计划数量 × BOM 单位用量 × (1 + 损耗率/100)（损耗率缺失时只给不含损耗的下限）；"
            + "可用量取 WMS available_qty 源值（不按在库−冻结−在检推算、不补 0）；"
            + "不跨单位相加，齐套只取与 BOM 单位一致的那一组；缺料 = max(0, 需求量 − 可用量)。"
            + "冲突与缺失只并列、不裁决。";

    /** 需要在检结论的检验状态（其余状态不再逐个打 QMS）。 */
    private static final Set<String> INSPECT_REQUIRED = Set.of("PENDING", "NOT_INSPECTED", "FAIL", "UNKNOWN");

    private final SourceRegistry registry;

    private final ObjectMapper objectMapper;

    private final ExecutorService executor;

    public KittingViewService(SourceRegistry registry, ObjectMapper objectMapper, CompositeProperties properties) {
        this.registry = registry;
        this.objectMapper = objectMapper;
        int parallelism = Math.max(1, properties.getParallelism());
        AtomicInteger seq = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(parallelism, runnable -> {
            Thread thread = new Thread(runnable, "composite-fanout-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 齐套视图入口。
     *
     * @param workOrderNo 完整工单号（WO-YYYYMMDD-NNN），不支持前缀/模糊匹配
     * @param asOfDate    BOM 生效判定时点；不传则取工单计划开工日
     * @param includeInspectionDetail 是否对在检/待判定批次逐个取 QMS 来料检验结论（默认 true）
     */
    public KittingView.Result getWorkOrderKitting(String workOrderNo, String asOfDate,
                                                  boolean includeInspectionDetail) {
        Map<String, Map<String, Long>> counterBefore = registry.countersSnapshot();
        List<SourceCall> sourceCalls = Collections.synchronizedList(new ArrayList<>());
        List<Warning> warnings = Collections.synchronizedList(new ArrayList<>());
        List<Conflict> conflicts = Collections.synchronizedList(new ArrayList<>());
        List<String> undetermined = Collections.synchronizedList(new ArrayList<>());
        List<String> inInspection = Collections.synchronizedList(new ArrayList<>());

        String workOrder = workOrderNo == null ? "" : workOrderNo.trim().toUpperCase();
        if (!WORK_ORDER_NO.matcher(workOrder).matches()) {
            return emptyResult(workOrder, false, "工单号必须是完整单号 WO-YYYYMMDD-NNN（如 WO-20261126-001）："
                    + "不支持日期前缀、日期片段或物料名匹配；只有日期或物料时请先用 mes_list_work_orders 查完整单号。",
                    sourceCalls, counterBefore, List.of());
        }

        // ---------- ① MES 工单 ----------
        JsonNode workOrderBody;
        try {
            workOrderBody = callTool("mes", "mes_get_work_order", Map.of("workOrderNo", workOrder), sourceCalls);
        } catch (SourceUnavailableException e) {
            return emptyResult(workOrder, false, "MES-MCP 不可用，" + e.getMessage() + "：齐套基数取不到，本问题无法判定。",
                    sourceCalls, counterBefore, List.of());
        }
        if (!workOrderBody.path("found").asBoolean(false)) {
            return emptyResult(workOrder, false, text(workOrderBody, "message", "MES 中不存在该工单"),
                    sourceCalls, counterBefore, List.of());
        }
        JsonNode wo = workOrderBody.path("workOrder");
        BigDecimal planQty = norm(decimal(wo, "planQuantity"));
        String planUnit = text(wo, "quantityUnit", null);
        String parentMaterial = text(wo, "materialCode", null);
        String planStartTime = text(wo, "planStartTime", null);
        String actualStartTime = text(wo, "actualStartTime", null);
        String woStatus = text(wo, "status", null);
        collectWarnings(wo, "mes.work_order", warnings);

        KittingView.Qty planQuantity = new KittingView.Qty(planQty, planUnit,
                "MES 工单计划数量（齐套基数）", "mes.work_order.plan_quantity（mes_get_work_order）", planQty == null);
        if (planQty == null) {
            undetermined.add("工单计划数量缺失（mes.work_order.plan_quantity），需求量无法计算");
        }

        // ---------- ② ERP BOM ----------
        String effectiveAsOf = isBlank(asOfDate) ? datePart(planStartTime) : asOfDate.trim();
        Map<String, Object> bomArgs = new LinkedHashMap<>();
        bomArgs.put("materialCode", parentMaterial);
        if (!isBlank(effectiveAsOf)) {
            bomArgs.put("asOfDate", effectiveAsOf);
        }
        JsonNode bomBody = null;
        boolean bomCallOk = true;
        try {
            bomBody = callTool("erp", "erp_query_bom", bomArgs, sourceCalls);
        } catch (SourceUnavailableException e) {
            bomCallOk = false;
            undetermined.add("ERP-MCP 不可用，BOM 取不到：" + e.getMessage());
        }

        JsonNode bomDetail = bomBody == null ? null : bomBody.path("detail");
        boolean bomFound = bomBody != null && bomBody.path("found").asBoolean(false);
        boolean bomAmbiguous = bomDetail != null && bomDetail.path("ambiguous").asBoolean(false);
        String selectedBomId = bomDetail == null ? null : text(bomDetail, "selectedBomId", null);
        String bomSelectionBasis = bomDetail == null ? null : text(bomDetail, "selectionBasis", null);
        List<String> bomCandidates = new ArrayList<>();
        JsonNode bomNode = null;
        if (bomDetail != null) {
            JsonNode boms = bomDetail.path("boms");
            for (JsonNode candidate : boms) {
                String id = text(candidate, "bomId", null);
                String version = text(candidate, "version", null);
                bomCandidates.add((id == null ? "?" : id) + "/" + (version == null ? "?" : version));
                if (selectedBomId != null && selectedBomId.equals(id)) {
                    bomNode = candidate;
                }
            }
            if (bomNode == null && !bomAmbiguous && boms.size() == 1) {
                // ERP 契约：selectedBomId 为空且唯一的版本被明确标为「该时点不生效」时，
                // 不能用它当当前 BOM（NO_VERSION_EFFECTIVE），只能如实说无法判定。
                JsonNode effective = boms.get(0).path("effectiveAtAsOf");
                boolean explicitlyNotEffective = !effective.isMissingNode() && !effective.isNull()
                        && !effective.asBoolean(true);
                if (!explicitlyNotEffective) {
                    bomNode = boms.get(0);
                }
            }
            collectWarnings(bomDetail, "erp.bom", warnings);
        }
        if (!bomCallOk) {
            // 已记入 undetermined
        } else if (!bomFound) {
            undetermined.add("ERP 中查不到父项物料 " + parentMaterial + " 的 BOM：" + text(bomBody, "message", ""));
        } else if (bomAmbiguous) {
            conflicts.add(new Conflict("BOM_VERSION_AMBIGUOUS", String.valueOf(parentMaterial),
                    "多版本同时生效", "候选：" + String.join("、", bomCandidates),
                    "必须让用户确认版本或给 asOfDate，禁止任选一版充当当前 BOM"));
            undetermined.add("BOM 版本歧义（同一时点多个版本生效），需求量无法确定");
        } else if (bomNode == null) {
            undetermined.add("BOM 没有在该时点生效的版本，需求量无法确定");
        }

        String parentMaterialName = text(bomDetail, "materialName", null);
        KittingView.Head head = new KittingView.Head(workOrder, parentMaterial, parentMaterialName, woStatus,
                planQuantity, planStartTime, actualStartTime,
                bomNode == null ? null : text(bomNode, "bomId", null),
                bomNode == null ? null : text(bomNode, "version", null),
                effectiveAsOf, bomAmbiguous, bomSelectionBasis, bomCandidates);

        if (bomNode == null) {
            return assemble(workOrder, head, List.of(), warnings, conflicts, undetermined, inInspection,
                    sourceCalls, counterBefore, bomCallOk, List.of());
        }

        // ---------- ③④⑤ 逐子件并行取数 ----------
        List<JsonNode> items = new ArrayList<>();
        bomNode.path("items").forEach(items::add);
        collectWarnings(bomNode, "erp.bom.items", warnings);

        // 计划数量 → BOM 单位的对齐结果按目标单位缓存：同一次请求里 5 个子件通常只需要查一次映射源
        Map<String, PlanBase> planBaseCache = new java.util.concurrent.ConcurrentHashMap<>();
        List<CompletableFuture<ComponentFetch>> futures = new ArrayList<>(items.size());
        for (JsonNode item : items) {
            futures.add(CompletableFuture.supplyAsync(() -> fetchComponent(item, planQty, planUnit,
                    planStartTime, includeInspectionDetail, planBaseCache, sourceCalls, warnings, conflicts), executor));
        }
        List<KittingView.Component> components = new ArrayList<>(items.size());
        List<KittingView.Shortage> shortages = new ArrayList<>();
        for (CompletableFuture<ComponentFetch> future : futures) {
            ComponentFetch fetch;
            try {
                fetch = future.join();
            } catch (RuntimeException e) {
                log.warn("[kitting][子件取数失败 {}]", e.toString());
                undetermined.add("子件取数失败：" + e.getMessage());
                continue;
            }
            components.add(fetch.component());
            if (fetch.shortage() != null) {
                shortages.add(fetch.shortage());
            }
            undetermined.addAll(fetch.undetermined());
            inInspection.addAll(fetch.inInspection());
        }

        return assemble(workOrder, head, components, warnings, conflicts, undetermined, inInspection,
                sourceCalls, counterBefore, bomCallOk, shortages);
    }

    // ==================== 子件取数 ====================

    private ComponentFetch fetchComponent(JsonNode item, BigDecimal planQty, String planUnit,
                                          String planStartTime, boolean includeInspectionDetail,
                                          Map<String, PlanBase> planBaseCache,
                                          List<SourceCall> sourceCalls, List<Warning> warnings,
                                          List<Conflict> conflicts) {
        List<Warning> localWarnings = new ArrayList<>();
        List<Conflict> localConflicts = new ArrayList<>();
        List<String> localUndetermined = new ArrayList<>();
        List<String> localInInspection = new ArrayList<>();
        List<Evidence> evidence = new ArrayList<>();

        int itemNo = item.path("itemNo").asInt(0);
        String code = text(item, "componentCode", null);
        String name = text(item, "componentName", null);
        String spec = text(item, "spec", null);
        BigDecimal qtyPer = decimal(item, "qtyPer");
        String bomUnit = text(item, "qtyUnit", null);
        BigDecimal scrapRate = decimal(item, "scrapRate");
        collectWarnings(item, "erp.bom_item[" + code + "]", localWarnings);

        // 需求量
        BigDecimal required = null;
        String requiredBasis;
        BigDecimal multiplier = BigDecimal.ONE;
        if (scrapRate != null) {
            multiplier = multiplier.add(scrapRate.movePointLeft(2));
        }
        PlanBase planBase = planBase(planQty, planUnit, bomUnit, planBaseCache, sourceCalls, localWarnings, localConflicts);
        if (!planBase.ok()) {
            localUndetermined.add(code + "：" + planBase.basis() + "，需求量无法判定");
        }
        if (planBase.value() != null && qtyPer != null) {
            required = norm(planBase.value().multiply(qtyPer).multiply(multiplier).setScale(3, RoundingMode.HALF_UP));
            requiredBasis = planBase.basis() + " × 单位用量 " + plain(qtyPer)
                    + (scrapRate == null
                    ? "（损耗率未记录，结果为不含损耗的下限）"
                    : " × (1 + " + plain(scrapRate) + "%）");
        } else if (qtyPer == null) {
            requiredBasis = "BOM 单位用量缺失（erp_bom_item.qty_per 为 NULL），需求量无法计算（禁止补 1）";
            localUndetermined.add(code + "：BOM 单位用量缺失，需求量无法计算");
        } else {
            requiredBasis = "工单计划数量无法确定（" + planBase.basis() + "），需求量无法计算";
        }
        KittingView.Qty requiredQty = new KittingView.Qty(required, bomUnit, requiredBasis,
                "erp.bom_item.qty_per × mes.work_order.plan_quantity（erp_query_bom + mes_get_work_order）",
                required == null);
        evidence.add(new Evidence("erp.bom_item.qty_per", "erp_query_bom"));
        evidence.add(new Evidence("erp.bom_item.scrap_rate", "erp_query_bom"));

        // 物料主数据（名称/单位一致性）
        String masterUnit = null;
        try {
            JsonNode material = callTool("erp", "erp_query_material", Map.of("materialCode", code), sourceCalls);
            if (material.path("found").asBoolean(false)) {
                JsonNode detail = material.path("detail");
                if (name == null) {
                    name = text(detail, "materialName", null);
                }
                masterUnit = text(detail, "unit", null);
                collectWarnings(detail, "erp.material[" + code + "]", localWarnings);
            } else {
                localWarnings.add(new Warning("MATERIAL_NOT_FOUND", "erp_material.material_code",
                        "ERP 物料主数据查不到 " + code + "：名称与主数据单位缺失，不得推断（不补建、不按 BOM 描述代替）"));
            }
        } catch (SourceUnavailableException e) {
            localWarnings.add(new Warning("MATERIAL_SOURCE_UNAVAILABLE", "erp.material",
                    "ERP 物料主数据取数失败：" + e.getMessage() + "；名称与主数据单位无法确认"));
        }
        if (masterUnit != null && bomUnit != null && !masterUnit.equalsIgnoreCase(bomUnit)) {
            localWarnings.add(new Warning("UNIT_MISMATCH_WITH_MASTER", "erp_bom_item.qty_unit / erp_material.unit",
                    "BOM 单位 " + bomUnit + " 与物料主数据单位 " + masterUnit + " 不一致：只标注，不换算"));
        }

        // WMS 库存
        JsonNode stockDetail = null;
        boolean stockOk = true;
        try {
            JsonNode stock = callTool("wms", "wms_query_material_stock", Map.of("materialCode", code), sourceCalls);
            if (stock.path("found").asBoolean(false)) {
                stockDetail = stock.path("detail");
                collectWarnings(stockDetail, "wms.material_stock[" + code + "]", localWarnings);
                collectRegisteredIssues(stockDetail, "wms.material_stock[" + code + "]", localWarnings);
            } else {
                localWarnings.add(new Warning("WMS_NO_STOCK_RECORD", "wms_batch_stock",
                        "WMS 没有物料 " + code + " 的库存记录：可用量视为「未记录」而不是 0，缺料无法判定"));
                localUndetermined.add(code + "：WMS 无库存记录，可用量无法判定（不补 0）");
            }
        } catch (SourceUnavailableException e) {
            stockOk = false;
            localWarnings.add(new Warning("STOCK_SOURCE_UNAVAILABLE", "wms.material_stock",
                    "WMS-MCP 取数失败：" + e.getMessage() + "；可用量无法判定"));
            localUndetermined.add(code + "：WMS 不可用，可用量无法判定");
        }

        // 单位对齐：只取与 BOM 单位一致的那一组
        KittingView.Qty available = null;
        KittingView.Qty frozen = null;
        KittingView.Qty inInspectionQty = null;
        List<KittingView.UnitGroup> groups = new ArrayList<>();
        String unitStatus = "NOT_CHECKED";
        String matchedUnit = null;
        List<JsonNode> batches = new ArrayList<>();
        if (stockDetail != null) {
            JsonNode unitGroups = stockDetail.path("unitGroups");
            JsonNode matched = null;
            List<JsonNode> extraGroups = new ArrayList<>();
            for (JsonNode group : unitGroups) {
                String unit = text(group, "unit", null);
                boolean used = isSameUnit(unit, bomUnit);
                groups.add(new KittingView.UnitGroup(unit, norm(decimal(group, "available")),
                        norm(decimal(group, "frozen")), norm(decimal(group, "inInspection")),
                        group.path("stockRowCount").asInt(0), used));
                if (used) {
                    matched = group;
                    matchedUnit = unit;
                } else {
                    extraGroups.add(group);
                }
            }
            // 与 BOM 单位不同的库存分组：原样并列、标冲突，既不并入可用量也不做 1:1 换算（齐套口径 §3）
            if (!extraGroups.isEmpty() && matched != null) {
                StringBuilder sideB = new StringBuilder("另有库存登记为其它单位：");
                for (JsonNode extra : extraGroups) {
                    sideB.append(text(extra, "unit", "?")).append(" 可用 ").append(plain(decimal(extra, "available")))
                            .append("、冻结 ").append(plain(decimal(extra, "frozen")))
                            .append("、在检 ").append(plain(decimal(extra, "inInspection"))).append("；");
                }
                localConflicts.add(new Conflict("UNIT_CONFLICT", code,
                        "BOM 单位 " + nz(bomUnit) + "：本视图只取该单位组（可用 "
                                + plain(decimal(matched, "available")) + "）", sideB.toString(),
                        "两者不合并、不相加、不换算；单位冲突须由主数据映射源确认（如 SA-1104 SET/PCS）"));
                localWarnings.add(new Warning("UNIT_CONFLICT_NOT_MERGED",
                        "wms_batch_stock.qty_unit",
                        "物料 " + code + " 存在与 BOM 单位不同的库存行：未计入可用量，回答时必须一并披露该组数量"));
            }
            if (matched != null) {
                unitStatus = "OK";
                available = new KittingView.Qty(norm(decimal(matched, "available")), matchedUnit,
                        "WMS 该物料与 BOM 同单位组的可用量合计（源值，未经推算）",
                        "wms.material_stock.unitGroups[" + matchedUnit + "].available（wms_query_material_stock）",
                        matched.path("available").isNull());
                frozen = new KittingView.Qty(norm(decimal(matched, "frozen")), matchedUnit,
                        "同单位组内 Σ frozen_qty", "wms.material_stock.unitGroups[" + matchedUnit + "].frozen",
                        matched.path("frozen").isNull());
                inInspectionQty = new KittingView.Qty(norm(decimal(matched, "inInspection")), matchedUnit,
                        "同单位组内 Σ in_inspection_qty",
                        "wms.material_stock.unitGroups[" + matchedUnit + "].inInspection",
                        matched.path("inInspection").isNull());
                evidence.add(new Evidence("wms.material_stock.unitGroups[" + matchedUnit + "]", "wms_query_material_stock"));
            } else if (unitGroups.isEmpty()) {
                JsonNode totals = stockDetail.path("totals");
                String totalsUnit = text(totals, "qtyUnit", null);
                if (totals.path("computable").asBoolean(false) && isSameUnit(totalsUnit, bomUnit)) {
                    unitStatus = "OK";
                    matchedUnit = totalsUnit;
                    available = new KittingView.Qty(norm(decimal(totals, "available")), totalsUnit, "WMS 物料级合计（同单位）",
                            "wms.material_stock.totals.available（wms_query_material_stock）", false);
                    frozen = new KittingView.Qty(norm(decimal(totals, "frozen")), totalsUnit, "WMS 物料级冻结合计",
                            "wms.material_stock.totals.frozen", false);
                    inInspectionQty = new KittingView.Qty(norm(decimal(totals, "inInspection")), totalsUnit, "WMS 物料级在检合计",
                            "wms.material_stock.totals.inInspection", false);
                } else {
                    unitStatus = "UNIT_MISMATCH";
                    localUndetermined.add(code + "：WMS 无与 BOM 单位（" + nz(bomUnit) + "）可对齐的库存分组，可用量无法判定");
                }
            } else {
                unitStatus = "UNIT_MISMATCH";
                String sideA = "BOM 需求量单位 " + nz(bomUnit) + "（需求量 " + (required == null ? "无法计算" : plain(required)) + "）";
                StringBuilder sideB = new StringBuilder("库存单位分组：");
                for (JsonNode group : unitGroups) {
                    sideB.append(text(group, "unit", "?")).append(" 可用 ").append(plain(decimal(group, "available")))
                            .append("、冻结 ").append(plain(decimal(group, "frozen")))
                            .append("、在检 ").append(plain(decimal(group, "inInspection"))).append("；");
                }
                localConflicts.add(new Conflict("UNIT_CONFLICT", code, sideA, sideB.toString(),
                        "不跨单位相加、不做 1:1 换算；须由主数据映射源确认单位后再判齐套"));
                localUndetermined.add(code + "：BOM 单位与库存单位不一致且未确认，可用量无法判定");
            }
            stockDetail.path("batches").forEach(batches::add);

            // 可选：引用主数据映射源确认单位冲突（FR-26 / T18 遗留）
            if ((!extraGroups.isEmpty() || !"OK".equals(unitStatus)) && registry.has("mdm")) {
                for (JsonNode group : unitGroups) {
                    String unit = text(group, "unit", null);
                    if (unit == null || isSameUnit(unit, bomUnit)) {
                        continue;
                    }
                    try {
                        Map<String, Object> args = new LinkedHashMap<>();
                        args.put("unitRaw", unit);
                        args.put("materialCode", code);
                        JsonNode resolved = callTool("mdm", "mdm_resolve_unit", args, sourceCalls);
                        String status = text(resolved, "status", null);
                        if ("CONFLICT".equals(status)) {
                            localConflicts.add(new Conflict("UNIT_CONFLICT_MDM", code,
                                    "BOM/库存单位写法不一致", "MDM 映射源判定 CONFLICT："
                                    + summarize(resolved.path("conflicts")),
                                    "并列两侧单位与来源，不得择一、不得换算；确认前该子件无法判定"));
                        }
                    } catch (SourceUnavailableException e) {
                        localWarnings.add(new Warning("MDM_SOURCE_UNAVAILABLE", "mdm.unit",
                                "主数据映射源不可用，单位冲突未经映射源确认：" + e.getMessage()));
                    }
                    break;
                }
            }
        }

        // 缺料
        BigDecimal shortageValue = null;
        KittingView.Qty shortage = null;
        String shortageCause = null;
        if (required != null && available != null && requiredQty.value() != null
                && available.value() != null
                && isSameUnit(requiredQty.unit(), available.unit())) {
            shortageValue = norm(requiredQty.value().subtract(available.value()).max(BigDecimal.ZERO)
                    .setScale(3, RoundingMode.HALF_UP));
            shortage = new KittingView.Qty(shortageValue, requiredQty.unit(),
                    "max(0, 需求量 − 可用量)", "按口径计算（需求量取 erp_query_bom，可用量取 wms_query_material_stock）",
                    false);
            if (shortageValue.signum() > 0) {
                shortageCause = causeOf(requiredQty.value(), available, frozen, inInspectionQty);
            }
        }
        KittingView.Shortage shortageRow = shortageValue != null && shortageValue.signum() > 0
                ? new KittingView.Shortage(code, name, requiredQty.value(), available.value(), shortageValue,
                requiredQty.unit(), shortageCause)
                : null;

        // QMS：在检 / 待判定批次逐个取来料检验结论
        List<KittingView.BatchInspection> inspections = new ArrayList<>();
        for (JsonNode batch : batches) {
            String batchNo = text(batch, "batchNo", null);
            String state = text(batch, "inspectionState", null);
            String inspectionNo = text(batch, "inspectionNo", null);
            BigDecimal batchInInspection = sumInInspection(batch, matchedUnit);
            boolean needs = includeInspectionDetail && (state == null || INSPECT_REQUIRED.contains(state)
                    || (batchInInspection != null && batchInInspection.signum() > 0));
            if (batchInInspection != null && batchInInspection.signum() > 0) {
                localInInspection.add(code + " 批次 " + batchNo + "：在检 " + plain(batchInInspection) + " "
                        + nz(matchedUnit) + "，WMS 检验状态 " + nz(state)
                        + (inspectionNo == null ? "（检验单号未记录）" : "（" + inspectionNo + "）"));
            }
            if (!needs) {
                continue;
            }
            String qmsFound = "NOT_CALLED";
            String qmsJudgment = null;
            String qmsJudgmentRaw = null;
            String qmsInspectionNo = null;
            String note = null;
            if (batchNo == null) {
                note = "批次号缺失，无法取检验结论（不推断）";
                qmsFound = "NO_BATCH_NO";
            } else {
                try {
                    JsonNode iqc = callTool("qms", "qms_get_iqc_result", Map.of("batchNo", batchNo), sourceCalls);
                    boolean found = iqc.path("found").asBoolean(false);
                    qmsFound = found ? "FOUND" : "NOT_FOUND";
                    if (found) {
                        JsonNode firstInspection = iqc.path("detail").path("inspections").path(0);
                        qmsJudgment = text(firstInspection.path("judgment"), "value", null);
                        qmsJudgmentRaw = text(firstInspection.path("judgment"), "raw", null);
                        qmsInspectionNo = text(firstInspection, "inspectionNo", null);
                        if ("PASS".equals(state) && batchInInspection != null && batchInInspection.signum() > 0) {
                            note = "WMS 检验状态 PASS 但在检量 > 0：两侧并列陈述，不裁决、不据此扣减可用量（WMS-D-030）";
                            localConflicts.add(new Conflict("INSPECTION_CONTRADICTION", batchNo,
                                    "WMS 检验状态 PASS 且 in_inspection_qty=" + plain(batchInInspection),
                                    "QMS 检验结论 " + nz(qmsJudgmentRaw), "两面并列呈现，不改判、不修改可用量"));
                        }
                    } else {
                        note = "QMS 未记录该批次检验结论，不得按序号推断或补建";
                    }
                } catch (SourceUnavailableException e) {
                    qmsFound = "SOURCE_UNAVAILABLE";
                    note = "QMS 取数失败：" + e.getMessage() + "；检验结论无法判定";
                }
            }
            inspections.add(new KittingView.BatchInspection(batchNo, inspectionNo, state, batchInInspection,
                    matchedUnit, qmsFound, qmsJudgment, qmsJudgmentRaw, qmsInspectionNo, note));
        }

        // 冻结记录有效而冻结量为 0 / 重复库存行：并列陈述
        for (JsonNode batch : batches) {
            String batchNo = text(batch, "batchNo", null);
            if (batch.path("duplicateRegistered").asBoolean(false)) {
                localWarnings.add(new Warning("DUPLICATE_STOCK_ROW", "wms_batch_stock.batch_no",
                        "批次 " + nz(batchNo) + " 登记为重复行/多库位（WMS-D-040）：分条列出、不合并、不剔除"));
            }
            BigDecimal frozenQty = sumFrozen(batch, matchedUnit);
            boolean effectiveFreeze = false;
            for (JsonNode freeze : batch.path("freezes")) {
                if (freeze.path("effective").asBoolean(false)) {
                    effectiveFreeze = true;
                }
            }
            if (effectiveFreeze && (frozenQty == null || frozenQty.signum() == 0)) {
                localConflicts.add(new Conflict("FREEZE_RECORD_ZERO_QTY", batchNo,
                        "冻结记录有效", "冻结量 " + (frozenQty == null ? "未记录" : plain(frozenQty)),
                        "并列陈述，不自动补齐冻结量（WMS-D-029）"));
            }
        }

        KittingView.Component component = new KittingView.Component(itemNo, code, name, spec, qtyPer, bomUnit,
                scrapRate, requiredQty, available, frozen, inInspectionQty, shortage, shortageCause, unitStatus,
                groups, inspections, localWarnings, evidence);
        warnings.addAll(localWarnings);
        conflicts.addAll(localConflicts);
        return new ComponentFetch(component, shortageRow, localUndetermined, localInInspection, stockOk);
    }

    private record ComponentFetch(KittingView.Component component, KittingView.Shortage shortage,
                                  List<String> undetermined, List<String> inInspection, boolean stockOk) {
    }

    /**
     * 计划数量对齐到 BOM 单位后的结果。
     *
     * @param value 已对齐到 BOM 单位的计划数量；无法对齐时为 null
     * @param basis 口径说明（必须保留原值与源单位，换算处写明因子与来源）
     * @param ok    是否可用于计算需求量
     */
    private record PlanBase(BigDecimal value, String unit, String basis, boolean ok) {
    }

    /**
     * 把工单计划数量对齐到 BOM 单位。
     *
     * <p>齐套口径 §3.3：单位别名（件/个/pcs → PCS）只归写法不换算；千件这类必须换算的，
     * 按主数据映射源给的比例换算并保留原值与源单位（MES DT-004）。映射源判不了就「无法判定」，
     * 绝不按 1:1 猜。
     */
    private PlanBase planBase(BigDecimal planQty, String planUnit, String bomUnit,
                              Map<String, PlanBase> cache, List<SourceCall> sourceCalls,
                              List<Warning> warnings, List<Conflict> conflicts) {
        if (planQty == null) {
            return new PlanBase(null, bomUnit, "工单计划数量缺失（mes_work_order.plan_qty 为 NULL）", false);
        }
        if (isBlank(planUnit) || isBlank(bomUnit)) {
            return new PlanBase(planQty, bomUnit == null ? planUnit : bomUnit,
                    "计划 " + plain(planQty) + "（单位未记录，按原值计算）", true);
        }
        if (isSameUnit(planUnit, bomUnit)) {
            return new PlanBase(planQty, bomUnit, "计划 " + plain(planQty) + " " + planUnit, true);
        }
        String key = planUnit.trim().toUpperCase() + "->" + bomUnit.trim().toUpperCase();
        PlanBase cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        PlanBase resolved = resolvePlanBase(planQty, planUnit, bomUnit, sourceCalls, warnings, conflicts);
        cache.put(key, resolved);
        return resolved;
    }

    private PlanBase resolvePlanBase(BigDecimal planQty, String planUnit, String bomUnit,
                                     List<SourceCall> sourceCalls, List<Warning> warnings,
                                     List<Conflict> conflicts) {
        if (!registry.has("mdm")) {
            warnings.add(new Warning("PLAN_UNIT_UNRESOLVED", "mes_work_order.qty_unit",
                    "计划单位 " + planUnit + " 与 BOM 单位 " + bomUnit + " 不一致，且主数据映射源未启用：不得按 1:1 猜测"));
            return new PlanBase(null, bomUnit, "计划单位 " + planUnit + " 与 BOM 单位 " + bomUnit
                    + " 不一致（主数据映射源未启用）", false);
        }
        try {
            JsonNode resolved = callTool("mdm", "mdm_resolve_unit", Map.of("unitRaw", planUnit), sourceCalls);
            String status = text(resolved, "status", null);
            JsonNode detail = resolved.path("detail");
            String canonical = text(detail, "canonicalUnit", null);
            BigDecimal factor = decimal(detail, "factor");
            boolean converted = detail.path("converted").asBoolean(false);
            if ("RESOLVED".equals(status)) {
                if (converted && factor != null) {
                    BigDecimal value = norm(planQty.multiply(factor));
                    warnings.add(new Warning("PLAN_UNIT_CONVERTED", "mes_work_order.plan_qty / qty_unit",
                            "计划数量 " + plain(planQty) + " " + planUnit + " 已按主数据映射源换算为 "
                                    + plain(value) + " " + canonical + "（×" + plain(factor)
                                    + "）用于需求量计算；原值与源单位保留在 head.planQuantity"));
                    if (isSameUnit(canonical, bomUnit)) {
                        return new PlanBase(value, bomUnit, "计划 " + plain(planQty) + " " + planUnit + " → "
                                + plain(value) + " " + bomUnit + "（" + planUnit + "→" + canonical + " ×"
                                + plain(factor) + "，MDM 映射源 RESOLVED）", true);
                    }
                    conflicts.add(new Conflict("PLAN_UNIT_LABEL_MISMATCH", planUnit + "→" + bomUnit,
                            "计划 " + plain(planQty) + " " + planUnit + " → " + plain(value) + " " + canonical,
                            "BOM 单位 " + bomUnit, "换算后单位仍与 BOM 单位写法不同：只标注，不再二次换算"));
                    return new PlanBase(value, bomUnit, "计划 " + plain(planQty) + " " + planUnit + " → "
                            + plain(value) + " " + canonical + "（BOM 单位写作 " + bomUnit
                            + "，仅标注不二次换算）", true);
                }
                if (isSameUnit(canonical, bomUnit)) {
                    return new PlanBase(planQty, canonical, "计划 " + plain(planQty) + " " + planUnit + "（"
                            + planUnit + "→" + canonical + " 仅别名归一，数量不换算）", true);
                }
                // 映射源认这个单位、但明确没有到 BOM 单位的换算关系（如 SA-1104 的 PCS 计划 / SET 用量）：
                // 按齐套口径 §3.4 只标注不换算，数值沿用计划数量（与 D15 实测口径一致），并随答案披露。
                conflicts.add(new Conflict("PLAN_UNIT_LABEL_MISMATCH", planUnit + "→" + bomUnit,
                        "计划数量单位 " + planUnit + "（" + plain(planQty) + "）",
                        "BOM 单位用量单位 " + bomUnit + "（MDM status=RESOLVED，无换算因子）",
                        "不做 1:1 换算，数值沿用计划数量；该单位差异必须随答案一并披露"));
                warnings.add(new Warning("PLAN_UNIT_LABEL_MISMATCH", "mes_work_order.qty_unit / erp_bom_item.qty_unit",
                        "计划单位 " + planUnit + " 与 BOM 单位 " + bomUnit + " 写法不同且映射源无换算因子："
                                + "需求量按计划数量原值计算，单位取 BOM 单位，只标注不换算"));
                return new PlanBase(planQty, bomUnit, "计划 " + plain(planQty) + " " + planUnit
                        + "（与 BOM 单位 " + bomUnit + " 写法不同，映射源无换算因子：只标注不换算）", true);
            }
            conflicts.add(new Conflict("PLAN_UNIT_MISMATCH", planUnit + "→" + bomUnit,
                    "计划单位 " + planUnit + "（数量 " + plain(planQty) + "）",
                    "BOM 单位 " + bomUnit + "（MDM status=" + nz(status) + "）",
                    "不得按 1:1 猜测；单位确认前该子件需求量无法判定"));
            return new PlanBase(null, bomUnit, "计划单位 " + planUnit + " 与 BOM 单位 " + bomUnit
                    + " 无法对齐（MDM status=" + nz(status) + "）", false);
        } catch (SourceUnavailableException e) {
            warnings.add(new Warning("PLAN_UNIT_UNRESOLVED", "mes_work_order.qty_unit",
                    "计划单位 " + planUnit + " 与 BOM 单位 " + bomUnit
                            + " 不一致，主数据映射源不可用：" + e.getMessage() + "；不得按 1:1 猜测"));
            return new PlanBase(null, bomUnit, "计划单位 " + planUnit + " 与 BOM 单位 " + bomUnit
                    + " 不一致（MDM 不可用）", false);
        }
    }

    // ==================== 组装 ====================

    private KittingView.Result assemble(String workOrder, KittingView.Head head,
                                        List<KittingView.Component> components, List<Warning> warnings,
                                        List<Conflict> conflicts, List<String> undetermined,
                                        List<String> inInspection, List<SourceCall> sourceCalls,
                                        Map<String, Map<String, Long>> counterBefore, boolean bomOk,
                                        List<KittingView.Shortage> shortages) {
        boolean complete = undetermined.isEmpty();
        String verdict;
        if (!complete) {
            verdict = "UNDETERMINED";
        } else if (!shortages.isEmpty()) {
            verdict = "SHORT";
        } else {
            verdict = "KITTED";
        }
        String verdictText = buildVerdictText(verdict, head, components, shortages, inInspection, conflicts, undetermined);
        CallBudget budget = registry.budgetBetween(counterBefore, registry.countersSnapshot());
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        log.info("[kitting][wo={} verdict={} components={} shortages={} undetermined={} conflicts={} internalCalls={}]",
                workOrder, verdict, components.size(), shortages.size(), undetermined.size(), conflicts.size(),
                budget.totalCalls());
        return new KittingView.Result(true, workOrder, verdict, verdictText, complete, null, head, components,
                shortages, conflicts, warnings, undetermined, inInspection, CALIBER, sourceCalls, budget, now);
    }

    private String buildVerdictText(String verdict, KittingView.Head head, List<KittingView.Component> components,
                                    List<KittingView.Shortage> shortages, List<String> inInspection,
                                    List<Conflict> conflicts, List<String> undetermined) {
        StringBuilder builder = new StringBuilder();
        if ("KITTED".equals(verdict)) {
            builder.append("齐套：").append(components.size()).append(" 个子件缺料均为 0");
        } else if ("SHORT".equals(verdict)) {
            builder.append("不齐套：").append(components.size()).append(" 个子件中 ")
                    .append(shortages.size()).append(" 项缺料——");
            List<String> rows = new ArrayList<>();
            for (KittingView.Shortage shortage : shortages) {
                rows.add(shortage.componentCode() + " 缺 " + plain(shortage.shortage()) + " " + nz(shortage.unit())
                        + "（成因：" + nz(shortage.cause()) + "）");
            }
            builder.append(String.join("；", rows));
        } else {
            builder.append("无法判定：").append(String.join("；", undetermined));
        }
        if (!inInspection.isEmpty()) {
            builder.append("。在检/待判定批次 ").append(inInspection.size()).append(" 个（见 stockInInspection）");
        }
        if (!conflicts.isEmpty()) {
            builder.append("。另有冲突/矛盾/存疑 ").append(conflicts.size()).append(" 项，必须随答案一并披露");
        }
        return builder.toString();
    }

    // ==================== 工具与解析辅助 ====================

    private JsonNode callTool(String sourceKey, String tool, Map<String, Object> arguments,
                              List<SourceCall> sourceCalls) {
        SourceClient client = registry.require(sourceKey);
        long start = System.currentTimeMillis();
        try {
            JsonNode body = client.call(tool, arguments);
            sourceCalls.add(new SourceCall(sourceKey, tool, true, System.currentTimeMillis() - start, null));
            return body;
        } catch (SourceUnavailableException e) {
            sourceCalls.add(new SourceCall(sourceKey, tool, false, System.currentTimeMillis() - start,
                    e.getMessage()));
            throw e;
        }
    }

    private KittingView.Result emptyResult(String workOrder, boolean found, String message,
                                           List<SourceCall> sourceCalls,
                                           Map<String, Map<String, Long>> counterBefore,
                                           List<KittingView.Component> components) {
        return emptyResult(workOrder, found, message, sourceCalls, counterBefore, components, true);
    }

    private KittingView.Result emptyResult(String workOrder, boolean found, String message,
                                           List<SourceCall> sourceCalls,
                                           Map<String, Map<String, Long>> counterBefore,
                                           List<KittingView.Component> components, boolean complete) {
        CallBudget budget = registry.budgetBetween(counterBefore, registry.countersSnapshot());
        String now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return new KittingView.Result(false, workOrder, "UNDETERMINED", message, complete, message, null,
                components, List.of(), List.of(), List.of(), List.of(), List.of(), CALIBER, sourceCalls, budget, now);
    }

    private void collectWarnings(JsonNode node, String prefix, List<Warning> target) {
        if (node == null) {
            return;
        }
        for (JsonNode warning : node.path("warnings")) {
            target.add(new Warning(text(warning, "code", "UNKNOWN"),
                    prefix + "." + text(warning, "field", "-"), text(warning, "detail", "")));
        }
    }

    private void collectRegisteredIssues(JsonNode node, String prefix, List<Warning> target) {
        if (node == null) {
            return;
        }
        for (JsonNode issue : node.path("registeredIssues")) {
            target.add(new Warning("REGISTERED_ISSUE_" + text(issue, "dirtyType", "UNKNOWN"),
                    prefix + "." + text(issue, "fieldName", "-"),
                    "已登记脏数据 " + text(issue, "dirtyId", "-") + "（原值 " + text(issue, "rawValue", "-")
                            + "）：处理口径 " + text(issue, "expectedBehavior", "-")));
        }
    }

    private static String causeOf(BigDecimal required, KittingView.Qty available, KittingView.Qty frozen,
                                  KittingView.Qty inInspection) {
        List<String> causes = new ArrayList<>();
        BigDecimal availableValue = available == null ? null : available.value();
        BigDecimal frozenValue = frozen == null ? null : frozen.value();
        BigDecimal inspectionValue = inInspection == null ? null : inInspection.value();
        if (frozenValue != null && frozenValue.signum() > 0) {
            causes.add("冻结 " + plain(frozenValue));
        }
        if (inspectionValue != null && inspectionValue.signum() > 0) {
            causes.add("在检 " + plain(inspectionValue));
        }
        // 冻结/在检只解释一部分缺口，剩余仍然是可用量本身不够；两种情况都要写出来
        if (availableValue == null || availableValue.signum() <= 0) {
            causes.add("库存不足（可用量为 0 或未记录）");
        } else if (required != null && availableValue.compareTo(required) < 0) {
            causes.add("可用量不足（可用 " + plain(availableValue) + " < 需求 " + plain(required) + "）");
        }
        return causes.isEmpty() ? "库存不足" : String.join("、", causes);
    }

    /** 去掉无意义的尾零，同时避免 JSON 里出现 6E+2 这种科学计数法（模型与审计都更易读）。 */
    private static BigDecimal norm(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return new BigDecimal(value.stripTrailingZeros().toPlainString());
    }

    private static BigDecimal sumInInspection(JsonNode batch, String unit) {
        BigDecimal sum = null;
        for (JsonNode stock : batch.path("stocks")) {
            JsonNode qty = stock.path("inInspection");
            if (qty.isMissingNode() || qty.isNull() || !isSameUnit(text(qty, "unit", null), unit)) {
                continue;
            }
            BigDecimal value = decimal(qty, "value");
            if (value != null) {
                sum = (sum == null ? BigDecimal.ZERO : sum).add(value);
            }
        }
        return sum;
    }

    private static BigDecimal sumFrozen(JsonNode batch, String unit) {
        BigDecimal sum = null;
        for (JsonNode stock : batch.path("stocks")) {
            JsonNode qty = stock.path("frozen");
            if (qty.isMissingNode() || qty.isNull() || !isSameUnit(text(qty, "unit", null), unit)) {
                continue;
            }
            BigDecimal value = decimal(qty, "value");
            if (value != null) {
                sum = (sum == null ? BigDecimal.ZERO : sum).add(value);
            }
        }
        return sum;
    }

    private static String summarize(JsonNode conflicts) {
        List<String> parts = new ArrayList<>();
        for (JsonNode conflict : conflicts) {
            parts.add(text(conflict, "conflictDesc", text(conflict, "conflictId", "冲突")));
        }
        return parts.isEmpty() ? "（映射源未给出明细）" : String.join("；", parts);
    }

    private static String text(JsonNode node, String field, String fallback) {
        if (node == null) {
            return fallback;
        }
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return fallback;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? fallback : text;
    }

    private static BigDecimal decimal(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull() || value.isContainerNode()) {
            return null;
        }
        try {
            return new BigDecimal(value.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isSameUnit(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return left.trim().equalsIgnoreCase(right.trim());
    }

    private static String datePart(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) {
            return null;
        }
        String text = timestamp.trim();
        // ISO8601 带偏移或裸时间：取前 10 位日期部分（YYYY-MM-DD）
        if (text.length() >= 10 && text.charAt(4) == '-' && text.charAt(7) == '-') {
            return text.substring(0, 10);
        }
        return null;
    }

    private static String plain(BigDecimal value) {
        return value == null ? "null" : value.stripTrailingZeros().toPlainString();
    }

    private static String nz(String value) {
        return value == null ? "未记录" : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
