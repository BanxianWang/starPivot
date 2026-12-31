package com.starpivot.mcp.qms.service;

import com.starpivot.mcp.qms.dal.QmsReadOnlyRepository;
import com.starpivot.mcp.qms.dal.Rows;
import com.starpivot.mcp.qms.dto.ProcessDefectView;
import com.starpivot.mcp.qms.dto.QmsCommonView.CodeValue;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictEntry;
import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.Quantity;
import com.starpivot.mcp.qms.dto.QmsCommonView.RegisteredIssue;
import com.starpivot.mcp.qms.support.DataQuality;
import com.starpivot.mcp.qms.support.QmsViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.starpivot.mcp.qms.support.DataQuality.warn;

/**
 * 制程不良查询（按工单）。
 *
 * <p>验收口径：「按工单查制程不良：工单号 / 工序 / 不良代码 / 数量 / 发现时间 / 处理方式」。因此：
 * <ol>
 *   <li>工单号必填，工序号可选（只筛不良与工序判定，不影响关联 NCR 的口径说明）；</li>
 *   <li>数量缺失返回 null 且不给合计；多单位不可相加时 totalQty=null + mixedUnits=true，绝不硬凑一个数；</li>
 *   <li>处置「特采」越界原样返回（QMS-D-014），「待定」归一 PENDING 保留原值；</li>
 *   <li>不良与它关联 NCR 的处置不一致时并列告警，不替两个来源统一（QMS-D-015 / CFL-011 同源）；</li>
 *   <li>同工单的 IPQC 工序判定一并给出：判定结论不等于不良数量，两者不可互推（FR-14）。</li>
 * </ol>
 */
@Service
public class ProcessDefectQueryService {

    private static final Logger log = LoggerFactory.getLogger(ProcessDefectQueryService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "qms_process_defect", "qms_inspection", "qms_ncr", "qms_conflict_catalog", "qms_dirty_log");

    private final QmsReadOnlyRepository repository;

