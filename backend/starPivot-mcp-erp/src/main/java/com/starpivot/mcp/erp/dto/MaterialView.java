package com.starpivot.mcp.erp.dto;

import java.util.List;

import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.ErpCommonView.Source;

/**
 * {@code erp_query_material} 的返回契约。
 *
 * <p>物料主数据是四个系统串联的主线（物料编码是全局主键），因此这里除了返回字段本身，
 * 还把三类「会影响跨系统关联」的事实显式化：
 * <ul>
 *   <li>双编码：同一物料存在第二个编码时只提示、不合并（T18 才做映射）；</li>
 *   <li>默认供应商：编码存在但名称为 NULL 时，只返回编码并标注，不用编码冒充名称；</li>
 *   <li>名称语言：只有中文或只有英文时标注缺失侧，不做机器翻译。</li>
 * </ul>
 */
public final class MaterialView {

    private MaterialView() {
    }

    /**
     * @param found   true 表示物料存在且查询成功
     * @param message found=false 时的人话说明
     */
    public record Result(boolean found, String materialCode, String message, Detail detail) {
    }

    /**
     * @param nameLanguage         ZH / EN / ZH_EN / UNKNOWN
     * @param missingNameLanguages 名称缺失的语言侧（如 ["EN"] 表示只有中文名），无缺失时为空数组
     * @param unit                 归一后的单位
     * @param unitRaw              源表单位原值
     * @param relatedCodes         同物料的其它编码候选（仅提示，不合并）
     */
    public record Detail(String materialCode, String materialName, String nameLanguage,
                         List<String> missingNameLanguages, String spec, String unit, String unitRaw,
                         boolean unitAliasApplied, String materialType, String status, String remark,
                         Supplier defaultSupplier, List<RelatedCode> relatedCodes,
                         List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues,
                         Source source) {
    }

    /**
     * 默认供应商。名称为 NULL 时 {@code supplierName=null}，禁止前端/模型拿编码冒充名称。
     */
    public record Supplier(String supplierCode, String supplierName, String category, String status,
                           List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues) {
    }

    /**
     * 关联编码。
     *
     * @param relation 关系类型：DUAL_CODE_CANDIDATE（同物料第二编码）
     */
    public record RelatedCode(String materialCode, String materialName, String relation, String note) {
    }

}
