package com.starpivot.mcp.wms.tool;

import com.starpivot.mcp.wms.dto.BatchHistoryView;
import com.starpivot.mcp.wms.dto.BatchQualityStateView;
import com.starpivot.mcp.wms.dto.BatchStockView;
import com.starpivot.mcp.wms.dto.MaterialStockView;
import com.starpivot.mcp.wms.service.BatchHistoryQueryService;
import com.starpivot.mcp.wms.service.BatchQualityStateService;
import com.starpivot.mcp.wms.service.BatchStockQueryService;
import com.starpivot.mcp.wms.service.MaterialStockQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * WMS-MCP 的四个 P0 只读工具。
 *
 * <p>全部只读：只有 SELECT，没有写操作；调用方拿到的每个字段都带来源（表名、只读账号、取数时间），
 * 每条缺口都带登记过的脏数据编号与期望行为，便于上层如实转述而不是补全。
 */
@Component
public class WmsQueryTools {

    private static final Logger log = LoggerFactory.getLogger(WmsQueryTools.class);

    private final BatchStockQueryService stockQueryService;
    private final BatchHistoryQueryService historyQueryService;
    private final BatchQualityStateService qualityStateService;
    private final MaterialStockQueryService materialStockQueryService;

    public WmsQueryTools(BatchStockQueryService stockQueryService,
                         BatchHistoryQueryService historyQueryService,
                         BatchQualityStateService qualityStateService,
                         MaterialStockQueryService materialStockQueryService) {
        this.stockQueryService = stockQueryService;
        this.historyQueryService = historyQueryService;
        this.qualityStateService = qualityStateService;
        this.materialStockQueryService = materialStockQueryService;
    }

    @Tool(name = "wms_get_batch_stock", description = """
            查询某个批次在当前仓库的库存分布，重点是「可用量与冻结量分列、不合并」。
            输入：batchNo，WMS 批次号，精确匹配（去空白、统一大写，不补零、不改写异形批号）。
            输出：批次头（物料、来源单据、生产/收货/有效期、检验单号与结论）、每条库存记录一行的
            availableQty / frozenQty / inInspectionQty（各自独立，没有总量字段，同批多库位分条返回）、
            账面结存与出入库履历的核对结果、数据质量告警、已登记的脏数据条目与来源。
            口径：缺失数量原样返回 null，绝不按「在库 - 冻结」推算，也不把在检量并入可用量；
            同批多条库存记录时不做合并核对；核对不一致以履历为准，不回写库存表；
            时间缺时区按 +08:00 解释并标 inferred；单位只做别名归一，「千件」按 1000 PCS 参与核对但保留原值。
            只读：单表 SELECT，不写库、不建缓存。
            """)
    public BatchStockView.Result getBatchStock(
            @ToolParam(description = "WMS 批次号，如 B20261117005；异形批号原样传入，如 2026-1116-001、LOT-26111801") String batchNo) {
        log.info("tool=wms_get_batch_stock batchNo={}", batchNo);
        return stockQueryService.getStock(batchNo);
    }

    @Tool(name = "wms_get_batch_history", description = """
            查询某个批次的出入库履历（收货、领料、生产入库、退货、期初等），按业务时间升序返回。
            输入：batchNo，WMS 批次号，精确匹配；limit 可选，默认 50，上限 200。
            输出：批次主数据是否存在、履历总条数与本次返回条数、进出口汇总（只在单位一致且数量非空时计算）、
            每条履历的单据类型/方向/数量/单位/业务时间/关联工单与订单/操作人、告警、脏数据条目与来源。
            口径：业务时间为空返回 null，不用相邻记录推算；裸时间按 +08:00 解释并标 inferred；
            单据类型越界（如 ADJUST）原样返回并标非法，不映射成合法类型；数量为 NULL 不补 0 也不计入汇总；
            超发等数量不平只作已登记问题回显，不补入库；返回条数小于总数时汇总是局部结论。
            只读：单表 SELECT，不写库。
            """)
    public BatchHistoryView.Result getBatchHistory(
            @ToolParam(description = "WMS 批次号，如 B20261119002") String batchNo,
            @ToolParam(description = "可选，返回条数上限，默认 50，最大 200", required = false) Integer limit) {
        log.info("tool=wms_get_batch_history batchNo={} limit={}", batchNo, limit);
        return historyQueryService.getHistory(batchNo, limit);
    }

