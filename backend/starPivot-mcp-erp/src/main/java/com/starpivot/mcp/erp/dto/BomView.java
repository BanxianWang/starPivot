package com.starpivot.mcp.erp.dto;

import java.math.BigDecimal;
import java.util.List;

import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.ErpCommonView.Source;
import com.starpivot.mcp.erp.dto.ErpCommonView.TimeField;

/**
 * {@code erp_query_bom} 的返回契约。
 *
 * <p>BOM 的核心风险是「拿错版本」：同一物料可能同时存在多个版本，只有按生效区间才能确定
 * 某一时点该用哪一版。因此本契约把「请求时点怎么解释」「每个版本在该时点是否生效」
 * 都显式返回，并且<b>多版本同时生效时返回全部并标 {@code ambiguous=true}</b>，
 * 绝不由本服务挑一个充当「当前 BOM」。
 */
public final class BomView {

    private BomView() {
    }

    /**
     * @param found   true 表示父项物料存在且查询成功（「没有 BOM」也是一种成功答案）
     * @param message found=false 时的人话说明（物料不存在 / 版本不存在 / 参数非法）
     */
    public record Result(boolean found, String materialCode, String message, Detail detail) {
    }

    /**
     * @param requestedAsOf     调用方传入的 as-of 原值
     * @param asOfInstant       实际参与比较的时点（ISO8601 带偏移）
     * @param asOfInterpretation 时点解释口径（date-only 取当日结束 / 裸时间按 +08:00 / 原偏移）
     * @param selectedBomId     过滤后唯一命中时给出，否则 null（不要拿 null 当「没有 BOM」）
     * @param ambiguous         是否多个版本同时命中，调用方必须让用户确认
     * @param selectionBasis    本次挑选依据的人话说明
     */
    public record Detail(String materialCode, String materialName, String spec, String materialUnit,
                         String materialStatus, String requestedVersion, String requestedAsOf,
                         String asOfInstant, String asOfInterpretation, String selectedBomId,
                         boolean ambiguous, String selectionBasis, List<Bom> boms,
                         List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues,
                         Source source) {
    }

    /**
     * 一个 BOM 版本。
     *
     * @param effectiveAtAsOf 版本在请求时点是否生效；未传 asOfDate 或区间无法解析时为 null（未知，不猜）
     * @param effectiveNow    版本在「现在」是否生效，供未传 asOfDate 时参考
     */
    public record Bom(String bomId, String version, String status, TimeField effectiveFrom,
                      TimeField effectiveTo, Boolean effectiveAtAsOf, Boolean effectiveNow, int itemCount,
                      List<Item> items, String remark, List<DataQualityWarning> warnings,
                      List<RegisteredIssue> registeredIssues) {
    }

    /**
     * 一个 BOM 子件。
     *
     * @param qtyPer                单位用量；源表为 NULL 时保持 null，禁止补 1
     * @param qtyUnitRaw            源表单位原值
     * @param qtyUnit               归一后单位
     * @param qtyUnitAliasApplied   是否发生单位别名归一
     * @param materialUnit          子件在物料主数据中的单位（用于发现 BOM 单位与主数据不一致）
     * @param unitMismatchWithMaterial BOM 单位（归一后）与主数据单位不一致
     * @param scrapRate             损耗率源值（erp_bom_item.scrap_rate），NULL 时保持 null
     * @param scrapRateUnit         损耗率单位。源表按百分数存储，固定为 "%"：1.000 表示 1%，0.000 表示无损耗
     * @param scrapRateNote         损耗率口径说明：含「需求 = 计划数 × 单位用量 × (1 + 损耗率/100)」与缺值时的下限提醒
     */
    public record Item(int itemNo, String componentCode, String componentName, String spec,
                       BigDecimal qtyPer, String qtyUnit, String qtyUnitRaw, boolean qtyUnitAliasApplied,
                       BigDecimal scrapRate, String scrapRateUnit, String scrapRateNote,
                       String materialUnit, boolean unitMismatchWithMaterial,
                       List<DataQualityWarning> warnings, List<RegisteredIssue> registeredIssues) {
    }

}
