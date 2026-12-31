package com.starpivot.mcp.qms.service;

import com.starpivot.mcp.qms.dal.QmsReadOnlyRepository;
import com.starpivot.mcp.qms.dal.Rows;
import com.starpivot.mcp.qms.dto.NcrView;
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
 * 不合格品单（NCR）查询。
 *
 * <p>验收口径：「按批次或工单查不合格品单：单号 / 批次号 / 不合格描述 / 处置意见 / 状态 / 责任部门」。因此：
 * <ol>
 *   <li>NCR 号优先；没有单号时按批次或工单过滤，两个都给则取交集；</li>
 *   <li>状态、处置越界或缺失都原样返回并告警，不把 NULL 当成 OPEN；</li>
 *   <li>「关闭时间早于开具时间」这类倒挂原样并列（QMS-D-016 / CFL-013），不改写任一侧；</li>
 *   <li>NCR 状态与关联 CAPA 状态互相矛盾时并列（CFL-014），不选边；</li>
 *   <li>CAPA 的 verify_result / root_cause / action 缺失一律 null，不填「已验证」「待分析」等占位。</li>
 * </ol>
 */
@Service
public class NcrQueryService {

    private static final Logger log = LoggerFactory.getLogger(NcrQueryService.class);

    private static final List<String> SOURCE_TABLES = List.of(
            "qms_ncr", "qms_capa", "qms_conflict_catalog", "qms_dirty_log");

    private final QmsReadOnlyRepository repository;

    public NcrQueryService(QmsReadOnlyRepository repository) {
        this.repository = repository;
    }

