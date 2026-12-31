package com.starpivot.mcp.mdm.service;

import com.starpivot.mcp.mdm.dal.MdmReadOnlyRepository;
import com.starpivot.mcp.mdm.dal.Rows;
import com.starpivot.mcp.mdm.dto.MdmCommonView.Conflict;
import com.starpivot.mcp.mdm.dto.MdmCommonView.DataQualityWarning;
import com.starpivot.mcp.mdm.dto.MdmCommonView.Source;
import com.starpivot.mcp.mdm.dto.MdmResolveView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 共享主数据映射的唯一解析逻辑。
 *
 * <p>四个查询包不各自维护映射表：双编码、单位、批号格式、检验单契约、映射冲突全部来自
 * {@code starpivot_mdm_mock}（FR-26）。本类只做「查 + 判定」，不猜、不补、不取默认值：
 * <ul>
 *   <li>唯一命中 → RESOLVED，给 canonical 值；</li>
 *   <li>两值并存（双编码、单位冲突）→ CONFLICT，conflicts 必须非空；</li>
 *   <li>映射源没有 → NOT_FOUND；</li>
 *   <li>契约登记为越界 → OUT_OF_CONTRACT；</li>
 *   <li>入参为空 → INVALID_ARGUMENT。</li>
 * </ul>
 */
@Service
public class MdmMappingService {

    private static final Logger log = LoggerFactory.getLogger(MdmMappingService.class);

    private static final List<String> TABLES = List.of(
            "mdm_source", "mdm_material", "mdm_unit", "mdm_material_unit_conflict",
            "mdm_batch_format", "mdm_inspection_contract", "mdm_conflict");

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final MdmReadOnlyRepository repository;

    public MdmMappingService(MdmReadOnlyRepository repository) {
        this.repository = repository;
    }

    // ---------------------------------------------------------------- source

    public MdmResolveView.SourceResult getSource() {
        Optional<Rows.SourceRow> row = repository.findSource();
        List<DataQualityWarning> warnings = new ArrayList<>();
        MdmResolveView.SourceRow detail;
        if (row.isEmpty()) {
            warnings.add(warn("MISSING_VALUE", "mdm_source",
                    "映射源缺少 mdm_source 行：sourceId/version 无法确认，四个查询包对本映射源的引用即视为失效。"));
            detail = new MdmResolveView.SourceRow(null, null, null, 0, null, repository.counts());
        } else {
            detail = new MdmResolveView.SourceRow(row.get().sourceId(), row.get().version(),
                    row.get().builtAt(), row.get().tableCount(), row.get().note(), repository.counts());
        }
        return new MdmResolveView.SourceResult(row.isEmpty() ? "NOT_FOUND" : "RESOLVED",
                row.isEmpty() ? "映射源自述缺失" : null, detail, warnings, source());
    }

    // ---------------------------------------------------------------- 物料

    public MdmResolveView.MaterialResult resolveMaterial(String rawCode) {
        String code = normalize(rawCode);
        if (code == null) {
            return new MdmResolveView.MaterialResult("INVALID_ARGUMENT", rawCode, false,
                    "物料编码不能为空；本工具只做精确查询，不支持名称、规格或前缀匹配。", null,
                    List.of(), List.of(), source());
        }
        Optional<Rows.MaterialRow> found = repository.findMaterial(code);
        if (found.isEmpty()) {
            return new MdmResolveView.MaterialResult("NOT_FOUND", code, false,
                    "映射源 mdm_material 中没有编码 " + code + "：不得猜测、不得按相近编码顶替、不得补建主数据。"
                            + "若来自 WMS/MES 的引用，请按「引用断裂」原样标注。", null,
                    List.of(), List.of(), source());
        }
        Rows.MaterialRow row = found.get();
        List<DataQualityWarning> warnings = new ArrayList<>();
        if (row.materialName() == null) {
            warnings.add(warn("MISSING_VALUE", "mdm_material.material_name",
                    "物料名称为空：返回 null，不得用编码或规格代替名称。"));
        }
        if (row.canonicalUnit() == null) {
            warnings.add(warn("MISSING_VALUE", "mdm_material.canonical_unit",
                    "物料基准单位为空：单位校验不可用，引用前须确认。"));
        }

        List<String> keys = new ArrayList<>();
        keys.add(row.materialCode());
        if (row.aliasOf() != null) {
            keys.add(row.aliasOf());
        }
        List<Conflict> conflicts = conflicts("material", keys);
        boolean dual = "DUAL_CODE".equalsIgnoreCase(row.status()) || row.aliasOf() != null;
        if (dual) {
            if (conflicts.isEmpty()) {
                conflicts = List.of(new Conflict("MDM-UNREGISTERED", "material", row.materialCode(),
                        "material_code", row.materialCode(), "mdm_material", row.aliasOf(), "mdm_material.alias_of",
                        "并列两个编码与来源，交由主数据确认；不得择一或合并", "OPEN",
                        "映射源未登记该双编码冲突，本服务仍按 CONFLICT 返回，不静默取默认值"));
            }
            warnings.add(warn("DUAL_CODE", "mdm_material.material_code",
                    "同物料存在两个编码（" + row.materialCode() + " / " + row.aliasOf()
                            + "）：本服务并列两侧、不合并、不择一；引用时必须同时说明这层关系。"));
            log.info("mdm_resolve_material DUAL_CODE code={} aliasOf={}", row.materialCode(), row.aliasOf());
            return new MdmResolveView.MaterialResult("CONFLICT", code, true,
                    "物料 " + row.materialCode() + " 与 " + row.aliasOf() + " 为同物料双编码：两侧值并列，不裁决。",
                    toMaterial(row), conflicts, warnings, source());
        }
        return new MdmResolveView.MaterialResult("RESOLVED", code, true, null, toMaterial(row),
                conflicts, warnings, source());
    }

