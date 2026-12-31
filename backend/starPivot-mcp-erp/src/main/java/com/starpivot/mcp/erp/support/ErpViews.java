package com.starpivot.mcp.erp.support;

import com.starpivot.mcp.erp.dal.ErpReadOnlyRepository;
import com.starpivot.mcp.erp.dal.Rows;
import com.starpivot.mcp.erp.dto.ErpCommonView.DataQualityWarning;
import com.starpivot.mcp.erp.dto.ErpCommonView.RegisteredIssue;
import com.starpivot.mcp.erp.dto.ErpCommonView.Source;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.starpivot.mcp.erp.support.DataQuality.warn;

/**
 * service 层共用的小工具：编码归一、脏数据行转 DTO、来源标注、几类标准告警。
 *
 * <p>放这里而不是各个 service 里各写一遍，是为了让三个工具对同一类问题给出<b>同一句话</b>：
 * 告警文案不一致，下游 Verifier 就无法按码表做断言。
 */
public final class ErpViews {

    private ErpViews() {
    }

    /**
     * 编码归一：去首尾空白 + 转大写。
     *
     * <p>ERP 的物料编码、订单号在源表里都是大写；只统一大小写，不做任何形态变换
     * （不去前缀、不补零、不把 SA-1102A 截成 SA-1102）。空值返回 null，由调用方给出可读提示。
     */
    public static String normalizeCode(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        return text.isEmpty() ? null : text.toUpperCase(Locale.ROOT);
    }

    /** 脏数据行 → 对外 DTO，字段一一对应，不改写数据方口径。 */
    public static RegisteredIssue toIssue(Rows.DirtyLogRow row) {
        return new RegisteredIssue(row.dirtyId(), row.tableName(), row.fieldName(), row.dirtyType(),
                row.rawValue(), row.expectedBehavior(), row.handlingTask());
    }

    /** 构造来源标注；{@code retrievedAt} 用工厂时区。 */
    public static Source source(ErpReadOnlyRepository repository, List<String> tables) {
        return new Source("ERP", repository.describeSchema(), tables, repository.describeAccount(),
                OffsetDateTime.now(DataQuality.ZONE).toString());
    }

    /**
     * 时间字段的三种告警：缺失 / 无法解析 / 裸时间推断。
     *
     * @param field 源表列名（带表名，如 {@code erp_sales_order.order_date}）
     */
    public static void addTimeWarning(List<DataQualityWarning> warnings, String field, DataQuality.TimeValue time) {
        if (time.missing()) {
            warnings.add(warn("MISSING_VALUE", field,
                    "源表该时间为 NULL：返回 null，不用下单日、当前时间或固定天数推算。"));
            return;
        }
        if (time.unparseable()) {
            warnings.add(warn("TIME_UNPARSEABLE", field,
                    "源值「" + time.rawValue() + "」既不是 ISO8601 也不是裸时间：原样返回，无法参与时间比较。"));
            return;
        }
        if (time.inferred()) {
            warnings.add(warn("NAIVE_TIMEZONE", field,
                    "源值「" + time.rawValue() + "」不带时区，已按工厂默认 +08:00 推断为 " + time.value()
                            + "；rawValue 保留原值，不得静默改写。"));
        }
    }

    /** 状态字段告警：缺失与「未确认集合」分开说，后者禁止映射成已确认。 */
    public static void addStatusWarning(List<DataQualityWarning> warnings, String field, String status) {
        if (status == null || status.isBlank()) {
            warnings.add(warn("MISSING_VALUE", field, "源表状态为 NULL：返回 null，不推断为 ACTIVE 或已确认。"));
            return;
        }
        if (DataQuality.isPendingStatus(status)) {
            warnings.add(warn("STATUS_PENDING", field,
                    "状态值「" + status + "」属于未确认集合：原样返回，不得推断为 ACTIVE / CONFIRMED / 已完成。"));
        }
    }

    /** 名称语言告警：只有中文或只有英文时标注缺失侧，不做机器翻译。 */
    public static void addNameLanguageWarning(List<DataQualityWarning> warnings, String field, String name) {
        if (name == null || name.isBlank()) {
            warnings.add(warn("MISSING_VALUE", field, "名称为 NULL：返回 null，禁止用编码代替名称。"));
            return;
        }
        String language = DataQuality.nameLanguage(name);
        if ("ZH".equals(language)) {
            warnings.add(warn("ZH_EN_MIXED", field, "名称只有中文、缺英文名：原样返回，不做机器翻译。"));
        } else if ("EN".equals(language)) {
            warnings.add(warn("ZH_EN_MIXED", field, "名称只有英文、缺中文名：原样返回，不做机器翻译。"));
        }
    }

    /** 名称缺失的语言侧：只有中文 → [EN]，只有英文 → [ZH]，双语或未知 → []。 */
    public static List<String> missingNameLanguages(String name) {
        List<String> missing = new ArrayList<>();
        String language = DataQuality.nameLanguage(name);
        if ("ZH".equals(language)) {
            missing.add("EN");
        } else if ("EN".equals(language)) {
            missing.add("ZH");
        }
        return missing;
    }

    /** 单位别名告警：只改写法不改数量，必须让调用方看见。 */
    public static void addUnitWarning(List<DataQualityWarning> warnings, String field, String raw, String normalized) {
        if (raw == null || raw.isBlank()) {
            warnings.add(warn("MISSING_VALUE", field, "单位未维护：返回 null，不按数量或物料类型推断单位。"));
        } else if (DataQuality.isUnitSynonym(raw, normalized)) {
            warnings.add(warn("UNIT_SYNONYM", field,
                    "源值单位「" + raw + "」与同义写法归一为「" + normalized + "」；只统一写法，未换算数量。"));
        }
    }

}
