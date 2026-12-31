package com.starpivot.mcp.wms.service;

import com.starpivot.mcp.wms.dal.Rows;
import com.starpivot.mcp.wms.dal.WmsReadOnlyRepository;
import com.starpivot.mcp.wms.dto.BatchQualityStateView;
import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.support.DataQuality;
import com.starpivot.mcp.wms.support.WmsViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.starpivot.mcp.wms.support.DataQuality.warn;

/**
 * 批次质量状态查询：检验结论 + 冻结记录 + 库存冻结量。
 *
 * <p>口径：
 * <ol>
 *   <li>检验结论以 wms_batch.inspection_state 为准，原值（inspectionStateRaw）与归一值并列返回；</li>
 *   <li>冻结以 wms_freeze_record 为准：ACTIVE 与 PENDING_REVIEW 都算有效冻结（WMS-D-023）；</li>
 *   <li>冻结数量取 wms_batch_stock.frozen_qty 按批次汇总，冻结单本身没有数量列；</li>
 *   <li>结论与冻结量互相矛盾时两个事实并列进 contradictions，不裁决、不覆盖、不据此改可用量（WMS-D-029/030）；</li>
 *   <li>ISSUE 号不在 wms_key_contract 契约内时不猜 QMS 结论，只标注越界（WMS-D-033）。</li>
 * </ol>
 */
@Service
public class BatchQualityStateService {

    private static final Logger log = LoggerFactory.getLogger(BatchQualityStateService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "wms_batch", "wms_freeze_record", "wms_batch_stock", "wms_key_contract", "wms_dirty_log");

    private final WmsReadOnlyRepository repository;

