package com.starpivot.mcp.wms.service;

import com.starpivot.mcp.wms.dal.Rows;
import com.starpivot.mcp.wms.dal.WmsReadOnlyRepository;
import com.starpivot.mcp.wms.dto.BatchStockView;
import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.support.DataQuality;
import com.starpivot.mcp.wms.support.WmsViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.starpivot.mcp.wms.support.DataQuality.warn;

/**
 * 批次库存查询。
 *
 * <p>这个工具的验收硬口径是「可用量与冻结量分列，不合并」。因此：
 * <ol>
 *   <li>每条库存记录单独返回（一个库位一条），同批多库位不合并、不取最大值（WMS-D-040）；</li>
 *   <li>available / frozen / inInspection 三个字段各自独立，不提供「总量」字段；</li>
 *   <li>available_qty 为 NULL 时原样返回 null，绝不按「在库 - 冻结」推算（WMS-D-004）；</li>
 *   <li>库存表与履历的核对只做说明：不一致时以履历为准，不自动改写库存表（WMS-D-027/028）。</li>
 * </ol>
 */
@Service
public class BatchStockQueryService {

    private static final Logger log = LoggerFactory.getLogger(BatchStockQueryService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "wms_batch", "wms_batch_stock", "wms_batch_history", "wms_dirty_log");

    private final WmsReadOnlyRepository repository;

    public BatchStockQueryService(WmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public BatchStockView.Result getStock(String rawBatchNo) {
        String batchNo = WmsViews.normalizeBatchNo(rawBatchNo);
        if (batchNo == null) {
            return new BatchStockView.Result(false, null,
                    "批号不能为空。本工具要求完整批号（如 B20261117005 / 2026-1116-001），"
                            + "不支持按物料、库位或日期区间模糊查询。", null);
        }

        Optional<Rows.BatchRow> batchFound = repository.findBatch(batchNo);
        List<Rows.StockRow> stockRows = repository.listStocks(batchNo);

        if (batchFound.isEmpty() && stockRows.isEmpty()) {
            return new BatchStockView.Result(false, batchNo,
                    "WMS 库中不存在批号 " + batchNo + "：wms_batch 与 wms_batch_stock 都没有该批号。"
                            + "本工具对批号做精确匹配（去空白并统一大写），不补零、不按相似度匹配；"
                            + "异形批号请原样传入（如 2026-1116-001、LOT-26111801），不要自行改写成标准格式。", null);
        }

        List<DataQualityWarning> warnings = new ArrayList<>();
        List<RegisteredIssue> issues = new ArrayList<>();
        BatchStockView.Batch batch = null;
        String message = null;

        if (batchFound.isEmpty()) {
            warnings.add(warn("ORPHAN_REFERENCE", "wms_batch_stock.batch_no",
                    "批号 " + batchNo + " 在 wms_batch 中不存在，但 wms_batch_stock 有 " + stockRows.size()
                            + " 条库存记录指向它（孤儿库存，WMS-D-031/032）：这些记录原样返回，"
                            + "但任何汇总都必须排除，不得为它补建批次主数据。"));
            message = "批次 " + batchNo + " 未在 wms_batch 登记，只找到孤儿库存记录 " + stockRows.size()
                    + " 条；本工具不回填批次主数据，也不把孤儿库存计入任何汇总。";
        }

        List<BatchStockView.StockLine> lines = new ArrayList<>();
        List<String> stockIds = new ArrayList<>();
        for (Rows.StockRow row : stockRows) {
            stockIds.add(row.stockId());
            lines.add(toLine(row, warnings));
        }

        if (batchFound.isPresent()) {
            batch = toBatch(batchFound.get(), warnings);
        }
        if (stockRows.size() > 1) {
            warnings.add(warn("DUPLICATE_STOCK_ROW", "wms_batch_stock",
                    "同一批次有 " + stockRows.size() + " 条库存记录（多库位或重复行）：按库位分条返回，"
                            + "不合并、不取最大值、不把多条相加成一个可用量（WMS-D-040）。"));
        }
        if (stockRows.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "wms_batch_stock",
                    "该批次在 wms_batch_stock 中没有库存记录：库存字段全部按缺失处理，不按 0 返回，"
                            + "也不从履历反推库存。"));
        }

        List<String> keys = new ArrayList<>();
        keys.add(batchNo);
        keys.addAll(stockIds);
        issues.addAll(collectIssues(keys));

