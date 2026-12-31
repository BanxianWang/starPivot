package com.starpivot.mcp.erp.support;

import com.starpivot.mcp.erp.dto.ErpCommonView;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 时间、单位、名称语言与告警的公共口径。
 *
 * <p>本类只做四件事，且四件事都必须「看得见」：
 * <ol>
 *   <li><b>时间归一</b>：源表时间列是 varchar，既有 {@code 2026-11-18T09:20:00+08:00} 这种合规值，
 *       也有 {@code 2026-11-20 09:00:00} 这种裸时间。裸时间按工厂默认时区 Asia/Shanghai 补成
 *       带时区的 ISO8601，但**必须**把原值一并返回并置 {@code inferred=true}，绝不静默改写。</li>
 *   <li><b>单位归一</b>：{@code 件} 与 {@code PCS} 是同一计量单位的两种写法，归一到 {@code PCS}
 *       并保留原值；{@code 千件} 不是同义写法（相差 1000 倍），原样保留并告警。</li>
 *   <li><b>名称语言判定</b>：中英混排是 ERP 主数据的常态，只有单侧语言时只标注缺失，
 *       不做机器翻译。</li>
 *   <li><b>告警构造</b>：三个工具共用同一个 {@link ErpCommonView.DataQualityWarning} 契约，
 *       保证错误码词表一致。</li>
 * </ol>
 *
 * <p>告警码词表（三个工具共用，出现新码必须同步改这里）：
 * <ul>
 *   <li>{@code MISSING_VALUE}：源系统该字段为 NULL，返回值保持 null，不补 0 / 不补 1 / 不补默认值</li>
 *   <li>{@code NAIVE_TIMEZONE}：时间原值不带时区，已按 +08:00 推断，原值回填在 rawValue</li>
 *   <li>{@code TIME_UNPARSEABLE}：时间原值既非 ISO8601 也非裸时间，原样返回且无法参与比较</li>
 *   <li>{@code UNIT_SYNONYM}：单位写法与归一值不同（件→PCS），数量未换算</li>
 *   <li>{@code UNIT_MIXED}：同一聚合里出现多种单位，合计不可相加</li>
 *   <li>{@code UNIT_MISMATCH_WITH_MASTER}：BOM 子件单位与物料主数据单位不一致</li>
 *   <li>{@code DUAL_CODE}：同一物料存在两个编码，禁止择一，交主数据映射</li>
 *   <li>{@code ZH_EN_MIXED}：名称只有中文或只有英文，仅标注缺失侧</li>
 *   <li>{@code SUPPLIER_NAME_MISSING}：默认供应商编码存在但名称为 NULL，禁止用编码冒充名称</li>
 *   <li>{@code STATUS_PENDING}：状态值属于未确认集合（PENDING / PENDING_REVIEW 等），原样返回</li>
 *   <li>{@code STATUS_OBSOLETE}：BOM 版本已标记 OBSOLETE，引用前必须说明失效</li>
 *   <li>{@code CURRENCY_ALIAS}：币种写法是别名（RMB→CNY），未做汇率换算</li>
 *   <li>{@code ROW_DELIVERY_DATE_MISSING}：行交期缺失，且**没有**继承订单头交期</li>
 *   <li>{@code ORPHAN_REFERENCE}：引用的主数据不存在（客户 / 供应商 / 物料 / BOM 子件）</li>
 *   <li>{@code NO_BOM_DEFINED}：物料存在但没有任何 BOM 版本</li>
 *   <li>{@code NO_VERSION_EFFECTIVE}：请求的时点上没有任何版本生效</li>
 *   <li>{@code VERSION_NOT_EFFECTIVE}：显式指定的版本在该时点不生效</li>
 *   <li>{@code MULTIPLE_VERSIONS_AVAILABLE}：物料存在多个版本，未指定版本时全部返回并标 ambiguous</li>
 *   <li>{@code MULTIPLE_VERSIONS_EFFECTIVE}：同一时点有多个版本同时生效，存在数据冲突</li>
 *   <li>{@code AMOUNT_RESTRICTED_NOT_ENFORCED}：金额字段按角色裁剪尚未实现（T26），本层原样返回</li>
 * </ul>
 *
 * <p>所有归一都遵守一条底线：<b>归一是为了能比较，不是为了把缺失补成有效值</b>。
 * NULL 仍然是 NULL，未记录仍然是未记录。
 */
public final class DataQuality {

    /** 工厂默认时区。源表裸时间、展示时间、{@code retrievedAt} 一律用它。 */
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Set<String> PIECE_UNIT_SYNONYMS = Set.of("件", "个", "pcs", "PCS");

    /** 未确认状态集合：命中即原样返回并告警，不映射成 ACTIVE / CONFIRMED。 */
    private static final Set<String> PENDING_STATUSES = Set.of(
            "PENDING", "PENDING_REVIEW", "PENDING_APPROVAL", "PENDING_DISPATCH", "待确认", "待复核", "待定");

    private static final Set<String> OBSOLETE_STATUSES = Set.of("OBSOLETE", "INACTIVE", "已失效");

    private static final Pattern DATE_ONLY = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    private DataQuality() {
    }

    // ------------------------------------------------------------------ 时间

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

    // ------------------------------------------------- BOM 的 as-of 日期解释

