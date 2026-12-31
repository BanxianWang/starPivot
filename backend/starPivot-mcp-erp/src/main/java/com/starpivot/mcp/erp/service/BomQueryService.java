package com.starpivot.mcp.erp.service;

import com.starpivot.mcp.erp.dal.ErpReadOnlyRepository;
import com.starpivot.mcp.erp.dal.Rows;
import com.starpivot.mcp.erp.dto.BomView;
import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.ErpCommonView.TimeField;
import com.starpivot.mcp.erp.support.DataQuality;
import com.starpivot.mcp.erp.support.ErpViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import static com.starpivot.mcp.erp.support.DataQuality.warn;

/**
 * BOM 查询：按物料编码 + 可选版本 + 可选 as-of 日期返回物料清单。
 *
 * <p><b>本工具最重要的口径是「版本与生效日期必须可解释」</b>（D10 验收：SA-1102 的 V1 与 V2
 * 按生效区间切换）。因此：
 * <ol>
 *   <li>{@code asOfDate} 的解释口径原样回给调用方（{@code asOfInterpretation}），
 *       date-only 视为「当日 23:59:59.999 +08:00」，让 2026-09-30 仍落在 V1 有效期内；</li>
 *   <li>同一时点多个版本生效 → <b>全部返回并标 ambiguous=true</b>，不替调用方挑「当前 BOM」；</li>
 *   <li>指定版本但在该时点不生效 → 仍返回该版本并标 effectiveAtAsOf=false，不擅自换成别的版本；</li>
 *   <li>没指定版本时返回全部版本，并给出每个版本的 effectiveNow，供调用方显式选择。</li>
 * </ol>
 *
 * <p>用量与损耗率缺失时返回 null（禁止补 1 / 补 0）；跨单位不求和，也不做 1:1 换算。
 */
@Service
public class BomQueryService {

    private static final Logger log = LoggerFactory.getLogger(BomQueryService.class);

    private static final List<String> SOURCE_TABLES =
            List.of("erp_bom", "erp_bom_item", "erp_material", "erp_dirty_log");

    private final ErpReadOnlyRepository repository;

    public BomQueryService(ErpReadOnlyRepository repository) {
        this.repository = repository;
    }