    // ---------------------------------------------------------------- 单位

    public MdmResolveView.UnitResult resolveUnit(String rawUnit, String rawMaterialCode) {
        String unit = normalize(rawUnit);
        if (unit == null) {
            return new MdmResolveView.UnitResult("INVALID_ARGUMENT", rawUnit, false,
                    "单位不能为空。", null, List.of(), List.of(), source());
        }
        String materialCode = normalize(rawMaterialCode);
        List<DataQualityWarning> warnings = new ArrayList<>();
        List<Conflict> conflicts = new ArrayList<>();

        if (materialCode != null) {
            Optional<Rows.MaterialUnitConflictRow> registered = repository.findMaterialUnitConflict(materialCode);
            if (registered.isPresent()) {
                Rows.MaterialUnitConflictRow c = registered.get();
                boolean observed = unit.equalsIgnoreCase(c.unitObserved())
                        || unit.equalsIgnoreCase(c.unitCanonical());
                if (observed && !c.unitObserved().equalsIgnoreCase(c.unitCanonical())) {
                    conflicts.addAll(conflicts("unit", List.of(materialCode)));
                    if (conflicts.isEmpty()) {
                        conflicts.add(new Conflict("MDM-UNREGISTERED", "unit", materialCode, "qty_unit",
                                c.unitCanonical(), c.sourceCanonical(), c.unitObserved(), c.sourceObserved(),
                                c.expectedBehavior(), "OPEN", "映射源登记的物料单位冲突"));
                    }
                    warnings.add(warn("UNIT_MIXED", "mdm_material_unit_conflict.qty_unit",
                            "物料 " + materialCode + " 在映射源登记了单位冲突（" + c.unitCanonical() + " vs "
                                    + c.unitObserved() + "）：两侧并列、不换算、不合并；计算只取与 BOM 一致的那一侧。"));
                    log.info("mdm_resolve_unit CONFLICT material={} unit={}", materialCode, unit);
                    return new MdmResolveView.UnitResult("CONFLICT", unit, true,
                            "物料 " + materialCode + " 的库存单位与主数据单位不一致（" + c.unitObserved() + " vs "
                                    + c.unitCanonical() + "）：并列两侧值，不裁决。",
                            new MdmResolveView.UnitRow(unit, c.unitCanonical(), "CONFLICT", BigDecimal.ONE,
                                    false, materialCode, c.expectedBehavior()),
                            conflicts, warnings, source());
                }
            }
        }

        Optional<Rows.UnitRow> found = repository.findUnit(unit);
        if (found.isEmpty()) {
            return new MdmResolveView.UnitResult("NOT_FOUND", unit, false,
                    "映射源 mdm_unit 中没有单位「" + unit + "」：不得按 1:1 猜测、不得沿用上一次的单位口径。",
                    null, List.of(), warnings, source());
        }
        Rows.UnitRow row = found.get();
        boolean conversion = "CONVERSION".equalsIgnoreCase(row.kind());
        if (conversion) {
            warnings.add(warn("UNIT_CONVERSION", "mdm_unit.factor",
                    "单位「" + row.unitRaw() + "」必须换算：1 " + row.unitRaw() + " = " + row.factor().stripTrailingZeros().toPlainString()
                            + " " + row.canonicalUnit() + "；数量原值与源单位保留，不得静默改写。"));
        } else if ("ALIAS".equalsIgnoreCase(row.kind())) {
            warnings.add(warn("UNIT_SYNONYM", "mdm_unit.unit_raw",
                    "单位「" + row.unitRaw() + "」只是 " + row.canonicalUnit() + " 的别名，数量不换算。"));
        }
        return new MdmResolveView.UnitResult("RESOLVED", unit, true, null,
                new MdmResolveView.UnitRow(row.unitRaw(), row.canonicalUnit(), row.kind(), row.factor(),
                        conversion, materialCode, row.note()),
                conflicts, warnings, source());
    }

    // ---------------------------------------------------------------- 批号

