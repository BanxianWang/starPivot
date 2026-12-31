package com.starpivot.mcp.erp.tool;

import com.starpivot.mcp.erp.dto.BomView;
import com.starpivot.mcp.erp.dto.MaterialView;
import com.starpivot.mcp.erp.dto.SalesOrderView;
import com.starpivot.mcp.erp.service.BomQueryService;
import com.starpivot.mcp.erp.service.MaterialQueryService;
import com.starpivot.mcp.erp.service.SalesOrderQueryService;
import com.starpivot.mcp.erp.support.FieldAccessGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * ERP-MCP 对外工具集。
 *
 * <p>D10 只交付三个 P0 工具，名字与需求 V1.6 表 11 一致：
 * {@code erp_query_sales_order}、{@code erp_query_bom}、{@code erp_query_material}。
 * 每个工具的描述都必须写清「什么时候用」「什么时候不要用」「需要哪些前置参数」「返回口径怎么读」，
 * 这是本包的硬约束；工具名一律是 {@code erp_query_} 开头的查询语义，不含任何写动词。
 *
 * <p>单号 / 编码类工具都要求完整值：拿不到完整值时应先向用户确认，或到 MES 工单、BOM 子件里取，
 * 不允许用前缀、名称或相似度碰运气——ERP 编码一旦猜错，跨系统关联会静默错到下游。
 */
@Component
public class ErpQueryTools {

    private static final Logger log = LoggerFactory.getLogger(ErpQueryTools.class);

    private static final String READ_ONLY_CLAUSE =
            "- 本工具只读：不写入、不修改 ERP 任何数据，不触发任何业务流程，也不回写主系统。";

    private final SalesOrderQueryService salesOrderQueryService;
    private final BomQueryService bomQueryService;
    private final MaterialQueryService materialQueryService;

    public ErpQueryTools(SalesOrderQueryService salesOrderQueryService,
                         BomQueryService bomQueryService,
                         MaterialQueryService materialQueryService) {
        this.salesOrderQueryService = salesOrderQueryService;
        this.bomQueryService = bomQueryService;
        this.materialQueryService = materialQueryService;
    }

    @Tool(name = "erp_query_sales_order", description = """
            按销售订单号查询 ERP 销售订单的订单头与全部行项目（含客户、交期、状态、币种、金额与数据质量提示）。

            【何时使用】
            - 用户给出完整销售订单号（SO-YYYY-NNNN），想确认这张订单订了什么、订给哪个客户、什么时候交、当前状态；
            - 需要把 MES 工单上的销售订单号回查 ERP 侧事实，核对客户或交期；
            - 需要确认某订单是否存在行交期缺失、金额缺失、币种别名、状态待复核等数据问题。
            【何时不要使用】
            - 只有客户名、物料名、日期区间或订单号片段时不要用：本工具做精确匹配，不提供候选枚举；
            - 想按物料反查订单（P2 未实现）、想查采购订单、或想改订单/确认订单时不要用；
            - 想查工单、库存、检验记录时不要用本工具（分别属于 MES / WMS / QMS）。
            【前置参数】
            - soNo：必填，完整销售订单号，例如 SO-2026-0101。首尾空白与大小写会被归一，但不会补前缀、补零或按相似度匹配。
            【返回口径（引用时必须遵守）】
            - found=false 表示订单不存在或输入不合格，message 说明原因，detail 为 null；
            - 任何字段为 null 都表示源系统未记录，不是 0 也不是空串；行交期缺失时不会继承订单头交期（deliveryDateInheritedFromHeader 恒为 false）；
            - 多单位时 quantitySummary.totalOrderQty 为 null，不得自行换算或相加；
            - 金额字段（totalAmount / unitPrice / lineAmount）按调用方角色做字段级裁剪（T26 / FR-27）：无权限时这些字段会从返回 JSON 中整体省略（不是 0、也不是 null），amountRestriction.visible=false 且 warnings 会出现 FIELD_TRIMMED 说明原因；有权限时 amountRestriction.visible=true、金额原样返回。被裁剪时不得猜测、反推或用其他字段推算金额，必须向用户说明该字段因当前角色权限被裁剪；
            - 引用前先读 warnings 与 registeredIssues。
            """ + READ_ONLY_CLAUSE)
    public Object erpQuerySalesOrder(
            @ToolParam(description = "完整销售订单号，格式 SO-YYYY-NNNN，例如 SO-2026-0101；精确匹配，不支持前缀或模糊查询")
            String soNo,
            ToolContext toolContext) {
        log.info("tool=erp_query_sales_order soNo={}", soNo);
        SalesOrderView.Result result = salesOrderQueryService.getSalesOrder(soNo);
        // T26 / FR-27：ToolContext 里携带 MCP 交换对象，从中读身份头并做金额字段级裁剪。
        // 无身份头（默认拒绝）时金额字段被整体省略；Spring AI 不会把 ToolContext 暴露为工具入参。
        return FieldAccessGuard.applySalesOrder(result, FieldAccessGuard.resolve(toolContext));
    }

