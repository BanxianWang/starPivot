package com.starpivot.mcp.erp.service;

import com.starpivot.mcp.erp.dal.ErpReadOnlyRepository;
import com.starpivot.mcp.erp.dal.Rows;
import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.MaterialView;
import com.starpivot.mcp.erp.support.DataQuality;
import com.starpivot.mcp.erp.support.ErpViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.starpivot.mcp.erp.support.DataQuality.warn;

/**
 * 物料主数据查询。
 *
 * <p>物料编码是四个系统串联的主键（MES 工单、WMS 批次、QMS 检验都挂在它上面），所以这里
 * 除了回显字段，重点是把「会让跨系统关联悄悄出错」的几件事显式化：
 * <ol>
 *   <li><b>双编码</b>：SA-1102 / SA-1102A 是同一物料。本工具只提示、绝不合并、绝不择一（T18 才做映射）；</li>
 *   <li><b>默认供应商缺失</b>：返回 null 并说明「禁止从采购订单或任一供应商兜底」；</li>
 *   <li><b>名称为 NULL</b>：返回 null，禁止用编码冒充名称；只有单侧语言时只标注缺失侧；</li>
 *   <li><b>单位别名</b>：件 → PCS，只统一写法，不换算数量。</li>
 * </ol>
 */
@Service
public class MaterialQueryService {

    private static final Logger log = LoggerFactory.getLogger(MaterialQueryService.class);

    private static final List<String> SOURCE_TABLES =
            List.of("erp_material", "erp_supplier", "erp_dirty_log");

    private final ErpReadOnlyRepository repository;

    public MaterialQueryService(ErpReadOnlyRepository repository) {
        this.repository = repository;
    }

