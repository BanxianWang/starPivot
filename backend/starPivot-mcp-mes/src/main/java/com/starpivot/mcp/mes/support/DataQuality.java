package com.starpivot.mcp.mes.support;

import com.starpivot.mcp.mes.dto.WorkOrderView;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 时间、单位与告警的公共口径。
 *
 * <p>本类只做三件事，且三件事都必须「看得见」：
 * <ol>
 *   <li><b>时间归一</b>：源表时间列是 varchar，既有 {@code 2026-11-18T09:20:00+08:00} 这种合规值，
 *       也有 {@code 2026-11-18 09:20:00} 这种裸时间。裸时间按工厂默认时区 Asia/Shanghai 补成
 *       带时区的 ISO8601，但**必须**把原值一并返回并置 {@code inferred=true}，绝不静默改写。</li>
 *   <li><b>单位归一</b>：{@code 件} 与 {@code PCS} 是同一计量单位的两种写法，归一到 {@code PCS}
 *       并保留原值；{@code 千件} 不是同义写法（相差 1000 倍），原样保留并告警。</li>
 *   <li><b>告警构造</b>：与 get_work_order 共用同一个 {@link WorkOrderView.DataQualityWarning} 契约，
 *       保证四个工具的错误码词表一致。</li>
 * </ol>
 *
 * <p>所有归一都遵守一条底线：<b>归一是为了能比较，不是为了把缺失补成有效值</b>。
 * NULL 仍然是 NULL，未记录仍然是未记录。
 */
public final class DataQuality {

    /** 工厂默认时区。源表裸时间、展示时间、{@code retrievedAt} 一律用它。 */
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Set<String> PIECE_UNIT_SYNONYMS = Set.of("件", "个", "pcs", "PCS");

    private DataQuality() {
    }

    /**
     * 一次时间归一的完整结果。
     *
     * @param value       归一后的值：能判定时区时一定是带偏移的 ISO8601；无法解析时为原值
     * @param rawValue    源表原值，仅当本值由裸时间推断得出（{@code inferred=true}）时非 null
     * @param inferred    是否由裸时间补时区推断而来
     * @param unparseable 原值能否被解析为时间（false 表示连裸时间都解析不了，{@code value} 即原值）
     */
    public record TimeValue(String value, String rawValue, boolean inferred, boolean unparseable) {

        public boolean missing() {
            return value == null;
        }
    }

    /**
     * 把源表时间归一为带时区的 ISO8601。
     *
     * <p>三种结局：① 原值已带偏移 → 原样返回、{@code inferred=false}；
     * ② 裸时间 → 补 {@code +08:00}、{@code inferred=true} 且回填 {@code rawValue}；
     * ③ 解析不了 → 原样返回、{@code unparseable=true}。缺失返回全 null，不补当前时间。
     */
    public static TimeValue normalizeTime(String raw) {
        if (raw == null) {
            return new TimeValue(null, null, false, false);
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return new TimeValue(null, null, false, false);
        }
        try {
            return new TimeValue(OffsetDateTime.parse(text).toString(), null, false, false);
        } catch (DateTimeParseException ignored) {
            // 继续尝试无时区格式
        }
        try {
            LocalDateTime local = LocalDateTime.parse(text.replace(' ', 'T'));
            return new TimeValue(local.atZone(ZONE).toOffsetDateTime().toString(), text, true, false);
        } catch (DateTimeParseException ignored) {
            return new TimeValue(text, text, false, true);
        }
    }

    /**
     * 原值是否自带时区偏移（{@code +08:00} / {@code Z}）。这是判定「裸时间」的唯一依据——
     * 不能用「能不能解析」来判断，因为解析器会把裸时间按工厂时区兜底解释。
     */
    public static boolean hasExplicitOffset(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return false;
        }
        try {
            OffsetDateTime.parse(value);
            return true;
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    /** 解析带时区或裸时间；裸时间按 {@link #ZONE} 解释。无法解析返回 null（不猜）。 */
    public static OffsetDateTime parseTime(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException ignored) {
            // 继续尝试无时区格式
        }
        try {
            return LocalDateTime.parse(value.replace(' ', 'T')).atZone(ZONE).toOffsetDateTime();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /** 能解析就按时刻比，解析不了退回字符串比较；原值原样返回，不重写格式。 */
    public static int compareTime(String a, String b) {
        OffsetDateTime ta = parseTime(a);
        OffsetDateTime tb = parseTime(b);
        if (ta != null && tb != null) {
            return ta.compareTo(tb);
        }
        return a.compareTo(b);
    }

    /**
     * 计量单位归一：{@code 件 / 个 / pcs} 归一到 {@code PCS}，其它单位原样返回。
     * 缺失返回 null（不返回空串）。
     */
    public static String normalizeUnit(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        return PIECE_UNIT_SYNONYMS.contains(text) ? "PCS" : text;
    }

    /** 原值是否属于「同义不同写法」——即归一前后字符串不同但语义相同。 */
    public static boolean isUnitSynonym(String raw, String normalized) {
        return raw != null && normalized != null
                && !raw.trim().equals(normalized)
                && PIECE_UNIT_SYNONYMS.contains(raw.trim());
    }

    /** 全部为 NULL 时返回 null（不返回 0）。部分为 NULL 时只累加非空值。 */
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

    /** 只有一个去重后的单位时返回它，否则返回 null（多单位不可相加）。 */
    public static String singleUnit(List<String> units) {
        Set<String> distinct = new LinkedHashSet<>();
        units.stream().filter(u -> u != null && !u.isBlank()).forEach(distinct::add);
        return distinct.size() == 1 ? distinct.iterator().next() : null;
    }

    /** 与 get_work_order 共用的告警构造器，错误码词表四个工具一致。 */
    public static WorkOrderView.DataQualityWarning warn(String code, String field, String detail) {
        return new WorkOrderView.DataQualityWarning(code, field, detail);
    }

    /** 状态值是否属于「未确认」集合（PENDING / 待确认）。 */
    public static boolean isPendingStatus(String status) {
        if (status == null) {
            return false;
        }
        String upper = status.toUpperCase(Locale.ROOT);
        return "PENDING".equals(upper) || "待确认".equals(status.trim());
    }
}
