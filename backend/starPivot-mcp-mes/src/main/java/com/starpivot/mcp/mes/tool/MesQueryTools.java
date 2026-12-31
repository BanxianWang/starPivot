package com.starpivot.mcp.mes.tool;

import com.starpivot.mcp.mes.dto.DefectView;
import com.starpivot.mcp.mes.dto.ReportView;
import com.starpivot.mcp.mes.dto.RoutingView;
import com.starpivot.mcp.mes.dto.WorkOrderListView;
import com.starpivot.mcp.mes.dto.WorkOrderView;
import com.starpivot.mcp.mes.service.DefectQueryService;
import com.starpivot.mcp.mes.service.ReportQueryService;
import com.starpivot.mcp.mes.service.RoutingQueryService;
import com.starpivot.mcp.mes.service.WorkOrderListQueryService;
import com.starpivot.mcp.mes.service.WorkOrderQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * MES-MCP 对外工具集。
 *
 * <p>工具数量受控在 8 个以内（当前 5 个）。每个工具的描述都必须写清
 * 「在什么情况下使用」「什么时候不要用」「需要哪些前置参数」「返回口径怎么读」，
 * 这是本包的硬约束；工具名一律是 {@code mes_get_} / {@code mes_list_} 开头的查询语义，
 * 不含任何写动词。
 *
 * <p>命名口径（本包统一）：五个工具分别对应工单候选枚举、工单抬头、工艺路线、报工序列、不良记录，
 * 名字格式统一为 {@code mes_list_work_orders} / {@code mes_get_work_order} /
 * {@code mes_get_wo_routing} / {@code mes_get_wo_report} / {@code mes_get_wo_defect}，
 * 描述之间互相引用时也用完整工具名，不使用简称，避免模型在编排时把简称当成另一个工具。
 * 单工单类工具都要求完整工单号，拿不到完整单号时必须先调 {@code mes_list_work_orders}。
 */
@Component
public class MesQueryTools {

    private static final Logger log = LoggerFactory.getLogger(MesQueryTools.class);

    private static final String READ_ONLY_CLAUSE =
            "- 本工具只读：不写入、不修改 MES 任何数据，不触发任何业务流程，也不回写主系统。";

    private final WorkOrderListQueryService workOrderListQueryService;
    private final WorkOrderQueryService workOrderQueryService;
    private final RoutingQueryService routingQueryService;
    private final ReportQueryService reportQueryService;
    private final DefectQueryService defectQueryService;

    public MesQueryTools(WorkOrderListQueryService workOrderListQueryService,
                         WorkOrderQueryService workOrderQueryService,
                         RoutingQueryService routingQueryService,
                         ReportQueryService reportQueryService,
                         DefectQueryService defectQueryService) {
        this.workOrderListQueryService = workOrderListQueryService;
        this.workOrderQueryService = workOrderQueryService;
        this.routingQueryService = routingQueryService;
        this.reportQueryService = reportQueryService;
        this.defectQueryService = defectQueryService;
    }