    public BatchQualityStateService(WmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public BatchQualityStateView.Result getQualityState(String rawBatchNo) {
        String batchNo = WmsViews.normalizeBatchNo(rawBatchNo);
        if (batchNo == null) {
            return new BatchQualityStateView.Result(false, null,
                    "批号不能为空。本工具要求完整批号（如 B20261111001），不支持按物料或检验单号反查批次。", null);
        }

        Optional<Rows.BatchRow> batchFound = repository.findBatch(batchNo);
        List<Rows.StockRow> stocks = repository.listStocks(batchNo);
        List<Rows.FreezeRow> freezes = repository.listFreezes(batchNo);

        if (batchFound.isEmpty() && stocks.isEmpty() && freezes.isEmpty()) {
            return new BatchQualityStateView.Result(false, batchNo,
                    "WMS 库中不存在批号 " + batchNo + "：wms_batch、wms_freeze_record、wms_batch_stock 都没有该批号。"
                            + "批号精确匹配（去空白并统一大写），不补零、不按相似度匹配。", null);
        }

        List<DataQualityWarning> warnings = new ArrayList<>();
        List<String> contradictions = new ArrayList<>();
        List<String> freezeNos = new ArrayList<>();
        List<BatchQualityStateView.FreezeRecord> freezeViews = new ArrayList<>();
        for (Rows.FreezeRow freeze : freezes) {
            freezeNos.add(freeze.freezeNo());
            freezeViews.add(toFreezeRecord(freeze, warnings, contradictions));
        }

        String inspectionNo = batchFound.map(Rows.BatchRow::inspectionNo).orElse(null);
        String inspectionRaw = batchFound.map(Rows.BatchRow::inspectionState).orElse(null);
        String inspection = DataQuality.normalizeInspectionState(inspectionRaw);
        boolean inspectionKnown = inspection != null && DataQuality.isKnownInspectionState(inspection);

        Optional<Rows.KeyContractRow> contract =
                inspectionNo == null ? Optional.empty() : repository.findKeyContract(inspectionNo);
        boolean inContract = contract.isPresent();
        String contractNote = contractNote(inspectionNo, contract);

        if (batchFound.isEmpty()) {
            warnings.add(warn("ORPHAN_REFERENCE", "wms_batch.batch_no",
                    "批号 " + batchNo + " 在 wms_batch 中不存在，但有 " + stocks.size() + " 条库存 / "
                            + freezes.size() + " 条冻结记录引用它：原样返回，不补建批次主数据。"));
        }
        if (inspectionRaw == null && batchFound.isPresent()) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.inspection_state",
                    "检验结论未记录：返回 null，不得据冻结记录推断为 FAIL（WMS-D-008）。"));
        } else if ("待定".equals(inspectionRaw == null ? null : inspectionRaw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", "wms_batch.inspection_state",
                    "原值「待定」归一为 PENDING，原值保留；不得推断为 PASS/FAIL（WMS-D-021）。"));
        } else if (inspectionRaw != null && !inspectionKnown) {
            warnings.add(warn("STATUS_DOUBTFUL", "wms_batch.inspection_state",
                    "检验结论「" + inspectionRaw + "」不在 PASS/FAIL/CONCESSION/PENDING/NOT_INSPECTED 内，原样返回。"));
        }

        // ---- 冻结数量汇总（按库存记录，逐条不合并） ----
        List<BatchQualityStateView.StockFrozen> frozenByStock = new ArrayList<>();
        Set<String> units = new LinkedHashSet<>();
        boolean computable = !stocks.isEmpty();
        BigDecimal total = BigDecimal.ZERO;
        boolean anyFrozen = false;
        for (Rows.StockRow stock : stocks) {
            String unit = DataQuality.normalizeUnit(stock.qtyUnit());
            if (stock.qtyUnit() != null) {
                units.add(DataQuality.conversionFactor(stock.qtyUnit()) != null ? "PCS" : unit);
            }
            if (stock.frozenQty() == null) {
                computable = false;
            } else {
                total = total.add(stock.frozenQty());
                if (stock.frozenQty().compareTo(BigDecimal.ZERO) > 0) {
                    anyFrozen = true;
                }
            }
            frozenByStock.add(new BatchQualityStateView.StockFrozen(
                    stock.stockId(), stock.locationCode(), stock.frozenQty(), stock.qtyUnit(),
                    DataQuality.normalizeStockStatus(stock.stockStatus())));
        }
        String unit = units.size() == 1 ? units.iterator().next() : null;
        if (!computable) {
            total = null;
        }
        if (stocks.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "wms_batch_stock",
                    "该批次没有库存记录：冻结量不可计算，返回 null，不按冻结单推断数量。"));
        } else if (units.size() > 1) {
            computable = false;
            total = null;
            warnings.add(warn("UNIT_MIXED", "wms_batch_stock.qty_unit",
                    "库存记录存在多个单位（" + String.join("/", units) + "）：冻结量不相加，返回 null（WMS-D-010）。"));
        }
        String frozenNote = "冻结量 = wms_batch_stock.frozen_qty 按库存记录汇总；冻结单没有数量列，"
                + "因此冻结原因与冻结数量分别来自两张表。";

        // ---- 矛盾并列 ----
        boolean anyEffective = freezes.stream().anyMatch(f -> DataQuality.isEffectiveFreeze(
                DataQuality.normalizeFreezeStatus(f.freezeStatus())));
        if (anyEffective && !anyFrozen && computable) {
            contradictions.add("wms_freeze_record 有有效冻结记录，但 wms_batch_stock 的冻结量为 0："
                    + "以冻结记录为准认定已冻结，不因库存数量为 0 解除冻结，也不反过来把冻结量改成冻结单条数（WMS-D-029）。");
        }
        if (!anyEffective && anyFrozen) {
            contradictions.add("wms_batch_stock 存在大于 0 的冻结量，但 wms_freeze_record 没有有效冻结记录："
                    + "两个事实并列，不推断冻结原因，也不清空冻结量。");
        }
        if ("PASS".equals(inspection) && anyInInspection(stocks)) {
            contradictions.add("检验结论为 PASS，但库存存在在检数量（in_inspection_qty > 0）："
                    + "结论与在检量并列返回，不裁决哪个正确，也不据此扣减可用量（WMS-D-030）。");
        }
        if (inspectionNo != null && !inContract) {
            contradictions.add("检验单号 " + inspectionNo + " 不在 wms_key_contract 的契约号清单内："
                    + "不猜 QMS 结论、不按相似号匹配（WMS-D-033）。");
        }
        if (inspectionNo == null && batchFound.isPresent()) {
            contradictions.add("批次未记录检验单号：无法核对 QMS 契约，不按批次或日期补一个检验号。");
        }

        List<String> keys = new ArrayList<>();
        keys.add(batchNo);
        keys.addAll(freezeNos);
        List<RegisteredIssue> issues = collectIssues(keys);

        BatchQualityStateView.Detail detail = new BatchQualityStateView.Detail(
                batchNo,
                batchFound.map(Rows.BatchRow::materialCode).orElse(null),
                inspectionNo, inspection, inspectionRaw, inspectionKnown, inContract, contractNote,
                freezeViews, frozenByStock, total, unit, computable, frozenNote,
                contradictions, warnings, issues, WmsViews.source(repository, SOURCE_TABLES));

        log.info("wms_get_batch_quality_state batch={} inspection={} freezes={} frozenQty={} contradictions={} warnings={}",
                batchNo, inspection, freezeViews.size(), total, contradictions.size(), warnings.size());
        return new BatchQualityStateView.Result(batchFound.isPresent(), batchNo, null, detail);
    }

    private boolean anyInInspection(List<Rows.StockRow> stocks) {
        return stocks.stream().anyMatch(s -> s.inInspectionQty() != null
                && s.inInspectionQty().compareTo(BigDecimal.ZERO) > 0);
    }

    private BatchQualityStateView.FreezeRecord toFreezeRecord(Rows.FreezeRow row,
                                                              List<DataQualityWarning> warnings,
                                                              List<String> contradictions) {
        String prefix = "wms_freeze_record[" + row.freezeNo() + "].";
        String statusRaw = row.freezeStatus();
        String status = DataQuality.normalizeFreezeStatus(statusRaw);
        boolean effective = DataQuality.isEffectiveFreeze(status);
        boolean active = DataQuality.isActiveFreeze(status);

        if (row.freezeReason() == null || row.freezeReason().isBlank()) {
            warnings.add(warn("MISSING_VALUE", prefix + "freeze_reason",
                    "冻结原因为空：原样返回 null，不按检验结论或单据号补原因。"));
        }
        if ("待审".equals(statusRaw == null ? null : statusRaw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "freeze_status",
                    "原值「待审」归一为 PENDING_REVIEW，原值保留；待审仍按有效冻结处理（WMS-D-023）。"));
        } else if (statusRaw != null && !DataQuality.isKnownFreezeStatus(status)) {
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "freeze_status",
                    "冻结状态「" + statusRaw + "」不在 ACTIVE/PENDING_REVIEW/RELEASED 内，原样返回。"));
        }
        var freezeTime = WmsViews.time(row.freezeTime());
        if (freezeTime.missing()) {
            warnings.add(warn("MISSING_VALUE", prefix + "freeze_time",
                    "冻结时间为 NULL：返回 null，禁止用检验时间或入库时间代替。"));
        } else if (freezeTime.inferred()) {
            warnings.add(warn("NAIVE_TIMEZONE", prefix + "freeze_time",
                    "冻结时间缺少时区，按 +08:00 解释并标 inferred，原值保留（WMS-D-018）。"));
        }
        var releaseTime = WmsViews.time(row.releaseTime());
        if ("RELEASED".equals(status) && releaseTime.missing()) {
            warnings.add(warn("MISSING_VALUE", prefix + "release_time",
                    "冻结状态为 RELEASED 但解冻时间为 NULL：两事实并列，不补时间。"));
        }
        String language = DataQuality.reasonLanguage(row.freezeReason());
        if ("EN".equals(language)) {
            contradictions.add("冻结单 " + row.freezeNo() + " 的冻结原因只有英文原文："
                    + "原样返回、不做机器翻译，中文原因视为缺失（WMS-D-014/015）。");
        }

        return new BatchQualityStateView.FreezeRecord(
                row.freezeNo(), row.freezeReason(), language,
                freezeTime, row.freezeBy(), status, statusRaw, effective, active,
                releaseTime, row.releaseReason(), row.relatedDocNo());
    }

    private String contractNote(String inspectionNo, Optional<Rows.KeyContractRow> contract) {
        if (inspectionNo == null) {
            return "批次未记录检验单号，无法核对 wms_key_contract 契约（契约内只有 inspection_iqc 一类键）。";
        }
        if (contract.isEmpty()) {
            return "检验单号 " + inspectionNo + " 不在 wms_key_contract 的 inspection_iqc 契约号内："
                    + "WMS 不提供 QMS 结论，也不得猜一个契约号。";
        }
        Rows.KeyContractRow row = contract.get();
        return "检验单号 " + inspectionNo + " 已在 wms_key_contract(inspection_iqc) 登记，"
                + "归属系统 " + row.ownerSystem() + "，由 " + row.filledByTask() + " 填充"
                + (row.note() == null ? "" : "（" + row.note() + "）")
                + "；WMS 只记录检验结论，QMS 侧不良明细不在本工具范围内。";
    }

    private List<RegisteredIssue> collectIssues(List<String> keys) {
        Map<String, Rows.DirtyLogRow> merged = new LinkedHashMap<>();
        repository.listDirtyLogs(keys).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        repository.listDirtyLogsByPrefix(keys.isEmpty() ? null : keys.get(0))
                .forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        return merged.values().stream().map(WmsViews::toIssue).toList();
    }

}