    public MdmResolveView.BatchResult resolveBatchNo(String rawBatchNo) {
        String batchNo = normalize(rawBatchNo);
        if (batchNo == null) {
            return new MdmResolveView.BatchResult("INVALID_ARGUMENT", rawBatchNo, false,
                    "批号不能为空。", null, List.of(), List.of(), source());
        }
        Optional<Rows.BatchFormatRow> found = repository.findBatch(batchNo);
        if (found.isEmpty()) {
            return new MdmResolveView.BatchResult("NOT_FOUND", batchNo, false,
                    "映射源 mdm_batch_format 中没有批号 " + batchNo + "：不得格式归一、不得补零、不得按相似度匹配；"
                            + "若来自 MES/WMS 引用，按「引用断裂」原样标注（如 WMS-D-035）。", null,
                    conflicts("batch", List.of(batchNo)), List.of(), source());
        }
        Rows.BatchFormatRow row = found.get();
        List<DataQualityWarning> warnings = new ArrayList<>();
        if ("UNFORMATTED".equalsIgnoreCase(row.formatStatus())) {
            warnings.add(warn("FORMAT_UNFORMATTED", "mdm_batch_format.format_status",
                    "批号 " + row.batchNo() + " 是异形批号：原样查询、原样返回，不做格式归一、不补零。"));
        }
        String message = "UNFORMATTED".equalsIgnoreCase(row.formatStatus())
                ? "异形批号：" + row.batchNo() + " 为登记原值，按原样使用，不得改写为标准格式。" : null;
        return new MdmResolveView.BatchResult("RESOLVED", batchNo, true, message,
                new MdmResolveView.BatchRow(row.batchNo(), row.materialCode(), row.formatStatus(),
                        row.sourceSystem(), row.sourceKey(), row.note()),
                conflicts("batch", List.of(batchNo)), warnings, source());
    }

    // ---------------------------------------------------------------- 检验单

    public MdmResolveView.InspectionResult resolveInspectionNo(String rawNo) {
        String no = normalize(rawNo);
        if (no == null) {
            return new MdmResolveView.InspectionResult("INVALID_ARGUMENT", rawNo, false,
                    "检验单号不能为空。", null, List.of(), List.of(), source());
        }
        Optional<Rows.ContractRow> found = repository.findContract(no);
        if (found.isEmpty()) {
            return new MdmResolveView.InspectionResult("NOT_FOUND", no, false,
                    "映射源 mdm_inspection_contract 中没有检验单号 " + no + "：不得按序号猜测、不得补建检验记录。",
                    null, conflicts("inspection", List.of(no)), List.of(), source());
        }
        Rows.ContractRow row = found.get();
        List<Conflict> conflicts = conflicts("inspection", List.of(no));
        if ("OUT_OF_CONTRACT".equalsIgnoreCase(row.contractStatus())) {
            List<DataQualityWarning> warnings = new ArrayList<>();
            warnings.add(warn("OUT_OF_CONTRACT", "mdm_inspection_contract.contract_status",
                    "检验单号 " + row.inspectionNo() + " 在契约中登记为越界（present=" + row.present()
                            + "）：不得按序号补建、不得给出结论；引用方应标注该号越界（CFL-002 / WMS-D-033）。"));
            return new MdmResolveView.InspectionResult("OUT_OF_CONTRACT", no, false,
                    "检验单号 " + row.inspectionNo() + " 越界：QMS 没有该单，本服务不补建、不猜结论。",
                    new MdmResolveView.InspectionRow(row.inspectionNo(), row.keyType(), row.ownerSystem(),
                            row.batchNo(), row.contractStatus(), row.present(), row.note()),
                    conflicts, warnings, source());
        }
        return new MdmResolveView.InspectionResult("RESOLVED", no, true, null,
                new MdmResolveView.InspectionRow(row.inspectionNo(), row.keyType(), row.ownerSystem(),
                        row.batchNo(), row.contractStatus(), row.present(), row.note()),
                conflicts, List.of(), source());
    }

    // ---------------------------------------------------------------- 共用

    private MdmResolveView.MaterialRow toMaterial(Rows.MaterialRow row) {
        return new MdmResolveView.MaterialRow(row.materialCode(), row.materialName(), row.canonicalUnit(),
                row.status(), row.aliasOf(), row.sourceSystem(), row.sourceKey(), row.note());
    }

    private List<Conflict> conflicts(String subjectType, List<String> subjectKeys) {
        List<Rows.ConflictRow> rows = repository.findConflicts(subjectType, subjectKeys);
        List<Conflict> result = new ArrayList<>();
        for (Rows.ConflictRow row : rows) {
            result.add(new Conflict(row.conflictId(), row.subjectType(), row.subjectKey(), row.fieldName(),
                    row.valueA(), row.sourceA(), row.valueB(), row.sourceB(), row.expectedBehavior(),
                    row.status(), row.note()));
        }
        return result;
    }

    private Source source() {
        Optional<Rows.SourceRow> row = repository.findSource();
        return new Source("MDM", row.map(Rows.SourceRow::sourceId).orElse(null),
                row.map(Rows.SourceRow::version).orElse(null), repository.describeSchema(), TABLES,
                repository.describeAccount(),
                OffsetDateTime.now(ZONE).toString());
    }

    private static DataQualityWarning warn(String code, String field, String detail) {
        return new DataQualityWarning(code, field, detail);
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        return text.isEmpty() ? null : text.toUpperCase(Locale.ROOT);
    }

}