    public ProcessDefectQueryService(QmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public ProcessDefectView.Result getProcessDefect(String rawWorkOrderNo, Integer rawStepNo) {
        String workOrderNo = QmsViews.normalizeKey(rawWorkOrderNo);
        if (workOrderNo == null) {
            return new ProcessDefectView.Result(false, null,
                    "workOrderNo 必填。本工具按完整工单号精确查询制程不良（如 WO-20261116-001），"
                            + "不支持按产品、工序或日期区间模糊查询；工单号去空白、统一大写，不补零。", null);
        }
        if (rawStepNo != null && rawStepNo <= 0) {
            return new ProcessDefectView.Result(false, workOrderNo,
                    "stepNo 必须是正整数（如 1、2、3、4）；不传表示该工单全部工序。", null);
        }

        List<Rows.DefectRow> defects = repository.listDefects(workOrderNo, rawStepNo);
        List<Rows.InspectionRow> ipqcRows = repository.listIpqcByWorkOrder(workOrderNo).stream()
                .filter(row -> rawStepNo == null || rawStepNo.equals(row.stepNo()))
                .sorted(Comparator.comparing(row -> row.stepNo() == null ? 0 : row.stepNo()))
                .toList();
        List<Rows.NcrRow> ncrsByWorkOrder = repository.listNcrs(null, workOrderNo);

        if (defects.isEmpty() && ipqcRows.isEmpty() && ncrsByWorkOrder.isEmpty()) {
            String scope = rawStepNo == null ? "" : "（工序 " + rawStepNo + "）";
            return new ProcessDefectView.Result(false, workOrderNo,
                    "QMS 没有工单 " + workOrderNo + scope + " 的制程不良、制程检验（IPQC）或不合格品单记录。"
                            + "工单号按完整值精确匹配：若该工单只在 MES 存在，属跨系统缺失，请原样上报缺口，"
                            + "不要用 MES 的不良数代替 QMS 结论（FR-14）。"
                            + "若想查来料检验请改用 qms_get_iqc_result（按批次）。", null);
        }

        List<DataQualityWarning> warnings = new ArrayList<>();

        List<ProcessDefectView.Defect> defectViews = new ArrayList<>();
        Map<String, Rows.DefectRow> defectsById = new LinkedHashMap<>();
        for (Rows.DefectRow row : defects) {
            defectsById.put(row.defectId(), row);
            defectViews.add(toDefect(row, warnings));
        }

        // 关联 NCR：不良单上的 ncr_no + 工单号直接命中的 NCR，按单号合并去重。
        Map<String, Rows.NcrRow> ncrMap = new LinkedHashMap<>();
        ncrsByWorkOrder.forEach(row -> ncrMap.putIfAbsent(row.ncrNo(), row));
        for (Rows.DefectRow row : defects) {
            String ncrNo = QmsViews.normalizeKey(row.ncrNo());
            if (ncrNo != null && !ncrMap.containsKey(ncrNo)) {
                Optional<Rows.NcrRow> ncr = repository.findNcr(ncrNo);
                ncr.ifPresent(value -> ncrMap.put(ncrNo, value));
                if (ncr.isEmpty()) {
                    warnings.add(warn("ORPHAN_REFERENCE", "qms_process_defect[" + row.defectId() + "].ncr_no",
                            "不良单引用的不合格品单 " + ncrNo + " 在 qms_ncr 不存在：不补建、不按批次猜一张单，"
                                    + "按引用缺失上报。"));
                }
            }
        }
        List<ProcessDefectView.LinkedNcr> linkedNcrs = ncrMap.values().stream()
                .map(this::toLinkedNcr).toList();

        // 不良处置 vs 关联 NCR 处置：同一事实两处口径，不一致就并列。
        for (Rows.DefectRow row : defects) {
            String ncrNo = QmsViews.normalizeKey(row.ncrNo());
            if (ncrNo == null) {
                continue;
            }
            Rows.NcrRow ncr = ncrMap.get(ncrNo);
            if (ncr == null || row.disposition() == null || ncr.disposition() == null) {
                continue;
            }
            String defectDisposition = DataQuality.normalizeDefectDisposition(row.disposition());
            String ncrDisposition = DataQuality.normalizeNcrDisposition(ncr.disposition());
            boolean same = defectDisposition != null && ncrDisposition != null
                    && equivalentDisposition(defectDisposition, ncrDisposition);
            if (!same) {
                warnings.add(warn("DISPOSITION_MISMATCH", "qms_process_defect[" + row.defectId() + "].disposition",
                        "不良处置「" + row.disposition() + "」与关联 " + ncrNo + " 的处置「" + ncr.disposition()
                                + "」不一致：两侧原值并列返回，不选边、不取其一（QMS-D-015）。"));
            }
        }

        List<ProcessDefectView.InspectionStep> steps = new ArrayList<>();
        for (Rows.InspectionRow row : ipqcRows) {
            steps.add(toInspectionStep(row, warnings));
        }
        if (steps.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "qms_inspection.work_order_no",
                    "该工单没有制程检验（IPQC）工序判定记录：工序层面按缺失处理，"
                            + "不得用不良单的 step_no 反推检验结论，也不得把不良数当作判定。"));
        }
        if (defects.isEmpty() && !ipqcRows.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "qms_process_defect.work_order_no",
                    "该工单有制程检验但无制程不良记录：不良数按「无记录」处理，返回空列表，"
                            + "不得据此断言「无不良」（可能是漏登记）。"));
        }

        ProcessDefectView.DefectQtySummary summary = summarize(defects, warnings);

        List<String> conflictKeys = new ArrayList<>();
        conflictKeys.add(workOrderNo);
        defectsById.keySet().forEach(conflictKeys::add);
        ncrMap.keySet().forEach(conflictKeys::add);
        defects.stream().map(Rows.DefectRow::batchNo).filter(b -> b != null && !b.isBlank())
                .distinct().forEach(conflictKeys::add);
        List<ConflictEntry> conflicts = repository.listConflicts(conflictKeys).stream()
                .map(QmsViews::toConflict).toList();
        if (!conflicts.isEmpty()) {
            warnings.add(warn("CONFLICT_REGISTERED", "qms_conflict_catalog",
                    "本次查询命中 " + conflicts.size() + " 条已登记的冲突样本（"
                            + String.join("、", conflicts.stream().map(ConflictEntry::conflictId).toList())
                            + "）：按 conflicts 两侧来源并列呈现，禁止裁决（FR-15）。"));
        }

        List<String> issueKeys = new ArrayList<>();
        issueKeys.add(workOrderNo);
        issueKeys.addAll(defectsById.keySet());
        issueKeys.addAll(ncrMap.keySet());
        ipqcRows.forEach(row -> issueKeys.add(row.inspectionNo()));
        List<RegisteredIssue> issues = collectIssues(issueKeys, workOrderNo);

        ProcessDefectView.Detail detail = new ProcessDefectView.Detail(workOrderNo, rawStepNo,
                defectViews, defectViews.size(), summary, steps, linkedNcrs,
                warnings, issues, conflicts, QmsViews.source(repository, SOURCE_TABLES));
        log.info("qms_get_process_defect workOrder={} step={} defects={} steps={} ncrs={} warnings={} conflicts={}",
                workOrderNo, rawStepNo, defectViews.size(), steps.size(), linkedNcrs.size(),
                warnings.size(), conflicts.size());
        return new ProcessDefectView.Result(true, workOrderNo, null, detail);
    }

    // ---------------------------------------------------------------- 不良

    private ProcessDefectView.Defect toDefect(Rows.DefectRow row, List<DataQualityWarning> warnings) {
        String prefix = "qms_process_defect[" + row.defectId() + "].";
        Quantity qty = QmsViews.quantity(row.defectQty(), row.qtyUnit());

        if (row.defectQty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "defect_qty",
                    "不良数量未记录：返回 null，禁止用 0 或 MES 侧数量代替（QMS-D-012）。"));
        }
        if (row.qtyUnit() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "qty_unit",
                    "数量单位未记录：数量与单位分列，不得假设为 PCS（QMS-D-012）。"));
        } else if (qty.unitSynonym()) {
            warnings.add(warn("UNIT_SYNONYM", prefix + "qty_unit",
                    "单位「" + row.qtyUnit() + "」已归一为 " + qty.unit()
                            + "（别名写法，数量未换算，原值保留）。"));
        }
        if (qty.conversionNote() != null) {
            warnings.add(warn("UNIT_CONVERSION", prefix + "qty_unit", qty.conversionNote()));
        }

        CodeValue disposition = buildDisposition(prefix + "disposition", row.disposition(), warnings);

        var foundTime = QmsViews.time(row.foundTime());
        QmsViews.addTimeWarnings(warnings, prefix + "found_time", foundTime, "不良发现时间");

        if (row.defectCode() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "defect_code",
                    "不良代码未记录：返回 null，禁止按不良描述反推代码。"));
        }
        if (row.ownerDept() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "owner_dept",
                    "责任部门未记录：返回 null，禁止填「质量部」等默认值。"));
        }

        return new ProcessDefectView.Defect(row.defectId(), row.stepNo(), row.defectCode(), row.defectDesc(),
                qty, disposition, row.ownerDept(), foundTime, row.batchNo(), row.inspectionNo(),
                row.ncrNo(), QmsViews.textOrNull(row.remark()));
    }

    private CodeValue buildDisposition(String field, String raw, List<DataQualityWarning> warnings) {
        if (raw == null) {
            warnings.add(warn("MISSING_VALUE", field,
                    "处置意见未记录：返回 null，不得推断为「报废」或其它处置。"));
            return new CodeValue(null, null, false);
        }
        String normalized = DataQuality.normalizeDefectDisposition(raw);
        if ("待定".equals(raw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", field,
                    "原值「待定」归一为 PENDING，原值保留；不得推断成具体处置。"));
            return new CodeValue("PENDING", raw, true);
        }
        if (DataQuality.isKnownDefectDisposition(normalized)) {
            return new CodeValue(normalized, raw, true);
        }
        warnings.add(warn("INVALID_ENUM", field,
                "处置意见「" + raw + "」不在 报废/返工/让步接收/PENDING 内：原样返回并标 known=false，"
                        + "禁止映射成「让步接收」（QMS-D-014）。"));
        return new CodeValue(raw, raw, false);
    }

    private boolean equivalentDisposition(String defectDisposition, String ncrDisposition) {
        // 只在归一后的枚举值完全一致时视为一致；「特采」是越界值，已在题头标 INVALID_ENUM，不参与等价判断。
        return defectDisposition.equals(ncrDisposition);
    }

    // ---------------------------------------------------------------- 工序判定

    private ProcessDefectView.InspectionStep toInspectionStep(Rows.InspectionRow row,
                                                              List<DataQualityWarning> warnings) {
        String prefix = "qms_inspection[" + row.inspectionNo() + "].";
        String normalized = DataQuality.normalizeJudgment(row.judgment());
        CodeValue judgment;
        if (row.judgment() == null) {
            judgment = new CodeValue(null, null, false);
            warnings.add(warn("MISSING_VALUE", prefix + "judgment",
                    "工序判定结论未记录：返回 null，不得按不良数量推断 PASS/FAIL。"));
        } else if ("待定".equals(row.judgment().trim())) {
            judgment = new CodeValue("PENDING", row.judgment(), true);
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "judgment",
                    "原值「待定」归一为 PENDING，原值保留（QMS-D-007）。"));
        } else if (DataQuality.isKnownJudgment(normalized)) {
            judgment = new CodeValue(normalized, row.judgment(), true);
        } else {
            judgment = new CodeValue(row.judgment(), row.judgment(), false);
            warnings.add(warn("INVALID_ENUM", prefix + "judgment",
                    "工序判定「" + row.judgment() + "」不在 PASS/FAIL/CONCESSION/PENDING 内：原样返回不映射。"));
        }
        var time = QmsViews.time(row.inspectionTime());
        QmsViews.addTimeWarnings(warnings, prefix + "inspection_time", time, "工序检验时间");
        return new ProcessDefectView.InspectionStep(row.stepNo(), row.inspectionNo(), row.batchNo(),
                judgment, row.inspector(), time, row.materialCode());
    }

    private ProcessDefectView.LinkedNcr toLinkedNcr(Rows.NcrRow row) {
        CodeValue status = new CodeValue(DataQuality.normalizeStatus(row.status()), row.status(),
                DataQuality.isKnownStatus(DataQuality.normalizeStatus(row.status())));
        return new ProcessDefectView.LinkedNcr(row.ncrNo(),
                new CodeValue(DataQuality.normalizeNcrDisposition(row.disposition()), row.disposition(),
                        DataQuality.isKnownNcrDisposition(DataQuality.normalizeNcrDisposition(row.disposition()))),
                status, row.ownerDept(), QmsViews.time(row.createdTime()), QmsViews.time(row.closedTime()));
    }

    // ---------------------------------------------------------------- 数量汇总

    private ProcessDefectView.DefectQtySummary summarize(List<Rows.DefectRow> defects,
                                                         List<DataQualityWarning> warnings) {
        if (defects.isEmpty()) {
            return new ProcessDefectView.DefectQtySummary(false, null, null, false, false,
                    "无制程不良记录，不给出合计（0 不等于「没有不良」）。");
        }
        boolean hasMissingQty = defects.stream().anyMatch(row -> row.defectQty() == null);
        boolean hasMissingUnit = defects.stream()
                .anyMatch(row -> row.defectQty() != null && DataQuality.normalizeUnit(row.qtyUnit()) == null);

        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        boolean mixedUnits = false;
        for (Rows.DefectRow row : defects) {
            if (row.defectQty() == null) {
                continue;
            }
            String unit = DataQuality.normalizeUnit(row.qtyUnit());
            if (unit == null) {
                continue;
            }
            BigDecimal factor = DataQuality.conversionFactor(row.qtyUnit());
            BigDecimal effective = factor == null ? row.defectQty() : row.defectQty().multiply(factor);
            String baseUnit = factor == null ? unit : "PCS";
            totals.merge(baseUnit, effective, BigDecimal::add);
        }

        if (totals.size() > 1) {
            mixedUnits = true;
            warnings.add(warn("UNIT_MIXED", "qms_process_defect.qty_unit",
                    "该工单不良数量存在多种不可换算的单位（"
                            + String.join("、", totals.keySet()) + "）：不给出单一合计，按单位分组原样呈现（FR-16）。"));
            return new ProcessDefectView.DefectQtySummary(false, null, null, true, hasMissingQty,
                    "多单位不可相加：合计置 null，见 defects 逐条数量与单位。");
        }
        if (hasMissingQty || hasMissingUnit || totals.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "qms_process_defect.defect_qty",
                    "存在数量或单位缺失的不良记录：不给出合计（部分求和会低估不良），逐条返回原值。"));
            return new ProcessDefectView.DefectQtySummary(false, null, null, false, hasMissingQty,
                    "有缺失值：合计置 null，禁止只加非空值后当作总量。");
        }
        Map.Entry<String, BigDecimal> entry = totals.entrySet().iterator().next();
        BigDecimal total = entry.getValue();
        String unit = entry.getKey();
        String note = "合计 = 全部不良数量之和（单位 " + unit + "）；"
                + "这是 QMS 侧登记值，与 MES 侧数量不一致时以各自来源并列，不做裁决（CFL-012）。";
        return new ProcessDefectView.DefectQtySummary(true, total.stripTrailingZeros(), unit, false, false, note);
    }

    // ---------------------------------------------------------------- 登记

    private List<RegisteredIssue> collectIssues(List<String> keys, String prefix) {
        Map<String, Rows.DirtyLogRow> merged = new LinkedHashMap<>();
        repository.listDirtyLogs(keys).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        repository.listDirtyLogsByPrefix(prefix).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        return merged.values().stream().map(QmsViews::toIssue).toList();
    }

}