    @Tool(name = "wms_get_batch_quality_state", description = """
            查询某个批次的质量状态：检验结论、冻结记录、库存冻结量三者并列。
            输入：batchNo，WMS 批次号，精确匹配。
            输出：检验单号与检验结论（原值与归一值并列）、该检验号是否在跨系统契约内、
            冻结记录逐条（原因、原因语言、冻结时间、状态、是否有效冻结、解冻信息）、
            按库存记录列出的冻结量与是否可汇总、矛盾说明、告警、脏数据条目与来源。
            口径：检验结论 null 就是 null，不据冻结记录推断；「待定」归一 PENDING 但保留原值；
            冻结以 wms_freeze_record 为准，ACTIVE 与 PENDING_REVIEW 都算有效；冻结数量取库存表 frozen_qty 汇总；
            结论 PASS 与在检量 > 0、冻结记录与冻结量为 0 等矛盾只并列陈述，不裁决、不改可用量；
            检验号不在 wms_key_contract 内不猜 QMS 结论；英文冻结原因原样返回不翻译。
            只读：多表 SELECT，不写库。
            """)
    public BatchQualityStateView.Result getBatchQualityState(
            @ToolParam(description = "WMS 批次号，如 B20261111001") String batchNo) {
        log.info("tool=wms_get_batch_quality_state batchNo={}", batchNo);
        return qualityStateService.getQualityState(batchNo);
    }

    @Tool(name = "wms_query_material_stock", description = """
            按物料编码查询该物料在 WMS 的全部批次与库存分布（物料级入口，不是批次级），用于齐套核查的「按子件取库存」一步。
            输入：materialCode，完整物料编码，精确匹配（去空白、统一大写），不接受名称、规格、前缀或模糊匹配。
            输出：批次清单（每批的检验单号、检验结论原值与归一值、库存状态汇总、冻结记录逐条与是否有效）、
            每批的库存行（stock_id、仓库/库位、availableQty / frozenQty / inInspectionQty 分列，同批多库位分条返回）、
            按单位分组的合计 unitGroups、仅在全部库存行同单位且数量非空时给出的 totals（账面在库 = 可用+冻结+在检，
            仅用于对账）、数据质量告警、已登记脏数据与来源。
            口径：可用量、冻结量、在检量取源表原值，不按「在库 - 冻结」推算，也不补 0；
            不同单位的数量不跨单位相加（例如半成品登记为 PCS 而 BOM 用 SET 时 totals 不可计算，
            齐套判定必须取与 BOM 单位一致的 unitGroups 那一组，WMS-D-011）；
            登记为重复库存行的批次只在 duplicateRegisteredBatches / duplicateRegistered 标注，
            本工具不合并、不取最大值、不替调用方剔除，去重需 T18 主数据确认（WMS-D-040）；
            检验结论 PASS 却在检量 > 0、冻结记录有效而冻结量为 0 等矛盾只并列陈述，不裁决、不扣减可用量；
            没有任何批次与库存行时 found=false，不把「物料在 WMS 无记录」写成 0。
            只读：多表 SELECT，不写库。
            """)
    public MaterialStockView.Result getMaterialStock(
            @ToolParam(description = "完整物料编码，如 SA-1104、RM-0004；精确匹配，不支持名称、规格或前缀查询") String materialCode) {
        log.info("tool=wms_query_material_stock materialCode={}", materialCode);
        return materialStockQueryService.getMaterialStock(materialCode);
    }

}