    @Tool(name = "mes_get_work_order", description = """
            查询 MES 中单张工单的执行详情：物料与工艺路线、计划/实际时间、当前做到哪道工序、
            各工序报工累计、不良概况，并附带该工单的数据质量告警。

            【何时使用】
            1. 用户给出一个具体工单号，问「这张工单做到哪了 / 进度如何 / 现在在哪个工序 / 有没有出问题 / 什么时候能完工」。
            2. 追溯链需要以工单为起点向下展开（工单 → 报工 → 不良 → 批次）时，作为第一步取工单抬头与工序进度。
            3. 需要确认某张工单引用的工艺路线是否已失效、计划数量与计量单位是否缺失。

            【何时不要使用】
            1. 只有产品名、物料号或日期，没有工单号：本工具不支持前缀、日期片段、物料名或产品名模糊匹配，
               请先用 mes_list_work_orders 按日期区间或完整物料编码列出候选，由结果确认真实完整单号，
               禁止自行拼接编号。
            2. 想看多张工单的产量对比或产线整体进度：请用生产概览类工具。
            3. 想看不良明细（不良代码、处置结论、关联批次）：请用 mes_get_wo_defect。

            【前置参数】
            - workOrderNo（必填，字符串）：完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。
              · 必须是 MES 中真实存在的完整单号，不支持日期前缀、日期片段、物料名或产品名模糊匹配。
              · 用户只给出日期（哪怕写成 WO-20261118 这种日期级单号）或物料名时，必须先调
                mes_list_work_orders 按日期区间或完整物料编码列出候选，从结果里取完整单号，
                禁止自行拼接或猜测编号。
              · 传入值会去除首尾空格并转为大写后做精确匹配，除此之外不做任何模糊化。

            【返回口径（引用时必须遵守）】
            - 缺失字段一律返回 null，绝不用 0 或空串填补。看到 null 只能理解为「源系统未记录」，
            不得当作 0 参与计算或下结论。
            - 工单不存在时返回 found=false 与 message，不抛异常；不要把 found=false 说成「工单还没开始生产」。
            - warnings 是代码按规则实时检测出的数据质量问题（缺失值、失效路线、裸时间、单位混用、
            数量不平、双编码、状态矛盾等），回答时必须转述，不得隐藏。
            - registeredIssues 是 mes_dirty_log 中人工登记的已知问题，属项目已确认的口径缺陷，与 warnings 分开引用。
            - 时间均为带时区 ISO8601；若某字段原值不带时区，会同时出现在 warnings 的 NAIVE_TIMEZONE 中，
            该值不可直接用于时长计算。
            - 数量单位可能是 PCS / 件 / 千件，单位随值返回，换算前必须先看 quantityUnit。
            - completedQuantity 是派生值（最靠后一道已开工工序的累计报工量），不是源表字段；
            completedQuantityBasis 写明口径，引用时必须一并说明，不得说成「系统记录的完工数量」。
            - 报工数量按工序记录，同一批实物会经过多道工序重复计报，跨工序累加没有产出意义；
            实际产出应看 reporting.latestOperationReportedQuantity。
            """ + READ_ONLY_CLAUSE)
    public WorkOrderView.Result getWorkOrder(
            @ToolParam(required = true, description = """
                    完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。
                    必须真实存在，不支持日期前缀、日期片段、物料名或产品名模糊匹配（WO-20261118 不是工单号）；
                    只有日期或物料时，请先用 mes_list_work_orders 按日期区间或完整物料编码查到完整单号，不要自行拼接。""")
            String workOrderNo) {

        WorkOrderView.Result result = workOrderQueryService.getWorkOrder(workOrderNo);
        if (result.found()) {
            log.info("[mes_get_work_order] work_order_no={} warnings={} registeredIssues={}",
                    result.workOrderNo(),
                    result.workOrder().warnings().size(),
                    result.workOrder().registeredIssues().size());
        } else {
            log.info("[mes_get_work_order] work_order_no={} not found", workOrderNo);
        }
        return result;
    }

