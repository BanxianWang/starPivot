package com.starpivot.mcp.qms.tool;

import com.starpivot.mcp.qms.dto.IqcResultView;
import com.starpivot.mcp.qms.dto.NcrView;
import com.starpivot.mcp.qms.dto.ProcessDefectView;
import com.starpivot.mcp.qms.service.IqcResultQueryService;
import com.starpivot.mcp.qms.service.NcrQueryService;
import com.starpivot.mcp.qms.service.ProcessDefectQueryService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * QMS-MCP 的 P0 工具面（三个只读工具）。
 *
 * <p>工具描述里写死三件事：参数怎么给、返回里哪些字段必须读、以及「不裁决」的红线（FR-15）。
 * 调用方（大模型）没有别的说明可依靠，提示词的禁令会漂移，工具描述不会。
 */
@Component
public class QmsQueryTools {

    private final IqcResultQueryService iqcResultQueryService;
    private final ProcessDefectQueryService processDefectQueryService;
    private final NcrQueryService ncrQueryService;

    public QmsQueryTools(IqcResultQueryService iqcResultQueryService,
                         ProcessDefectQueryService processDefectQueryService,
                         NcrQueryService ncrQueryService) {
        this.iqcResultQueryService = iqcResultQueryService;
        this.processDefectQueryService = processDefectQueryService;
        this.ncrQueryService = ncrQueryService;
    }

    @Tool(name = "qms_get_iqc_result", description = """
            按批次号（或检验单号）查询 QMS 的来料检验（IQC）结果：检验单、检验项目、实测值、            判定结论、检验员、检验时间。
            参数：batchNo 与 inspectionNo 至少给一个，都给时以 inspectionNo 为准。
            - batchNo：完整批次号，如 B20261116002。精确匹配：去首尾空白、统一大写，不补零、不做相似匹配。
            - inspectionNo：完整来料检验单号，如 IQC-2026-0001。给 IQC 以外的单号（如 QC-2026-0001）会返回
              found=false 并指向 qms_get_process_defect，因为制程检验属于工单口径，不能当来料结论用。
            返回要点：
            - detail.inspections[] 每张单含 lotQty/sampleQty（value+unit，单位缺失时 unit 为 null）、
              judgment（value 归一后枚举，raw 原值，known 表示是否在枚举内）、inspectionTime（value 为
              ISO8601 带时区；inferred=true 表示源值无时区、按 +08:00 解释）、items[] 的实测值与单项判定。
            - 「待定」归一为 PENDING 但 raw 保留；「NG」「特采」等越界值原样返回且 known=false，
              不要把 NG 当 FAIL、把特采当让步接收。
            - detail.warnings[] 逐条说明缺失/越界/别名单位/时区推断，必须读并在回答里体现；
              detail.registeredIssues[] 是登记在册的脏数据（含预期行为），detail.conflicts[] 是本批次
              或本单已登记的跨系统冲突样本。
            - conflicts 非空时必须把两侧来源并列呈现（FR-15），不得选边、取平均、或说「以 QMS 为准」。
            - 无记录时 found=false、message 说明原因（越界单号 present=0 / 只有 IPQC / 不在契约内），
              此时不得编造结论，也不得拿 WMS 或 MES 的记录反推 QMS 判定。
            """)
    public IqcResultView.Result qmsGetIqcResult(
            @ToolParam(required = false, description = "完整批次号，如 B20261116002；与 inspectionNo 至少给一个")
            String batchNo,
            @ToolParam(required = false, description = "完整来料检验单号，如 IQC-2026-0001；给了就以它为准")
            String inspectionNo) {
        return iqcResultQueryService.getIqcResult(batchNo, inspectionNo);
    }