    public NcrView.Result getNcr(String rawNcrNo, String rawBatchNo, String rawWorkOrderNo) {
        String ncrNo = QmsViews.normalizeKey(rawNcrNo);
        String batchNo = QmsViews.normalizeKey(rawBatchNo);
        String workOrderNo = QmsViews.normalizeKey(rawWorkOrderNo);

        if (ncrNo == null && batchNo == null && workOrderNo == null) {
            return new NcrView.Result(false, null,
                    "ncrNo / batchNo / workOrderNo 至少需要一个。本工具按 NCR 单号、完整批次号或完整工单号"
                            + "精确查询（如 NCR-2026-0007 / B20261116002 / WO-20261116-001），"
                            + "不支持按不合格描述、责任部门或日期区间模糊查询。", null);
        }

        List<Rows.NcrRow> rows = new ArrayList<>();
        if (ncrNo != null) {
            Optional<Rows.NcrRow> found = repository.findNcr(ncrNo);
            if (found.isEmpty()) {
                return new NcrView.Result(false, "ncrNo=" + ncrNo,
                        "QMS 没有不合格品单 " + ncrNo + "。单号按完整值精确匹配（去空白、统一大写、不补零）；"
                                + "现有单号范围为 NCR-2026-0001..0020。若该单只在 MES 侧存在，属跨系统缺口，"
                                + "请原样上报，不要按批次猜一张单（FR-14）。", null);
            }
            rows.add(found.get());
        } else {
            rows = repository.listNcrs(batchNo, workOrderNo);
            if (rows.isEmpty()) {
                StringBuilder query = new StringBuilder();
                if (batchNo != null) {
                    query.append("batchNo=").append(batchNo);
                }
                if (workOrderNo != null) {
                    if (query.length() > 0) {
                        query.append("&");
                    }
                    query.append("workOrderNo=").append(workOrderNo);
                }
                return new NcrView.Result(false, query.toString(),
                        "QMS 没有匹配条件 " + query + " 的不合格品单。按批次/工单精确匹配"
                                + "（source_no 为 NULL 的单不会被任何批次命中，见 NCR-2026-0011）。"
                                + "若想查来料检验结论请改用 qms_get_iqc_result，查制程不良请改用 qms_get_process_defect。",
                        null);
            }
        }

        List<DataQualityWarning> warnings = new ArrayList<>();
        List<String> ncrNos = rows.stream().map(Rows.NcrRow::ncrNo).toList();
        List<String> capaNos = new ArrayList<>();
        Map<String, List<Rows.CapaRow>> capasByNcr = new LinkedHashMap<>();

        String queryText = ncrNo != null ? "ncrNo=" + ncrNo
                : (batchNo != null ? "batchNo=" + batchNo : "workOrderNo=" + workOrderNo);

        List<NcrView.Ncr> views = new ArrayList<>();
        for (Rows.NcrRow row : rows) {
            List<Rows.CapaRow> capas = repository.listCapas(List.of(row.ncrNo()));
            capasByNcr.put(row.ncrNo(), capas);
            capas.forEach(capa -> capaNos.add(capa.capaNo()));
            views.add(toNcr(row, capas, warnings));
        }

        if (rows.size() > 1) {
            warnings.add(warn("ORPHAN_REFERENCE", "qms_ncr.batch_no",
                    "该条件命中 " + rows.size() + " 张不合格品单：逐张返回，不合并、不取最新一张、不按状态取其一。"));
        }

        List<String> conflictKeys = new ArrayList<>(ncrNos);
        rows.stream().map(Rows.NcrRow::batchNo).filter(b -> b != null && !b.isBlank())
                .distinct().forEach(conflictKeys::add);
        rows.stream().map(Rows.NcrRow::workOrderNo).filter(w -> w != null && !w.isBlank())
                .distinct().forEach(conflictKeys::add);
        List<ConflictEntry> conflicts = repository.listConflicts(conflictKeys).stream()
                .map(QmsViews::toConflict).toList();
        if (!conflicts.isEmpty()) {
            warnings.add(warn("CONFLICT_REGISTERED", "qms_conflict_catalog",
                    "本次查询命中 " + conflicts.size() + " 条已登记的冲突样本（"
                            + String.join("、", conflicts.stream().map(ConflictEntry::conflictId).toList())
                            + "）：按 conflicts 两侧来源并列呈现，禁止裁决（FR-15）。"));
        }

        List<String> issueKeys = new ArrayList<>(ncrNos);
        issueKeys.addAll(capaNos);
        rows.stream().map(Rows.NcrRow::batchNo).filter(b -> b != null && !b.isBlank())
                .distinct().forEach(issueKeys::add);
        rows.stream().map(Rows.NcrRow::workOrderNo).filter(w -> w != null && !w.isBlank())
                .distinct().forEach(issueKeys::add);
        List<RegisteredIssue> issues = collectIssues(issueKeys, ncrNo != null ? ncrNo : ncrNos.get(0));

        NcrView.Detail detail = new NcrView.Detail(views, views.size(), warnings, issues, conflicts,
                QmsViews.source(repository, SOURCE_TABLES));
        log.info("qms_get_ncr query={} ncrs={} warnings={} conflicts={}", queryText, views.size(),
                warnings.size(), conflicts.size());
        return new NcrView.Result(true, queryText, null, detail);
    }

    // ---------------------------------------------------------------- 单张 NCR