    @Tool(name = "mes_get_wo_routing", description = """
            查询 MES 中一张工单引用的工艺路线与完整工序清单：路线号、路线版本、路线状态、有效期，
            以及逐道工序的工序号、工序名称、工作中心、标准工时、准备工时、是否检验点，
            并附带每道工序的报工概况与路线的数据质量告警。

            【何时使用】
            1. 用户问「这张工单按什么工艺做 / 有哪几道工序 / 每道工序多少工时 / 哪几道要检验」。
            2. 需要判断工单引用的工艺路线是否已失效（OBSOLETE）、是否还没到生效日期、
               计划开工时点是否落在路线有效期内（effectiveAtPlanStart）。
            3. 需要标准工时与准备工时做产能、交期或换型成本推算，但必须先确认这些值是否已维护。
            4. 报工明细里的工序号需要翻译成工序名称时，用本工具取工序字典。

            【何时不要使用】
            1. 用户问「做到哪道工序了 / 还剩几道」：这是进度问题，用 mes_get_work_order（本工具只给路线定义，
               只在每道工序上附带报工条数与累计数，不判断当前工序）。
            2. 用户要逐条报工的时间、操作工、设备、班次：用 mes_get_wo_report。
            3. 用户要不良明细与处置结论：用 mes_get_wo_defect。

            【前置参数】
            - workOrderNo（必填，字符串）：完整工单号，格式 WO-YYYYMMDD-NNN。
              · 路线必须通过工单间接取得，本工具不接受直接传 routing_id，避免绕过工单上下文。
              · 不支持日期前缀、日期片段、物料名或产品名模糊匹配；只有日期或物料时，
                先用 mes_list_work_orders 取到完整单号，不要为凑单号自行拼接。
              · 传入值去除首尾空格并转大写后精确匹配，不做任何模糊化。

            【返回口径（引用时必须遵守）】
            - 工单不存在，或工单存在但未关联工艺路线（routing_id 为 NULL），或路线在 mes_routing 中查无记录时，
              返回 found=false 与 message：这三种情况都表示「没有工序清单可给」，不是「该工单没有工序」。
            - 所有时间字段都是带偏移的 ISO8601（+08:00）。若源值是不带时区的裸时间，本工具按工厂默认时区补齐，
            同时把原值放进对应的 *Raw 字段并置 *Inferred=true——
            引用这类时间时必须说明「时区是推断的」，不得当成源系统声明的时区。
            - effectiveAtPlanStart 三态：true=计划开工时点在有效期内，false=早于生效或晚于失效，
              null=时间缺失或无法解析（表示「无法判断」，不是「有效」）。
            - standardTimeMinutes / setupTimeMinutes 为 null 表示工时未维护，不是 0 分钟；
              这时任何基于标准工时的产能或交期推算都不成立，必须先说明。
            - totalStandardTimeMinutes / totalSetupTimeMinutes 是对已维护值的求和，null 值不参与累加，
              因此合计在存在缺失时是偏小的，引用时必须带上「部分工序工时未维护」这句话。
            - inspectionPoint 为 null 表示源系统未标注，不等于「不是检验点」。
            - warnings 必须转述；registeredIssues 是 mes_dirty_log 里针对该路线/工序的人工登记项。
            """ + READ_ONLY_CLAUSE)
    public RoutingView.Result getWorkOrderRouting(
            @ToolParam(required = true, description = """
                    完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。
                    本工具通过工单反查路线，不接受 routing_id；工单号必须真实存在。""")
            String workOrderNo) {

        RoutingView.Result result = routingQueryService.getRouting(workOrderNo);
        if (result.found()) {
            log.info("[mes_get_wo_routing] work_order_no={} routing={} steps={} warnings={}",
                    result.workOrderNo(),
                    result.routing().routingId(),
                    result.routing().stepCount(),
                    result.routing().warnings().size());
        } else {
            log.info("[mes_get_wo_routing] work_order_no={} no routing: {}", workOrderNo, result.message());
        }
        return result;
    }

    @Tool(name = "mes_get_wo_report", description = """
            查询 MES 中一张工单的报工序列：逐条报工的工序、报工时间、报工数量、良品与不良数量、
            操作工、设备工位、班次、报工状态，以及按工序聚合的合计与首末报工时间。

            【何时使用】
            1. 用户问「这张单报了哪些工 / 什么时候报的 / 每条报了多少 / 良品和不良各多少」。
            2. 需要按工序对账（某道工序累计报了多少件、由谁在哪台设备上报的）。
            3. 需要识别未确认报工（PENDING）、数量不平（良品+不良≠报工数）、
               时间不带时区、单位写法混用（件 / PCS）等数据质量问题。

            【何时不要使用】
            1. 用户只要一个总产量或完工结论：先看 mes_get_work_order 的 reporting.latestOperationReportedQuantity，
               本工具的跨工序合计没有产出意义。
            2. 用户问「做到哪道工序了」：用 mes_get_work_order 的 progress。
            3. 用户问工艺路线本身（工序定义、标准工时、是否检验点）：用 mes_get_wo_routing。
            4. 用户要不良明细（不良代码、处置结论、关联批次）：用 mes_get_wo_defect。

            【前置参数】
            - workOrderNo（必填，字符串）：完整工单号，格式 WO-YYYYMMDD-NNN，必须真实存在。
              · 传入值去除首尾空格并转大写后精确匹配；不支持日期前缀、日期片段、物料名模糊匹配，
                也不支持按日期或物料查报工——要按日期/物料找单，先用 mes_list_work_orders。
              · 本工具一次返回该工单的全部报工记录，不分页；若记录很多，回答时按工序汇总而不是逐条罗列。

            【返回口径（引用时必须遵守）】
            - found=false 只在工单不存在时出现；工单存在但从未报工时 found=true 且 reportCount=0，
              并带 REPORT_EMPTY 告警——「没有报工记录」不等于「数量为 0」，也不等于「已完工」。
            - 逐条报工的 reportTime 一律是带偏移的 ISO8601。若由裸时间推断而来，reportTimeRaw 保留原值且
              reportTimeInferred=true，引用时必须说明时区是推断的。
            - quantityUnit 是归一后的单位（件 / 个 / pcs 一律归一为 PCS），归一前原值在 quantityUnitRaw；
              数值本身不做任何换算，千件仍是千件，跨单位不可相加。
            - operatorCode / equipmentCode / shift 为 null 表示源系统未记录，不得推断为「无人操作」或「未排班」。
            - stepAggregates 只对已有报工的工序聚合，没有报工的工序不会出现（不会补 0 行）；
              某工序有报工但数量为 null 时，聚合里的 reportedQuantity 仍只累加非空值，quantityMissingCount 给出条数。
            - reports 里的 stepNo 为 null 或不在本工单路线上时，工序名称字段为 null 并触发 REPORT_STEP_MISSING，
              这些记录的工序归属是源数据问题，不能自行指定。
            - qty_sum_mismatch、PENDING 报工、单位混用等一律以 warnings 暴露，回答时必须转述，
              不得自行补齐差额或把 PENDING 当作已确认。
            - quantitySemantics 是数量口径说明，回答涉及跨工序数字时必须一并说明。
            """ + READ_ONLY_CLAUSE)
    public ReportView.Result getWorkOrderReport(
            @ToolParam(required = true, description = """
                    完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261118-002。
                    必须真实存在；本工具一次性返回该工单的全部报工记录。""")
            String workOrderNo) {

        ReportView.Result result = reportQueryService.getReport(workOrderNo);
        if (result.found()) {
            log.info("[mes_get_wo_report] work_order_no={} reports={} steps={} warnings={}",
                    result.workOrderNo(),
                    result.report().reportCount(),
                    result.report().reportedStepCount(),
                    result.report().warnings().size());
        } else {
            log.info("[mes_get_wo_report] work_order_no={} not found", workOrderNo);
        }
        return result;
    }

