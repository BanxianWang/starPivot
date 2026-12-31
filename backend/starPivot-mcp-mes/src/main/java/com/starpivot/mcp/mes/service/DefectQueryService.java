package com.starpivot.mcp.mes.service;

import com.starpivot.mcp.mes.dal.MesReadOnlyRepository;
import com.starpivot.mcp.mes.dal.Rows;
import com.starpivot.mcp.mes.dto.DefectView;
import com.starpivot.mcp.mes.dto.WorkOrderView;
import com.starpivot.mcp.mes.support.DataQuality;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 不良记录查询：{@code mes.get_wo_defect} 的服务实现。
 *
 * <p>只读一张工单的不良记录，并给出按不良代码与处置结论两种维度的小计。
 * 不做不良等级判定、不做责任归属推断、不补数量差额——这些都是源系统的职责。
 */
@Service
public class DefectQueryService {

    private static final List<String> SOURCE_TABLES = List.of(
            "mes_work_order", "mes_routing_step", "mes_defect_record", "mes_dirty_log");

    /**
     * 批次号标准形态：B + YYYYMMDD + 3 位流水，例如 B20261116002。
     */
    private static final Pattern BATCH_PATTERN = Pattern.compile("B\\d{11}");

    private static final String QUANTITY_SEMANTICS =
            "不良数量来自 mes_defect_record 的逐条记录，合计是「不良记录件次」而不是唯一不良品数："
                    + "同一实物在不同工序被重复登记不良时不会去重，不同批次之间也不能直接相加。"
                    + "要判断报废或返工影响，请看按处置结论分组的小计，而不是总量。";

    private final MesReadOnlyRepository repository;

    public DefectQueryService(MesReadOnlyRepository repository) {
        this.repository = repository;
    }