    public BomView.Result getBom(String rawMaterialCode, String rawVersion, String rawAsOf) {
        String materialCode = ErpViews.normalizeCode(rawMaterialCode);
        if (materialCode == null) {
            return new BomView.Result(false, null,
                    "物料（父项）编码不能为空。本工具要求完整物料编码（如 SA-1102 / FG-1201），"
                            + "不支持按名称或规格模糊查询。", null);
        }

        Optional<Rows.MaterialRow> parentFound = repository.findMaterial(materialCode);
        if (parentFound.isEmpty()) {
            return new BomView.Result(false, materialCode,
                    "ERP 库中不存在物料编码 " + materialCode + "。本工具对物料编码做精确匹配（大小写统一为大写），"
                            + "不支持前缀、名称或规格模糊查询；请先确认编码本身。", null);
        }
        Rows.MaterialRow parent = parentFound.get();

        String requestedVersion;
        try {
            requestedVersion = DataQuality.normalizeVersion(rawVersion);
        } catch (IllegalArgumentException invalid) {
            return new BomView.Result(false, materialCode, invalid.getMessage(), null);
        }

        DataQuality.AsOf asOf;
        try {
            asOf = DataQuality.parseAsOf(rawAsOf);
        } catch (IllegalArgumentException invalid) {
            return new BomView.Result(false, materialCode, invalid.getMessage(), null);
        }

        List<Rows.BomRow> allBoms = repository.findBomsByParent(materialCode);
        List<DataQualityWarning> warnings = new ArrayList<>();
        ErpViews.addStatusWarning(warnings, "erp_material.status", parent.status());

        if (allBoms.isEmpty()) {
            warnings.add(warn("NO_BOM_DEFINED", "erp_bom",
                    "物料存在，但 erp_bom 中没有任何版本：只能认为「BOM 未维护」，不能认为「该物料无子件」。"));
            return new BomView.Result(true, materialCode, null,
                    buildDetail(parent, requestedVersion, asOf, List.of(), warnings, List.of(),
                            "NO_BOM_DEFINED", false, null));
        }

        // ---------------- 版本过滤 ----------------
        List<Rows.BomRow> candidates = allBoms;
        if (requestedVersion != null) {
            candidates = allBoms.stream()
                    .filter(bom -> requestedVersion.equals(versionLabel(bom.version())))
                    .toList();
            if (candidates.isEmpty()) {
                String available = allBoms.stream()
                        .map(Rows.BomRow::version)
                        .filter(Objects::nonNull)
                        .distinct()
                        .collect(Collectors.joining("、"));
                return new BomView.Result(false, materialCode,
                        "物料 " + materialCode + " 没有版本 " + requestedVersion
                                + "；该物料现有版本：" + (available.isEmpty() ? "（版本号为空）" : available)
                                + "。版本号请用 V1 / V2 写法，不要写序号之外的描述。", null);
            }
        }

        // ---------------- 生效判定 ----------------
        Map<String, Boolean> effectiveAtAsOf = new LinkedHashMap<>();
        Map<String, Boolean> effectiveNow = new LinkedHashMap<>();
        OffsetDateTime now = OffsetDateTime.now(DataQuality.ZONE);
        for (Rows.BomRow bom : candidates) {
            effectiveAtAsOf.put(bom.bomId(), asOf == null ? null : effectiveAt(bom, asOf.instant()));
            effectiveNow.put(bom.bomId(), effectiveAt(bom, now));
        }

        boolean ambiguous = false;
        String selectionBasis;
        List<Rows.BomRow> returned;

        if (asOf != null) {
            List<Rows.BomRow> hit = candidates.stream()
                    .filter(bom -> Boolean.TRUE.equals(effectiveAtAsOf.get(bom.bomId())))
                    .toList();
            if (hit.isEmpty()) {
                if (requestedVersion != null) {
                    warnings.add(warn("VERSION_NOT_EFFECTIVE", "erp_bom.effective_from/effective_to",
                            "请求版本 " + requestedVersion + " 在 " + asOf.instant()
                                    + " 不在生效区间内：仍返回该版本并标 effectiveAtAsOf=false，"
                                    + "不自动替换成其它版本。"));
                    selectionBasis = "REQUESTED_VERSION_NOT_EFFECTIVE";
                } else {
                    warnings.add(warn("NO_VERSION_EFFECTIVE", "erp_bom.effective_from/effective_to",
                            "在 " + asOf.instant() + " 没有任何版本生效：返回全部候选版本并标 effectiveAtAsOf=false，"
                                    + "请人工确认版本策略，不要任选一版当作生效 BOM。"));
                    selectionBasis = "NO_VERSION_EFFECTIVE_AT_ASOF";
                }
                returned = candidates;
            } else if (hit.size() == 1) {
                returned = hit;
                selectionBasis = "EFFECTIVE_AT_ASOF";
            } else {
                ambiguous = true;
                warnings.add(warn("MULTIPLE_VERSIONS_EFFECTIVE", "erp_bom.effective_from/effective_to",
                        "在 " + asOf.instant() + " 有 " + hit.size() + " 个版本同时生效（"
                                + hit.stream().map(Rows.BomRow::bomId).collect(Collectors.joining("、"))
                                + "）：存在数据冲突，全部返回并标 ambiguous=true，禁止任选其一充当当前 BOM。"));
                returned = hit;
                selectionBasis = "MULTIPLE_EFFECTIVE_AT_ASOF";
            }
        } else {
            returned = candidates;
            if (requestedVersion != null) {
                selectionBasis = "VERSION_REQUESTED";
            } else if (candidates.size() > 1) {
                ambiguous = true;
                warnings.add(warn("MULTIPLE_VERSIONS_AVAILABLE", "erp_bom.version",
                        "该物料有 " + candidates.size() + " 个 BOM 版本（"
                                + candidates.stream().map(Rows.BomRow::version).collect(Collectors.joining("、"))
                                + "）：未传 asOfDate 时全部返回并标 ambiguous=true，"
                                + "调用方必须按生效日期或显式版本再查一次。"));
                selectionBasis = "ALL_VERSIONS";
            } else {
                selectionBasis = "SINGLE_VERSION";
            }
        }

        String selectedBomId = null;
        if (returned.size() == 1) {
            Boolean effective = effectiveAtAsOf.get(returned.get(0).bomId());
            if (!Boolean.FALSE.equals(effective)) {
                selectedBomId = returned.get(0).bomId();
            }
        }

        // ---------------- 子件与脏数据 ----------------
        List<String> bomIds = returned.stream().map(Rows.BomRow::bomId).toList();
        List<Rows.BomItemRow> allItems = repository.listBomItems(bomIds);
        Map<String, List<Rows.BomItemRow>> itemsByBom = allItems.stream()
                .collect(Collectors.groupingBy(Rows.BomItemRow::bomId, LinkedHashMap::new, Collectors.toList()));

        List<String> componentCodes = allItems.stream()
                .map(Rows.BomItemRow::componentCode)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<String, Rows.MaterialRow> components = repository.listMaterials(componentCodes).stream()
                .collect(Collectors.toMap(Rows.MaterialRow::materialCode, row -> row, (a, b) -> a));

        List<String> dirtyKeys = new ArrayList<>();
        returned.forEach(bom -> itemsByBom.getOrDefault(bom.bomId(), List.of())
                .forEach(item -> dirtyKeys.add(bom.bomId() + "/" + item.itemNo())));
        List<Rows.DirtyLogRow> dirtyLogs = repository.listDirtyLogs(dirtyKeys);
        Map<String, List<RegisteredIssue>> issuesByKey = dirtyLogs.stream()
                .collect(Collectors.groupingBy(Rows.DirtyLogRow::recordKey, LinkedHashMap::new,
                        Collectors.mapping(ErpViews::toIssue, Collectors.toList())));

        List<BomView.Bom> bomViews = new ArrayList<>();
        for (Rows.BomRow bom : returned) {
            List<DataQualityWarning> bomWarnings = new ArrayList<>();
            ErpViews.addStatusWarning(bomWarnings, "erp_bom.status", bom.status());
            if (DataQuality.isObsoleteStatus(bom.status())) {
                bomWarnings.add(warn("STATUS_OBSOLETE", "erp_bom.status",
                        "版本状态为「" + bom.status() + "」：引用该 BOM 前必须显式说明它已失效。"));
            }

            DataQuality.TimeValue fromValue = DataQuality.normalizeTime(bom.effectiveFrom());
            ErpViews.addTimeWarning(bomWarnings, "erp_bom.effective_from", fromValue);
            DataQuality.TimeValue toValue = DataQuality.normalizeTime(bom.effectiveTo());
            // effective_to 为 NULL 表示「长期有效」，不是缺失，所以只在原值非空且解析不了时告警
            if (bom.effectiveTo() != null && !bom.effectiveTo().isBlank()) {
                ErpViews.addTimeWarning(bomWarnings, "erp_bom.effective_to", toValue);
            }

            Boolean effectiveAt = effectiveAtAsOf.get(bom.bomId());
            if (asOf != null && effectiveAt == null) {
                bomWarnings.add(warn("MISSING_VALUE", "erp_bom.effective_from/effective_to",
                        "生效区间无法解析：无法判定该版本在请求时点是否生效（effectiveAtAsOf=null），不按其它版本推测。"));
            }

            List<BomView.Item> itemViews = new ArrayList<>();
            for (Rows.BomItemRow item : itemsByBom.getOrDefault(bom.bomId(), List.of())) {
                itemViews.add(buildItem(bom.bomId(), item, components, issuesByKey));
            }

            bomViews.add(new BomView.Bom(
                    bom.bomId(),
                    bom.version(),
                    bom.status(),
                    TimeField.of(fromValue),
                    TimeField.of(toValue),
                    effectiveAt,
                    effectiveNow.get(bom.bomId()),
                    itemViews.size(),
                    itemViews,
                    bom.remark(),
                    bomWarnings,
                    itemsByBom.getOrDefault(bom.bomId(), List.of()).stream()
                            .flatMap(item -> issuesByKey.getOrDefault(bom.bomId() + "/" + item.itemNo(),
                                    List.of()).stream())
                            .toList()));
        }

        BomView.Detail detail = buildDetail(parent, requestedVersion, asOf, bomViews, warnings,
                dirtyLogs.stream().map(ErpViews::toIssue).toList(), selectionBasis, ambiguous, selectedBomId);

        log.info("erp_query_bom material={} version={} asOf={} returnedBoms={} ambiguous={} warnings={}",
                materialCode, requestedVersion, asOf == null ? null : asOf.instant(),
                bomViews.size(), ambiguous, warnings.size());
        return new BomView.Result(true, materialCode, null, detail);
    }

