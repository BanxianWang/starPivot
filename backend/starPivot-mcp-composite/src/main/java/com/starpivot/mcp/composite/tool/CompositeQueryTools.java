package com.starpivot.mcp.composite.tool;

import com.starpivot.mcp.composite.client.SourceRegistry;
import com.starpivot.mcp.composite.dto.CompositeQualityView;
import com.starpivot.mcp.composite.dto.CompositeTraceView;
import com.starpivot.mcp.composite.dto.KittingView;
import com.starpivot.mcp.composite.service.BatchTraceService;
import com.starpivot.mcp.composite.service.KittingViewService;
import com.starpivot.mcp.composite.service.WorkOrderQualityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * composite-mcp 的只读复合视图工具。
 *
 * <p>命名沿用「系统_动作_对象」全下划线小写（网关不接受带点的工具名，D7 记录）。
 * 本包不做任何写操作，也不接数据源：每次调用都在服务端通过 MCP 调前四个查询包代取数据。
 */
@Component
public class CompositeQueryTools {

    private static final Logger log = LoggerFactory.getLogger(CompositeQueryTools.class);

    private final KittingViewService kittingViewService;

    private final BatchTraceService batchTraceService;

    private final WorkOrderQualityService workOrderQualityService;

    private final SourceRegistry sourceRegistry;

    private final InboundCallCounter inboundCallCounter;

    public CompositeQueryTools(KittingViewService kittingViewService, BatchTraceService batchTraceService,
                               WorkOrderQualityService workOrderQualityService, SourceRegistry sourceRegistry,
                               InboundCallCounter inboundCallCounter) {
        this.kittingViewService = kittingViewService;
        this.batchTraceService = batchTraceService;
        this.workOrderQualityService = workOrderQualityService;
        this.sourceRegistry = sourceRegistry;
        this.inboundCallCounter = inboundCallCounter;
    }

    @Tool(name = "composite_get_sources", description = """
            读取复合视图的下游依赖自述：由哪几个查询包代取数据、各自端点、当前是否可达、工具数。
            用途：
            1. 回答「齐套视图的数据是从哪来的 / 覆盖哪几个系统」；
            2. 结论里出现 UNDETERMINED 时，先看这里确认是不是某个包没起来（不要把「包没起来」说成「系统没有数据」）。
            口径：composite-mcp 本身不连接任何业务数据库，数据全部由 MES/ERP/WMS/QMS 四个查询包代取，
            主数据映射由 MDM 映射源回答（FR-23 / FR-26）；任一包不可用时，相关字段一律「无法判定」，不补默认值。
            """)
    public Map<String, Object> getSources() {
        inboundCallCounter.increment("composite_get_sources");
        log.info("tool=composite_get_sources");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("server", "starPivot-mcp-composite");
        body.put("role", "领域服务层复合视图（FR-23）：在服务端完成跨系统字段对齐、单位对齐与缺口计算");
        body.put("views", Map.of(
                "kitting", "齐套视图（composite_get_wo_kitting）",
                "trace", "批次追溯视图（composite_get_batch_trace）",
                "quality", "工单质量视图（composite_get_wo_quality）"));
        body.put("dependencies", sourceRegistry.dependencies());
        body.put("directDataSource", false);
        body.put("note", "本服务不直连任何数据源；下游包全部只读");
        return body;
    }