    public DefectView.Result getDefects(String rawWorkOrderNo) {
        String workOrderNo = normalize(rawWorkOrderNo);
        if (workOrderNo == null) {
            return new DefectView.Result(false, null,
                    "workOrderNo 为空。请传入完整工单号，格式 WO-YYYYMMDD-NNN，例如 WO-20261116-001。", null);
        }

        Optional<Rows.WorkOrderRow> found = repository.findWorkOrder(workOrderNo);
        if (found.isEmpty()) {
            return new DefectView.Result(false, workOrderNo,
                    "MES 库中不存在工单号 " + workOrderNo + "。本工具要求完整单号且不支持模糊匹配；"
                            + "请先用 mes_list_work_orders 或 mes_get_work_order 确认单号，不要自行拼接。", null);
        }

        Rows.WorkOrderRow row = found.get();
        List<WorkOrderView.DataQualityWarning> warnings = new ArrayList<>();
        List<Rows.DefectRow> defects = repository.listDefects(workOrderNo);
        List<Rows.RoutingStepRow> steps = row.routingId() == null
                ? List.of() : repository.listRoutingSteps(row.routingId());

        Map<Integer, Rows.RoutingStepRow> stepIndex = new LinkedHashMap<>();
        steps.forEach(s -> stepIndex.put(s.stepNo(), s));

        if (defects.isEmpty()) {
            warnings.add(DataQuality.warn("DEFECT_EMPTY", "mes_defect_record",
                    "工单 " + workOrderNo + " 在 mes_defect_record 中没有任何不良记录。"
                            + "这表示「本工单没有登记不良」，不等于「没有不良发生」，"
                            + "也不等于「质量合格」——没有登记的原因可能是未检验、未录入或数据未同步，"
                            + "回答时不得据此下合格结论。"));
        }

        List<DefectView.DefectEntry> entries = new ArrayList<>();
        List<String> naiveIds = new ArrayList<>();
        List<String> unparseableIds = new ArrayList<>();
        List<String> missingQuantityIds = new ArrayList<>();
        List<String> pendingIds = new ArrayList<>();
        List<String> missingInspectionIds = new ArrayList<>();
        List<String> badBatchIds = new ArrayList<>();
        List<String> synonymIds = new ArrayList<>();
        List<String> mixedUnitIds = new ArrayList<>();
        List<String> orphanStepIds = new ArrayList<>();

        Map<String, DefectView.CodeBucket> codeBuckets = new TreeMap<>();
        Map<String, DefectView.DispositionBucket> dispositionBuckets = new TreeMap<>();
        Map<String, BigDecimal> codeQuantities = new LinkedHashMap<>();
        Map<String, BigDecimal> dispositionQuantities = new LinkedHashMap<>();
        Map<String, Integer> codeCounts = new LinkedHashMap<>();
        Map<String, Integer> dispositionCounts = new LinkedHashMap<>();
        Map<String, String> codeDescriptions = new LinkedHashMap<>();

        for (Rows.DefectRow defect : defects) {
            DataQuality.TimeValue time = DataQuality.normalizeTime(defect.foundTime());
            if (time.inferred()) {
                naiveIds.add(defect.defectId());
            } else if (time.unparseable()) {
                unparseableIds.add(defect.defectId());
            }

            String unit = DataQuality.normalizeUnit(defect.quantityUnit());
            boolean synonym = DataQuality.isUnitSynonym(defect.quantityUnit(), unit);
            if (synonym) {
                synonymIds.add(defect.defectId());
            }
            if (unit != null && !mixedUnitIds.contains(unit)) {
                mixedUnitIds.add(unit);
            }
            if (defect.defectQuantity() == null) {
                missingQuantityIds.add(defect.defectId());
            }

            boolean pending = DataQuality.isPendingStatus(defect.disposition());
            if (pending) {
                pendingIds.add(defect.defectId());
            }
            if (defect.inspectionNo() == null || defect.inspectionNo().isBlank()) {
                missingInspectionIds.add(defect.defectId());
            }

            String batchFormat = classifyBatch(defect.batchNo());
            if ("UNEXPECTED_FORMAT".equals(batchFormat)) {
                badBatchIds.add(defect.defectId());
            }

            Rows.RoutingStepRow step = defect.stepNo() == null ? null : stepIndex.get(defect.stepNo());
            if (defect.stepNo() != null && step == null) {
                orphanStepIds.add(defect.defectId());
            }

            String codeKey = defect.defectCode() == null ? "(未填不良代码)" : defect.defectCode();
            codeCounts.merge(codeKey, 1, Integer::sum);
            codeDescriptions.putIfAbsent(codeKey, defect.defectDescription());
            if (defect.defectQuantity() != null) {
                // 只有源值非空才进入小计；全组为空时小计保持 null，不返回 0。
                codeQuantities.merge(codeKey, defect.defectQuantity(), BigDecimal::add);
            }

            String dispositionKey = defect.disposition() == null ? "(未填处置结论)" : defect.disposition();
            dispositionCounts.merge(dispositionKey, 1, Integer::sum);
            if (defect.defectQuantity() != null) {
                dispositionQuantities.merge(dispositionKey, defect.defectQuantity(), BigDecimal::add);
            }

            entries.add(new DefectView.DefectEntry(
                    defect.defectId(),
                    defect.stepNo(),
                    step == null ? null : step.operationCode(),
                    step == null ? null : step.operationName(),
                    step == null ? null : step.workCenter(),
                    defect.defectCode(),
                    defect.defectDescription(),
                    defect.defectQuantity(),
                    unit,
                    synonym ? defect.quantityUnit() : null,
                    time.value(),
                    time.inferred() ? time.rawValue() : null,
                    time.inferred(),
                    defect.batchNo(),
                    batchFormat,
                    defect.inspectionNo(),
                    defect.inspectionNo() != null && !defect.inspectionNo().isBlank(),
                    defect.disposition(),
                    pending,
                    defect.ownerDept()));
        }

        for (Map.Entry<String, Integer> entry : codeCounts.entrySet()) {
            codeBuckets.put(entry.getKey(), new DefectView.CodeBucket(
                    entry.getKey(), codeDescriptions.get(entry.getKey()), entry.getValue(),
                    codeQuantities.get(entry.getKey())));
        }
        for (Map.Entry<String, Integer> entry : dispositionCounts.entrySet()) {
            dispositionBuckets.put(entry.getKey(), new DefectView.DispositionBucket(
                    entry.getKey(), entry.getValue(), dispositionQuantities.get(entry.getKey())));
        }

        // 合计只用非空值，全部为空时保持 null（不返回 0）。
        BigDecimal total = DataQuality.sumQuantity(
                defects.stream().map(Rows.DefectRow::defectQuantity).toList());
        String totalUnit = DataQuality.singleUnit(defects.stream()
                .map(d -> DataQuality.normalizeUnit(d.quantityUnit())).toList());

        String first = entries.stream().map(DefectView.DefectEntry::foundTime)
                .filter(t -> t != null && !t.isBlank()).min(DataQuality::compareTime).orElse(null);
        String last = entries.stream().map(DefectView.DefectEntry::foundTime)
                .filter(t -> t != null && !t.isBlank()).max(DataQuality::compareTime).orElse(null);

        addWarnings(warnings, naiveIds, unparseableIds, missingQuantityIds, pendingIds, missingInspectionIds,
                badBatchIds, synonymIds, mixedUnitIds, orphanStepIds);

        List<WorkOrderView.RegisteredIssue> registered = repository.listDirtyLogsByKeys(
                        defects.stream().map(Rows.DefectRow::defectId).toList())
                .stream()
                .map(DefectQueryService::toRegisteredIssue)
                .toList();

        DefectView.Defect detail = new DefectView.Defect(
                workOrderNo,
                row.materialCode(),
                row.materialDescription(),
                defects.size(),
                total,
                totalUnit,
                missingQuantityIds.size(),
                pendingIds.size(),
                first,
                last,
                new ArrayList<>(codeBuckets.values()),
                new ArrayList<>(dispositionBuckets.values()),
                entries,
                warnings,
                registered,
                new WorkOrderView.Source("MES", repository.describeSchema(), SOURCE_TABLES,
                        repository.describeAccount(), OffsetDateTime.now(DataQuality.ZONE).toString()));

        return new DefectView.Result(true, workOrderNo, null, detail);
    }

