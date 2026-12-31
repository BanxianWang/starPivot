package com.starpivot.mcp.wms.support;

import com.starpivot.mcp.wms.dto.WmsCommonView.DataQualityWarning;
import com.starpivot.mcp.wms.dto.WmsCommonView.TimeField;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * WMS 数据质量口径：把「源表里的可疑写法」翻译成显式提示，而不是替调用方修数据。
 *
 * <p>错误码词表（新增必须补这里）：
 * <ul>
 *   <li>{@code MISSING_VALUE} 源值为 NULL，禁止推算/补零；</li>
 *   <li>{@code NAIVE_TIMEZONE} 时间无时区，按 +08:00 解释并标 inferred，原值不改写；</li>
 *   <li>{@code TIME_UNPARSEABLE} 时间无法解析；</li>
 *   <li>{@code TIME_INVERSION} 同批次出库时间早于入库时间；</li>
 *   <li>{@code UNIT_SYNONYM} 单位只是别名（件→PCS、米→M）；</li>
 *   <li>{@code UNIT_CONVERSION} 单位必须换算才能比对（千件→1000 PCS），原值保留；</li>
 *   <li>{@code UNIT_MIXED} 同批多单位，数量不可相加；</li>
 *   <li>{@code STATUS_DOUBTFUL} 状态值不在枚举内（待定/待确认/待审）；</li>
 *   <li>{@code INVALID_ENUM} 单据类型或方向越界（ADJUST 等）；</li>
 *   <li>{@code DUPLICATE_STOCK_ROW} 同批多条库存记录，必须按库位分条返回；</li>
 *   <li>{@code ORPHAN_REFERENCE} 引用的批次/单号在本系统不存在；</li>
 *   <li>{@code QTY_MISMATCH} 库存表与履历汇总不一致，以履历为准，不自动改写；</li>
 *   <li>{@code QC_INSPECTION_CONFLICT} 检验结论与在检数量互相矛盾；</li>
 *   <li>{@code FREEZE_STOCK_CONFLICT} 冻结记录与库存冻结量互相矛盾；</li>
 *   <li>{@code INSPECTION_NO_OUT_OF_CONTRACT} 检验号不在 wms_key_contract 的 30 个契约号内；</li>
 *   <li>{@code DATE_INVERSION} 生产日期晚于收货日期等日期倒挂，两原值并列标注；</li>
 *   <li>{@code TRUNCATED_RESULT} 明细被 limit 截断，汇总结论只覆盖返回部分。</li>
 * </ul>
 */
public final class DataQuality {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Pattern DATE_ONLY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private static final Set<String> INSPECTION_STATES =
            Set.of("PASS", "FAIL", "CONCESSION", "PENDING", "NOT_INSPECTED");

    private static final Set<String> STOCK_STATUSES =
            Set.of("AVAILABLE", "DEPLETED", "FROZEN", "PARTIAL_FROZEN", "QC_HOLD", "PARTIAL_QC_HOLD");

    private static final Set<String> FREEZE_STATUSES =
            Set.of("ACTIVE", "PENDING_REVIEW", "RELEASED");

    /** WMS 侧认可的履历单据类型；ADJUST 是登记在案的越界值（WMS-D-039），不得映射成 RETURN_IN。 */
    private static final Set<String> DOC_TYPES =
            Set.of("OPENING_BALANCE", "WO_ISSUE", "PURCHASE_RECEIPT", "PRODUCTION_RECEIPT", "RETURN_IN");

    private DataQuality() {
    }

    // ------------------------------------------------------------------ 时间