    /**
     * {@code asOfDate} 参数的解析结果。
     *
     * @param raw            调用方原值
     * @param instant        用于比较的时点
     * @param interpretation 解释口径，必须原样回给调用方，避免「按哪天算」被猜
     */
    public record AsOf(String raw, OffsetDateTime instant, String interpretation) {
    }

    /**
     * 解析 BOM 查询的 as-of 日期。
     *
     * <p>三种写法：
     * <ul>
     *   <li>{@code 2026-09-15}（date-only）→ 当日 {@code 23:59:59.999 +08:00}，即「按这天结束时点算」，
     *       这样 {@code 2026-09-30} 仍落在 V1 的有效期内（V1 effective_to = 2026-09-30T23:59:59+08:00）；</li>
     *   <li>{@code 2026-09-15 10:00:00}（裸时间）→ 按 +08:00 解释；</li>
     *   <li>{@code 2026-09-15T10:00:00+08:00} / {@code ...Z} → 按原偏移解释。</li>
     * </ul>
     *
     * @throws IllegalArgumentException 参数无法解析时抛出，由工具层转成 found=false 的可读提示
     */
    public static AsOf parseAsOf(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (DATE_ONLY.matcher(text).matches()) {
            LocalDate date = LocalDate.parse(text);
            OffsetDateTime instant = date.atTime(23, 59, 59, 999_000_000).atZone(ZONE).toOffsetDateTime();
            return new AsOf(text, instant,
                    "date-only 按当日 23:59:59.999 +08:00 解释（取整日结束，使当日仍在有效期内）");
        }
        try {
            OffsetDateTime parsed = OffsetDateTime.parse(text);
            return new AsOf(text, parsed, "原值自带偏移，按该偏移解释");
        } catch (DateTimeParseException ignored) {
            // 继续尝试裸时间
        }
        try {
            LocalDateTime local = LocalDateTime.parse(text.replace(' ', 'T'));
            return new AsOf(text, local.atZone(ZONE).toOffsetDateTime(),
                    "裸时间按工厂默认时区 +08:00 解释");
        } catch (DateTimeParseException ignored) {
            throw new IllegalArgumentException("asOfDate 无法解析为日期或时间：\"" + text
                    + "\"。接受 YYYY-MM-DD、YYYY-MM-DDTHH:mm:ss+08:00 或 YYYY-MM-DD HH:mm:ss。");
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

    // ------------------------------------------------------------------ 单位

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
        List<String> distinct = distinctUnits(units);
        return distinct.size() == 1 ? distinct.get(0) : null;
    }

    /** 去重后的单位清单，保持首次出现顺序。 */
    public static List<String> distinctUnits(List<String> units) {
        Set<String> distinct = new LinkedHashSet<>();
        units.stream().filter(u -> u != null && !u.isBlank()).forEach(distinct::add);
        return List.copyOf(distinct);
    }

    // ------------------------------------------------------------------ 名称

    /** 名称语言判定结果：ZH / EN / ZH_EN / UNKNOWN（null 或空串）。 */
    public static String nameLanguage(String name) {
        if (name == null || name.isBlank()) {
            return "UNKNOWN";
        }
        boolean zh = containsChinese(name);
        boolean en = containsLatinLetter(name);
        if (zh && en) {
            return "ZH_EN";
        }
        if (zh) {
            return "ZH";
        }
        return en ? "EN" : "UNKNOWN";
    }

    /** 是否含中日韩统一表意文字（这里只用于中文名判定）。 */
    public static boolean containsChinese(String text) {
        return text.codePoints().anyMatch(cp ->
                (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF));
    }

    /** 是否含拉丁字母（英文名判定）。 */
    public static boolean containsLatinLetter(String text) {
        return text.codePoints().anyMatch(cp -> (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z'));
    }

    // ------------------------------------------------------------------ 版本

    /**
     * BOM 版本号归一：{@code V2 / v2 / 2} 一律归一为 {@code V2}。
     *
     * <p>只接受「V + 数字」这一种形态，不做语义猜测（不把 {@code NEW} 当成 V3，也不按版本号排序）。
     *
     * @throws IllegalArgumentException 形态不合法时抛出，由工具层转成 found=false 的可读提示
     */
    public static String normalizeVersion(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        String digits = text.toUpperCase(Locale.ROOT).startsWith("V") ? text.substring(1) : text;
        if (!digits.matches("\\d+")) {
            throw new IllegalArgumentException("版本号只接受 V1 / V2 这种写法（字母 V 可省略），实际收到「"
                    + text + "」。不传版本则返回该物料的全部版本。");
        }
        return "V" + digits;
    }

    // ------------------------------------------------------------------ 状态

    /** 状态值是否属于「未确认」集合（PENDING / PENDING_REVIEW / 待复核 …）。 */
    public static boolean isPendingStatus(String status) {
        if (status == null) {
            return false;
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        return PENDING_STATUSES.contains(upper) || PENDING_STATUSES.contains(status.trim());
    }

    /** 状态值是否表示已失效（BOM 版本引用前必须说明）。 */
    public static boolean isObsoleteStatus(String status) {
        if (status == null) {
            return false;
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        return OBSOLETE_STATUSES.contains(upper) || OBSOLETE_STATUSES.contains(status.trim());
    }

    // ------------------------------------------------------------------ 告警

    /** 三个工具共用的告警构造器，错误码词表见类注释。 */
    public static ErpCommonView.DataQualityWarning warn(String code, String field, String detail) {
        return new ErpCommonView.DataQualityWarning(code, field, detail);
    }

}
