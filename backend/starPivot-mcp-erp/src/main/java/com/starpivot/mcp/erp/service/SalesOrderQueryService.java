package com.starpivot.mcp.erp.service;

import com.starpivot.mcp.erp.dal.ErpReadOnlyRepository;
import com.starpivot.mcp.erp.dal.Rows;
import com.starpivot.mcp.erp.dto.ErpCommonView.AmountRestriction;
import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.ErpCommonView.TimeField;
import com.starpivot.mcp.erp.dto.SalesOrderView;
import com.starpivot.mcp.erp.support.DataQuality;
import com.starpivot.mcp.erp.support.FieldAccessGuard;
import com.starpivot.mcp.erp.support.ErpViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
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
 * 销售订单查询：订单头 + 行项目 + 客户 + 数据质量提示。
 *
 * <p>设计要点（对应 D10 的验收口径）：
 * <ol>
 *   <li><b>精确匹配</b>：只接受完整订单号并做 trim + 大写，绝不做前缀/模糊/按客户名猜；
 *       查不到就说查不到，并指出订单号该从哪来。</li>
 *   <li><b>缺失就是缺失</b>：交期、金额、单位、行数量为 NULL 时返回 null 并逐项告警，
 *       不补 0、不继承订单头交期、不用下单日推算。</li>
 *   <li><b>可比较但不可换算</b>：单位「件」归一为 PCS；多单位时不给出总量，只列各数量。</li>
 *   <li><b>金额字段权限</b>（T26 / FR-27）：本层只负责取数；按角色的字段级裁剪在工具入口
 *       {@code FieldAccessGuard} 执行（无权限则整体省略金额字段并说明原因），本层不感知请求头。</li>
 * </ol>
 */
@Service
public class SalesOrderQueryService {

    private static final Logger log = LoggerFactory.getLogger(SalesOrderQueryService.class);

    private static final Map<String, String> CURRENCY_ALIASES = Map.of(
            "RMB", "CNY",
            "人民币", "CNY",
            "¥", "CNY",
            "￥", "CNY");

    private static final List<String> SOURCE_TABLES = List.of(
            "erp_sales_order", "erp_sales_order_line", "erp_customer", "erp_dirty_log");

    private final ErpReadOnlyRepository repository;

    public SalesOrderQueryService(ErpReadOnlyRepository repository) {
        this.repository = repository;
    }

