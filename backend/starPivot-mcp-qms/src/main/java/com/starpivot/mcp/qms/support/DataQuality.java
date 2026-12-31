package com.starpivot.mcp.qms.support;

import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.TimeField;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * QMS 数据质量口径：把「源表里的可疑写法」翻译成显式提示，而不是替调用方修数据。
 *
 * <p>错误码词表（新增必须补这里）：
 * <ul>
 *   <li>{@code MISSING_VALUE} 源值为 NULL，禁止推算/补默认值；</li>
 *   <li>{@code NAIVE_TIMEZONE} 时间无时区，按 +08:00 解释并标 inferred，原值不改写；</li>
 *   <li>{@code TIME_UNPARSEABLE} 时间无法解析；</li>
 *   <li>{@code DATE_INVERSION} 时间倒挂（如 NCR 关闭早于开具，QMS-D-016）；</li>
 *   <li>{@code UNIT_SYNONYM} 单位只是别名（件→PCS、米→M）；</li>
 *   <li>{@code UNIT_CONVERSION} 单位必须换算才能比对（千件→1000 PCS），原值保留；</li>
 *   <li>{@code UNIT_MIXED} 同一次汇总内多单位，数量不可相加；</li>
 *   <li>{@code STATUS_DOUBTFUL} 判定值可疑（「待定」归一 PENDING，原值保留，QMS-D-007）；</li>
 *   <li>{@code INVALID_ENUM} 枚举越界（「特采」「NG」），原样返回，禁止映射成合法值（QMS-D-010/014）；</li>
 *   <li>{@code ZH_EN_MIXED} 字段中英混排或纯英文（备注、责任部门），原样返回不翻译（QMS-D-005/019）；</li>
 *   <li>{@code ORPHAN_REFERENCE} 引用记录在本系统不存在；</li>
 *   <li>{@code DISPOSITION_MISMATCH} 同一不良与其关联 NCR 的处置意见不一致（QMS-D-015 / CFL-011 同源），并列不裁决；</li>
 *   <li>{@code QTY_MISMATCH} 同一事实两个来源数量不一致（已登记 CFL-012），并列不裁决；</li>
 *   <li>{@code STATUS_CONFLICT} 同一事实状态互相矛盾（NCR OPEN vs CAPA CLOSED，CFL-014）；</li>
 *   <li>{@code INSPECTION_NO_OUT_OF_CONTRACT} 检验单号不在 qms_key_contract 契约内或 present=0；</li>
 *   <li>{@code CONFLICT_REGISTERED} 本次查询命中 qms_conflict_catalog 的 FR-15 样本，须并列呈现。</li>
 * </ul>
 */
public final class DataQuality {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Pattern DATE_ONLY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /** 判定结论枚举；「待定」归一为 PENDING，但原值保留。 */
    private static final Set<String> JUDGMENTS = Set.of("PASS", "FAIL", "CONCESSION", "PENDING");

    /** 检验项目判定枚举；NG 是登记在案的越界值（QMS-D-010），不得映射成 FAIL。 */
    private static final Set<String> ITEM_RESULTS = Set.of("PASS", "FAIL", "PENDING", "NA");

    /** 制程不良处置枚举；「特采」是登记在案的越界值（QMS-D-014），不得映射成让步接收。 */
    private static final Set<String> DEFECT_DISPOSITIONS = Set.of("报废", "返工", "让步接收", "PENDING");

    /** 不合格品单处置枚举（比不良多了「退货」）。 */
    private static final Set<String> NCR_DISPOSITIONS = Set.of("退货", "返工", "让步接收", "报废", "PENDING");

    /** 单据状态枚举（NCR / CAPA 共用）。 */
    private static final Set<String> STATUSES = Set.of("OPEN", "PENDING", "CLOSED");

    private DataQuality() {
    }

    // ------------------------------------------------------------------ 时间

    /**
     * 归一一个时间字段。
     *
     * <p>规则：带偏移的 ISO8601 原样通过；裸时间（{@code 2026-11-11 09:20:00}）按 +08:00 解释并标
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

    /** 结束时间早于开始时间（两个时间都能解析时才判断）。 */
    public static boolean isBefore(String earlierRaw, String laterRaw) {
        OffsetDateTime a = parseTime(earlierRaw);
        OffsetDateTime b = parseTime(laterRaw);
        return a != null && b != null && a.isBefore(b);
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
     * <p>只在需要与 PCS 口径核对时使用，数量原值永远保留（QC-2026-0041..0044 的 1.200 千件）。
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

    // ------------------------------------------------------------------ 枚举

    /** 判定结论：待定 → PENDING（保留原值）；英文大写。 */
    public static String normalizeJudgment(String raw) {
        return normalizeCnPending(raw);
    }

    public static boolean isKnownJudgment(String normalized) {
        return normalized != null && JUDGMENTS.contains(normalized);
    }

    /** 检验项目判定：待定 → PENDING；NG 不在枚举内，不映射成 FAIL。 */
    public static String normalizeItemResult(String raw) {
        return normalizeCnPending(raw);
    }

    public static boolean isKnownItemResult(String normalized) {
        return normalized != null && ITEM_RESULTS.contains(normalized);
    }

    /** 不良处置：待定 → PENDING；「特采」不在枚举内，不映射成让步接收。 */
    public static String normalizeDefectDisposition(String raw) {
        return normalizeCnPending(raw);
    }

    public static boolean isKnownDefectDisposition(String normalized) {
        return normalized != null && DEFECT_DISPOSITIONS.contains(normalized);
    }

    /** 不合格品单处置：待定 → PENDING；比不良多「退货」。 */
    public static String normalizeNcrDisposition(String raw) {
        return normalizeCnPending(raw);
    }

    public static boolean isKnownNcrDisposition(String normalized) {
        return normalized != null && NCR_DISPOSITIONS.contains(normalized);
    }

    /** NCR / CAPA 状态：英文大写，不把「待定」映射成 PENDING（状态没有待定语义）。 */
    public static String normalizeStatus(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.toUpperCase(Locale.ROOT);
    }

    public static boolean isKnownStatus(String normalized) {
        return normalized != null && STATUSES.contains(normalized);
    }

    private static String normalizeCnPending(String raw) {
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

    // ------------------------------------------------------------------ 语言

    public static boolean containsChinese(String text) {
        return text != null && text.codePoints().anyMatch(cp ->
                (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF));
    }

    public static boolean containsLatinLetter(String text) {
        return text != null && text.codePoints().anyMatch(cp ->
                (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z'));
    }

    /** 字段语言：ZH / EN / ZH_EN / UNKNOWN。英文原样返回，不翻译（QMS-D-005/019）。 */
    public static String language(String text) {
        if (text == null || text.isBlank()) {
            return "UNKNOWN";
        }
        boolean zh = containsChinese(text);
        boolean en = containsLatinLetter(text);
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
    public static BigDecimal sumQuantity(List<BigDecimal> values) {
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