    // ------------------------------------------------------------------ 告警

    private void addWarnings(List<WorkOrderView.DataQualityWarning> warnings,
                             List<String> naiveIds,
                             List<String> unparseableIds,
                             List<String> missingQuantityIds,
                             List<String> pendingIds,
                             List<String> missingInspectionIds,
                             List<String> badBatchIds,
                             List<String> synonymIds,
                             List<String> units,
                             List<String> orphanStepIds) {
        if (!naiveIds.isEmpty()) {
            warnings.add(DataQuality.warn("NAIVE_TIMEZONE", "mes_defect_record.found_time",
                    "有 " + naiveIds.size() + " 条不良记录的发现时间不带时区：" + String.join(", ", naiveIds)
                            + "。这些时间已按工厂默认 +08:00 归一为带时区的 ISO8601，"
                            + "推断前的原值见各条的 foundTimeRaw 且 foundTimeInferred=true——"
                            + "该时区是推断值，不是源系统声明。"));
        }
        if (!unparseableIds.isEmpty()) {
            warnings.add(DataQuality.warn("TIME_UNPARSEABLE", "mes_defect_record.found_time",
                    "有 " + unparseableIds.size() + " 条不良记录的发现时间无法解析为 ISO8601："
                            + String.join(", ", unparseableIds) + "。这些值已原样返回，不能参与任何时间运算。"));
        }
        if (!missingQuantityIds.isEmpty()) {
            warnings.add(DataQuality.warn("DEFECT_QTY_MISSING", "mes_defect_record.defect_qty",
                    "有 " + missingQuantityIds.size() + " 条不良记录的 defect_qty 为 NULL："
                            + String.join(", ", missingQuantityIds) + "。这些记录没有按 0 处理，"
                            + "因此不良合计只覆盖了已登记数量的记录，合计可能偏小。"));
        }
        if (!pendingIds.isEmpty()) {
            warnings.add(DataQuality.warn("DISPOSITION_PENDING", "mes_defect_record.disposition",
                    "有 " + pendingIds.size() + " 条不良记录的处置结论为 PENDING（待定）："
                            + String.join(", ", pendingIds) + "。PENDING 表示处置尚未确定，"
                            + "本工具原样返回，不得推断为返工、报废或让步接收。"));
        }
        if (!missingInspectionIds.isEmpty()) {
            warnings.add(DataQuality.warn("INSPECTION_NO_MISSING", "mes_defect_record.inspection_no",
                    "有 " + missingInspectionIds.size() + " 条不良记录未关联 QMS 检验单："
                            + String.join(", ", missingInspectionIds) + "。这些不良没有检验结论可引用，"
                            + "回答时不能声称已有检验判定。"));
        }
        if (!badBatchIds.isEmpty()) {
            warnings.add(DataQuality.warn("BATCH_FORMAT_UNEXPECTED", "mes_defect_record.batch_no",
                    "有 " + badBatchIds.size() + " 条不良记录的批次号格式不是 B{YYYYMMDD}{NNN}："
                            + String.join(", ", badBatchIds) + "。这些批次号原样返回，"
                            + "没有做任何猜测或映射，也不能据此确定对应批次。"));
        }
        if (!synonymIds.isEmpty()) {
            warnings.add(DataQuality.warn("UNIT_SYNONYM_NORMALIZED", "mes_defect_record.qty_unit",
                    "有 " + synonymIds.size() + " 条不良记录的单位写法是「件/个/pcs」而非 PCS："
                            + String.join(", ", synonymIds) + "。本工具已归一为 PCS，归一前的原值见各条的 "
                            + "quantityUnitRaw；数值本身未做任何换算。"));
        }
        if (units.size() > 1) {
            warnings.add(DataQuality.warn("UNIT_MIXED", "mes_defect_record.qty_unit",
                    "本工单的不良记录出现 " + units.size() + " 种计量单位：" + String.join(" / ", units)
                            + "。跨单位相加没有意义，引用合计前必须先分组。"));
        }
        if (!orphanStepIds.isEmpty()) {
            warnings.add(DataQuality.warn("DEFECT_STEP_MISSING", "mes_defect_record.step_no",
                    "有 " + orphanStepIds.size() + " 条不良记录的工序号不在本工单路线上："
                            + String.join(", ", orphanStepIds) + "。这些记录的工序名称无法解析，"
                            + "不能自行指定归属工序。"));
        }
    }

    // ------------------------------------------------------------------- 杂项

    /**
     * 只做格式识别，不做修正：识别不了就返回 UNEXPECTED_FORMAT，让调用方看到原值。
     */
    private static String classifyBatch(String batchNo) {
        if (batchNo == null || batchNo.isBlank()) {
            return "MISSING";
        }
        return BATCH_PATTERN.matcher(batchNo.trim()).matches() ? "RECOGNIZED" : "UNEXPECTED_FORMAT";
    }

    private static WorkOrderView.RegisteredIssue toRegisteredIssue(Rows.DirtyLogRow row) {
        return new WorkOrderView.RegisteredIssue(row.dirtyId(), row.tableName(), row.fieldName(),
                row.dirtyType(), row.rawValue(), row.expectedBehavior(), row.handlingTask());
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed.toUpperCase(Locale.ROOT);
    }
}