        BatchStockView.LedgerCheck ledgerCheck = batchFound.isEmpty()
                ? new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                        "批次主数据缺失（孤儿库存）：不与履历核对，也不进入任何汇总（WMS-D-031/032）。")
                : ledgerCheck(batchNo, stockRows, warnings);

        BatchStockView.Detail detail = new BatchStockView.Detail(
                batch, lines, stockRows.size(), stockRows.size() > 1, ledgerCheck,
                warnings, issues, WmsViews.source(repository, SOURCE_TABLES));

        log.info("wms_get_batch_stock batch={} stocks={} multiple={} ledgerComputable={} warnings={}",
                batchNo, lines.size(), stockRows.size() > 1, ledgerCheck.computable(), warnings.size());
        return new BatchStockView.Result(batchFound.isPresent(), batchNo, message, detail);
    }

    // ---------------------------------------------------------------- 批次头

    private BatchStockView.Batch toBatch(Rows.BatchRow row, List<DataQualityWarning> warnings) {
        String inspectionRaw = row.inspectionState();
        String inspection = DataQuality.normalizeInspectionState(inspectionRaw);

        if (row.productionDate() == null) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.production_date",
                    "生产日期未记录：返回 null，禁止用收货日期或入库日期代替（WMS-D-003）。"));
        }
        if (row.receivedDate() == null) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.received_date",
                    "收货日期未记录：返回 null，禁止按生产日期或入库时间推算。"));
        }
        if (row.expiryDate() == null) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.expiry_date",
                    "有效期未记录：返回 null，禁止按「生产日期 + 保质期」推算（WMS-D-001）。"));
        }
        if (row.supplierCode() == null && "PURCHASE_RECEIPT".equalsIgnoreCase(row.sourceDocType())) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.supplier_code",
                    "采购入库批次的供应商未记录：返回 null，禁止从采购订单或「任一供应商」兜底（WMS-D-002）。"));
        }
        if (row.inspectionNo() == null) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.inspection_no",
                    "检验单号未记录：返回 null，禁止按批次或日期猜一个 IQC 号。"));
        }
        if (inspectionRaw == null) {
            warnings.add(warn("MISSING_VALUE", "wms_batch.inspection_state",
                    "检验结论未记录：返回 null，不得推断为 PASS（WMS-D-008）。"));
        } else if ("待定".equals(inspectionRaw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", "wms_batch.inspection_state",
                    "原值「待定」归一为 PENDING，原值保留；不得推断为 PASS/FAIL（WMS-D-021）。"));
        } else if (!DataQuality.isKnownInspectionState(inspection)) {
            warnings.add(warn("STATUS_DOUBTFUL", "wms_batch.inspection_state",
                    "检验结论「" + inspectionRaw + "」不在 PASS/FAIL/CONCESSION/PENDING/NOT_INSPECTED 内："
                            + "原样返回并标注，不猜测语义。"));
        }
        if (row.productionDate() != null && row.receivedDate() != null
                && row.productionDate().compareTo(row.receivedDate()) > 0) {
            warnings.add(warn("DATE_INVERSION", "wms_batch.production_date",
                    "生产日期 " + row.productionDate() + " 晚于收货日期 " + row.receivedDate()
                            + "：两个原值并列返回，不自动交换、不取其一（WMS-D-037）。"));
        }

        return new BatchStockView.Batch(
                row.batchNo(), row.materialCode(), row.materialType(), row.supplierCode(),
                row.productionDate(), row.receivedDate(), row.expiryDate(),
                row.inspectionNo(), inspection, inspectionRaw,
                row.sourceDocType(), row.sourceDocNo(), row.remark());
    }

    // ---------------------------------------------------------------- 库存行

    private BatchStockView.StockLine toLine(Rows.StockRow row, List<DataQualityWarning> warnings) {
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
        if (row.locationCode() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "location_code",
                    "库位未记录：返回 null，禁止用仓库编码或默认库位代替（WMS-D-005）。"));
        }
        if (available.unitSynonym() || frozen.unitSynonym() || inInspection.unitSynonym()) {
            warnings.add(warn("UNIT_SYNONYM", prefix + "qty_unit",
                    "单位「" + row.qtyUnit() + "」已归一为 " + available.unit()
                            + "（只是别名写法，数量未换算）（WMS-D-013）。"));
        }
        if (available.conversionNote() != null) {
            warnings.add(warn("UNIT_CONVERSION", prefix + "qty_unit",
                    available.conversionNote()));
        }
        String statusRaw = row.stockStatus();
        String status = DataQuality.normalizeStockStatus(statusRaw);
        if (statusRaw == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "stock_status",
                    "库存状态未记录：返回 null，禁止按可用量是否大于 0 推断状态。"));
        } else if (!DataQuality.isKnownStockStatus(status)) {
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "stock_status",
                    "库存状态「" + statusRaw + "」不在枚举内：原样返回并标注，不按数量推断为 AVAILABLE（WMS-D-022）。"));
        }
        var updatedAt = WmsViews.time(row.updatedAt());
        addTimeWarnings(warnings, prefix + "updated_at", updatedAt, "库存更新时间");

        return new BatchStockView.StockLine(row.stockId(), row.warehouseCode(), row.locationCode(),
                available, frozen, inInspection, status, statusRaw, updatedAt);
    }

    private void addTimeWarnings(List<DataQualityWarning> warnings, String field,
                                 com.starpivot.mcp.wms.dto.WmsCommonView.TimeField time, String label) {
        if (time.missing()) {
            warnings.add(warn("MISSING_VALUE", field, label + "为 NULL：返回 null，禁止用相邻记录的时间推算。"));
        } else if (time.unparseable()) {
            warnings.add(warn("TIME_UNPARSEABLE", field, label + "「" + time.value() + "」无法解析，原样返回。"));
        } else if (time.inferred()) {
            warnings.add(warn("NAIVE_TIMEZONE", field,
                    label + "缺少时区，按工厂默认 +08:00 解释并标 inferred，原值不改写（WMS-D-017/018/019/020）。"));
        }
    }

    // ---------------------------------------------------------------- 账面核对

    /**
     * 用履历汇总核对单条库存记录。
     *
     * <p>只在「一条库存记录 + 三个数量都非空 + 履历单位一致」时计算；其余情况一律不计算并说明原因，
     * 避免把「合并 / 推算」偷偷带进来。
     */
    private BatchStockView.LedgerCheck ledgerCheck(String batchNo, List<Rows.StockRow> stockRows,
                                                   List<DataQualityWarning> warnings) {
        if (stockRows.size() != 1) {
            return new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                    "同批 " + stockRows.size() + " 条库存记录：按库位分条返回，禁止合并成一条后再核对（WMS-D-040）。");
        }
        Rows.StockRow row = stockRows.get(0);
        if (row.availableQty() == null || row.frozenQty() == null || row.inInspectionQty() == null) {
            return new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                    "库存数量存在 NULL（可用/冻结/在检）：不推算账面结存，核对跳过（WMS-D-004）。");
        }
        String unit = DataQuality.normalizeUnit(row.qtyUnit());
        List<Rows.HistoryRow> history = repository.listHistory(batchNo, 1000);
        if (history.isEmpty()) {
            return new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                    "该批次没有出入库履历，无法核对。");
        }

        BigDecimal in = BigDecimal.ZERO;
        BigDecimal out = BigDecimal.ZERO;
        for (Rows.HistoryRow record : history) {
            if (record.qty() == null) {
                return new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                        "履历 " + record.recordId() + " 数量为 NULL：不跳过、不补 0，核对跳过。");
            }
            String effectiveUnit = effectiveUnit(record.qtyUnit());
            if (!Objects.equals(effectiveUnit, unit)) {
                return new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                        "履历单位（" + record.qtyUnit() + "）与库存单位（" + row.qtyUnit()
                                + "）不一致：不换算、不相加，核对跳过（WMS-D-010）。");
            }
            BigDecimal qty = record.qty();
            BigDecimal factor = DataQuality.conversionFactor(record.qtyUnit());
            if (factor != null) {
                qty = qty.multiply(factor);
            }
            if ("IN".equalsIgnoreCase(record.direction())) {
                in = in.add(qty);
            } else if ("OUT".equalsIgnoreCase(record.direction())) {
                out = out.add(qty);
            } else {
                return new BatchStockView.LedgerCheck(false, null, null, null, null, null, false,
                        "履历 " + record.recordId() + " 方向非法（" + record.direction() + "）：核对跳过。");
            }
        }

        BigDecimal book = row.availableQty().add(row.frozenQty()).add(row.inInspectionQty());
        BigDecimal net = in.subtract(out);
        boolean consistent = book.compareTo(net) == 0;
        if (!consistent) {
            warnings.add(warn("QTY_MISMATCH", "wms_batch_stock.available_qty",
                    "账面结存（可用 " + row.availableQty() + " + 冻结 " + row.frozenQty() + " + 在检 "
                            + row.inInspectionQty() + " = " + book + "）与履历汇总（IN " + in + " - OUT " + out
                            + " = " + net + "）不一致：以 wms_batch_history 汇总为准，"
                            + "不得自动改写库存表，也不得把差额补进任一字段（WMS-D-027/028）。"));
        }
        return new BatchStockView.LedgerCheck(true, in, out, net, book, unit, consistent,
                "账面结存 = 可用 + 冻结 + 在检，仅用于与履历核对，不是对外可用量；不一致以履历为准。");
    }

    /** 千件按 1000 PCS 参与核对；其它单位只做别名归一。 */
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
        String batchNo = keys.isEmpty() ? null : keys.get(0);
        repository.listDirtyLogsByPrefix(batchNo).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        return merged.values().stream().map(WmsViews::toIssue).toList();
    }

}
