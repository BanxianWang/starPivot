package com.starpivot.mcp.wms.service;

import com.starpivot.mcp.wms.dal.Rows;
import com.starpivot.mcp.wms.dal.WmsReadOnlyRepository;
import com.starpivot.mcp.wms.dto.BatchHistoryView;
import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.support.DataQuality;
import com.starpivot.mcp.wms.support.WmsViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.starpivot.mcp.wms.support.DataQuality.warn;

/**
 * 批次出入库履历查询。
 *
 * <p>口径：
 * <ol>
 *   <li>按 biz_time 升序返回，NULL 时间排最后（不替缺失时间排位置）；</li>
 *   <li>单据类型与方向只认枚举，越界值（ADJUST）原样返回并标非法，不映射成任何合法类型（WMS-D-039）；</li>
 *   <li>裸时间按 +08:00 解释并标 inferred，原值不改写（WMS-D-017/019）；</li>
 *   <li>汇总只在全部单位一致、数量非空时计算；千件按 1000 PCS 参与汇总但保留原值（WMS-D-012）；</li>
 *   <li>数量不平（超发）只作为已登记问题回显，工具不补入库、不改数量（WMS-D-028）。</li>
 * </ol>
 */
@Service
public class BatchHistoryQueryService {

    private static final Logger log = LoggerFactory.getLogger(BatchHistoryQueryService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "wms_batch", "wms_batch_history", "wms_dirty_log");

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    private final WmsReadOnlyRepository repository;