    @Tool(name = "mes_get_wo_defect", description = """
            查询 MES 中一张工单的不良记录明细：不良代码与描述、发生工序、不良数量与单位、发现时间、
            批次号、关联检验单、处置结论与责任部门，并附按不良代码与按处置结论两种维度的小计。

            【何时使用】
            1. 用户问「这张单出了哪些不良 / 不良多少 / 集中在哪道工序 / 什么时候发现的」。
            2. 不良复盘（S3）需要把不良按时序排开，看同一工单是不是从某个时间点或某道工序开始集中出现。
            3. 需要区分「已定性的处置」（报废 / 返工 / 让步接收）与「处置待定」（PENDING），
               以判断哪些不良还没结论、不能当作损失定量。
            4. 需要把不良挂到具体批次号上，判断是单批次问题还是跨批次问题——但前提是批次号能被识别。

            【何时不要使用】
            1. 用户只要工单整体进度或不良概况（条数、合计、是否有 PENDING）：用 mes_get_work_order，
               它的 defects 段就是概况，本工具返回的是逐条明细。
            2. 用户问工艺路线本身（工序定义、标准工时、是否检验点）：用 mes_get_wo_routing。
            3. 用户问报工数量、良品与不良的报工口径：用 mes_get_wo_report；本工具的数字来自不良登记表，
               与报工表的不良数量不是同一口径，两者不一致时要在回答里并列说明，不要自行取一个。
            4. 用户要做不良率、工序能力或质量判定：本工具只给源系统登记的事实，
               不计算不良率、不做合格判定、不给原因分析。

            【前置参数】
            - workOrderNo（必填，字符串）：完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261116-001。
              · 必须是 MES 中真实存在的完整单号，不支持日期前缀、日期片段、物料名或产品名模糊匹配。
              · 只给出不良代码、批次号或日期时，先调 mes_list_work_orders 按日期区间或完整物料编码
                列出候选拿到完整单号（已知单号则直接用 mes_get_work_order），不得自行拼接编号。
              · 传入值去除首尾空格并转大写后精确匹配，除此之外不做任何模糊化。

            【返回口径（引用时必须遵守）】
            - found=false 只在工单不存在或参数为空时出现；工单存在但没有不良记录时 found=true 且
              defectRecordCount=0，并带 DEFECT_EMPTY 告警——「没有登记不良」不等于「质量合格」，
              也不等于「没有不良发生」，回答时不得据此下合格结论。
            - defectQuantity 是「不良记录件次」的合计，只累加非空值：同一实物在不同工序各登记一次时
              会被重复计入，因此它不是唯一不良品数。要谈报废或返工影响，看 dispositionDistribution 里
              对应处置结论的小计，而不是总量。
            - defect_qty 为 null 的记录没有按 0 处理（见 DEFECT_QTY_MISSING），合计因此可能偏小；
              null 只能理解为「源系统未登记数量」。
            - disposition 为 PENDING 表示处置结论待定（见 DISPOSITION_PENDING）：必须原样引用为「待定」，
              不得推断为返工、报废或让步接收，也不能把它归入任何一类损失。
            - batchNo 只做格式识别：batchNoFormat=RECOGNIZED 表示符合 B{YYYYMMDD}{NNN}；
              UNEXPECTED_FORMAT 表示原值与标准形态不符，已原样返回并进 BATCH_FORMAT_UNEXPECTED 告警；
              这两种情况都不得自行猜测它对应哪个批次，也不得据此做批次追溯。
            - inspectionNo 为 null 表示未关联 QMS 检验单（见 INSPECTION_NO_MISSING）：
              这些不良没有检验结论可引用，不得声称已有检验判定或已放行。
            - foundTime 一律是带偏移的 ISO8601（+08:00）；由裸时间推断而来的值，原值在 foundTimeRaw 且
              foundTimeInferred=true，引用时必须说明时区是推断的。
            - quantityUnit 是归一后的单位（件 / 个 / pcs 一律归一为 PCS），归一前原值在 quantityUnitRaw；
              数值本身不做任何换算，跨单位不可相加。
            - stepNo 不在本工单路线上时（DEFECT_STEP_MISSING），operationName 为 null，
              该记录的工序归属是源数据问题，不能自行指定。
            - warnings 是代码按规则实时检测出的问题，必须转述；registeredIssues 是 mes_dirty_log 中
              针对这些不良记录的人工登记项，回答时与 warnings 分开引用。
            """ + READ_ONLY_CLAUSE)
    public DefectView.Result getWorkOrderDefect(
            @ToolParam(required = true, description = """
                    完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261116-001。
                    必须真实存在，不支持前缀、日期片段或产品名模糊匹配；
                    本工具一次性返回该工单的全部不良记录，不分页。""")
            String workOrderNo) {

        DefectView.Result result = defectQueryService.getDefects(workOrderNo);
        if (result.found()) {
            log.info("[mes_get_wo_defect] work_order_no={} records={} warnings={} registeredIssues={}",
                    result.workOrderNo(),
                    result.detail().defectRecordCount(),
                    result.detail().warnings().size(),
                    result.detail().registeredIssues().size());
        } else {
            log.info("[mes_get_wo_defect] work_order_no={} not found", workOrderNo);
        }
        return result;
    }

