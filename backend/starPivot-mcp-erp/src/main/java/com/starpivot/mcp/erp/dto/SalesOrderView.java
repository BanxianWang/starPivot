package com.starpivot.mcp.erp.dto;

import java.math.BigDecimal;
import java.util.List;

import com.starpivot.mcp.erp.dto.ErpCommonView.AmountRestriction;
import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.ErpCommonView.Source;
import com.starpivot.mcp.erp.dto.ErpCommonView.TimeField;

/**
 * {@code erp_query_sales_order} 的返回契约。
 *
 * <p>订单头与行项目一起返回，是为了让「这张订单到底要交什么、什么时候交」在一屏内闭合；
 * 行交期缺失时<b>不继承</b>订单头交期（DT-017），而是返回 null 并标注
 * {@code deliveryDateInheritedFromHeader=false}，让调用方看见「这行确实没填」。
 */
public final class SalesOrderView {

    private SalesOrderView() {
    }

    /**
     * @param found   true 表示订单存在且查询成功；false 时 {@code message} 说明原因
     * @param soNo    归一后的订单号（大写、去空白），输入不合格时为 null
     * @param message found=false 时的人话说明
     * @param detail  found=true 时的完整内容
     */
    public record Result(boolean found, String soNo, String message, Detail detail) {
    }

    public record Detail(String soNo, String status, String customerCode, String customerName,
                         String customerRegion, String customerStatus, TimeField orderDate,
                         TimeField deliveryDate, String currency, String currencyNormalized,
                         boolean currencyAliasApplied, BigDecimal totalAmount, List<Line> lines,
                         QuantitySummary quantitySummary, String remark, AmountRestriction amountRestriction,
                         List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues,
                         Source source) {
    }

    /**
     * 一行订单。
     *
     * @param qtyUnitRaw               源表单位原值（如「件」）
     * @param qtyUnit                  归一后的单位（如「PCS」）；归一只改写法，不改数量
     * @param qtyUnitAliasApplied      是否发生过单位别名归一
     * @param deliveryDateInheritedFromHeader 恒为 false：本工具从不把订单头交期填进行
     */
    public record Line(int lineNo, String materialCode, String materialName, String spec,
                       BigDecimal orderQty, String qtyUnit, String qtyUnitRaw,
                       boolean qtyUnitAliasApplied, BigDecimal unitPrice, BigDecimal lineAmount,
                       TimeField deliveryDate, boolean deliveryDateInheritedFromHeader, String remark,
                       List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues) {
    }

    /**
     * 数量汇总。
     *
     * @param totalOrderQty 仅当所有行单位一致（归一后）时非 null；多单位时为 null，不做换算
     * @param unitMixed     是否出现多种单位
     * @param units         去重后的单位清单
     */
    public record QuantitySummary(int lineCount, BigDecimal totalOrderQty, String unit,
                                  boolean unitMixed, List<String> units) {
    }

}