    public BatchHistoryQueryService(WmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public BatchHistoryView.Result getHistory(String rawBatchNo, Integer limitArg) {
        String batchNo = WmsViews.normalizeBatchNo(rawBatchNo);
        if (batchNo == null) {
            return new BatchHistoryView.Result(false, null,
                    "批号不能为空。本工具要求完整批号（如 B20261119002），不支持按物料、单号或日期区间模糊查询。", null);
        }

        int limit = limitArg == null ? DEFAULT_LIMIT : limitArg;
        List<String> limitNotes = new ArrayList<>();
        if (limit < 1) {
            limit = DEFAULT_LIMIT;
            limitNotes.add("limit 小于 1，按默认 " + DEFAULT_LIMIT + " 处理");
        } else if (limit > MAX_LIMIT) {
            limit = MAX_LIMIT;
            limitNotes.add("limit 超过上限，按 " + MAX_LIMIT + " 处理");
        }

        Optional<Rows.BatchRow> batchFound = repository.findBatch(batchNo);
        int total = repository.countHistory(batchNo);
        List<Rows.HistoryRow> rows = repository.listHistory(batchNo, limit);

        if (batchFound.isEmpty() && total == 0) {
            return new BatchHistoryView.Result(false, batchNo,
                    "WMS 库中不存在批号 " + batchNo + "：wms_batch 与 wms_batch_history 都没有该批号。"
                            + "批号精确匹配（去空白并统一大写），不补零、不按相似度匹配。", null);
        }

        List<DataQualityWarning> warnings = new ArrayList<>();
        List<String> recordIds = new ArrayList<>();
        List<BatchHistoryView.Line> lines = new ArrayList<>();
        boolean allQtyPresent = true;
        Set<String> units = new LinkedHashSet<>();
        OffsetDateTime firstIn = null;
        boolean timeInversion = false;

        for (Rows.HistoryRow row : rows) {
            recordIds.add(row.recordId());
            BatchHistoryView.Line line = toLine(row, warnings);
            lines.add(line);
            if (row.qty() == null) {
                allQtyPresent = false;
            } else {
                units.add(effectiveUnit(row.qtyUnit()));
            }
            OffsetDateTime bizTime = DataQuality.parseTime(row.bizTime());
            if (bizTime != null && "IN".equalsIgnoreCase(row.direction())
                    && (firstIn == null || bizTime.isBefore(firstIn))) {
                firstIn = bizTime;
            }
            if (bizTime != null && "OUT".equalsIgnoreCase(row.direction())
                    && firstIn != null && bizTime.isBefore(firstIn)) {
                timeInversion = true;
            }
        }
        if (timeInversion) {
            warnings.add(warn("TIME_INVERSION", "wms_batch_history.biz_time",
                    "存在出库记录的时间早于本批最早入库时间：时间线异常，原样返回，不调整时间、不重排语义（WMS-D-038）。"));
        }

        if (batchFound.isEmpty() && total > 0) {
            warnings.add(warn("ORPHAN_REFERENCE", "wms_batch_history.batch_no",
                    "批号 " + batchNo + " 在 wms_batch 中不存在，但有 " + total
                            + " 条履历指向它（孤儿履历，WMS-D-031）：原样返回，不得据此补建批次，"
                            + "也不得参与库存或批次汇总。"));
        }

        String stockUnit = stockUnit(batchNo);
        String unitConflict = stockUnit != null && units.size() == 1
                && !stockUnit.equals(units.iterator().next()) ? stockUnit : null;
        if (unitConflict != null) {
            warnings.add(warn("UNIT_MIXED", "wms_batch_history.qty_unit",
                    "履历单位（" + units.iterator().next() + "）与本批库存单位（" + unitConflict
                            + "）不一致：原样保留履历数量，不做单位换算，汇总不计算（WMS-D-010）。"));
        }

        BatchHistoryView.Summary summary = summarize(rows, total, allQtyPresent, units, limitNotes, unitConflict);
        if (summary.computable() && summary.netQty() != null && summary.netQty().signum() < 0) {
            warnings.add(warn("QTY_MISMATCH", "wms_batch_history.qty",
                    "出库合计（" + summary.outQty() + "）大于入库合计（" + summary.inQty() + "），净差 "
                            + summary.netQty() + " " + summary.qtyUnit()
                            + "：疑似领料超发，只作矛盾提示，不补入库、不改数量（WMS-D-028）。"));
        }
        if (total == 0) {
            warnings.add(warn("MISSING_VALUE", "wms_batch_history",
                    "该批次没有出入库履历：数量汇总不可计算，不从库存表反推出入库。"));
        } else if (rows.size() < total) {
            warnings.add(warn("TRUNCATED_RESULT", "wms_batch_history",
                    "本次只返回 " + rows.size() + "/" + total + " 条履历（limit=" + limit
                            + "）：汇总是基于本次返回的明细，不能当作全量结论；需要全量请提高 limit（上限 "
                            + MAX_LIMIT + "）。"));
        }

        List<String> keys = new ArrayList<>();
        keys.add(batchNo);
        keys.addAll(recordIds);
        List<RegisteredIssue> issues = collectIssues(keys);

        BatchHistoryView.Detail detail = new BatchHistoryView.Detail(
                batchNo,
                batchFound.map(Rows.BatchRow::materialCode).orElse(null),
                batchFound.isEmpty(),
                total, rows.size(), summary, lines, warnings, issues,
                WmsViews.source(repository, SOURCE_TABLES));

        log.info("wms_get_batch_history batch={} total={} returned={} computable={} warnings={}",
                batchNo, total, rows.size(), summary.computable(), warnings.size());
        return new BatchHistoryView.Result(batchFound.isPresent(), batchNo,
                batchFound.isEmpty()
                        ? "批次主数据缺失（wms_batch 无此批号），但存在 " + total
                        + " 条孤儿履历：履历原样返回，不得据此补建批次，也不得参与库存汇总（WMS-D-031）。"
                        : null,
                detail);
    }

    // ---------------------------------------------------------------- 明细行

    private BatchHistoryView.Line toLine(Rows.HistoryRow row, List<DataQualityWarning> warnings) {
        String prefix = "wms_batch_history[" + row.recordId() + "].";
        String docTypeRaw = row.docType();
        boolean docTypeValid = DataQuality.isKnownDocType(docTypeRaw);
        if (!docTypeValid) {
            warnings.add(warn("INVALID_ENUM", prefix + "doc_type",
                    "单据类型「" + docTypeRaw + "」不在 OPENING_BALANCE/WO_ISSUE/PURCHASE_RECEIPT/"
                            + "PRODUCTION_RECEIPT/RETURN_IN 内：原样返回并标非法，不得映射成其它类型（WMS-D-039）。"));
        }
        if (!DataQuality.isKnownDirection(row.direction())) {
            warnings.add(warn("INVALID_ENUM", prefix + "direction",
                    "出入库方向「" + row.direction() + "」不是 IN/OUT：原样返回，不猜方向。"));
        }
        if (row.qty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "qty",
                    "数量为 NULL：原样返回 null，不补 0，也不把该记录计入汇总。"));
        }
        if (row.operatorCode() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "operator_code",
                    "操作人未记录：返回 null，不按流程节点或默认账号补全（WMS-D-006）。"));
        }
        var bizTime = WmsViews.time(row.bizTime());
        if (bizTime.missing()) {
            warnings.add(warn("MISSING_VALUE", prefix + "biz_time",
                    "业务时间为 NULL：返回 null，禁止用相邻记录的时间推算（WMS-D-007）。"));
        } else if (bizTime.unparseable()) {
            warnings.add(warn("TIME_UNPARSEABLE", prefix + "biz_time",
                    "业务时间「" + bizTime.value() + "」无法解析，原样返回。"));
        } else if (bizTime.inferred()) {
            warnings.add(warn("NAIVE_TIMEZONE", prefix + "biz_time",
                    "业务时间缺少时区，按 +08:00 解释并标 inferred，原值保留（WMS-D-017/019）。"));
        }
        if (row.qtyUnit() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "qty_unit",
                    "数量单位未记录：返回 null，不按同批其它记录的单位补齐。"));
        } else if (DataQuality.isUnitSynonym(row.qtyUnit(), DataQuality.normalizeUnit(row.qtyUnit()))) {
            warnings.add(warn("UNIT_SYNONYM", prefix + "qty_unit",
                    "单位「" + row.qtyUnit() + "」只是别名写法，已归一为 "
                            + DataQuality.normalizeUnit(row.qtyUnit()) + "，数量未换算。"));
        }

        var quantity = WmsViews.quantity(row.qty(), row.qtyUnit());
        if (quantity.conversionNote() != null) {
            warnings.add(warn("UNIT_CONVERSION", prefix + "qty_unit", quantity.conversionNote()));
        }

        return new BatchHistoryView.Line(
                row.recordId(), docTypeRaw, docTypeValid, row.docNo(), row.direction(),
                row.qty(), quantity.unit(), quantity.unitRaw(), quantity.unitSynonym(),
                quantity.equivalentValue(), quantity.equivalentUnit(), quantity.conversionNote(),
                bizTime, row.relatedWorkOrderNo(), row.relatedOrderNo(),
                row.warehouseCode(), row.locationCode(), row.operatorCode(), row.remark());
    }

    // ---------------------------------------------------------------- 汇总

    private BatchHistoryView.Summary summarize(List<Rows.HistoryRow> rows, int total,
                                               boolean allQtyPresent, Set<String> units,
                                               List<String> limitNotes, String stockUnitConflict) {
        if (rows.isEmpty()) {
            return new BatchHistoryView.Summary(null, null, null, null, false,
                    "没有可汇总的履历记录。");
        }
        if (!allQtyPresent) {
            return new BatchHistoryView.Summary(null, null, null, null, false,
                    "存在数量为 NULL 的履历记录：不做部分汇总，避免把缺失当成 0。");
        }
        if (units.size() != 1) {
            return new BatchHistoryView.Summary(null, null, null, null, false,
                    "本次返回的履历含多个单位（" + String.join("/", units)
                            + "）：数量不可相加，汇总不计算（WMS-D-010/012）。");
        }
        String unit = units.iterator().next();
        if (stockUnitConflict != null) {
            return new BatchHistoryView.Summary(null, null, null, null, false,
                    "履历单位（" + unit + "）与库存单位（" + stockUnitConflict
                            + "）不一致：不做单位换算、不跨单位相加，汇总不计算（WMS-D-010）。");
        }
        BigDecimal in = BigDecimal.ZERO;
        BigDecimal out = BigDecimal.ZERO;
        for (Rows.HistoryRow row : rows) {
            if (!unit.equals(effectiveUnit(row.qtyUnit()))) {
                return new BatchHistoryView.Summary(null, null, null, null, false,
                        "单位在汇总过程中出现不一致：汇总不计算。");
            }
            BigDecimal qty = row.qty();
            BigDecimal factor = DataQuality.conversionFactor(row.qtyUnit());
            if (factor != null) {
                qty = qty.multiply(factor);
            }
            if ("IN".equalsIgnoreCase(row.direction())) {
                in = in.add(qty);
            } else if ("OUT".equalsIgnoreCase(row.direction())) {
                out = out.add(qty);
            }
        }
        BigDecimal net = in.subtract(out);
        String note = "汇总基于本次返回的 " + rows.size() + "/" + total + " 条记录"
                + (limitNotes.isEmpty() ? "" : "（" + String.join("；", limitNotes) + "）")
                + "；方向非 IN/OUT 的记录不计入。";
        return new BatchHistoryView.Summary(in, out, net, unit, true, note);
    }

    /** 本批库存单位（仅当全部库存行单位唯一时返回，否则 null：不做单位归并）。 */
    private String stockUnit(String batchNo) {
        Set<String> stockUnits = new LinkedHashSet<>();
        for (Rows.StockRow stock : repository.listStocks(batchNo)) {
            if (stock.qtyUnit() != null && !stock.qtyUnit().isBlank()) {
                stockUnits.add(DataQuality.normalizeUnit(stock.qtyUnit()));
            }
        }
        return stockUnits.size() == 1 ? stockUnits.iterator().next() : null;
    }

    /** 千件按 1000 PCS 参与汇总；其它单位只做别名归一。 */
    private static String effectiveUnit(String unitRaw) {
        if (DataQuality.conversionFactor(unitRaw) != null) {
            return "PCS";
        }
        return DataQuality.normalizeUnit(unitRaw);
    }

    // ---------------------------------------------------------------- 脏数据

    private List<RegisteredIssue> collectIssues(List<String> keys) {
        Map<String, Rows.DirtyLogRow> merged = new LinkedHashMap<>();
        repository.listDirtyLogs(keys).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        repository.listDirtyLogsByPrefix(keys.isEmpty() ? null : keys.get(0))
                .forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        return merged.values().stream().map(WmsViews::toIssue).toList();
    }

}