    /** 组装一个子件，并对用量 / 损耗率 / 单位 / 主数据关联逐项告警。 */
    private BomView.Item buildItem(String bomId, Rows.BomItemRow item,
                                   Map<String, Rows.MaterialRow> components,
                                   Map<String, List<RegisteredIssue>> issuesByKey) {
        List<DataQualityWarning> warnings = new ArrayList<>();
        Rows.MaterialRow component = item.componentCode() == null ? null : components.get(item.componentCode());

        if (item.componentCode() == null || item.componentCode().isBlank()) {
            warnings.add(warn("MISSING_VALUE", "erp_bom_item.component_code",
                    "子件编码为空：名称/规格返回 null，不做任何推断。"));
        } else if (component == null) {
            warnings.add(warn("ORPHAN_REFERENCE", "erp_bom_item.component_code",
                    "子件编码 " + item.componentCode() + " 在 erp_material 中不存在：名称/规格返回 null。"));
        }

        if (item.qtyPer() == null) {
            warnings.add(warn("MISSING_VALUE", "erp_bom_item.qty_per",
                    "单位用量未维护：返回 null，禁止补 1 或用金额反推（DT-009）。"));
        }
        if (item.scrapRate() == null) {
            warnings.add(warn("MISSING_VALUE", "erp_bom_item.scrap_rate",
                    "损耗率未维护：返回 null，禁止补 0（DT-010）。"));
        }

        String unitRaw = item.qtyUnit();
        String unit = DataQuality.normalizeUnit(unitRaw);
        ErpViews.addUnitWarning(warnings, "erp_bom_item.qty_unit", unitRaw, unit);

        String materialUnit = component == null ? null : DataQuality.normalizeUnit(component.unit());
        boolean mismatch = unit != null && materialUnit != null && !unit.equals(materialUnit);
        if (mismatch) {
            warnings.add(warn("UNIT_MISMATCH_WITH_MASTER", "erp_bom_item.qty_unit",
                    "BOM 单位「" + unit + "」与物料主数据单位「" + materialUnit
                            + "」不一致：不做 1:1 换算，用量必须按 BOM 单位引用并标注。"));
        }

        return new BomView.Item(
                item.itemNo(),
                item.componentCode(),
                component == null ? null : component.materialName(),
                component == null ? null : component.spec(),
                item.qtyPer(),
                unit,
                unitRaw,
                DataQuality.isUnitSynonym(unitRaw, unit),
                item.scrapRate(),
                "%",
                item.scrapRate() == null
                        ? "损耗率未维护（DT-010）：需求只能按「计划数 × 单位用量」算出不含损耗的下限，"
                        + "不得补 0 当作真实需求。"
                        : "损耗率以百分数存储（1.000 = 1%）：需求 = 计划数 × 单位用量 × (1 + scrapRate/100)。",
                materialUnit,
                mismatch,
                warnings,
                issuesByKey.getOrDefault(bomId + "/" + item.itemNo(), List.of()));
    }