    public SalesOrderView.Result getSalesOrder(String rawSoNo) {
        String soNo = ErpViews.normalizeCode(rawSoNo);
        if (soNo == null) {
            return new SalesOrderView.Result(false, null,
                    "销售订单号不能为空。本工具要求完整订单号（格式 SO-YYYY-NNNN），"
                            + "不接受前缀、日期片段或客户名。", null);
        }

        Optional<Rows.SalesOrderRow> found = repository.findSalesOrder(soNo);
        if (found.isEmpty()) {
            return new SalesOrderView.Result(false, soNo,
                    "ERP 库中不存在销售订单号 " + soNo + "。本工具对订单号做精确匹配，"
                            + "不支持前缀或模糊查询；订单号应取自 MES 工单的销售订单字段或 ERP 单据，"
                            + "不要自行拼接。", null);
        }

        Rows.SalesOrderRow order = found.get();
        List<Rows.SalesOrderLineRow> lines = repository.listSalesOrderLines(soNo);
        List<DataQualityWarning> warnings = new ArrayList<>();

        // ---------------- 订单头 ----------------
        ErpViews.addStatusWarning(warnings, "erp_sales_order.status", order.status());

        DataQuality.TimeValue orderDateValue = DataQuality.normalizeTime(order.orderDate());
        ErpViews.addTimeWarning(warnings, "erp_sales_order.order_date", orderDateValue);
        DataQuality.TimeValue deliveryDateValue = DataQuality.normalizeTime(order.deliveryDate());
        ErpViews.addTimeWarning(warnings, "erp_sales_order.delivery_date", deliveryDateValue);

        String currencyRaw = order.currency();
        String currencyNormalized = normalizeCurrency(currencyRaw);
        boolean currencyAliasApplied = currencyRaw != null && currencyNormalized != null
                && !currencyRaw.trim().equals(currencyNormalized);
        if (currencyRaw == null || currencyRaw.isBlank()) {
            warnings.add(warn("MISSING_VALUE", "erp_sales_order.currency",
                    "币种未维护：返回 null，不用客户区域或历史订单推断币种。"));
        } else if (currencyAliasApplied) {
            warnings.add(warn("CURRENCY_ALIAS", "erp_sales_order.currency",
                    "币种原值「" + currencyRaw + "」是别名，已归一为「" + currencyNormalized
                            + "」；只统一写法，不做汇率换算。"));
        }
        if (order.totalAmount() == null) {
            warnings.add(warn("MISSING_VALUE", "erp_sales_order.total_amount",
                    "订单金额未维护：返回 null；不得用行金额求和代替（行金额也可能缺失）。"));
        }

        // ---------------- 客户 ----------------
        String customerName = null;
        String customerRegion = null;
        String customerStatus = null;
        if (order.customerCode() == null || order.customerCode().isBlank()) {
            warnings.add(warn("MISSING_VALUE", "erp_sales_order.customer_code",
                    "订单未记录客户编码：客户名/区域/状态返回 null。"));
        } else {
            Optional<Rows.CustomerRow> customer = repository.findCustomer(order.customerCode());
            if (customer.isEmpty()) {
                warnings.add(warn("ORPHAN_REFERENCE", "erp_sales_order.customer_code",
                        "客户编码 " + order.customerCode() + " 在 erp_customer 中不存在：客户信息返回 null，"
                                + "不得按编码前缀猜测客户。"));
            } else {
                Rows.CustomerRow row = customer.get();
                customerName = row.customerName();
                customerRegion = row.region();
                customerStatus = row.status();
                ErpViews.addNameLanguageWarning(warnings, "erp_customer.customer_name", row.customerName());
                ErpViews.addStatusWarning(warnings, "erp_customer.status", row.status());
            }
        }

        // ---------------- 行项目 ----------------
        List<String> materialCodes = lines.stream()
                .map(Rows.SalesOrderLineRow::materialCode)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<String, Rows.MaterialRow> materials = repository.listMaterials(materialCodes).stream()
                .collect(Collectors.toMap(Rows.MaterialRow::materialCode, row -> row, (a, b) -> a));

        List<String> dirtyKeys = new ArrayList<>();
        dirtyKeys.add(soNo);
        lines.forEach(line -> dirtyKeys.add(soNo + "/" + line.lineNo()));
        List<Rows.DirtyLogRow> dirtyLogs = repository.listDirtyLogs(dirtyKeys);
        Map<String, List<RegisteredIssue>> issuesByKey = dirtyLogs.stream()
                .collect(Collectors.groupingBy(Rows.DirtyLogRow::recordKey, LinkedHashMap::new,
                        Collectors.mapping(ErpViews::toIssue, Collectors.toList())));

        if (lines.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "erp_sales_order_line",
                    "该订单在 erp_sales_order_line 中没有任何行项目：可能未录入，也可能确实为空单，"
                            + "不得用订单金额反推行项目。"));
        }

        List<SalesOrderView.Line> lineViews = new ArrayList<>();
        List<BigDecimal> quantities = new ArrayList<>();
        List<String> units = new ArrayList<>();
        int missingQuantityLines = 0;

        for (Rows.SalesOrderLineRow line : lines) {
            List<DataQualityWarning> lineWarnings = new ArrayList<>();
            Rows.MaterialRow material = line.materialCode() == null ? null : materials.get(line.materialCode());

            if (line.materialCode() == null || line.materialCode().isBlank()) {
                lineWarnings.add(warn("MISSING_VALUE", "erp_sales_order_line.material_code",
                        "行物料编码为空：名称/规格返回 null，不做任何推断。"));
            } else if (material == null) {
                lineWarnings.add(warn("ORPHAN_REFERENCE", "erp_sales_order_line.material_code",
                        "物料编码 " + line.materialCode() + " 在 erp_material 中不存在：名称/规格返回 null。"));
            }

            if (line.orderQty() == null) {
                lineWarnings.add(warn("MISSING_VALUE", "erp_sales_order_line.order_qty",
                        "行数量未维护：返回 null，不补 0，也不按金额/单价反推。"));
                missingQuantityLines++;
            }

            String unitRaw = line.qtyUnit();
            String unit = DataQuality.normalizeUnit(unitRaw);
            ErpViews.addUnitWarning(lineWarnings, "erp_sales_order_line.qty_unit", unitRaw, unit);

            DataQuality.TimeValue lineDeliveryValue = DataQuality.normalizeTime(line.deliveryDate());
            if (lineDeliveryValue.missing()) {
                lineWarnings.add(warn("ROW_DELIVERY_DATE_MISSING", "erp_sales_order_line.delivery_date",
                        "行交期未维护：返回 null，且不继承订单头交期（DT-017）。"));
            } else {
                ErpViews.addTimeWarning(lineWarnings, "erp_sales_order_line.delivery_date", lineDeliveryValue);
            }

            if (line.unitPrice() == null) {
                lineWarnings.add(warn("MISSING_VALUE", "erp_sales_order_line.unit_price",
                        "行单价未维护：返回 null；不得用行金额反推。"));
            }
            if (line.lineAmount() == null) {
                lineWarnings.add(warn("MISSING_VALUE", "erp_sales_order_line.line_amount",
                        "行金额未维护：返回 null；不得用数量×单价补齐（单价也可能缺失）。"));
            }

            quantities.add(line.orderQty());
            units.add(unit);

            lineViews.add(new SalesOrderView.Line(
                    line.lineNo(),
                    line.materialCode(),
                    material == null ? null : material.materialName(),
                    material == null ? null : material.spec(),
                    line.orderQty(),
                    unit,
                    unitRaw,
                    DataQuality.isUnitSynonym(unitRaw, unit),
                    line.unitPrice(),
                    line.lineAmount(),
                    TimeField.of(lineDeliveryValue),
                    false,
                    line.remark(),
                    lineWarnings,
                    issuesByKey.getOrDefault(soNo + "/" + line.lineNo(), List.of())));
        }

        // ---------------- 数量汇总 ----------------
        List<String> distinctUnits = DataQuality.distinctUnits(units);
        boolean unitMixed = distinctUnits.size() > 1;
        String singleUnit = DataQuality.singleUnit(units);
        BigDecimal totalOrderQty = singleUnit == null ? null : DataQuality.sumQuantity(quantities);
        if (unitMixed) {
            warnings.add(warn("UNIT_MIXED", "erp_sales_order_line.qty_unit",
                    "行单位不统一（" + String.join(" / ", distinctUnits) + "）：总数量不可相加，返回 null；"
                            + "各数量必须按原单位分别引用。"));
        }
        if (missingQuantityLines > 0 && singleUnit != null) {
            warnings.add(warn("MISSING_VALUE", "erp_sales_order_line.order_qty",
                    "有 " + missingQuantityLines + " 行数量为 NULL：总数量只累加非空行，不代表订单总量。"));
        }
        SalesOrderView.QuantitySummary quantitySummary = new SalesOrderView.QuantitySummary(
                lines.size(), totalOrderQty, singleUnit, unitMixed, distinctUnits);

        // T26：此处只是内部中间态，工具入口 FieldAccessGuard 会按请求头重写 amountRestriction；
        // 无权限的角色拿不到金额字段（从 JSON 中省略），不再出现 AMOUNT_RESTRICTED_NOT_ENFORCED。
        AmountRestriction amountRestriction = new AmountRestriction(false, false,
                FieldAccessGuard.FIELD_GROUP_AMOUNT, null, null, List.of(),
                "字段权限尚未评估（内部中间态，不得直接返回给调用方）。");

        SalesOrderView.Detail detail = new SalesOrderView.Detail(
                order.soNo(),
                order.status(),
                order.customerCode(),
                customerName,
                customerRegion,
                customerStatus,
                TimeField.of(orderDateValue),
                TimeField.of(deliveryDateValue),
                currencyRaw,
                currencyNormalized,
                currencyAliasApplied,
                order.totalAmount(),
                lineViews,
                quantitySummary,
                order.remark(),
                amountRestriction,
                warnings,
                dirtyLogs.stream().map(ErpViews::toIssue).toList(),
                ErpViews.source(repository, SOURCE_TABLES));

        log.info("erp_query_sales_order soNo={} lines={} warnings={} registeredIssues={}",
                order.soNo(), lineViews.size(), warnings.size(), dirtyLogs.size());
        return new SalesOrderView.Result(true, order.soNo(), null, detail);
    }

    /** 币种别名归一：只统一写法，绝不换算金额。 */
    private static String normalizeCurrency(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        return CURRENCY_ALIASES.getOrDefault(upper, upper);
    }

}
