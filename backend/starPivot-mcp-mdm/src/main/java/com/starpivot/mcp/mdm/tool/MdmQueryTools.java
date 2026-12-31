package com.starpivot.mcp.mdm.tool;

import com.starpivot.mcp.mdm.dto.MdmResolveView;
import com.starpivot.mcp.mdm.service.MdmMappingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 共享主数据映射服务的五个只读工具。
 *
 * <p>四个查询包不各自维护映射表（FR-26）：双编码、单位、批号格式、检验单契约、映射冲突
 * 全部由本服务回答。核心口径：**对不上就返回 NOT_FOUND / OUT_OF_CONTRACT，两值并存就返回
 * CONFLICT，绝不静默取默认值**。
 */
@Component
public class MdmQueryTools {

    private static final Logger log = LoggerFactory.getLogger(MdmQueryTools.class);

    private final MdmMappingService mappingService;

    public MdmQueryTools(MdmMappingService mappingService) {
        this.mappingService = mappingService;
    }

    @Tool(name = "mdm_get_source", description = """
            读取映射源自述：sourceId、版本、构建时间、表清单与行数、只读账号。
            用途：确认当前问答引用的主数据映射源是哪一份（四个查询包与基座都应指向同一 sourceId）。
            口径：只有一份映射源；sourceId/版本来自 mdm_source 表，缺失时返回 NOT_FOUND 并提示引用失效。
            只读：单表 SELECT。
            """)
    public MdmResolveView.SourceResult getSource() {
        log.info("tool=mdm_get_source");
        return mappingService.getSource();
    }

    @Tool(name = "mdm_resolve_material", description = """
            按物料编码解析主数据：canonical 编码、名称、基准单位、是否双编码。
            输入：materialCode，完整编码，精确匹配（去空白、统一大写），不支持名称/规格/前缀。
            口径：唯一命中 → RESOLVED；同物料双编码（如 SA-1102 / SA-1102A）→ **CONFLICT**，
            conflicts 里给两侧编码与各自来源，必须并列呈现、不得择一或合并；
            映射源没有该编码 → **NOT_FOUND**，不得猜测、不得按相近编码顶替、不得补建。
            只读：单表 SELECT + 冲突登记表。
            """)
    public MdmResolveView.MaterialResult resolveMaterial(
            @ToolParam(description = "完整物料编码，如 SA-1102、SA-1102A、RM-0004；精确匹配") String materialCode) {
        log.info("tool=mdm_resolve_material materialCode={}", materialCode);
        return mappingService.resolveMaterial(materialCode);
    }

    @Tool(name = "mdm_resolve_unit", description = """
            解析数量单位：canonical 单位、是否只是别名、是否必须换算。
            输入：unitRaw 必填（如 件 / 千件 / PCS / SET / 米），materialCode 可选（给了就同时校验该物料的单位冲突）。
            口径：别名（件→PCS、米→M）→ RESOLVED 且 converted=false，数量不换算；
            必须换算（千件→PCS×1000）→ RESOLVED 且 converted=true + factor，原值与源单位保留；
            该物料在映射源登记了单位冲突（如 SA-1104 主数据 SET / 库存 PCS）→ **CONFLICT**，两侧并列、不换算不合并；
            映射源没有该单位 → **NOT_FOUND**，不得按 1:1 猜测。
            只读：两表 SELECT + 冲突登记表。
            """)
    public MdmResolveView.UnitResult resolveUnit(
            @ToolParam(description = "单位原值，如 件、千件、PCS、SET、米、M") String unitRaw,
            @ToolParam(required = false, description = "可选物料编码；给了就同时校验该物料的单位冲突（如 SA-1104）") String materialCode) {
        log.info("tool=mdm_resolve_unit unitRaw={} materialCode={}", unitRaw, materialCode);
        return mappingService.resolveUnit(unitRaw, materialCode);
    }

    @Tool(name = "mdm_resolve_batch_no", description = """
            解析批号：是否为登记批号、批量格式（REGULAR / UNFORMATTED）与所属物料。
            输入：batchNo，完整批号，精确匹配（去空白、统一大写，不补零、不改写异形批号）。
            口径：登记批号 → RESOLVED，并给 formatStatus；异形批号（2026-1116-001、LOT-26111801）
            返回 UNFORMATTED 并明确「原样使用、不做格式归一」；映射源没有 → **NOT_FOUND**
            （不得格式归一、不得补零、不得按相似度匹配；来自 MES/WMS 的引用按「引用断裂」标注）。
            只读：单表 SELECT + 冲突登记表。
            """)
    public MdmResolveView.BatchResult resolveBatchNo(
            @ToolParam(description = "WMS/MES 批号原值，如 B20261116002、2026-1116-001") String batchNo) {
        log.info("tool=mdm_resolve_batch_no batchNo={}", batchNo);
        return mappingService.resolveBatchNo(batchNo);
    }

    @Tool(name = "mdm_resolve_inspection_no", description = """
            解析检验单号归属：属于哪类检验（IQC/IPQC）、归属系统、关联批次、是否在契约内。
            输入：inspectionNo，完整单号，精确匹配（如 IQC-2026-0001、QC-2026-0001、IQC-2026-0099）。
            口径：契约内 → RESOLVED；契约登记为越界（如 IQC-2026-0099，present=0）→ **OUT_OF_CONTRACT**，
            不得按序号补建、不得给出结论（CFL-002 / WMS-D-033）；映射源没有 → **NOT_FOUND**。
            只读：单表 SELECT + 冲突登记表。
            """)
    public MdmResolveView.InspectionResult resolveInspectionNo(
            @ToolParam(description = "检验单号原值，如 IQC-2026-0001、QC-2026-0001") String inspectionNo) {
        log.info("tool=mdm_resolve_inspection_no inspectionNo={}", inspectionNo);
        return mappingService.resolveInspectionNo(inspectionNo);
    }

}