    @Tool(name = "composite_get_wo_kitting", description = """
            齐套视图（S1）：一次调用返回「工单 WO-XXXX 的物料齐套吗、哪些料还在检验中」所需的全部对齐结果。

            【何时使用】
            1. 用户给出完整工单号，问齐套 / 缺料 / 备料是否够 / 哪些料还在检验中；
            2. S1 场景任何时候都优先用本工具：它已在服务端完成 MES 工单 → ERP BOM → ERP 物料 →
               WMS 库存 → QMS 来料检验的取数、单位对齐与缺料计算，单次提问调用一次即可
               （FR-23 要求「齐套核查单次提问的工具调用不超过两次」）。

            【何时不要使用】
            1. 只有日期、物料名或产品名，没有完整工单号：先用 mes_list_work_orders 查完整单号，禁止自行拼接；
            2. 只问单系统事实（比如单张工单工序进度、单张检验单结论）：用对应系统的单系统工具更直接；
            3. 问批次全链路流转（S2 追溯）或工单质量复盘（S3）：对应复合视图尚未提供（T20）。

            【返回口径（引用时必须遵守）】
            - verdict 只有三种：KITTED（齐套）/ SHORT（不齐套）/ UNDETERMINED（无法判定）；
              UNDETERMINED 时 undetermined 逐条写明是哪个字段、为什么判不了，禁止把「无法判定」说成「齐套」或「缺料」。
            - 需求量 = 计划数量 × BOM 单位用量 × (1 + 损耗率/100)；scrapRate 为 NULL 时只给不含损耗的下限，
              转述时必须说「下限」。
            - 可用量取 WMS available_qty 源值，不按「在库 − 冻结 − 在检」推算；缺失字段为 null 表示「源系统未记录」，
              不是 0，不得补 0。
            - 不跨单位相加：库存行单位与 BOM 单位不一致时，另一单位的分组原样列出并标 UNIT_CONFLICT，
              既不并入可用量，也不做 1:1 换算。
            - shortages 只列缺料 > 0 的子件，并写成因（冻结 / 在检 / 库存不足）；stockInInspection 列出在检/待判定批次。
            - conflicts / warnings 是口径冲突与数据质量问题（重复库存行、检验结论与在检量矛盾、冻结记录与冻结量不符、
              版本歧义等），回答时必须转述，不得隐藏、不得裁决、不得挑一个值充当结论。
            - 每个数值的 source 字段写明它来自哪个包的哪个工具、哪个字段，引用时一并说明来源。
            - unresolvedVersion（版本歧义）时禁止自选一版 BOM，必须让用户确认版本或用 asOfDate 再查。
            """)
    public KittingView.Result getWorkOrderKitting(
            @ToolParam(description = "完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261126-001；精确匹配，不支持前缀或模糊匹配")
            String workOrderNo,
            @ToolParam(required = false, description = "BOM 生效判定时点，YYYY-MM-DD；不传则取工单计划开工日")
            String asOfDate,
            @ToolParam(required = false, description = "是否对在检/待判定批次逐个取 QMS 来料检验结论，默认 true；只要数量时传 false 更快")
            Boolean includeInspectionDetail) {
        inboundCallCounter.increment("composite_get_wo_kitting");
        log.info("tool=composite_get_wo_kitting workOrderNo={} asOfDate={} includeInspectionDetail={}",
                workOrderNo, asOfDate, includeInspectionDetail);
        boolean withInspection = includeInspectionDetail == null || includeInspectionDetail;
        return kittingViewService.getWorkOrderKitting(workOrderNo, asOfDate, withInspection);
    }

    @Tool(name = "composite_get_batch_trace", description = """
            批次追溯视图（S3 / S4 的事实底座）：一次调用返回「这个批次去了哪里、被哪些工单用掉、出了什么不良与不合格单」
            的跨系统对齐行集。

            【何时使用】
            1. 用户给出完整批次号，问这个批次的来料检验结论、被哪些工单领用、对应哪些不良与不合格单；
            2. 需要把 WMS 出入库履历、MES 工单与不良、QMS 来料/制程检验与 NCR 按时间排成一条链时；
            3. 复盘（S3）里「本次事实」部分：批次质量状态、检验判定、不良与处置、NCR/CAPA 单号。

            【何时不要使用】
            1. 问「历史上同类问题是怎么整改的」：那是检索层（T21）的范围，本视图只给本次事实，不召回历史经验；
            2. 只问单系统事实（例如只问库存数量）：用对应的单系统工具更直接；
            3. 只有工单号、没有批次号：用 composite_get_wo_quality。

            【返回口径（引用时必须遵守）】
            - rows 已按时间升序对齐好，每行标 system / recordType / recordId / sourceTool；
              跨系统 join 已在服务端完成，不得再用单系统工具重复取数或自行拼链。
            - 履历里的关联工单号是唯一连接键；工单在 MES 查不到时按「引用断裂」如实标注，不补建、不猜。
            - 同一事实多来源并列（如 IQC 判定 PASS 但存在 NCR）：conflicts 里给两侧值，不裁决。
            - 缺失字段为 null 表示源系统未记录，不是 0；冻结量、在检量、可用量分列，不互相推算。
            - 历史经验、根因分析、整改建议不在本视图返回；不要用本次 NCR/CAPA 冒充历史经验。
            """)
    public CompositeTraceView.Result getBatchTrace(
            @ToolParam(description = "完整批次号，如 B20261116002；异形批号原样传入，如 2026-1116-001")
            String batchNo,
            @ToolParam(required = false, description = "是否按履历里的关联工单展开 MES 不良与 QMS 制程不良，默认 true")
            Boolean includeWorkOrderDetail) {
        inboundCallCounter.increment("composite_get_batch_trace");
        log.info("tool=composite_get_batch_trace batchNo={} includeWorkOrderDetail={}", batchNo, includeWorkOrderDetail);
        boolean detail = includeWorkOrderDetail == null || includeWorkOrderDetail;
        return batchTraceService.getBatchTrace(batchNo, detail);
    }