    public MaterialView.Result getMaterial(String rawMaterialCode) {
        String materialCode = ErpViews.normalizeCode(rawMaterialCode);
        if (materialCode == null) {
            return new MaterialView.Result(false, null,
                    "物料编码不能为空。本工具要求完整物料编码（如 SA-1102 / RM-0001），"
                            + "不支持按名称、规格或类型模糊搜索。", null);
        }

        Optional<Rows.MaterialRow> found = repository.findMaterial(materialCode);
        if (found.isEmpty()) {
            return new MaterialView.Result(false, materialCode,
                    "ERP 库中不存在物料编码 " + materialCode + "。本工具对物料编码做精确匹配"
                            + "（大小写统一为大写），不支持前缀、名称、规格或类型模糊查询；"
                            + "编码请从 MES 工单、BOM 子件或采购订单里取，不要自行拼接。", null);
        }

        Rows.MaterialRow material = found.get();
        List<DataQualityWarning> warnings = new ArrayList<>();

        ErpViews.addNameLanguageWarning(warnings, "erp_material.material_name", material.materialName());

        if (material.spec() == null || material.spec().isBlank()) {
            warnings.add(warn("MISSING_VALUE", "erp_material.spec",
                    "规格未维护：返回 null，禁止用物料名称或型号代替（DT-001 / DT-006）。"));
        }

        String unitRaw = material.unit();
        String unit = DataQuality.normalizeUnit(unitRaw);
        ErpViews.addUnitWarning(warnings, "erp_material.unit", unitRaw, unit);

        if (material.materialType() == null || material.materialType().isBlank()) {
            warnings.add(warn("MISSING_VALUE", "erp_material.material_type",
                    "物料类型未维护：返回 null，不按编码前缀（SA/FG/RM）反推类型。"));
        }
        ErpViews.addStatusWarning(warnings, "erp_material.status", material.status());

        // ---------------- 默认供应商 ----------------
        MaterialView.Supplier supplier = null;
        String supplierCode = material.defaultSupplierCode();
        if (supplierCode == null || supplierCode.isBlank()) {
            warnings.add(warn("MISSING_VALUE", "erp_material.default_supplier_code",
                    "默认供应商未维护：返回 null，禁止从采购订单历史或「任一供应商」兜底（DT-004）。"));
        } else {
            Optional<Rows.SupplierRow> supplierFound = repository.findSupplier(supplierCode);
            if (supplierFound.isEmpty()) {
                warnings.add(warn("ORPHAN_REFERENCE", "erp_material.default_supplier_code",
                        "默认供应商编码 " + supplierCode + " 在 erp_supplier 中不存在：供应商信息返回 null。"));
            } else {
                supplier = buildSupplier(supplierFound.get());
            }
        }

        // ---------------- 双编码提示（不合并） ----------------
        List<MaterialView.RelatedCode> relatedCodes = new ArrayList<>();
        String dualBase = dualCodeBase(material.materialCode());
        if (dualBase != null) {
            Optional<Rows.MaterialRow> counterpart = repository.findMaterial(dualBase);
            if (counterpart.isPresent()) {
                Rows.MaterialRow other = counterpart.get();
                relatedCodes.add(new MaterialView.RelatedCode(
                        other.materialCode(), other.materialName(), "DUAL_CODE_CANDIDATE",
                        "与 " + material.materialCode() + " 疑似同一物料的第二个编码；"
                                + "本工具不合并、不择一，待 T18 共享主数据映射确认唯一编码（DT-007）。"));
                warnings.add(warn("DUAL_CODE", "erp_material.material_code",
                        "物料编码 " + material.materialCode() + " 与 " + other.materialCode()
                                + " 疑似同一物料：两个编码都原样存在，任何跨系统关联都必须显式说明用的是哪一个，"
                                + "不得自动合并或按「带后缀的是新版」推断。"));
            }
        }

        List<RegisteredIssue> issues = repository.listDirtyLogs(List.of(material.materialCode())).stream()
                .map(ErpViews::toIssue)
                .toList();

        MaterialView.Detail detail = new MaterialView.Detail(
                material.materialCode(),
                material.materialName(),
                DataQuality.nameLanguage(material.materialName()),
                ErpViews.missingNameLanguages(material.materialName()),
                material.spec(),
                unit,
                unitRaw,
                DataQuality.isUnitSynonym(unitRaw, unit),
                material.materialType(),
                material.status(),
                material.remark(),
                supplier,
                relatedCodes,
                warnings,
                issues,
                ErpViews.source(repository, SOURCE_TABLES));

        log.info("erp_query_material material={} relatedCodes={} warnings={} registeredIssues={}",
                material.materialCode(), relatedCodes.size(), warnings.size(), issues.size());
        return new MaterialView.Result(true, material.materialCode(), null, detail);
    }

    private MaterialView.Supplier buildSupplier(Rows.SupplierRow row) {
        List<DataQualityWarning> warnings = new ArrayList<>();
        ErpViews.addNameLanguageWarning(warnings, "erp_supplier.supplier_name", row.supplierName());
        if (DataQuality.isPendingStatus(row.status())) {
            ErpViews.addStatusWarning(warnings, "erp_supplier.status", row.status());
        }
        List<RegisteredIssue> issues = repository.listDirtyLogs(List.of(row.supplierCode())).stream()
                .map(ErpViews::toIssue)
                .toList();
        return new MaterialView.Supplier(row.supplierCode(), row.supplierName(), row.category(),
                row.status(), warnings, issues);
    }

    /**
     * 识别「同物料第二编码」的基码：去掉末尾一个大写字母后仍有数字的编码。
     *
     * <p>只做这一个模式（SA-1102A → SA-1102），不猜其它命名规则——猜错编码比不猜更危险。
     */
    private static String dualCodeBase(String materialCode) {
        if (materialCode == null || materialCode.length() < 2) {
            return null;
        }
        char last = materialCode.charAt(materialCode.length() - 1);
        if (last < 'A' || last > 'Z') {
            return null;
        }
        String base = materialCode.substring(0, materialCode.length() - 1);
        return base.chars().anyMatch(Character::isDigit) ? base : null;
    }

}