    private NcrView.Ncr toNcr(Rows.NcrRow row, List<Rows.CapaRow> capas,
                              List<DataQualityWarning> warnings) {
        String prefix = "qms_ncr[" + row.ncrNo() + "].";
        CodeValue disposition = buildDisposition(prefix + "disposition", row.disposition(), warnings);
        CodeValue status = buildStatus(prefix + "status", row.status(), warnings);

        var createdTime = QmsViews.time(row.createdTime());
        var closedTime = QmsViews.time(row.closedTime());
        QmsViews.addTimeWarnings(warnings, prefix + "created_time", createdTime, "开具时间");
        QmsViews.addTimeWarnings(warnings, prefix + "closed_time", closedTime, "关闭时间");

        boolean closedBeforeCreated = false;
        if (row.createdTime() != null && row.closedTime() != null
                && DataQuality.isBefore(row.closedTime(), row.createdTime())) {
            closedBeforeCreated = true;
            warnings.add(warn("DATE_INVERSION", prefix + "closed_time",
                    "关闭时间 " + row.closedTime() + " 早于开具时间 " + row.createdTime()
                            + "：两侧原值并列返回，不改写、不取其一、不推断真实关闭时间（QMS-D-016 / CFL-013）。"));
        }

        String normalizedStatus = status.value();
        if ("CLOSED".equals(normalizedStatus) && closedTime.missing()) {
            warnings.add(warn("MISSING_VALUE", prefix + "closed_time",
                    "状态为 CLOSED 但关闭时间缺失：返回 null，禁止用最后修改时间补上。"));
        }
        if (normalizedStatus != null && !"CLOSED".equals(normalizedStatus) && !closedTime.missing()) {
            warnings.add(warn("STATUS_CONFLICT", prefix + "closed_time",
                    "状态为 " + normalizedStatus + "（未关闭）却记录了关闭时间 " + row.closedTime()
                            + "：状态与时间并列返回，不替调用方选一个。"));
        }
        if (row.sourceNo() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "source_no",
                    "来源单据号未记录：返回 null，禁止按批次号猜一张检验单（NCR-2026-0011）。"));
        }
        if (row.ownerDept() == null) {
            warnings.add(warn("MISSING_VALUE", prefix + "owner_dept",
                    "责任部门未记录：返回 null，禁止填「质量部」等默认值（QMS-D-020）。"));
        } else {
            String language = DataQuality.language(row.ownerDept());
            if (!"ZH".equals(language) && !"UNKNOWN".equals(language)) {
                warnings.add(warn("ZH_EN_MIXED", prefix + "owner_dept",
                        "责任部门为中英混排或纯英文（" + language + "）：原样返回，不翻译、不映射成部门全称（QMS-D-019）。"));
            }
        }
        String defectLanguage = DataQuality.language(row.defectDesc());
        if (row.defectDesc() != null && !"ZH".equals(defectLanguage) && !"UNKNOWN".equals(defectLanguage)) {
            warnings.add(warn("ZH_EN_MIXED", prefix + "defect_desc",
                    "不合格描述为中英混排或纯英文（" + defectLanguage + "）：原样返回，不翻译。"));
        }

        List<NcrView.Capa> capaViews = new ArrayList<>();
        for (Rows.CapaRow capa : capas) {
            capaViews.add(toCapa(capa, row, warnings));
        }

        return new NcrView.Ncr(row.ncrNo(), row.sourceType(), row.sourceNo(), row.batchNo(), row.workOrderNo(),
                row.defectDesc(), defectLanguage, disposition, status, row.ownerDept(),
                DataQuality.language(row.ownerDept()), createdTime, closedTime, closedBeforeCreated, capaViews);
    }

    private CodeValue buildDisposition(String field, String raw, List<DataQualityWarning> warnings) {
        if (raw == null) {
            warnings.add(warn("MISSING_VALUE", field,
                    "处置意见未记录：返回 null，不得推断为「退货」「报废」等具体处置。"));
            return new CodeValue(null, null, false);
        }
        if ("待定".equals(raw.trim())) {
            warnings.add(warn("STATUS_DOUBTFUL", field,
                    "原值「待定」归一为 PENDING，原值保留；不得推断成具体处置。"));
            return new CodeValue("PENDING", raw, true);
        }
        String normalized = DataQuality.normalizeNcrDisposition(raw);
        if (DataQuality.isKnownNcrDisposition(normalized)) {
            return new CodeValue(normalized, raw, true);
        }
        warnings.add(warn("INVALID_ENUM", field,
                "处置意见「" + raw + "」不在 退货/返工/让步接收/报废/PENDING 内：原样返回并标 known=false，不猜语义。"));
        return new CodeValue(raw, raw, false);
    }

    private CodeValue buildStatus(String field, String raw, List<DataQualityWarning> warnings) {
        if (raw == null) {
            warnings.add(warn("MISSING_VALUE", field,
                    "单据状态未记录：返回 null，禁止当成 OPEN 或 CLOSED。"));
            return new CodeValue(null, null, false);
        }
        String normalized = DataQuality.normalizeStatus(raw);
        if (DataQuality.isKnownStatus(normalized)) {
            return new CodeValue(normalized, raw, true);
        }
        warnings.add(warn("INVALID_ENUM", field,
                "状态「" + raw + "」不在 OPEN/PENDING/CLOSED 内：原样返回并标 known=false，不映射。"));
        return new CodeValue(raw, raw, false);
    }

    // ---------------------------------------------------------------- CAPA

    private NcrView.Capa toCapa(Rows.CapaRow capa, Rows.NcrRow ncr, List<DataQualityWarning> warnings) {
        String prefix = "qms_capa[" + capa.capaNo() + "].";
        CodeValue status = buildStatus(prefix + "status", capa.status(), warnings);
        var createdDate = QmsViews.time(capa.createdDate());
        var closeDate = QmsViews.time(capa.closeDate());
        QmsViews.addTimeWarnings(warnings, prefix + "created_date", createdDate, "CAPA 创建时间");
        QmsViews.addTimeWarnings(warnings, prefix + "close_date", closeDate, "CAPA 关闭时间");

        boolean verifyResultMissing = capa.verifyResult() == null;
        boolean rootCauseMissing = capa.rootCause() == null;
        boolean actionMissing = capa.action() == null;
        if (verifyResultMissing) {
            warnings.add(warn("MISSING_VALUE", prefix + "verify_result",
                    "CAPA 验证结果未记录：返回 null，禁止填「已验证」「有效」等占位（QMS-D-018）。"));
        }
        if (rootCauseMissing) {
            warnings.add(warn("MISSING_VALUE", prefix + "root_cause",
                    "CAPA 根因未记录：返回 null，禁止按不合格描述倒推根因。"));
        }
        if (actionMissing) {
            warnings.add(warn("MISSING_VALUE", prefix + "action",
                    "CAPA 措施未记录：返回 null，禁止按处置意见代写措施。"));
        }
        if (capa.ownerDept() != null) {
            String language = DataQuality.language(capa.ownerDept());
            if (!"ZH".equals(language) && !"UNKNOWN".equals(language)) {
                warnings.add(warn("ZH_EN_MIXED", prefix + "owner_dept",
                        "责任部门为中英混排或纯英文（" + language + "）：原样返回，不翻译（QMS-D-019）。"));
            }
        }
        if (createdDate.value() != null && closeDate.value() != null
                && DataQuality.isBefore(capa.closeDate(), capa.createdDate())) {
            warnings.add(warn("DATE_INVERSION", prefix + "close_date",
                    "CAPA 关闭时间早于创建时间：两侧原值并列，不取其一。"));
        }
        if ("CLOSED".equals(status.value()) && closeDate.missing()) {
            warnings.add(warn("MISSING_VALUE", prefix + "close_date",
                    "CAPA 状态为 CLOSED 但关闭时间缺失：返回 null，禁止用 NCR 关闭时间代替。"));
        }

        // NCR 与 CAPA 状态互相矛盾：并列呈现，不选边（CFL-014）。
        String ncrStatus = DataQuality.normalizeStatus(ncr.status());
        boolean ncrClosed = "CLOSED".equals(ncrStatus);
        if (ncr.status() != null && status.value() != null) {
            if (ncrClosed && !"CLOSED".equals(status.value())) {
                warnings.add(warn("STATUS_CONFLICT", "qms_capa[" + capa.capaNo() + "].status",
                        "NCR " + ncr.ncrNo() + " 状态 CLOSED，但 CAPA " + capa.capaNo() + " 状态为 "
                                + status.value() + "：两侧并列返回，不判定谁对（CFL-014 同类）。"));
            } else if (!ncrClosed && "CLOSED".equals(status.value())) {
                warnings.add(warn("STATUS_CONFLICT", "qms_capa[" + capa.capaNo() + "].status",
                        "CAPA " + capa.capaNo() + " 状态 CLOSED，但 NCR " + ncr.ncrNo() + " 状态为 "
                                + ncrStatus + "：两侧并列返回，不选边（CFL-014）。"));
            }
        }

        return new NcrView.Capa(capa.capaNo(), capa.reportType(), status, capa.ownerDept(),
                createdDate, closeDate, capa.verifyResult(), verifyResultMissing,
                capa.rootCause(), rootCauseMissing, capa.action(), actionMissing);
    }

    // ---------------------------------------------------------------- 登记

    private List<RegisteredIssue> collectIssues(List<String> keys, String prefix) {
        Map<String, Rows.DirtyLogRow> merged = new LinkedHashMap<>();
        repository.listDirtyLogs(keys).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        repository.listDirtyLogsByPrefix(prefix).forEach(row -> merged.putIfAbsent(row.dirtyId(), row));
        return merged.values().stream().map(QmsViews::toIssue).toList();
    }

}