    @Tool(name = "erp_query_bom", description = """
            按物料（父项）编码查询 ERP 物料清单（BOM），可指定版本与生效日期，返回版本、生效区间、子件用量、损耗率与数据质量提示。

            【何时使用】
            - 需要某物料的 BOM 结构、子件用量与损耗率；
            - 需要回答「某个日期生效的是哪一版 BOM」（传 asOfDate），或核对 V1 / V2 的差异；
            - 需要发现子件用量缺失、损耗率缺失、BOM 单位与物料主数据单位不一致等问题。
            【何时不要使用】
            - 只知道物料名称、规格或类型时不要用：本工具要求完整物料编码并精确匹配；
            - 想看工艺路线 / MBOM / 工序（属于 MES）、想按子件反查父项（P1 未实现）时不要用；
            - 想修改 BOM 或发布新版本时不要用：本服务全部只读。
            【前置参数】
            - materialCode：必填，父项完整物料编码，例如 SA-1102 / FG-1201；
            - version：可选，V1 / V2 这种写法（字母 V 可省略）。不传时返回该物料全部版本；
            - asOfDate：可选，YYYY-MM-DD 或带时区的 ISO8601。date-only 按当日 23:59:59.999 +08:00 解释，实际口径见返回的 asOfInterpretation。
            - version 与 asOfDate 同时给时：先按 version 过滤，再用 asOfDate 判定该版本是否生效，不会用别的版本顶替。
            【返回口径（引用时必须遵守）】
            - ambiguous=true 表示同一时点有多个版本生效（或未指定版本而存在多版）：必须让用户确认版本，禁止任选其一充当「当前 BOM」；
            - 传 asOfDate 且恰有一个版本在当日生效时，boms 只返回该版本；没有任何版本生效时返回全部候选并逐个标 effectiveAtAsOf=false；
            - selectedBomId 只有在唯一命中且在请求时点生效时才非 null，不能把 null 读成「没有 BOM」；
            - qtyPer / scrapRate 为 null 表示未维护：禁止补 1、补 0 或用金额反推；
            - scrapRate 以百分数存储（scrapRateUnit="%"，1.000 表示 1%、0.000 表示无损耗）：
              需求 = 计划数 × 单位用量 × (1 + scrapRate/100)；scrapRate 为 null 时只能给不含损耗的下限并标注；
            - 不跨单位求和，也不做 1:1 单位换算；effective_to 为 NULL 表示长期有效，不是缺失；
            - 引用前先读 warnings 与 registeredIssues。
            """ + READ_ONLY_CLAUSE)
    public BomView.Result erpQueryBom(
            @ToolParam(description = "父项完整物料编码，例如 SA-1102 / FG-1201；精确匹配，不支持按名称或规格查询")
            String materialCode,
            @ToolParam(required = false, description = "BOM 版本号，V1 / V2 写法（字母 V 可省略）；不传则返回该物料全部版本")
            String version,
            @ToolParam(required = false, description = "生效判定时点，YYYY-MM-DD 或带时区 ISO8601，例如 2026-09-15；date-only 按当日结束（+08:00）解释")
            String asOfDate) {
        log.info("tool=erp_query_bom materialCode={} version={} asOfDate={}", materialCode, version, asOfDate);
        return bomQueryService.getBom(materialCode, version, asOfDate);
    }

    @Tool(name = "erp_query_material", description = """
            按物料编码查询 ERP 物料主数据：名称、规格、单位、物料类型、默认供应商、状态，并标注双编码与数据质量提示。

            【何时使用】
            - 需要确认物料编码对应的名称、规格、单位、类型、默认供应商与状态；
            - 需要判断某个编码是否存在第二个编码（如 SA-1102 / SA-1102A），或默认供应商、名称、规格是否缺失；
            - 跨系统串联前，想先确认 ERP 侧的物料主数据口径。
            【何时不要使用】
            - 只有物料名称、规格或类型时不要用：本工具要求完整物料编码并精确匹配，不提供模糊搜索；
            - 想查库存与批次（WMS）、检验记录（QMS）、工单（MES）时不要用；
            - 想修改主数据或合并双编码时不要用：合并属于 T18 的共享主数据映射，本服务只提示不合并。
            【前置参数】
            - materialCode：必填，完整物料编码，例如 SA-1102 / RM-0001。首尾空白与大小写会被归一。
            【返回口径（引用时必须遵守）】
            - 名称为 null 时禁止用编码或规格代替名称；只有单侧语言时只标注 missingNameLanguages，不做机器翻译；
            - defaultSupplier 为 null 表示「未维护」，不代表「没有供应商」，禁止从采购历史兜底；
            - relatedCodes 只是提示同物料的第二个编码，禁止合并、禁止按「带后缀的是新版」推断；
            - unitRaw 保留源表原值，unit 是归一后的写法（件→PCS），数量未换算；
            - 引用前先读 warnings 与 registeredIssues。
            """ + READ_ONLY_CLAUSE)
    public MaterialView.Result erpQueryMaterial(
            @ToolParam(description = "完整物料编码，例如 SA-1102 / RM-0001；精确匹配，不支持按名称、规格或类型查询")
            String materialCode) {
        log.info("tool=erp_query_material materialCode={}", materialCode);
        return materialQueryService.getMaterial(materialCode);
    }

}