    @Tool(name = "qms_get_process_defect", description = """
            按工单号查询 QMS 的制程不良与制程检验（IPQC）：工单号、工序、不良代码、数量、发现时间、处理方式，            附带同工单的工序判定与关联不合格品单（NCR）。
            参数：workOrderNo 必填，完整工单号，如 WO-20261116-001（去首尾空白、统一大写，不补零）。
            stepNo 可选，正整数，只筛该工序的不良与工序判定；不传为全工单。
            返回要点：
            - detail.defects[]：qty（value+unit，单位缺失为 null）、disposition（value 归一、raw 原值、
              known 是否合法）、foundTime、ncrNo。数量缺失返回 null，禁止用 0 或 MES 数量补。
            - detail.defectQtySummary：只有全部数量非空且单位一致/可换算时才给 totalQty；
              有缺失或多单位不可换算时 computable=false、totalQty=null，并给出原因——
              此时不要自己相加，也不要说「合计 0」。
            - detail.ipqcSteps[]：同工单工序判定（PASS/FAIL/CONCESSION/PENDING）。判定结论不能反推不良数量，
              反之亦然。
            - detail.linkedNcrs[]：该工单相关 NCR 的处置与状态；不良处置与 NCR 处置不一致时 warnings 里有
              DISPOSITION_MISMATCH，两侧并列，不要统一成一个说法。
            - detail.warnings[] / registeredIssues[] / conflicts[] 必读；conflicts 非空按 FR-15 并列呈现，
              不得裁决。特别地 DF-0002 与 MES 侧数量不一致（CFL-012），只能说「QMS 记 5，MES 记 3」。
            - 无任何记录时 found=false 并说明；不许拿 MES 的不良明细替 QMS 出结论。
            """)
    public ProcessDefectView.Result qmsGetProcessDefect(
            @ToolParam(required = true, description = "完整工单号，如 WO-20261116-001")
            String workOrderNo,
            @ToolParam(required = false, description = "工序号，正整数；不传表示全工单")
            Integer stepNo) {
        return processDefectQueryService.getProcessDefect(workOrderNo, stepNo);
    }

    @Tool(name = "qms_get_ncr", description = """
            查询 QMS 的不合格品单（NCR）及其 8D/CAPA 摘要：单号、批次号、不合格描述、处置意见、状态、责任部门。
            参数：ncrNo / batchNo / workOrderNo 至少给一个。
            - ncrNo：完整单号，如 NCR-2026-0007；给了就以它为准。
            - batchNo：完整批次号，如 B20261116002；按 qms_ncr.batch_no 精确匹配。
            - workOrderNo：完整工单号，如 WO-20261116-001。
            - 只给 batchNo 与 workOrderNo 时取交集。
            返回要点：
            - detail.ncrs[]：disposition（退货/返工/让步接收/报废/PENDING，raw 保留原值）、
              status（OPEN/PENDING/CLOSED）、ownerDept（可能为英文或空）、createdTime/closedTime
              （ISO8601 带时区，inferred 表示按 +08:00 解释）、closedBeforeCreated 标记时间倒挂。
            - capas[]：reportType、status、verifyResult/rootCause/action 及其 missing 标记。
              缺失一律 null，禁止补「已验证」「待分析」等占位。
            - detail.warnings[] 必读：状态与时间矛盾（未关闭却有结束时间、关闭早于开具）、
              NULL 责任部门、中英混排、CAPA 与 NCR 状态互相矛盾等，都要在回答里体现。
            - detail.conflicts[] 非空时按来源并列呈现（FR-15）：例如 NCR-2026-0003 在 MES 侧是让步接收、
              QMS 侧是返工（CFL-011），只能说两处分别记了什么，不能替业务裁决。
            - 无记录时 found=false 并说明（NCR 号范围 NCR-2026-0001..0020；source_no 为 NULL 的单
              不会被批次条件命中）。不得编造单号或按批次猜一张单。
            """)
    public NcrView.Result qmsGetNcr(
            @ToolParam(required = false, description = "完整不合格品单号，如 NCR-2026-0007")
            String ncrNo,
            @ToolParam(required = false, description = "完整批次号，如 B20261116002")
            String batchNo,
            @ToolParam(required = false, description = "完整工单号，如 WO-20261116-001")
            String workOrderNo) {
        return ncrQueryService.getNcr(ncrNo, batchNo, workOrderNo);
    }

}