    // ------------------------------------------------------ 工单候选枚举（只读列表）

    /**
     * 只读枚举工单候选。
     *
     * <p>它存在的目的不是「多一个查询」，而是把「不知道完整单号」这个现实入口接住：
     * 另外四个工具都要求完整单号，用户却常常只给日期或物料。此处按日期区间 / 完整物料编码 /
     * 状态列候选，由结果确认真实单号，模型不允许自行拼接编号。
     */
    @Tool(name = "mes_list_work_orders", description = """
            按条件列出 MES 工单（只读枚举）：支持日期区间、完整物料编码、工单状态三类过滤，
            返回命中总数、本次返回条数与工单列表项，用于在还不知道完整工单号时先把候选单号列出来。

            【何时使用】
            1. 用户只给出日期或日期区间，问「这天 / 这几天有哪些工单」，包括把日期写成
               WO-20261118 这种日期级单号的情况——先列出当天全部工单，让结果确认真实完整单号。
            2. 用户给出一个物料编码，问「这个物料有哪些工单 / 各是什么状态 / 什么时候开工」。
            3. 用户按状态筛工单：未开工 CREATED、已下达 RELEASED、生产中 IN_PROGRESS、
               已完工 FINISHED、已关闭 CLOSED。
            4. 需要先拿到完整工单号，再交给 mes_get_work_order / mes_get_wo_routing /
               mes_get_wo_report / mes_get_wo_defect 继续深挖单张工单。

            【何时不要使用】
            1. 已经有完整工单号，要问单张工单的进度、工序、报工或不良：直接用 mes_get_work_order、
               mes_get_wo_routing、mes_get_wo_report、mes_get_wo_defect，不要绕一圈列表。
            2. 想要产量对比、产线整体进度、产能或交期推算：本工具只列工单抬头与登记计数，
               不给工序进度、报工数量与不良明细。
            3. 想按物料名或产品名找单：本工具只认完整物料编码，请先向用户确认编码。
            4. 想按工单号前缀或日期片段直接命中某张工单：本工具不做这种匹配，也不会替调用方拼号。

            【前置参数】（五个参数全部可选；都不传时按工单号升序返回前 limit 条）
            - dateFrom / dateTo（字符串，YYYY-MM-DD）：按工单 plan_start_time 的日期部分过滤，
              闭区间，可只传一端；起点晚于终点会被拒绝，只给月份或年份也会被拒绝。
            - materialCode（字符串）：完整物料编码，精确匹配，例如 SA-1102。
            - status（字符串）：CREATED / RELEASED / IN_PROGRESS / FINISHED / CLOSED 之一，大小写不敏感；
              其它值会被拒绝，而不是被忽略。
            - limit（整数）：本次最多返回条数，默认 20，最大 50；必须是 1~50 的整数，越界即拒绝。
            - 本工具只接受完整物料编码与日期区间，不接受前缀、日期片段、物料名或工单号模糊匹配；
              用户给出日期级工单号（如 WO-20261118）时，用本工具按日期区间列出候选，由结果确认真实完整单号，
              禁止自行拼接编号。

            【返回口径（引用时必须遵守）】
            - total 是命中总数（不受 limit 影响），returned 是本次实际返回条数，truncated=true 表示被 limit 截断；
              回答条数时必须说清「命中 total 条、本次返回 returned 条」，不得把 returned 当成 total。
            - items 固定按工单号升序，顺序稳定；每个 item 含 workOrderNo、soNo、materialCode、materialDescription、
              routingId、planQuantity、quantityUnit、planStartTime、planEndTime、actualStartTime、actualEndTime、
              status、lineCode、priority，以及 registeredIssueCount（该工单在 mes_dirty_log 的登记条数，可为 0）。
            - 缺失字段一律返回 null，绝不用 0 或空串填补：planQuantity / quantityUnit / routingId /
              actualStartTime / actualEndTime 都可能为 null，null 只表示「源系统未记录」，
              不等于 0，也不等于「未开工」或「已完工」。
            - total=0 时 items 为空并带 message，不抛异常；参数非法时 error 非 null 且 total=0，
              且本次查询未执行。两者必须区分：前者是「查了但没有」，后者是「没查，输入不合格」。
            - appliedFilters 原样回显本次真正生效的过滤条件、limit 与排序，核对过滤是否落地以它为准。
            - 本工具不判断进度、不算产量、不给不良明细；这些必须继续调用对应的单工单工具。
            """ + READ_ONLY_CLAUSE)
    public WorkOrderListView.Result listWorkOrders(
            @ToolParam(required = false, description = """
                    日期区间起点，格式 YYYY-MM-DD，例如 2026-11-18；按 plan_start_time 的日期部分做闭区间过滤。
                    只接受完整日期，不接受月份、年份或日期片段；不传表示起点不限。""")
            String dateFrom,
            @ToolParam(required = false, description = """
                    日期区间终点，格式 YYYY-MM-DD，例如 2026-11-20；按 plan_start_time 的日期部分做闭区间过滤。
                    只接受完整日期，且不得早于 dateFrom；不传表示终点不限。""")
            String dateTo,
            @ToolParam(required = false, description = """
                    完整物料编码，精确匹配，例如 SA-1102。不接受前缀、模糊匹配或物料名；
                    SA-110 这类半截编码不会被当成前缀展开，结果只含编码完全相等的工单。不传表示不限。""")
            String materialCode,
            @ToolParam(required = false, description = """
                    工单状态，只接受 CREATED / RELEASED / IN_PROGRESS / FINISHED / CLOSED 之一（大小写不敏感）。
                    其它值会被拒绝并返回明确错误；不传表示不限状态。""")
            String status,
            @ToolParam(required = false, description = """
                    本次最多返回条数，默认 20，最大 50。必须是 1~50 的整数，越界会被拒绝。
                    total 不受它影响；被截断时返回 truncated=true。""")
            Integer limit) {

        WorkOrderListView.Result result =
                workOrderListQueryService.listWorkOrders(dateFrom, dateTo, materialCode, status, limit);
        log.info("[mes_list_work_orders] total={} returned={} truncated={} filters={}",
                result.total(), result.returned(), result.truncated(), result.appliedFilters());
        return result;
    }

}