    /**
     * 归一一个时间字段。
     *
     * <p>规则：带偏移的 ISO8601 原样通过；裸时间（{@code 2026-11-20 08:00:00}）按 +08:00 解释并标
     * {@code inferred=true}；日期串按当日 00:00 +08:00 解释；NULL 返回 missing=true；解析失败返回
     * unparseable=true 并保留原串。无论哪种情况都不改写原值。
     */
    public static TimeField normalizeTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return new TimeField(null, raw, false, false, true);
        }
        String text = raw.trim();
        if (DATE_ONLY.matcher(text).matches()) {
            return new TimeField(text, text, true, false, false);
        }
        try {
            OffsetDateTime.parse(text);
            return new TimeField(text, text, false, false, false);
        } catch (DateTimeParseException ignored) {
            // 继续尝试裸时间
        }
        try {
            LocalDateTime.parse(text.replace(' ', 'T'));
            return new TimeField(text, text, true, false, false);
        } catch (DateTimeParseException ignored) {
            return new TimeField(text, text, false, true, false);
        }
    }

    /** 解析为时刻；按以上口径解释裸时间，无法解析返回 null。 */
    public static OffsetDateTime parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        if (DATE_ONLY.matcher(text).matches()) {
            return LocalDate.parse(text).atStartOfDay(ZONE).toOffsetDateTime();
        }
        try {
            return OffsetDateTime.parse(text);
        } catch (DateTimeParseException ignored) {
            // 继续尝试裸时间
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T')).atZone(ZONE).toOffsetDateTime();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 单位

    /** 单位归一：件/个/pcs/pc → PCS，米/m → M，其余去空白后大写原样返回；NULL 返回 null。 */
    public static String normalizeUnit(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.equals("件") || lower.equals("个") || lower.equals("pcs") || lower.equals("pc")) {
            return "PCS";
        }
        if (lower.equals("米") || lower.equals("m")) {
            return "M";
        }
        return text.toUpperCase(Locale.ROOT);
    }

    /** 源单位是否只是别名写法（件/米/大小写差异），不涉及数量换算。 */
    public static boolean isUnitSynonym(String raw, String normalized) {
        if (raw == null || normalized == null) {
            return false;
        }
        String text = raw.trim();
        if (text.isEmpty() || text.equals(normalized)) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        boolean alias = lower.equals("件") || lower.equals("个") || lower.equals("pcs") || lower.equals("pc")
                || lower.equals("米") || lower.equals("m");
        return alias || text.equalsIgnoreCase(normalized);
    }

    /**
     * 必须换算的单位系数：千件 → 1000（PCS）。其它单位返回 null。
     *
     * <p>只在需要与 PCS 口径核对时使用，数量原值永远保留（WMS-D-012）。
     */
    public static BigDecimal conversionFactor(String unitRaw) {
        if (unitRaw == null) {
            return null;
        }
        String text = unitRaw.trim().toLowerCase(Locale.ROOT);
        if (text.equals("千件") || text.equals("千个") || text.equals("kpcs")) {
            return new BigDecimal("1000");
        }
        return null;
    }

    // ------------------------------------------------------------------ 状态

    /** 检验结论归一：待定 → PENDING（保留原值），英文原样大写。 */
    public static String normalizeInspectionState(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.equals("待定")) {
            return "PENDING";
        }
        return text.toUpperCase(Locale.ROOT);
    }

    public static boolean isKnownInspectionState(String normalized) {
        return normalized != null && INSPECTION_STATES.contains(normalized);
    }

    /** 库存状态归一：待确认 → PENDING_CONFIRMATION（保留原值）。 */
    public static String normalizeStockStatus(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.equals("待确认")) {
            return "PENDING_CONFIRMATION";
        }
        return text.toUpperCase(Locale.ROOT);
    }

    public static boolean isKnownStockStatus(String normalized) {
        return normalized != null && STOCK_STATUSES.contains(normalized);
    }

    /** 冻结状态归一：待审 → PENDING_REVIEW。
     *
     * <p>ACTIVE（有效）与 PENDING_REVIEW（待审但冻结仍然生效）都占库存；RELEASED 已解冻。
     */
    public static String normalizeFreezeStatus(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.equals("待审")) {
            return "PENDING_REVIEW";
        }
        return text.toUpperCase(Locale.ROOT);
    }

    public static boolean isKnownFreezeStatus(String normalized) {
        return normalized != null && FREEZE_STATUSES.contains(normalized);
    }

    /** 冻结是否仍然生效（ACTIVE 或 PENDING_REVIEW）。RELEASED 返回 false。 */
    public static boolean isEffectiveFreeze(String normalized) {
        return "ACTIVE".equals(normalized) || "PENDING_REVIEW".equals(normalized);
    }

    /** 是否计入 ACTIVE 统计（PENDING_REVIEW 不计入 ACTIVE，但冻结仍然生效）。 */
    public static boolean isActiveFreeze(String normalized) {
        return "ACTIVE".equals(normalized);
    }

    /** 单据类型是否在 WMS 枚举内；ADJUST 属于登记在案的越界值（WMS-D-039）。 */
    public static boolean isKnownDocType(String raw) {
        return raw != null && DOC_TYPES.contains(raw.trim().toUpperCase(Locale.ROOT));
    }

    /** 方向只接受 IN / OUT。 */
    public static boolean isKnownDirection(String raw) {
        if (raw == null) {
            return false;
        }
        String text = raw.trim().toUpperCase(Locale.ROOT);
        return text.equals("IN") || text.equals("OUT");
    }

    // ------------------------------------------------------------------ 语言

    public static boolean containsChinese(String text) {
        return text != null && text.codePoints().anyMatch(cp ->
                (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF));
    }

    public static boolean containsLatinLetter(String text) {
        return text != null && text.codePoints().anyMatch(cp ->
                (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z'));
    }

    /** 冻结原因语言：ZH / EN / ZH_EN / UNKNOWN。英文原因原样返回，不翻译（WMS-D-014/015）。 */
    public static String reasonLanguage(String reason) {
        if (reason == null || reason.isBlank()) {
            return "UNKNOWN";
        }
        boolean zh = containsChinese(reason);
        boolean en = containsLatinLetter(reason);
        if (zh && en) {
            return "ZH_EN";
        }
        if (zh) {
            return "ZH";
        }
        return en ? "EN" : "UNKNOWN";
    }

    // ------------------------------------------------------------------ 求和

    /** 全部为 NULL 时返回 null（不返回 0）；部分为 NULL 时只累加非空值。 */
    public static BigDecimal sumQuantity(java.util.List<BigDecimal> values) {
        BigDecimal total = null;
        for (BigDecimal value : values) {
            if (value == null) {
                continue;
            }
            total = total == null ? value : total.add(value);
        }
        return total;
    }

    /** 三个工具共用的告警构造器。 */
    public static DataQualityWarning warn(String code, String field, String detail) {
        return new DataQualityWarning(code, field, detail);
    }

}
