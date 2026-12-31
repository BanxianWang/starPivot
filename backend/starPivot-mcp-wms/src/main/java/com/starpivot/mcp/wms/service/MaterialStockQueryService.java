package com.starpivot.mcp.wms.service;

import com.starpivot.mcp.wms.dal.Rows;
import com.starpivot.mcp.wms.dal.WmsReadOnlyRepository;
import com.starpivot.mcp.wms.dto.MaterialStockView;
import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.support.DataQuality;
import com.starpivot.mcp.wms.support.WmsViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.starpivot.mcp.wms.support.DataQuality.warn;

/**
 * 物料级库存查询：齐套核查（S1）按物料取数的那一步。
 *
 * <p>与 {@link BatchStockQueryService}（批次级）的区别是入口从「批号」换成「物料编码」，
 * 口径完全一致：可用 / 冻结 / 在检三列分列、缺失返回 null、同批多库位分条、矛盾只陈述不裁决。
 * 额外多两条物料级约束：
 * <ol>
 *   <li><b>不跨单位相加</b>：同一物料的不同批次可能登记成不同单位（如半成品应为 SET 却登记 PCS，
 *       WMS-D-011），此时 {@code totals} 不可计算，只给 {@code unitGroups} 分组值；齐套判定必须取与
 *       BOM 一致的单位，混单位相加会把「350 SET + 250 PCS」算成 600 这种伪合计。</li>
 *   <li><b>登记重复行不替调用方剔除</b>：多库位/重复库存行（WMS-D-040）只标注批次与行，
 *       是否剔除要等 T18 主数据确认；本服务不合并、不取最大值、不自行去重。</li>
 * </ol>
 */
@Service
public class MaterialStockQueryService {

    private static final Logger log = LoggerFactory.getLogger(MaterialStockQueryService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "wms_batch", "wms_batch_stock", "wms_freeze_record", "wms_dirty_log");

    private final WmsReadOnlyRepository repository;