    private BomView.Detail buildDetail(Rows.MaterialRow parent, String requestedVersion, DataQuality.AsOf asOf,
                                       List<BomView.Bom> boms, List<DataQualityWarning> warnings,
                                       List<RegisteredIssue> issues, String selectionBasis,
                                       boolean ambiguous, String selectedBomId) {
        return new BomView.Detail(
                parent.materialCode(),
                parent.materialName(),
                parent.spec(),
                DataQuality.normalizeUnit(parent.unit()),
                parent.status(),
                requestedVersion,
                asOf == null ? null : asOf.raw(),
                asOf == null ? null : asOf.instant().toString(),
                asOf == null ? null : asOf.interpretation(),
                selectedBomId,
                ambiguous,
                selectionBasis,
                boms,
                warnings,
                issues,
                ErpViews.source(repository, SOURCE_TABLES));
    }

    /**
     * 版本在给定时点是否生效。生效区间左闭右闭（种子数据 effective_to 写作 2026-09-30T23:59:59，
     * 语义就是「含这一秒」）。
     *
     * @return null 表示无法判定（effective_from 缺失或区间无法解析），不是 false
     */
    private static Boolean effectiveAt(Rows.BomRow bom, OffsetDateTime at) {
        OffsetDateTime from = DataQuality.parseTime(bom.effectiveFrom());
        if (from == null) {
            return null;
        }
        if (at.isBefore(from)) {
            return false;
        }
        String toRaw = bom.effectiveTo();
        if (toRaw == null || toRaw.isBlank()) {
            return true;
        }
        OffsetDateTime to = DataQuality.parseTime(toRaw);
        if (to == null) {
            return null;
        }
        return !at.isAfter(to);
    }

    /** 版本号归一为 V1 / V2 形态，便于与源表写法比较（源表缺 V 前缀时也能对上）。 */
    private static String versionLabel(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim().toUpperCase(Locale.ROOT);
        String digits = text.startsWith("V") ? text.substring(1) : text;
        return digits.matches("\\d+") ? "V" + digits : text;
    }

}
