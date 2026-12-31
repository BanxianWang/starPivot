package com.starpivot.mcp.wms.support;

import com.starpivot.mcp.wms.dal.Rows;
import com.starpivot.mcp.wms.dal.WmsReadOnlyRepository;
import com.starpivot.mcp.wms.dto.WmsCommonView.Quantity;
import com.starpivot.mcp.wms.dto.WmsCommonView.RegisteredIssue;
import com.starpivot.mcp.wms.dto.WmsCommonView.Source;
import com.starpivot.mcp.wms.dto.WmsCommonView.TimeField;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

/** 三个服务共用的小工具：批号归一、数量包装、脏数据映射、来源回显。 */
public final class WmsViews {

    private WmsViews() {
    }

    /**
     * 批号归一：只去首尾空白并统一大写，绝不补零、绝不改格式。
     *
     * <p>异形批号（2026-1116-001、LOT-26111801）必须原样可查，格式冲突留给 T18。
     */
    public static String normalizeBatchNo(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.toUpperCase(Locale.ROOT);
    }

    /**
     * 物料编码归一：只去首尾空白并统一大写。
     *
     * <p>与批号一致，不做前缀、模糊或名称匹配：物料级查询也只认完整编码。
     */
    public static String normalizeMaterialCode(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.toUpperCase(Locale.ROOT);
    }

    /**
     * 包装一个数量：别名与换算都显式化，原值与源单位永不改写。
     *
     * <p>value 为 NULL 时返回 missing=true 的条目，绝不补 0。
     */
    public static Quantity quantity(BigDecimal value, String unitRaw) {
        String unit = DataQuality.normalizeUnit(unitRaw);
        String unitText = unitRaw == null ? null : unitRaw.trim();
        boolean synonym = DataQuality.isUnitSynonym(unitText, unit);
        BigDecimal factor = DataQuality.conversionFactor(unitText);
        BigDecimal equivalent = null;
        String equivalentUnit = null;
        String note = null;
        if (factor != null && value != null) {
            equivalent = value.multiply(factor);
            equivalentUnit = "PCS";
            note = "源单位「" + unitText + "」按 1 千件 = 1000 PCS 提供等价值；原值与源单位保持不变，"
                    + "与其它批次汇总前必须先确认单位口径（WMS-D-012）。";
        }
        return new Quantity(value, unit, unitText, synonym, equivalent, equivalentUnit, note, value == null);
    }

    /** 时间字段包装，统一走 DataQuality 的口径。 */
    public static TimeField time(String raw) {
        return DataQuality.normalizeTime(raw);
    }

    /** 脏数据登记行 → 对外条目，字段原样、不翻译。 */
    public static RegisteredIssue toIssue(Rows.DirtyLogRow row) {
        return new RegisteredIssue(row.dirtyId(), row.tableName(), row.fieldName(), row.dirtyType(),
                row.rawValue(), row.expectedBehavior(), row.handlingTask());
    }

    /** 来源回显：库名、表清单、只读账号、取数时点。 */
    public static Source source(WmsReadOnlyRepository repository, List<String> tables) {
        return new Source("WMS", repository.describeSchema(), tables, repository.describeAccount(),
                OffsetDateTime.now(DataQuality.ZONE).toString());
    }

    /** 把 null 的字符串统一成 null 语义（空白也当缺失，但不改成空串返回）。 */
    public static String textOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw;
    }

}