    public MaterialStockQueryService(WmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public MaterialStockView.Result getMaterialStock(String rawMaterialCode) {
        String materialCode = WmsViews.normalizeMaterialCode(rawMaterialCode);
        if (materialCode == null) {
            return new MaterialStockView.Result(false, null,
                    "物料编码不能为空。本工具要求完整物料编码（如 SA-1104 / RM-0004），"
                            + "不支持按名称、规格或前缀查询。", null);
        }

        List<Rows.BatchRow> batchRows = repository.listBatchesByMaterial(materialCode);
        List<Rows.StockRow> stockRows = repository.listStocksByMaterial(materialCode);
        List<Rows.FreezeRow> freezeRows = repository.listFreezesByMaterial(materialCode);

        if (batchRows.isEmpty() && stockRows.isEmpty()) {
            return new MaterialStockView.Result(false, materialCode,
                    "WMS 中不存在物料 " + materialCode + "：wms_batch 与 wms_batch_stock（含批次主数据）都没有该物料。"
                            + "本工具对物料编码做精确匹配（去空白并统一大写），不补零、不按名称或规格匹配，"
                            + "也不把「物料在 WMS 无库存」写成 0 —— 没有任何批次就是没有记录，不是零库存。", null);
        }

        List<DataQualityWarning> warnings = new ArrayList<>();

        Map<String, Rows.BatchRow> batchByNo = new LinkedHashMap<>();
        for (Rows.BatchRow row : batchRows) {
            batchByNo.put(row.batchNo(), row);
        }
        Map<String, List<Rows.StockRow>> stocksByBatch = new LinkedHashMap<>();
        List<String> stockIds = new ArrayList<>();
        for (Rows.StockRow row : stockRows) {
            stocksByBatch.computeIfAbsent(row.batchNo(), key -> new ArrayList<>()).add(row);
            stockIds.add(row.stockId());
        }
        Map<String, List<Rows.FreezeRow>> freezesByBatch = new LinkedHashMap<>();
        for (Rows.FreezeRow row : freezeRows) {
            freezesByBatch.computeIfAbsent(row.batchNo(), key -> new ArrayList<>()).add(row);
        }

        Map<String, Rows.DirtyLogRow> mergedIssues = collectIssueRows(batchByNo.keySet(), stockIds);
        Set<String> duplicateBatches = duplicateRegisteredBatches(mergedIssues, batchByNo.keySet());

        List<MaterialStockView.BatchLine> batchLines = new ArrayList<>();
        for (Rows.BatchRow batch : batchRows) {
            batchLines.add(toBatchLine(batch, stocksByBatch.getOrDefault(batch.batchNo(), List.of()),
                    freezesByBatch.getOrDefault(batch.batchNo(), List.of()),
                    duplicateBatches.contains(batch.batchNo()), warnings));
        }

        List<MaterialStockView.UnitGroup> unitGroups = buildUnitGroups(stockRows);
        MaterialStockView.Totals totals = buildTotals(stockRows, unitGroups, duplicateBatches, warnings);

        List<RegisteredIssue> issues = mergedIssues.values().stream().map(WmsViews::toIssue).toList();
        MaterialStockView.Detail detail = new MaterialStockView.Detail(
                materialCode, batchLines.size(), stockRows.size(), batchLines, totals, unitGroups,
                warnings, issues, WmsViews.source(repository, SOURCE_TABLES));

        log.info("wms_query_material_stock material={} batches={} stocks={} units={} totComputable={} warnings={}",
                materialCode, batchLines.size(), stockRows.size(), unitGroups.size(), totals.computable(),
                warnings.size());
        return new MaterialStockView.Result(true, materialCode, null, detail);
    }

    // ---------------------------------------------------------------- 批次行

    private MaterialStockView.BatchLine toBatchLine(Rows.BatchRow batch, List<Rows.StockRow> stocks,
                                                    List<Rows.FreezeRow> freezes, boolean duplicateRegistered,
                                                    List<DataQualityWarning> warnings) {
        String prefix = "wms_batch[" + batch.batchNo() + "].";
        String inspectionRaw = batch.inspectionState();
        String inspection = DataQuality.normalizeInspectionState(inspectionRaw);

        if (batch.inspectionNo() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "inspection_no",
                    "检验单号未记录：返回 null，禁止按批次号或日期猜一个 IQC 号。"));
        }
        if (inspectionRaw == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "inspection_state",
                    "检验结论未记录：返回 null，不得推断为 PASS（WMS-D-008）。"));
        } else if ("待定".equals(inspectionRaw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "inspection_state",
                    "原值「待定」归一为 PENDING，原值保留；不得推断为 PASS/FAIL（WMS-D-021）。"));
        } else if (!DataQuality.isKnownInspectionState(inspection)) {
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "inspection_state",
                    "检验结论「" + inspectionRaw + "」不在 PASS/FAIL/CONCESSION/PENDING/NOT_INSPECTED 内："
                            + "原样返回并标注，不猜测语义。"));
        }

        List<MaterialStockView.StockLine> lines = new ArrayList<>();
        Set<String> statuses = new LinkedHashSet<>();
        BigDecimal frozenSum = BigDecimal.ZERO;
        BigDecimal inInspectionSum = BigDecimal.ZERO;
        boolean frozenSumOk = true;
        for (Rows.StockRow row : stocks) {
            lines.add(toStockLine(row, warnings));
            String status = DataQuality.normalizeStockStatus(row.stockStatus());
            statuses.add(status == null ? "UNKNOWN" : status);
            if (row.frozenQty() == null) {
                frozenSumOk = false;
            } else {
                frozenSum = frozenSum.add(row.frozenQty());
            }
            if (row.inInspectionQty() != null) {
                inInspectionSum = inInspectionSum.add(row.inInspectionQty());
            }
        }

        if (stocks.size() > 1) {
            warnings.add(warn("DUPLICATE_STOCK_ROW", prefix + "wms_batch_stock",
                    "该批次有 " + stocks.size() + " 条库存记录（多库位或重复行）：按库位分条返回，"
                            + "不合并、不取最大值、不把多条相加成一个可用量（WMS-D-040）。"));
        }
        if (duplicateRegistered) {
            warnings.add(warn("DUPLICATE_STOCK_ROW", prefix + "wms_batch_stock",
                    "该批次在 wms_dirty_log 登记为重复库存行（WMS-D-040）：本工具只标注、不替调用方剔除，"
                            + "是否去重需由 T18 共享主数据确认，齐套判定时必须说明该行存在。"));
        }
        if ("PASS".equals(inspection) && inInspectionSum.compareTo(BigDecimal.ZERO) > 0) {
            warnings.add(warn("QC_INSPECTION_CONFLICT", prefix + "inspection_state",
                    "检验结论为 PASS，但该批在检量合计为 " + inInspectionSum.stripTrailingZeros().toPlainString()
                            + "：两边并列呈现，不裁决以哪边为准，也不据此扣减可用量（WMS-D-030）。"));
        }
        List<Rows.FreezeRow> effective = freezes.stream()
                .filter(f -> DataQuality.isEffectiveFreeze(DataQuality.normalizeFreezeStatus(f.freezeStatus())))
                .toList();
        if (!effective.isEmpty() && frozenSumOk && frozenSum.compareTo(BigDecimal.ZERO) == 0) {
            warnings.add(warn("FREEZE_STOCK_CONFLICT", prefix + "wms_batch_stock.frozen_qty",
                    "冻结记录有效（" + effective.size() + " 条）但库存冻结量为 0：两边并列陈述，"
                            + "不自动补齐冻结量（WMS-D-029）。"));
        }

        List<MaterialStockView.FreezeLine> freezeLines = freezes.stream().map(this::toFreezeLine).toList();
        return new MaterialStockView.BatchLine(batch.batchNo(), batch.materialCode(), batch.materialType(),
                batch.supplierCode(), batch.inspectionNo(), inspection, inspectionRaw,
                String.join("/", statuses), stocks.size() > 1, duplicateRegistered, lines, freezeLines);
    }

    private MaterialStockView.StockLine toStockLine(Rows.StockRow row, List<DataQualityWarning> warnings) {
        String prefix = "wms_batch_stock[" + row.stockId() + "].";
        var available = WmsViews.quantity(row.availableQty(), row.qtyUnit());
        var frozen = WmsViews.quantity(row.frozenQty(), row.qtyUnit());
        var inInspection = WmsViews.quantity(row.inInspectionQty(), row.qtyUnit());

        if (row.availableQty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "available_qty",
                    "可用量为 NULL：原样返回 null，不得按「在库 - 冻结 - 在检」推算（WMS-D-004）。"));
        }
        if (row.frozenQty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "frozen_qty",
                    "冻结量为 NULL：原样返回 null，不得按冻结记录条数或原因推断数量。"));
        }
        if (row.inInspectionQty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "in_inspection_qty",
                    "在检量为 NULL：原样返回 null，不得与可用量合并。"));
        }
        if (available.unitSynonym() || frozen.unitSynonym() || inInspection.unitSynonym()) {
            warnings.add(warn("UNIT_SYNONYM", prefix + "qty_unit",
                    "单位「" + row.qtyUnit() + "」已归一为 " + available.unit()
                            + "（只是别名写法，数量未换算）（WMS-D-013）。"));
        }
        if (available.conversionNote() != null) {
            warnings.add(warn("UNIT_CONVERSION", prefix + "qty_unit", available.conversionNote()));
        }
        String statusRaw = row.stockStatus();
        String status = DataQuality.normalizeStockStatus(statusRaw);
        if (statusRaw == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "stock_status",
                    "库存状态未记录：返回 null，禁止按可用量是否大于 0 推断状态。"));
        } else if (!DataQuality.isKnownStockStatus(status)) {
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "stock_status",
                    "库存状态「" + statusRaw + "」不在枚举内：原样返回并标注（WMS-D-022）。"));
        }
        var updatedAt = WmsViews.time(row.updatedAt());
        if (updatedAt.inferred()) {
            warnings.add(warn("NAIVE_TIMEZONE", prefix + "updated_at",
                    "库存更新时间缺少时区，按工厂默认 +08:00 解释并标 inferred，原值不改写（WMS-D-020）。"));
        } else if (updatedAt.unparseable()) {
            warnings.add(warn("TIME_UNPARSEABLE", prefix + "updated_at",
                    "库存更新时间「" + updatedAt.value() + "」无法解析，原样返回。"));
        }

        return new MaterialStockView.StockLine(row.stockId(), row.warehouseCode(), row.locationCode(),
                available, frozen, inInspection, status, statusRaw, updatedAt);
    }

    private MaterialStockView.FreezeLine toFreezeLine(Rows.FreezeRow row) {
        String status = DataQuality.normalizeFreezeStatus(row.freezeStatus());
        return new MaterialStockView.FreezeLine(row.freezeNo(), row.freezeReason(),
                DataQuality.reasonLanguage(row.freezeReason()), status,
                DataQuality.isEffectiveFreeze(status), WmsViews.time(row.freezeTime()),
                WmsViews.time(row.releaseTime()), row.relatedDocNo());
    }

    // ---------------------------------------------------------------- 汇总

    /** 按单位分组求和：只累加非空值，数量为 NULL 的行在 warnings 里已单独标注。 */
    private List<MaterialStockView.UnitGroup> buildUnitGroups(List<Rows.StockRow> stockRows) {
        Map<String, List<Rows.StockRow>> byUnit = new LinkedHashMap<>();
        for (Rows.StockRow row : stockRows) {
            String unit = DataQuality.normalizeUnit(row.qtyUnit());
            byUnit.computeIfAbsent(unit == null ? "UNKNOWN" : unit, key -> new ArrayList<>()).add(row);
        }
        List<MaterialStockView.UnitGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<Rows.StockRow>> entry : byUnit.entrySet()) {
            BigDecimal available = sum(entry.getValue(), Rows.StockRow::availableQty);
            BigDecimal frozen = sum(entry.getValue(), Rows.StockRow::frozenQty);
            BigDecimal inInspection = sum(entry.getValue(), Rows.StockRow::inInspectionQty);
            BigDecimal book = (available == null || frozen == null || inInspection == null)
                    ? null : available.add(frozen).add(inInspection);
            groups.add(new MaterialStockView.UnitGroup(entry.getKey(), available, frozen, inInspection,
                    book, entry.getValue().size(),
                    entry.getValue().stream().map(Rows.StockRow::stockId).toList()));
        }
        return groups;
    }

    private MaterialStockView.Totals buildTotals(List<Rows.StockRow> stockRows,
                                                 List<MaterialStockView.UnitGroup> unitGroups,
                                                 Set<String> duplicateBatches,
                                                 List<DataQualityWarning> warnings) {
        List<String> duplicateList = duplicateBatches.stream().sorted().toList();
        if (stockRows.isEmpty()) {
            return new MaterialStockView.Totals(false, null, null, null, null, null, 0, 0, duplicateList,
                    "该物料没有任何库存行（只有批次主数据或只有冻结记录）：合计不可计算，"
                            + "不得把「没有库存记录」写成 0。");
        }
        boolean nullQty = stockRows.stream().anyMatch(row -> row.availableQty() == null
                || row.frozenQty() == null || row.inInspectionQty() == null);
        List<String> units = unitGroups.stream().map(MaterialStockView.UnitGroup::unit).toList();
        if (units.size() > 1) {
            warnings.add(warn("UNIT_MIXED", "wms_batch_stock.qty_unit",
                    "该物料的库存行分布在 " + String.join(" / ", units) + " 多个单位：不跨单位相加，"
                            + "totals 不可计算，只给 unitGroups 分组值；齐套判定必须取与 BOM 单位一致的那一组，"
                            + "混单位相加会得到伪合计（WMS-D-011）。"));
            return new MaterialStockView.Totals(false, null, null, null, null, null, batchCount(stockRows),
                    stockRows.size(), duplicateList,
                    "库存行单位不一致（" + String.join(" / ", units) + "）：可用/冻结/在检不得跨单位相加，"
                            + "请按 unitGroups 取与 BOM 单位一致的那组；不替调用方做单位换算或归并。");
        }
        if (nullQty) {
            return new MaterialStockView.Totals(false, null, null, null, null, null, batchCount(stockRows),
                    stockRows.size(), duplicateList,
                    "库存存在 NULL 数量：合计不可计算，不补 0、不按在库反推缺失值（WMS-D-004）。");
        }
        MaterialStockView.UnitGroup group = unitGroups.get(0);
        String unit = "UNKNOWN".equals(group.unit()) ? null : group.unit();
        String note = "可用 / 冻结 / 在检取源表原值相加；账面在库 = 可用 + 冻结 + 在检，仅用于对账，"
                + "不是对外可用量。";
        if (!duplicateList.isEmpty()) {
            note = note + " 批次 " + String.join("、", duplicateList) + " 在 wms_dirty_log 登记为重复库存行"
                    + "（WMS-D-040），本合计未剔除重复行，齐套判定必须说明这一点。";
        }
        return new MaterialStockView.Totals(true, unit,
                WmsViews.quantity(group.available(), group.unit()),
                WmsViews.quantity(group.frozen(), group.unit()),
                WmsViews.quantity(group.inInspection(), group.unit()),
                group.bookQty(), batchCount(stockRows), stockRows.size(), duplicateList, note);
    }

    private static int batchCount(List<Rows.StockRow> stockRows) {
        return (int) stockRows.stream().map(Rows.StockRow::batchNo).distinct().count();
    }

    private static BigDecimal sum(List<Rows.StockRow> rows,
                                  java.util.function.Function<Rows.StockRow, BigDecimal> getter) {
        BigDecimal total = null;
        for (Rows.StockRow row : rows) {
            BigDecimal value = getter.apply(row);
            if (value == null) {
                continue;
            }
            total = total == null ? value : total.add(value);
        }
        return total;
    }

    // ---------------------------------------------------------------- 脏数据

    private Map<String, Rows.DirtyLogRow> collectIssueRows(Set<String> batchNos, List<String> stockIds) {
        Map<String, Rows.DirtyLogRow> merged = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(batchNos);
        keys.addAll(stockIds);
        repository.listDirtyLogs(keys).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        for (String batchNo : batchNos) {
            repository.listDirtyLogsByPrefix(batchNo).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        }
        return merged;
    }

    /** 登记为 duplicate_record 的批次：record_key 形如「B20261117005（两条库存记录）」。 */
    private Set<String> duplicateRegisteredBatches(Map<String, Rows.DirtyLogRow> issues, Set<String> batchNos) {
        Set<String> result = new HashSet<>();
        for (Rows.DirtyLogRow row : issues.values()) {
            if (!"duplicate_record".equalsIgnoreCase(row.dirtyType()) || row.recordKey() == null) {
                continue;
            }
            batchNos.stream()
                    .filter(batchNo -> row.recordKey().startsWith(batchNo))
                    .forEach(result::add);
        }
        return result;
    }

}
