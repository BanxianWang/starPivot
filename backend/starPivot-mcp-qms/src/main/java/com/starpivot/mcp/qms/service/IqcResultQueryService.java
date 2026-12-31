package com.starpivot.mcp.qms.service;

import com.starpivot.mcp.qms.dal.QmsReadOnlyRepository;
import com.starpivot.mcp.qms.dal.Rows;
import com.starpivot.mcp.qms.dto.IqcResultView;
import com.starpivot.mcp.qms.dto.QmsCommonView.CodeValue;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictEntry;
import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.RegisteredIssue;
import com.starpivot.mcp.qms.support.DataQuality;
import com.starpivot.mcp.qms.support.QmsViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.starpivot.mcp.qms.support.DataQuality.warn;

/**
 * 来料检验（IQC）查询。
 *
 * <p>这个工具的验收硬口径是「按批次查来料检验：批次号 / 检验项目 / 实测值 / 判定结论 / 检验员 / 检验时间」。因此：
 * <ol>
 *   <li>批次号是主入口；同时支持按检验单号查（一号两批的冲突登记册场景需要单独定位某张单）；</li>
 *   <li>判定结论「待定」归一 PENDING 但保留原值，越界值原样返回（QMS-D-007/010）；</li>
 *   <li>检验员、检验时间、抽样数缺失一律 null，不按相邻单或生产记录推算（QMS-D-001/004）；</li>
 *   <li>实测值是源表字符串，不转数字、不做单位换算（QMS-D-009）；</li>
 *   <li>本次查询命中的冲突样本（qms_conflict_catalog）原样并列，不裁决（FR-15）。</li>
 * </ol>
 */
@Service
public class IqcResultQueryService {

    private static final Logger log = LoggerFactory.getLogger(IqcResultQueryService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "qms_inspection", "qms_inspection_item", "qms_key_contract",
            "qms_conflict_catalog", "qms_dirty_log");

    private final QmsReadOnlyRepository repository;