    @Tool(name = "composite_get_wo_quality", description = """
            工单质量视图（S2）：一次调用返回「这张工单做到哪道工序、有没有不良、质量结论是什么」所需的全部对齐结果。

            【何时使用】
            1. 用户给出完整工单号，问做到哪道工序 / 进度 / 有没有不良 / 不良多少 / 集中在哪道工序；
            2. 需要把报工序列、MES 不良、QMS 制程检验与不良、NCR/CAPA、关联批次来料检验一次拿齐时；
            3. 质量复盘的事实部分（不含历史经验召回）。

            【何时不要使用】
            1. 问齐套 / 缺料：用 composite_get_wo_kitting；
            2. 问某个批次的全链路流向：用 composite_get_batch_trace；
            3. 问历史同类问题的整改经验：属检索层（T21），本视图不返回。

            【返回口径（引用时必须遵守）】
            - 当前工序 = 已报工的最大工序号；head.nextOperation 是下一道待开工工序，必须单独说明「下一道未开工」，
              不得把 nextOperation 当作当前工序；工单未开工时 currentStepNo 与完成比例均为 null。
            - 完成比例 = 该工序累计报工 ÷ 计划数量，口径写在 head.completionBasis；跨工序报工量相加没有产出意义。
            - defectRows 已按「工序 × 不良代码」对齐：mesQty 与 qmsQty 是两套口径，数量不一致时在 conflicts 里并列，
              不合并、不取其一、不据此判定合格与否。
            - 处置 PENDING 不归入报废/返工；缺失字段为 null（源系统未记录），不补 0。
            - inspectionRows 区分 IQC（按批次）与 IPQC（按工序）；判定原值在 judgmentRaw。
            """)
    public CompositeQualityView.Result getWorkOrderQuality(
            @ToolParam(description = "完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261123-002；精确匹配")
            String workOrderNo,
            @ToolParam(required = false, description = "是否同时返回工艺路线（工序清单与检验点），默认 true")
            Boolean includeRouting) {
        inboundCallCounter.increment("composite_get_wo_quality");
        log.info("tool=composite_get_wo_quality workOrderNo={} includeRouting={}", workOrderNo, includeRouting);
        boolean routing = includeRouting == null || includeRouting;
        return workOrderQualityService.getWorkOrderQuality(workOrderNo, routing);
    }

    /** 供 /health 复用：五个下游的当前可用性。 */
    public List<Map<String, Object>> dependencySnapshot() {
        return sourceRegistry.dependencies().stream().map(dependency -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("source", dependency.source());
            item.put("displayName", dependency.displayName());
            item.put("url", dependency.url());
            item.put("enabled", dependency.enabled());
            item.put("required", dependency.required());
            item.put("reachable", dependency.reachable());
            item.put("toolCount", dependency.toolCount());
            item.put("error", dependency.error());
            return item;
        }).toList();
    }
}
