package com.starpivot.mcp.qms.support;

import com.starpivot.mcp.qms.dal.QmsReadOnlyRepository;
import com.starpivot.mcp.qms.dal.Rows;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictEntry;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictSide;
import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.Quantity;
import com.starpivot.mcp.qms.dto.QmsCommonView.RegisteredIssue;
import com.starpivot.mcp.qms.dto.QmsCommonView.Source;
import com.starpivot.mcp.qms.dto.QmsCommonView.TimeField;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

/** 三个服务共用的小工具：编号归一、数量包装、时间告警、脏数据映射、冲突映射、来源回显。 */
public final class QmsViews {

    private QmsViews() {
    }

    /**
     * 业务编号归一：只去首尾空白并统一大写，绝不补零、绝不改格式。
     *
     * <p>异形批号（2026-1116-001、LOT-26111801）必须原样可查，格式冲突留给 T18。
     */
    public static String normalizeKey(String raw) {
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
                    + "与其它批次汇总前必须先确认单位口径。";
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

    /** 冲突登记行 → FR-15 条目：两侧来源原样、期望行为与用例原样。 */
    public static ConflictEntry toConflict(Rows.ConflictRow row) {
        return new ConflictEntry(
                row.conflictId(), row.conflictType(), row.subjectType(), row.subjectKey(), row.fieldName(),
                new ConflictSide(row.sourceASystem(), row.sourceAKey(), row.sourceAValue()),
                new ConflictSide(row.sourceBSystem(), row.sourceBKey(), row.sourceBValue()),
                row.conflictDesc(), row.fr15Expectation(), row.testCase(), row.relatedDirtyId(),
                row.status());
    }

    /** 来源回显：库名、表清单、只读账号、取数时点。 */
    public static Source source(QmsReadOnlyRepository repository, List<String> tables) {
        return new Source("QMS", repository.describeSchema(), tables, repository.describeAccount(),
                OffsetDateTime.now(DataQuality.ZONE).toString());
    }

    /** 把 null 的字符串统一成 null 语义（空白也当缺失，但不改成空串返回）。 */
    public static String textOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw;
    }

    /**
     * 时间字段的通用告警：缺失 / 无法解析 / 裸时区。
     *
     * <p>三个服务共用，字段名带上记录键便于定位。
     */
    public static void addTimeWarnings(List<DataQualityWarning> warnings, String field, TimeField time,
                                       String label) {
        if (time.missing()) {
            warnings.add(DataQuality.warn("MISSING_VALUE", field,
                    label + "为 NULL：返回 null，禁止用相邻记录的时间推算。"));
        } else if (time.unparseable()) {
            warnings.add(DataQuality.warn("TIME_UNPARSEABLE", field,
                    label + "「" + time.value() + "」无法解析，原样返回。"));
        } else if (time.inferred()) {
            warnings.add(DataQuality.warn("NAIVE_TIMEZONE", field,
                    label + "缺少时区，按工厂默认 +08:00 解释并标 inferred，原值不改写。"));
        }
    }

}