    public IqcResultQueryService(QmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public IqcResultView.Result getIqcResult(String rawBatchNo, String rawInspectionNo) {
        String batchNo = QmsViews.normalizeKey(rawBatchNo);
        String inspectionNo = QmsViews.normalizeKey(rawInspectionNo);

        if (batchNo == null && inspectionNo == null) {
            return new IqcResultView.Result(false, null,
                    "batchNo 与 inspectionNo 至少需要一个。本工具按完整批次号或完整检验单号精确查询"
                            + "（如 B20261116002 / IQC-2026-0001），不支持按物料、供应商或日期区间模糊查询。", null);
        }

        List<Rows.InspectionRow> inspections = new ArrayList<>();
        if (inspectionNo != null) {
            Optional<Rows.InspectionRow> found = repository.findInspection(inspectionNo);
            if (found.isEmpty()) {
                Optional<Rows.KeyContractRow> contract = repository.listKeyContracts(List.of(inspectionNo))
                        .stream().findFirst();
                String reason;
                if (contract.isEmpty()) {
                    reason = "检验单号 " + inspectionNo + " 不在 qms_key_contract 契约内（契约覆盖 46 个 QC 与 30 个 IQC），"
                            + "QMS 也没有该检验单。";
                } else if (contract.get().present() == 0) {
                    reason = "检验单号 " + inspectionNo + " 在契约内，但 present=0：QMS 侧确实没有这张检验单"
                            + "（越界/缺失号，登记在案的跨系统缺口），不得据外部系统反填结论。";
                } else {
                    reason = "检验单号 " + inspectionNo + " 在契约内且 present=1，但当前库查不到记录，"
                            + "属于数据一致性问题，请按源系统原样上报。";
                }
                return new IqcResultView.Result(false, batchNo, reason, null);
            }
            Rows.InspectionRow row = found.get();
            if (!"IQC".equalsIgnoreCase(row.inspectionType())) {
                return new IqcResultView.Result(false, batchNo,
                        "检验单 " + inspectionNo + " 的类型是 " + row.inspectionType() + "（"
                                + ("IPQC".equalsIgnoreCase(row.inspectionType()) ? "制程检验" : "非来料检验")
                                + "），不属于来料检验范围。请改用 qms_get_process_defect 按工单 "
                                + (row.workOrderNo() == null ? "（该单未记录工单号）" : row.workOrderNo())
                                + " 查询制程不良与工序判定。", null);
            }
            inspections.add(row);
        } else {
            List<Rows.InspectionRow> byBatch = repository.listInspectionsByBatch(batchNo);
            inspections = byBatch.stream()
                    .filter(row -> "IQC".equalsIgnoreCase(row.inspectionType()))
                    .toList();
            if (inspections.isEmpty()) {
                boolean onlyIpqc = byBatch.stream()
                        .anyMatch(row -> "IPQC".equalsIgnoreCase(row.inspectionType()));
                String reason = onlyIpqc
                        ? "批次 " + batchNo + " 在 QMS 只有制程检验（IPQC）记录，没有来料检验（IQC）记录。"
                        + "请用 qms_get_process_defect 按工单查制程不良与工序判定，不要用制程结论代替来料结论。"
                        : "QMS 没有批次 " + batchNo + " 的来料检验记录：本工具按完整批次号精确匹配"
                        + "（去空白、统一大写，不补零、不按相似度匹配）。IQC 契约覆盖 IQC-2026-0001..0030 对应批次，"
                        + "若该批次只在 WMS 侧存在，说明检验单号引用越界，请以 WMS 原值为准做冲突登记，不要猜结论。";
                return new IqcResultView.Result(false, batchNo, reason, null);
            }
        }

        List<DataQualityWarning> warnings = new ArrayList<>();
        List<String> inspectionNos = inspections.stream().map(Rows.InspectionRow::inspectionNo).toList();
        List<String> batchKeys = inspections.stream().map(Rows.InspectionRow::batchNo)
                .filter(b -> b != null && !b.isBlank()).distinct().toList();

        Map<String, List<Rows.ItemRow>> itemsByInspection = new LinkedHashMap<>();
        repository.listItems(inspectionNos).forEach(item ->
                itemsByInspection.computeIfAbsent(item.inspectionNo(), key -> new ArrayList<>()).add(item));

        Map<String, Rows.KeyContractRow> contractByNo = new LinkedHashMap<>();
        repository.listKeyContracts(inspectionNos).forEach(row -> contractByNo.put(row.keyValue(), row));

        List<IqcResultView.Inspection> views = new ArrayList<>();
        List<String> itemKeys = new ArrayList<>();
        for (Rows.InspectionRow row : inspections) {
            List<Rows.ItemRow> itemRows = itemsByInspection.getOrDefault(row.inspectionNo(), List.of());
            itemRows.forEach(item -> itemKeys.add(item.itemId()));
            views.add(toInspection(row, itemRows, contractByNo.get(row.inspectionNo()), warnings));
        }
        if (inspections.size() > 1) {
            warnings.add(warn("ORPHAN_REFERENCE", "qms_inspection.batch_no",
                    "同一批次 " + batchNo + " 关联了 " + inspections.size() + " 张来料检验单：逐张返回，"
                            + "不合并、不取最新一张、不按检验时间取其一。"));
        }
        if (inspections.stream().allMatch(row -> itemsByInspection.getOrDefault(row.inspectionNo(), List.of())
                .isEmpty())) {
            warnings.add(warn("MISSING_VALUE", "qms_inspection_item",
                    "这些检验单没有检验项目明细：实测值按缺失处理，不按规格或批量反推。"));
        }

        List<String> conflictKeys = new ArrayList<>(batchKeys);
        conflictKeys.addAll(inspectionNos);
        List<ConflictEntry> conflicts = repository.listConflicts(conflictKeys).stream()
                .map(QmsViews::toConflict).toList();
        if (!conflicts.isEmpty()) {
            warnings.add(warn("CONFLICT_REGISTERED", "qms_conflict_catalog",
                    "本次查询命中 " + conflicts.size() + " 条已登记的冲突样本（"
                            + String.join("、", conflicts.stream().map(ConflictEntry::conflictId).toList())
                            + "）：必须按 conflicts 两侧来源并列呈现，禁止选边、取平均或替调用方裁决（FR-15）。"));
        }

        List<String> issueKeys = new ArrayList<>();
        issueKeys.addAll(inspectionNos);
        issueKeys.addAll(batchKeys);
        issueKeys.addAll(itemKeys);
        List<RegisteredIssue> issues = collectIssues(issueKeys, inspectionNos.isEmpty() ? batchNo : inspectionNos.get(0));

        IqcResultView.Detail detail = new IqcResultView.Detail(batchNo, views, views.size(),
                warnings, issues, conflicts,
                QmsViews.source(repository, SOURCE_TABLES));
        log.info("qms_get_iqc_result batch={} inspection={} inspections={} warnings={} conflicts={}",
                batchNo, inspectionNo, views.size(), warnings.size(), conflicts.size());
        return new IqcResultView.Result(true, batchNo, null, detail);
    }

    // ---------------------------------------------------------------- 检验单

    private IqcResultView.Inspection toInspection(Rows.InspectionRow row, List<Rows.ItemRow> items,
                                                  Rows.KeyContractRow contract,
                                                  List<DataQualityWarning> warnings) {
        String prefix = "qms_inspection[" + row.inspectionNo() + "].";
        var lotQty = QmsViews.quantity(row.lotQty(), row.qtyUnit());
        var sampleQty = QmsViews.quantity(row.sampleQty(), row.qtyUnit());
        var inspectionTime = QmsViews.time(row.inspectionTime());

        if (row.lotQty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "lot_qty",
                    "批量未记录：返回 null，禁止用抽样数或库存数量代替。"));
        }
        if (row.sampleQty() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "sample_qty",
                    "抽样数未记录：返回 null，禁止按批量比例推算（QMS-D-004）。"));
        }
        if (row.inspector() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "inspector",
                    "检验员未记录：返回 null，禁止填「未知」「系统」或任何占位值（QMS-D-001）。"));
        }
        if (row.qtyUnit() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "qty_unit",
                    "数量单位未记录：数量与单位分列，单位缺失时不得假设为 PCS。"));
        } else if (lotQty.unitSynonym() || sampleQty.unitSynonym()) {
            warnings.add(warn("UNIT_SYNONYM", prefix + "qty_unit",
                    "单位「" + row.qtyUnit() + "」已归一为 " + lotQty.unit()
                            + "（只是别名写法，数量未换算，原值保留，QMS-D-003）。"));
        }
        if (lotQty.conversionNote() != null) {
            warnings.add(warn("UNIT_CONVERSION", prefix + "qty_unit", lotQty.conversionNote()));
        }
        QmsViews.addTimeWarnings(warnings, prefix + "inspection_time", inspectionTime, "检验时间");

        String judgmentRaw = row.judgment();
        String judgmentValue = DataQuality.normalizeJudgment(judgmentRaw);
        CodeValue judgment = buildJudgment(prefix + "judgment", judgmentRaw, judgmentValue, warnings);

        String remark = QmsViews.textOrNull(row.remark());
        String remarkLanguage = DataQuality.language(remark);
        if (remark != null && !"ZH".equals(remarkLanguage) && !"UNKNOWN".equals(remarkLanguage)) {
            warnings.add(warn("ZH_EN_MIXED", prefix + "remark",
                    "备注为中英混排或纯英文（" + remarkLanguage + "）：原样返回，不翻译、不改写（QMS-D-005）。"));
        }
        if (row.sourceDocNo() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "source_doc_no",
                    "来源单据号未记录：返回 null，禁止按批次号猜一个 GRN / 工序单据号。"));
        }

        boolean inContract = false;
        String contractNote = null;
        if (contract == null) {
            warnings.add(warn("INSPECTION_NO_OUT_OF_CONTRACT", prefix + "inspection_no",
                    "检验单号不在 qms_key_contract 契约内：本单结论不参与跨系统比对，也不得据它反推 WMS/MES 侧状态。"));
        } else {
            inContract = contract.present() == 1;
            contractNote = contract.note();
            if (contract.present() == 0) {
                warnings.add(warn("INSPECTION_NO_OUT_OF_CONTRACT", prefix + "inspection_no",
                        "契约登记 present=0（越界号）：QMS 不应存在该单的结论，"
                                + "若其它系统引用了它，属于已登记冲突，不得补建。"));
            }
        }

        List<IqcResultView.Item> itemViews = new ArrayList<>();
        if (items.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", prefix + "items",
                    "该检验单没有检验项目：实测值按缺失处理，不按外观结论补写项目。"));
        }
        for (Rows.ItemRow item : items) {
            itemViews.add(toItem(item, warnings));
        }

        return new IqcResultView.Inspection(row.inspectionNo(), row.inspectionType(), row.batchNo(),
                row.materialCode(), row.supplierCode(), row.workOrderNo(), row.stepNo(),
                lotQty, sampleQty, judgment, row.inspector(), inspectionTime,
                row.sourceDocType(), row.sourceDocNo(), remark, remarkLanguage,
                inContract, contractNote, itemViews);
    }

    private IqcResultView.Item toItem(Rows.ItemRow row, List<DataQualityWarning> warnings) {
        String prefix = "qms_inspection_item[" + row.itemId() + "].";
        String resultValue = DataQuality.normalizeItemResult(row.itemResult());
        CodeValue itemResult;
        if (row.itemResult() == null) {
            itemResult = new CodeValue(null, null, false);
            warnings.add(warn("MISSING_VALUE", prefix + "item_result",
                    "单项判定未记录：返回 null，禁止按实测值或整单结论推断。"));
        } else if ("待定".equals(row.itemResult().trim())) {
            itemResult = new CodeValue("PENDING", row.itemResult(), true);
            warnings.add(warn("STATUS_DOUBTFUL", prefix + "item_result",
                    "原值「待定」归一为 PENDING，原值保留；不得推断为 PASS/FAIL。"));
        } else if (DataQuality.isKnownItemResult(resultValue)) {
            itemResult = new CodeValue(resultValue, row.itemResult(), true);
        } else {
            itemResult = new CodeValue(row.itemResult(), row.itemResult(), false);
            warnings.add(warn("INVALID_ENUM", prefix + "item_result",
                    "单项判定「" + row.itemResult() + "」不在 PASS/FAIL/PENDING/NA 内：原样返回并标 known=false，"
                            + "禁止映射成 FAIL 或 PASS（QMS-D-010）。"));
        }

        String measuredUnit = QmsViews.textOrNull(row.measuredUnit());
        String normalizedUnit = DataQuality.normalizeUnit(measuredUnit);
        if (row.measuredValue() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "measured_value",
                    "实测值未记录：返回 null，禁止用规格值、中值或「合格」字样代替（QMS-D-008）。"));
        }
        if (measuredUnit != null && DataQuality.isUnitSynonym(measuredUnit, normalizedUnit)) {
            warnings.add(warn("UNIT_SYNONYM", prefix + "measured_unit",
                    "实测单位「" + measuredUnit + "」已归一为 " + normalizedUnit
                            + "（只是别名写法，数值未换算，原值保留，QMS-D-009）。"));
        }
        if (row.judgedBy() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "judged_by",
                    "单项判定人未记录：返回 null，禁止用整单检验员代替（QMS-D-011）。"));
        }
        var itemTime = QmsViews.time(row.itemTime());
        QmsViews.addTimeWarnings(warnings, prefix + "item_time", itemTime, "单项判定时间");

        return new IqcResultView.Item(row.itemId(), row.itemSeq() == null ? 0 : row.itemSeq(),
                row.itemName(), row.specText(), row.measuredValue(), measuredUnit, normalizedUnit,
                itemResult, row.judgedBy(), itemTime);
    }

    private CodeValue buildJudgment(String field, String raw, String normalized,
                                    List<DataQualityWarning> warnings) {
        if (raw == null) {
            warnings.add(warn("MISSING_VALUE", field,
                    "判定结论未记录：返回 null，不得推断为 PASS（QMS-D-007 同类口径）。"));
            return new CodeValue(null, null, false);
        }
        if ("待定".equals(raw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", field,
                    "原值「待定」归一为 PENDING，原值保留；不得推断为 PASS/FAIL（QMS-D-007）。"));
            return new CodeValue("PENDING", raw, true);
        }
        if (DataQuality.isKnownJudgment(normalized)) {
            return new CodeValue(normalized, raw, true);
        }
        warnings.add(warn("INVALID_ENUM", field,
                "判定结论「" + raw + "」不在 PASS/FAIL/CONCESSION/PENDING 内：原样返回并标 known=false，不猜语义。"));
        return new CodeValue(raw, raw, false);
    }

    // ---------------------------------------------------------------- 登记

    private List<RegisteredIssue> collectIssues(List<String> keys, String prefix) {
        Map<String, Rows.DirtyLogRow> merged = new LinkedHashMap<>();
        repository.listDirtyLogs(keys).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        repository.listDirtyLogsByPrefix(prefix).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        return merged.values().stream().map(QmsViews::toIssue).toList();
    }

}
