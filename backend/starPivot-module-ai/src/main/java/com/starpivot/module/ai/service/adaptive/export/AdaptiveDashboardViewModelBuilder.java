package com.starpivot.module.ai.service.adaptive.export;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.BarLineModel;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.Binding;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.CardView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.ConflictView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.DashNotice;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.EvidenceNoticeView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.DegradeView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.FallbackView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.FilterView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.Grid;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.KpiView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.Layout;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.LegendItem;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.MeasureCaliberView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.PieModel;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.PieSlice;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.ScatterModel;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.ScatterPoint;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.ScatterSeries;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.SeriesValues;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.TableCellView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.TableColumnView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.TableRowView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.TableView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * T59 / FR-49：看板 PDF 导出视图构建器——Java 侧对 T58 chartModel.ts 的确定性复刻。
 *
 * <p>输入为该轮 T53 ValidatedDataset + T57 DashboardPresentation（AI 原始方案）+ 可选手动调整
 * （类型覆盖/布局矩形）。输出与前端 buildDashboardView 同口径的视图模型：卡片类型/布局/状态、
 * 图例、系列、KPI、表格、降级与提示；不访问数据库/网络，不补 0、不编造值。
 *
 * <p>与 TS 的细微差异仅限实现语言：数字显示采用与 T56 相同的 String.format 定点口径；
 * 时间按 Asia/Shanghai 墙钟解析（与浏览器本地时区 +08:00 一致）。
 */
public final class AdaptiveDashboardViewModelBuilder {

    static final String[] CHART_PALETTE = {
            "#2563eb", "#0ea5e9", "#10b981", "#f59e0b", "#8b5cf6", "#ec4899",
            "#14b8a6", "#f97316", "#64748b", "#84cc16", "#6366f1", "#06b6d4",
            "#e11d48", "#a855f7", "#22c55e", "#d97706"
    };
    static final int MAX_TABLE_ROWS = 500;
    static final String MISSING_TEXT = "未知";
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private AdaptiveDashboardViewModelBuilder() {
    }

    // ==================================================================== 内部结构

    static final class FieldDef {
        String path;
        String label;
        String dataType;
    }

    static final class MeasureDef {
        String measureId;
        String label;
        String op;
        String field;
        String unit;
        int decimals;
        String nullPolicy;
    }

    static final class FilterDef {
        String field;
        String operator;
        boolean hasValue;
        JsonNode value;
        String display;
    }

    static final class SortDef {
        String by;
        String direction;
    }

    static final class FallbackDef {
        String type;
        String reason;
    }

    static final class CardDef {
        String cardId;
        String title;
        String type;
        Layout layout;
        ObjectNode encoding;
        SortDef sort;
        JsonNode options;
        FallbackDef fallback;
        String note;
    }

    static final class Ref {
        final String kind;
        final String value;

        Ref(String kind, String value) {
            this.kind = kind;
            this.value = value;
        }
    }

    static final class MeasureResult {
        Double value;
        int nonNullCount;
        int nullCount;
        int totalRowCount;
        int ignoredNonNumeric;
    }

    static final class PresData {
        String title;
        String subtitle;
        String dataAsOf;
        List<String> sources = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        List<MetricRef> measuresRaw = new ArrayList<>();
        List<MeasureDef> measures = new ArrayList<>();
        List<FilterDef> globalFilters = new ArrayList<>();
        List<CardDef> baseCards = new ArrayList<>();
        Grid grid = new Grid();
        String turnId;
        String fingerprint;
        String validatedAt;
    }

    /** 保留 presentation.measures 的顺序以复刻 TS 映射。 */
    static final class MetricRef {
        String measureId;
    }

    /** 数据集侧信息。 */
    static final class DatasetCtx {
        String status;
        String turnId;
        String fingerprint;
        String validatedAt;
        int rowCount;
        int columnCount;
        int nullCells;
        int conflicts;
        int warnings;
        /** T62: 逐条冲突/警告/未判定明细（供 PDF 附录原样披露）。 */
        List<ConflictView> conflictDetails = new ArrayList<>();
        List<EvidenceNoticeView> warningDetails = new ArrayList<>();
        List<EvidenceNoticeView> undeterminedDetails = new ArrayList<>();
        List<FieldDef> fields = new ArrayList<>();
        Map<String, FieldDef> fieldMap = new LinkedHashMap<>();
        List<JsonNode> rows = new ArrayList<>();
    }

    static final class PresMeta {
        String title;
        String subtitle;
        String dataAsOf;
        List<String> sources = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        List<MeasureDef> measures = new ArrayList<>();
        List<FilterDef> globalFilters = new ArrayList<>();
        Grid grid = new Grid();
        String turnId;
        String fingerprint;
        String validatedAt;
    }

    // ==================================================================== 入口

    /** 与 chartModel.buildDashboardView(dataset, applyAdjustments(pres, adj, dataset), pres) 等价。 */
    public static AdaptiveDashboardExportModel build(JsonNode datasetNode, JsonNode presentationNode,
                                                     AdaptiveDashboardAdjustments adjustments) {
        DatasetCtx ds = parseDataset(datasetNode);
        PresData base = parsePresentation(presentationNode);
        List<CardDef> effectiveCards = applyAdjustments(base, ds, adjustments);
        PresMeta meta = toMeta(base);
        return buildView(ds, meta, base.baseCards, effectiveCards, datasetNode, presentationNode);
    }

    /** 同时返回生效卡片定义，供离线一致性校验（不改变导出路径）。 */
    static List<CardDef> effectiveCardsFor(JsonNode datasetNode, JsonNode presentationNode,
                                           AdaptiveDashboardAdjustments adjustments) {
        return applyAdjustments(parsePresentation(presentationNode), parseDataset(datasetNode), adjustments);
    }

    // ==================================================================== 解析

    private static JsonNode norm(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() ? null : n;
    }

    private static String text(JsonNode n) {
        JsonNode v = norm(n);
        return v == null ? null : (v.isTextual() ? v.textValue() : v.asText());
    }

    private static String textOr(JsonNode n, String fallback) {
        String s = text(n);
        return s == null ? fallback : s;
    }

    private static int intVal(JsonNode n, int fallback) {
        JsonNode v = norm(n);
        if (v == null || !v.isNumber()) return fallback;
        return (int) v.asDouble();
    }

    private static double doubleVal(JsonNode n, double fallback) {
        JsonNode v = norm(n);
        if (v == null || !v.isNumber()) return fallback;
        double d = v.asDouble();
        return Double.isFinite(d) ? d : fallback;
    }

    static FieldDef parseField(JsonNode n) {
        FieldDef f = new FieldDef();
        f.path = text(n.path("path"));
        f.label = text(n.path("label"));
        f.dataType = textOr(n.path("dataType"), "string");
        return f;
    }

    static MeasureDef parseMeasure(JsonNode n) {
        MeasureDef m = new MeasureDef();
        m.measureId = text(n.path("measureId"));
        m.label = textOr(n.path("label"), "");
        m.op = textOr(n.path("op"), "");
        m.field = text(n.get("field"));
        m.unit = text(n.get("unit"));
        m.decimals = intVal(n.get("decimals"), 0);
        m.nullPolicy = textOr(n.get("nullPolicy"), "display_unknown");
        return m;
    }

    static FilterDef parseFilter(JsonNode n) {
        FilterDef f = new FilterDef();
        f.field = text(n.path("field"));
        f.operator = textOr(n.path("operator"), "");
        f.hasValue = n.isObject() && n.has("value");
        f.value = f.hasValue ? n.get("value") : null;
        f.display = text(n.get("display"));
        return f;
    }

    static CardDef parseCard(JsonNode n) {
        CardDef c = new CardDef();
        c.cardId = text(n.path("cardId"));
        c.title = textOr(n.get("title"), "");
        c.type = textOr(n.path("type"), "");
        Layout l = new Layout();
        JsonNode ln = norm(n.get("layout"));
        if (ln != null && ln.isObject()) {
            l.setX(intVal(ln.get("x"), 0));
            l.setY(intVal(ln.get("y"), 0));
            l.setW(intVal(ln.get("w"), 1));
            l.setH(intVal(ln.get("h"), 1));
        }
        c.layout = l;
        JsonNode enc = norm(n.get("encoding"));
        c.encoding = enc != null && enc.isObject() ? ((ObjectNode) enc).deepCopy() : JsonNodeFactory.instance.objectNode();
        JsonNode so = norm(n.get("sort"));
        if (so != null && so.isObject()) {
            String by = text(so.get("by"));
            if (by != null && !by.isEmpty()) {
                SortDef sd = new SortDef();
                sd.by = by;
                sd.direction = textOr(so.get("direction"), "asc");
                c.sort = sd;
            }
        }
        JsonNode opt = norm(n.get("options"));
        c.options = opt != null && opt.isObject() ? opt.deepCopy() : null;
        JsonNode fb = norm(n.get("fallback"));
        if (fb != null && fb.isObject()) {
            FallbackDef f = new FallbackDef();
            f.type = textOr(fb.get("type"), "table");
            f.reason = textOr(fb.get("reason"), "");
            c.fallback = f;
        }
        c.note = textOr(n.get("note"), "");
        return c;
    }

    static CardDef copyCard(CardDef c) {
        CardDef d = new CardDef();
        d.cardId = c.cardId;
        d.title = c.title;
        d.type = c.type;
        d.layout = copyLayout(c.layout);
        d.encoding = c.encoding == null ? JsonNodeFactory.instance.objectNode() : c.encoding.deepCopy();
        if (c.sort != null) {
            SortDef sd = new SortDef();
            sd.by = c.sort.by;
            sd.direction = c.sort.direction;
            d.sort = sd;
        }
        d.options = c.options == null ? null : c.options.deepCopy();
        if (c.fallback != null) {
            FallbackDef f = new FallbackDef();
            f.type = c.fallback.type;
            f.reason = c.fallback.reason;
            d.fallback = f;
        }
        d.note = c.note;
        return d;
    }

    static Layout copyLayout(Layout l) {
        Layout n = new Layout();
        n.setX(l.getX());
        n.setY(l.getY());
        n.setW(l.getW());
        n.setH(l.getH());
        return n;
    }

    static DatasetCtx parseDataset(JsonNode node) {
        DatasetCtx d = new DatasetCtx();
        if (node == null || !node.isObject()) {
            d.status = "";
            return d;
        }
        d.status = textOr(node.get("status"), "");
        JsonNode ref = norm(node.get("dataRef"));
        if (ref != null && ref.isObject()) {
            d.turnId = text(ref.get("turnId"));
            d.fingerprint = text(ref.get("datasetFingerprint"));
            d.validatedAt = text(ref.get("validatedAt"));
        }
        d.rowCount = intVal(node.get("rowCount"), 0);
        d.columnCount = intVal(node.get("columnCount"), 0);
        JsonNode fields = norm(node.get("fields"));
        if (fields != null && fields.isArray()) {
            for (JsonNode fn : fields) {
                FieldDef f = parseField(fn);
                if (f.path != null) {
                    d.fields.add(f);
                    d.fieldMap.put(f.path, f);
                }
            }
        }
        JsonNode rows = norm(node.get("rows"));
        if (rows != null && rows.isArray()) {
            for (JsonNode r : rows) d.rows.add(r);
        }
        JsonNode missing = norm(node.get("missing"));
        if (missing != null && missing.isObject()) d.nullCells = intVal(missing.get("nullCells"), 0);
        JsonNode conflicts = norm(node.get("conflicts"));
        if (conflicts != null && conflicts.isArray()) {
            d.conflicts = conflicts.size();
            for (JsonNode item : conflicts) d.conflictDetails.add(parseConflictView(item));
        }
        JsonNode warnings = norm(node.get("warnings"));
        if (warnings != null && warnings.isArray()) {
            d.warnings = warnings.size();
            for (JsonNode item : warnings) d.warningDetails.add(parseEvidenceNotice(item));
        }
        JsonNode undetermined = norm(node.get("undetermined"));
        if (undetermined != null && undetermined.isArray()) {
            for (JsonNode item : undetermined) d.undeterminedDetails.add(parseEvidenceNotice(item));
        }
        return d;
    }

    /** T62: 冲突条目与前端 chartModel.conflicts 同构（侧值字符串化、空值用 —、不裁决）。 */
    static ConflictView parseConflictView(JsonNode env) {
        ConflictView c = new ConflictView();
        JsonNode val = env != null ? norm(env.get("value")) : null;
        JsonNode v = val != null && val.isObject() ? val : null;
        if (v != null) {
            String topic = text(v.get("topic"));
            if (topic == null) topic = text(v.get("code"));
            if (topic == null) topic = text(v.get("type"));
            if (topic == null) topic = "冲突";
            String subject = text(v.get("subject"));
            if (subject == null) subject = text(v.get("field"));
            if (subject == null) subject = "";
            c.setTopic(topic);
            c.setSubject(subject);
            if (v.has("sideA") || v.has("sideB")) {
                c.setSideA(sideText(v.get("sideA")));
                c.setSideB(sideText(v.get("sideB")));
            } else {
                c.setSideA(sideText(v));
                c.setSideB("—");
            }
            String action = text(v.get("action"));
            if (action == null) action = text(v.get("detail"));
            if (action == null) action = text(v.get("note"));
            c.setAction(action == null ? "" : action);
        } else {
            c.setTopic("冲突");
            c.setSubject("");
            c.setSideA(sideText(val));
            c.setSideB("—");
            c.setAction("");
        }
        if (env != null) {
            c.setTool(textOr(env.get("tool"), ""));
            c.setPointer(textOr(env.get("pointer"), ""));
        }
        return c;
    }

    static String sideText(JsonNode v) {
        JsonNode n = norm(v);
        if (n == null) return "—";
        if (n.isTextual()) return n.textValue();
        if (n.isNumber() || n.isBoolean()) return n.asText();
        return n.toString();
    }

    /** T62: 警告/未判定条目与前端 datasetWarnings/datasetUndetermined 同构。 */
    static EvidenceNoticeView parseEvidenceNotice(JsonNode env) {
        EvidenceNoticeView n = new EvidenceNoticeView();
        JsonNode val = env != null ? norm(env.get("value")) : null;
        if (val != null && val.isObject()) {
            String code = text(val.get("code"));
            if (code == null) code = text(val.get("topic"));
            if (code == null) code = text(val.get("type"));
            if (code == null) code = "提示";
            String detail = text(val.get("detail"));
            if (detail == null) detail = text(val.get("message"));
            if (detail == null) detail = text(val.get("action"));
            if (detail == null) detail = val.toString();
            String field = text(val.get("field"));
            if (field == null) field = text(val.get("subject"));
            n.setCode(code);
            n.setDetail(detail);
            n.setField(field == null ? "" : field);
        } else {
            n.setCode("提示");
            n.setDetail(val == null ? "" : val.asText());
            n.setField("");
        }
        if (env != null) {
            n.setTool(textOr(env.get("tool"), ""));
            n.setPointer(textOr(env.get("pointer"), ""));
        }
        return n;
    }

    static PresData parsePresentation(JsonNode node) {
        PresData p = new PresData();
        if (node == null || !node.isObject()) return p;
        p.title = textOr(node.get("title"), "");
        p.subtitle = textOr(node.get("subtitle"), "");
        p.dataAsOf = text(node.get("dataAsOf"));
        JsonNode dref = norm(node.get("dataRef"));
        if (dref != null && dref.isObject()) {
            p.turnId = text(dref.get("turnId"));
            p.fingerprint = text(dref.get("datasetFingerprint"));
            p.validatedAt = text(dref.get("validatedAt"));
        }
        JsonNode src = norm(node.get("sources"));
        if (src != null && src.isArray()) for (JsonNode s : src) p.sources.add(jsString(s));
        JsonNode notes = norm(node.get("notes"));
        if (notes != null && notes.isArray()) for (JsonNode s : notes) p.notes.add(jsString(s));
        JsonNode measures = norm(node.get("measures"));
        if (measures != null && measures.isArray()) {
            for (JsonNode mn : measures) {
                MeasureDef m = parseMeasure(mn);
                MetricRef mr = new MetricRef();
                mr.measureId = m.measureId;
                p.measuresRaw.add(mr);
                p.measures.add(m);
            }
        }
        JsonNode gf = norm(node.get("globalFilters"));
        if (gf != null && gf.isArray()) for (JsonNode fn : gf) p.globalFilters.add(parseFilter(fn));
        JsonNode cards = norm(node.get("cards"));
        if (cards != null && cards.isArray()) for (JsonNode cn : cards) p.baseCards.add(parseCard(cn));
        JsonNode grid = norm(node.get("grid"));
        if (grid != null && grid.isObject()) {
            int columns = intVal(grid.get("columns"), 12);
            p.grid.setColumns(columns == 0 ? 12 : columns);
            double rh = doubleVal(grid.get("rowHeight"), 88);
            p.grid.setRowHeight(rh == 0 ? 88 : rh);
            JsonNode gap = norm(grid.get("gap"));
            double g = gap != null && gap.isNumber() && Double.isFinite(gap.asDouble()) ? gap.asDouble() : 12;
            p.grid.setGap(g);
        } else {
            p.grid.setColumns(12);
            p.grid.setRowHeight(88);
            p.grid.setGap(12);
        }
        return p;
    }

    static PresMeta toMeta(PresData base) {
        PresMeta m = new PresMeta();
        m.title = base.title;
        m.subtitle = base.subtitle;
        m.dataAsOf = base.dataAsOf;
        m.sources = base.sources;
        m.notes = base.notes;
        m.measures = base.measures;
        m.globalFilters = base.globalFilters;
        m.grid = base.grid;
        m.turnId = base.turnId;
        m.fingerprint = base.fingerprint;
        m.validatedAt = base.validatedAt;
        return m;
    }

    // ==================================================================== JS 标量语义

    static boolean isNumber(JsonNode n) {
        return n != null && n.isNumber();
    }

    static boolean isBoolean(JsonNode n) {
        return n != null && n.isBoolean();
    }

    static boolean isText(JsonNode n) {
        return n != null && n.isTextual();
    }

    static boolean isNullish(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode();
    }

    /** 等价 JS Number.prototype.toString / String(number)。 */
    static String jsNumberToString(double v) {
        if (Double.isNaN(v)) return "NaN";
        if (Double.isInfinite(v)) return v > 0 ? "Infinity" : "-Infinity";
        if (v == 0) return "0";
        double abs = Math.abs(v);
        if (abs >= 1e-6 && abs < 1e21) {
            String s = new java.math.BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString();
            if (s.equals("-0")) return "0";
            return s;
        }
        String s = Double.toString(v);
        int e = s.indexOf('E');
        if (e >= 0) {
            String mant = s.substring(0, e);
            if (mant.endsWith(".0")) mant = mant.substring(0, mant.length() - 2);
            int exp = Integer.parseInt(s.substring(e + 1));
            return mant + "e" + (exp >= 0 ? "+" : "") + exp;
        }
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s;
    }

    /** 等价 JS String(value)（标量/数组；对象仅作兜底）。 */
    static String jsString(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return "null";
        if (n.isNumber()) return jsNumberToString(n.asDouble());
        if (n.isBoolean()) return n.asBoolean() ? "true" : "false";
        if (n.isTextual()) return n.textValue();
        if (n.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n.size(); i++) {
                if (i > 0) sb.append(',');
                JsonNode c = n.get(i);
                if (c != null && !c.isNull()) sb.append(jsString(c));
            }
            return sb.toString();
        }
        return "[object Object]";
    }

    static String scalarKey(JsonNode raw) {
        if (raw == null || raw.isNull() || raw.isMissingNode()) return "null:";
        if (raw.isNumber()) return "number:" + jsNumberToString(raw.asDouble());
        if (raw.isBoolean()) return "boolean:" + raw.asBoolean();
        if (raw.isTextual()) return "string:" + raw.textValue();
        return "object:" + raw.toString();
    }

    static String scalarLabel(JsonNode raw) {
        if (raw == null || raw.isNull() || raw.isMissingNode()) return MISSING_TEXT;
        return jsString(raw);
    }

    static String jsTypeof(JsonNode raw) {
        if (raw == null || raw.isNull() || raw.isMissingNode()) return "object";
        if (raw.isNumber()) return "number";
        if (raw.isBoolean()) return "boolean";
        if (raw.isTextual()) return "string";
        return "object";
    }

    static String jsonStringifyScalar(JsonNode raw) {
        if (raw == null || raw.isNull() || raw.isMissingNode()) return "null";
        if (raw.isNumber()) return jsNumberToString(raw.asDouble());
        if (raw.isBoolean()) return raw.asBoolean() ? "true" : "false";
        if (raw.isTextual()) {
            try {
                return MAPPER.writeValueAsString(raw.textValue());
            } catch (Exception e) {
                return "\"" + raw.textValue() + "\"";
            }
        }
        return raw.toString();
    }

    static String jsToFixed(double value, int digits) {
        if (!Double.isFinite(value)) return jsNumberToString(value);
        if (value == 0) value = 0.0;
        int d = Math.max(0, Math.min(6, digits));
        return String.format(Locale.ROOT, "%." + d + "f", value);
    }

    static String formatNumber(Double value, int decimals) {
        if (value == null || !Double.isFinite(value)) return MISSING_TEXT;
        return jsToFixed(value, decimals);
    }

    static String measureUnitText(String unit) {
        return unit == null ? "" : unit.trim();
    }

    static String axisTitle(String label, String unit) {
        String u = unit == null ? "" : unit.trim();
        return u.isEmpty() ? label : label + "\n(" + u + ")";
    }

    static String measureExpression(MeasureDef m) {
        String op = m.op == null ? "" : m.op;
        return "count_rows".equals(op) ? "count_rows()" : op + "(" + (m.field == null ? "" : m.field) + ")";
    }

    // ==================================================================== 时间与数字语义

    private static Double toTimestamp(JsonNode raw) {
        if (raw == null || raw.isNull() || raw.isMissingNode()) return null;
        if (raw.isNumber()) {
            double v = raw.asDouble();
            return Double.isFinite(v) ? v : null;
        }
        if (!raw.isTextual()) return null;
        String text = raw.textValue().trim();
        if (text.isEmpty()) return null;
        if (text.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            try {
                LocalDate d = LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE);
                return (double) d.atStartOfDay(ZONE).toInstant().toEpochMilli();
            } catch (Exception ignored) {
                // 与 JS 一致：非法纯日期继续走通用解析（通常失败）
            }
        }
        Double ms = parseDateTimeText(text, ZONE);
        return ms;
    }

    /** 解析 ISO/常见日期时间文本；offset 缺省按 zone 墙钟。失败返回 null。 */
    private static Double parseDateTimeText(String text, ZoneId zone) {
        String s = text.trim();
        if (s.isEmpty()) return null;
        // ISO offset / Z
        try {
            return (double) OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        String iso = s;
        if (iso.matches("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}.*")) iso = iso.substring(0, 10) + "T" + iso.substring(11);
        // 带 offset 但用空格分隔
        try {
            return (double) OffsetDateTime.parse(iso).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        // 本地时间（无 offset）
        try {
            LocalDateTime dt = LocalDateTime.parse(iso, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            return (double) dt.atZone(zone).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        // 常见格式兜底
        String[][] patterns = {
                {"yyyy-MM-dd HH:mm:ss", "0"}, {"yyyy-MM-dd HH:mm", "0"},
                {"yyyy/MM/dd HH:mm:ss", "0"}, {"yyyy/MM/dd HH:mm", "0"},
                {"yyyy-MM-dd", "1"}
        };
        for (String[] p : patterns) {
            try {
                DateTimeFormatter f = DateTimeFormatter.ofPattern(p[0]);
                if ("1".equals(p[1])) {
                    LocalDate d = LocalDate.parse(s, f);
                    return (double) d.atStartOfDay(zone).toInstant().toEpochMilli();
                }
                LocalDateTime dt = LocalDateTime.parse(s, f);
                return (double) dt.atZone(zone).toInstant().toEpochMilli();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String pad2(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    static String formatTimestampValue(double ms) {
        if (!Double.isFinite(ms)) return MISSING_TEXT;
        ZonedDateTime dt = Instant.ofEpochMilli((long) Math.floor(ms)).atZone(ZONE);
        String date = dt.getYear() + "-" + pad2(dt.getMonthValue()) + "-" + pad2(dt.getDayOfMonth());
        if (dt.getHour() == 0 && dt.getMinute() == 0 && dt.getSecond() == 0) return date;
        return date + " " + pad2(dt.getHour()) + ":" + pad2(dt.getMinute());
    }

    /** 等价 JS Number(value)，用于筛选宽松数值比较。 */
    static double jsToNumber(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return 0d;
        if (n.isNumber()) return n.asDouble();
        if (n.isBoolean()) return n.asBoolean() ? 1d : 0d;
        if (n.isTextual()) {
            String s = n.textValue().trim();
            if (s.isEmpty()) return 0d;
            if ("Infinity".equals(s) || "+Infinity".equals(s)) return Double.POSITIVE_INFINITY;
            if ("-Infinity".equals(s)) return Double.NEGATIVE_INFINITY;
            if (s.startsWith("0x") || s.startsWith("0X")) {
                try { return Long.parseLong(s.substring(2), 16); } catch (Exception e) { return Double.NaN; }
            }
            if (s.startsWith("0b") || s.startsWith("0B")) {
                try { return Long.parseLong(s.substring(2), 2); } catch (Exception e) { return Double.NaN; }
            }
            if (s.startsWith("0o") || s.startsWith("0O")) {
                try { return Long.parseLong(s.substring(2), 8); } catch (Exception e) { return Double.NaN; }
            }
            if (!s.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")) return Double.NaN;
            try { return Double.parseDouble(s); } catch (Exception e) { return Double.NaN; }
        }
        return Double.NaN;
    }

    /** 等价 JS Date.parse(text)（用于筛选日期比较）；纯日期按 UTC，RFC 风格带时区按偏移。 */
    private static Double jsDateParseForCompare(String text) {
        String s = text.trim();
        if (s.isEmpty()) return null;
        if (s.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            try {
                return (double) LocalDate.parse(s).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli();
            } catch (Exception e) {
                return null;
            }
        }
        return parseDateTimeText(s, ZONE);
    }

    // ==================================================================== 度量与筛选

    static MeasureResult computeMeasureRows(List<JsonNode> rows, MeasureDef m) {
        MeasureResult r = new MeasureResult();
        r.totalRowCount = rows.size();
        String op = m.op == null ? "" : m.op;
        if ("count_rows".equals(op)) {
            r.value = (double) rows.size();
            r.nonNullCount = rows.size();
            r.nullCount = 0;
            r.ignoredNonNumeric = 0;
            return r;
        }
        if (m.field == null || m.field.isEmpty()) {
            r.value = null;
            r.nullCount = rows.size();
            return r;
        }
        int nonNull = 0;
        int nulls = 0;
        int ignored = 0;
        List<Double> numeric = new ArrayList<>();
        Set<String> distinct = new LinkedHashSet<>();
        for (JsonNode row : rows) {
            JsonNode v = row == null ? null : row.get(m.field);
            if (isNullish(v)) {
                nulls++;
                continue;
            }
            nonNull++;
            distinct.add(jsTypeof(v) + ":" + jsonStringifyScalar(v));
            if (v.isNumber() && Double.isFinite(v.asDouble())) {
                numeric.add(v.asDouble());
            } else {
                ignored++;
            }
        }
        r.nonNullCount = nonNull;
        r.nullCount = nulls;
        r.ignoredNonNumeric = ignored;
        if ("count_non_null".equals(op)) {
            r.value = (double) nonNull;
            return r;
        }
        if ("count_distinct".equals(op)) {
            r.value = (double) distinct.size();
            return r;
        }
        if (numeric.isEmpty()) {
            r.value = null;
            return r;
        }
        if ("sum".equals(op)) {
            double s = 0d;
            for (double v : numeric) s += v;
            r.value = s;
        } else if ("avg".equals(op)) {
            double s = 0d;
            for (double v : numeric) s += v;
            r.value = s / numeric.size();
        } else if ("min".equals(op)) {
            double x = numeric.get(0);
            for (double v : numeric) x = Math.min(x, v);
            r.value = x;
        } else if ("max".equals(op)) {
            double x = numeric.get(0);
            for (double v : numeric) x = Math.max(x, v);
            r.value = x;
        } else {
            r.value = null;
            r.ignoredNonNumeric = ignored + numeric.size();
        }
        return r;
    }

    static boolean filterIsApplicable(FilterDef flt) {
        if (!flt.hasValue || flt.value == null) return false;
        JsonNode v = flt.value;
        String op = flt.operator == null ? "" : flt.operator;
        switch (op) {
            case "in": return v.isArray();
            case "between": return v.isArray() && v.size() >= 2;
            case "gte": case "lte": case "contains": return !v.isNull();
            case "eq": case "neq": return !v.isArray();
            default: return false;
        }
    }

    private static boolean strictEquals(JsonNode raw, JsonNode target) {
        if (raw == null || raw.isNull() || raw.isMissingNode()) return target == null || target.isNull();
        if (target == null || target.isNull()) return false;
        if (raw.isNumber() && target.isNumber()) return raw.asDouble() == target.asDouble();
        if (raw.isTextual() && target.isTextual()) return raw.textValue().equals(target.textValue());
        if (raw.isBoolean() && target.isBoolean()) return raw.asBoolean() == target.asBoolean();
        return false;
    }

    private static boolean looseEqual(JsonNode raw, JsonNode target, FieldDef field) {
        if (target == null || target.isNull()) return raw == null || raw.isNull() || raw.isMissingNode();
        if (raw == null || raw.isNull() || raw.isMissingNode()) return false;
        String dt = field == null ? "" : field.dataType;
        if ("integer".equals(dt) || "number".equals(dt)) {
            if (raw.isBoolean() || target.isBoolean()) return false;
            double a = jsToNumber(raw);
            double b = jsToNumber(target);
            return Double.isFinite(a) && Double.isFinite(b) && a == b;
        }
        if ("boolean".equals(dt) || "string".equals(dt)) {
            return jsString(raw).equals(jsString(target));
        }
        return strictEquals(raw, target);
    }

    private static Integer orderedCompare(JsonNode raw, JsonNode target, FieldDef field) {
        if (raw == null || raw.isNull() || raw.isMissingNode() || target == null || target.isNull() || target.isMissingNode()) return null;
        if (raw.isNumber() && target.isNumber()) return Double.compare(raw.asDouble(), target.asDouble());
        String dt = field == null ? "" : field.dataType;
        if ("integer".equals(dt) || "number".equals(dt)) {
            if (raw.isBoolean() || target.isBoolean()) return null;
            double a = jsToNumber(raw);
            double b = jsToNumber(target);
            if (!Double.isFinite(a) || !Double.isFinite(b)) return null;
            return Double.compare(a, b);
        }
        String rawText = jsString(raw);
        String targetText = jsString(target);
        if ("date".equals(dt) || "datetime".equals(dt) || "time".equals(dt)) {
            Double a = jsDateParseForCompare(rawText);
            Double b = jsDateParseForCompare(targetText);
            if (a != null && b != null) return Double.compare(a, b);
        }
        int c = rawText.compareTo(targetText);
        return c < 0 ? -1 : c > 0 ? 1 : 0;
    }

    static boolean rowMatchesFilter(JsonNode raw, FilterDef flt, FieldDef field) {
        JsonNode value = flt.value;
        String op = flt.operator == null ? "" : flt.operator;
        switch (op) {
            case "eq": return looseEqual(raw, value, field);
            case "neq": {
                if (value == null || value.isNull()) return raw != null && !raw.isNull() && !raw.isMissingNode();
                return raw != null && !raw.isNull() && !raw.isMissingNode() && !looseEqual(raw, value, field);
            }
            case "in": {
                if (value == null || !value.isArray()) return false;
                for (JsonNode item : value) if (looseEqual(raw, item, field)) return true;
                return false;
            }
            case "contains":
                return raw != null && !raw.isNull() && !raw.isMissingNode() && value != null && !value.isNull()
                        && jsString(raw).contains(jsString(value));
            case "between": {
                if (value == null || !value.isArray() || value.size() < 2) return false;
                Integer ge = orderedCompare(raw, value.get(0), field);
                Integer le = orderedCompare(raw, value.get(1), field);
                return ge != null && le != null && ge >= 0 && le <= 0;
            }
            case "gte": {
                Integer cmp = orderedCompare(raw, value, field);
                return cmp != null && cmp >= 0;
            }
            case "lte": {
                Integer cmp = orderedCompare(raw, value, field);
                return cmp != null && cmp <= 0;
            }
            default: return false;
        }
    }

    static String fallbackFilterDisplay(FilterDef flt) {
        String op = flt.operator == null ? "" : flt.operator;
        if (!flt.hasValue || flt.value == null) return flt.field + " " + op;
        JsonNode v = flt.value;
        if ("between".equals(op) && v.isArray()) return flt.field + " 介于 " + jsString(v.size() > 0 ? v.get(0) : null) + " ~ " + jsString(v.size() > 1 ? v.get(1) : null);
        if ("in".equals(op) && v.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < v.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(jsString(v.get(i)));
            }
            return flt.field + " 属于 [" + sb + "]";
        }
        return flt.field + " " + op + " " + jsString(v);
    }

    // ==================================================================== 类型切换 / 调整

    static Ref readRef(JsonNode raw) {
        if (raw == null || !raw.isObject()) return null;
        JsonNode f = raw.get("field");
        if (f != null && f.isTextual()) return new Ref("field", f.textValue());
        JsonNode m = raw.get("measureId");
        if (m != null && m.isTextual()) return new Ref("measure", m.textValue());
        return null;
    }

    private static JsonNode cloneRefRaw(JsonNode raw) {
        Ref r = readRef(raw);
        if (r == null) return raw == null ? NullNode.getInstance() : raw.deepCopy();
        ObjectNode n = JsonNodeFactory.instance.objectNode();
        if ("field".equals(r.kind)) n.put("field", r.value);
        else n.put("measureId", r.value);
        return n;
    }

    static boolean sameLayout(Layout a, Layout b) {
        if (a == null || b == null) return false;
        return a.getX() == b.getX() && a.getY() == b.getY() && a.getW() == b.getW() && a.getH() == b.getH();
    }

    private static Layout validAdjustmentLayout(AdaptiveDashboardAdjustments.Rect r, int columns) {
        if (r == null || columns != 12) return null;
        Double[] vals = {r.getX(), r.getY(), r.getW(), r.getH()};
        double[] out = new double[4];
        for (int i = 0; i < 4; i++) {
            Double v = vals[i];
            if (v == null || !Double.isFinite(v) || v != Math.rint(v)) return null;
            if (Math.abs(v) > 1e9) return null;
            out[i] = v;
        }
        int x = (int) out[0], y = (int) out[1], w = (int) out[2], h = (int) out[3];
        if (!(x >= 0 && x <= columns - 1 && w >= 1 && w <= columns && x + w <= columns
                && y >= 0 && y <= 1000 && h >= 1 && h <= 20)) return null;
        Layout l = new Layout();
        l.setX(x); l.setY(y); l.setW(w); l.setH(h);
        return l;
    }

    private static boolean rectsOverlap(Layout a, Layout b) {
        return !(a.getX() + a.getW() <= b.getX() || b.getX() + b.getW() <= a.getX()
                || a.getY() + a.getH() <= b.getY() || b.getY() + b.getH() <= a.getY());
    }

    private static MeasureDef implicitFieldMeasure(String field, Map<String, FieldDef> fields) {
        FieldDef f = fields.get(field);
        if (f == null) return null;
        MeasureDef m = new MeasureDef();
        m.measureId = "__field__" + f.path;
        m.label = f.label == null || f.label.isEmpty() ? f.path : f.label;
        m.op = "sum";
        m.field = f.path;
        m.unit = null;
        m.decimals = "integer".equals(f.dataType) ? 0 : 2;
        m.nullPolicy = "display_unknown";
        return m;
    }

    private static MeasureDef resolveMeasureRef(Ref ref, Map<String, MeasureDef> measures, Map<String, FieldDef> fields) {
        if (ref == null) return null;
        if ("measure".equals(ref.kind)) return measures.get(ref.value);
        return implicitFieldMeasure(ref.value, fields);
    }

    private static int distinctCountRows(String field, List<JsonNode> rows) {
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode row : rows) {
            JsonNode v = row == null ? null : row.get(field);
            if (v != null && !v.isNull() && !v.isMissingNode()) seen.add(scalarKey(v));
        }
        return seen.size();
    }

    private static boolean refNonNegative(Ref ref, PresData pres, DatasetCtx ds) {
        if (ref == null) return false;
        Map<String, MeasureDef> measures = new LinkedHashMap<>();
        for (MeasureDef m : pres.measures) if (m.measureId != null) measures.put(m.measureId, m);
        MeasureDef m = resolveMeasureRef(ref, measures, ds.fieldMap);
        if (m == null) return false;
        if ("count_rows".equals(m.op) || "count_non_null".equals(m.op) || "count_distinct".equals(m.op)) return true;
        if (m.field == null || m.field.isEmpty()) return false;
        boolean found = false;
        for (JsonNode row : ds.rows) {
            JsonNode v = row == null ? null : row.get(m.field);
            if (v == null || v.isNull() || v.isMissingNode()) continue;
            if (!v.isNumber() || !Double.isFinite(v.asDouble())) continue;
            found = true;
            if (v.asDouble() < 0) return false;
        }
        return found;
    }

    static List<String> availableChartTypes(CardDef card, PresData pres, DatasetCtx ds) {
        List<String> out = new ArrayList<>();
        String base = card.type == null ? "" : card.type;
        out.add(base);
        if (card == null || card.encoding == null) return out;
        ObjectNode enc = card.encoding;
        if ("bar".equals(base)) {
            Ref xRef = readRef(enc.get("x"));
            Ref yRef = readRef(enc.get("y"));
            if (xRef != null && "field".equals(xRef.kind) && yRef != null) {
                FieldDef xf = ds.fieldMap.get(xRef.value);
                boolean temporal = xf != null && isTemporal(xf.dataType);
                if (temporal) addType(out, "line");
                if (!temporal && xf != null && !enc.has("seriesBy")) {
                    int lowCard = distinctCountRows(xRef.value, ds.rows);
                    boolean nonNeg = refNonNegative(yRef, pres, ds);
                    if (lowCard <= 10 && nonNeg) addType(out, "pie");
                }
            }
        } else if ("line".equals(base)) {
            addType(out, "bar");
        } else if ("pie".equals(base)) {
            JsonNode category = enc.get("category");
            JsonNode value = enc.get("value");
            boolean truthyCategory = category != null && !category.isNull() && !category.isMissingNode() && !(category.isBoolean() && !category.asBoolean()) && !(category.isTextual() && category.textValue().isEmpty());
            boolean truthyValue = value != null && !value.isNull() && !value.isMissingNode() && !(value.isBoolean() && !value.asBoolean()) && !(value.isTextual() && value.textValue().isEmpty());
            if (truthyCategory && truthyValue) addType(out, "bar");
        }
        return out;
    }

    private static void addType(List<String> out, String t) {
        if (!out.contains(t)) out.add(t);
    }

    private static boolean isTemporal(String dataType) {
        return "date".equals(dataType) || "datetime".equals(dataType) || "time".equals(dataType);
    }

    private static CardDef convertCardType(CardDef card, String target) {
        if (target.equals(card.type)) return card;
        CardDef next = copyCard(card);
        ObjectNode enc = next.encoding;
        if ("bar".equals(card.type) && "pie".equals(target)) {
            ObjectNode ne = JsonNodeFactory.instance.objectNode();
            ne.set("category", cloneRefRaw(enc.get("x")));
            ne.set("value", cloneRefRaw(enc.get("y")));
            next.encoding = ne;
        } else if ("pie".equals(card.type) && "bar".equals(target)) {
            ObjectNode ne = JsonNodeFactory.instance.objectNode();
            ne.set("x", cloneRefRaw(enc.get("category")));
            ne.set("y", cloneRefRaw(enc.get("value")));
            next.encoding = ne;
        }
        if (next.options != null && next.options.isObject()) {
            ObjectNode opts = (ObjectNode) next.options;
            if (!"bar".equals(target)) {
                opts.remove("stack");
                opts.remove("horizontal");
            }
        }
        next.type = target;
        next.layout = copyLayout(card.layout);
        return next;
    }

    static List<CardDef> applyAdjustments(PresData base, DatasetCtx ds, AdaptiveDashboardAdjustments adjustments) {
        Map<String, String> types = adjustments == null ? Map.of() : adjustments.safeTypes();
        Map<String, AdaptiveDashboardAdjustments.Rect> layouts = adjustments == null ? Map.of() : adjustments.safeLayouts();
        int columns = base.grid.getColumns() == 0 ? 12 : base.grid.getColumns();
        List<CardDef> cards = new ArrayList<>();
        for (CardDef card : base.baseCards) {
            CardDef next = copyCard(card);
            next.layout = copyLayout(card.layout);
            String want = types.get(card.cardId);
            if (want != null && !want.equals(card.type) && availableChartTypes(card, base, ds).contains(want)) {
                next = convertCardType(card, want);
            }
            cards.add(next);
        }
        List<CardDef> tentative = new ArrayList<>();
        for (CardDef card : cards) {
            AdaptiveDashboardAdjustments.Rect ov = layouts.get(card.cardId);
            Layout valid = ov == null ? null : validAdjustmentLayout(ov, columns);
            if (valid != null) {
                CardDef c = copyCard(card);
                c.layout = valid;
                tentative.add(c);
            } else {
                tentative.add(card);
            }
        }
        boolean layoutsOk = true;
        outer:
        for (int i = 0; i < tentative.size(); i++) {
            for (int j = i + 1; j < tentative.size(); j++) {
                if (rectsOverlap(tentative.get(i).layout, tentative.get(j).layout)) {
                    layoutsOk = false;
                    break outer;
                }
            }
        }
        return layoutsOk ? tentative : cards;
    }

    // ==================================================================== 视图构建

    private static String checkBinding(DatasetCtx ds, PresMeta pres, JsonNode presentationNode) {
        if (ds == null) return "缺少本轮已校验数据集，拒绝渲染看板。";
        if (!"OK".equals(ds.status)) return "数据集状态为 " + (ds.status == null ? "" : ds.status) + "，不渲染看板。";
        if (presentationNode == null || !presentationNode.isObject() || !"dashboard".equals(presentationNode.path("kind").asText(""))) {
            return "本轮没有经校验的看板方案，拒绝渲染。";
        }
        String aTurn = ds.turnId;
        String aFp = ds.fingerprint;
        String bTurn = pres.turnId;
        String bFp = pres.fingerprint;
        boolean turnBad = aTurn == null || aTurn.isEmpty();
        boolean fpBad = aFp == null || aFp.isEmpty();
        if (turnBad || fpBad || !Objects.equals(aTurn, bTurn) || !Objects.equals(aFp, bFp)) {
            return "看板方案与本轮已校验数据集不同源（dataRef 不一致），拒绝渲染以避免旧方案/旧数据串入。";
        }
        String aVal = ds.validatedAt;
        String bVal = pres.validatedAt;
        if (aVal != null && !aVal.isEmpty() && bVal != null && !bVal.isEmpty() && !aVal.equals(bVal)) {
            return "看板方案与本轮已校验数据集的校验时间不一致（dataRef 不一致），拒绝渲染。";
        }
        return null;
    }

    private static AdaptiveDashboardExportModel emptyView(String bindingError) {
        AdaptiveDashboardExportModel m = new AdaptiveDashboardExportModel();
        m.setBindingError(bindingError);
        m.setTitle("");
        m.setSubtitle("");
        m.setTitleType("看板");
        Grid g = new Grid();
        g.setColumns(12);
        g.setRowHeight(88);
        g.setGap(12);
        m.setGrid(g);
        m.setBinding(new Binding());
        return m;
    }

    private static final class BuildCtx {
        DatasetCtx ds;
        PresData pres;
        Map<String, MeasureDef> measures = new LinkedHashMap<>();
        Map<String, CardDef> baseCards = new LinkedHashMap<>();
        List<JsonNode> rows = new ArrayList<>();
    }

    private static AdaptiveDashboardExportModel buildView(DatasetCtx ds, PresMeta meta, List<CardDef> baseCards,
                                                          List<CardDef> effectiveCards, JsonNode datasetNode, JsonNode presentationNode) {
        PresData effPres = new PresData();
        effPres.title = meta.title;
        effPres.subtitle = meta.subtitle;
        effPres.dataAsOf = meta.dataAsOf;
        effPres.sources = meta.sources;
        effPres.notes = meta.notes;
        effPres.measures = meta.measures;
        effPres.globalFilters = meta.globalFilters;
        effPres.grid = meta.grid;
        effPres.baseCards = baseCards;
        effPres.measuresRaw = new ArrayList<>();
        for (MeasureDef m : meta.measures) {
            MetricRef mr = new MetricRef();
            mr.measureId = m.measureId;
            effPres.measuresRaw.add(mr);
        }
        PresMeta presMeta = new PresMeta();
        presMeta.turnId = meta.turnId;
        presMeta.fingerprint = meta.fingerprint;
        presMeta.validatedAt = meta.validatedAt;

        String bindingError = checkBinding(ds, presMeta, presentationNode);
        if (bindingError != null) return emptyView(bindingError);

        BuildCtx ctx = new BuildCtx();
        ctx.ds = ds;
        ctx.pres = effPres;
        for (MeasureDef m : effPres.measures) if (m.measureId != null) ctx.measures.put(m.measureId, m);
        for (CardDef c : baseCards) ctx.baseCards.put(c.cardId, c);

        List<JsonNode> rawRows = ds.rows;
        List<FilterDef> globalFilters = effPres.globalFilters;
        List<FilterDef> active = new ArrayList<>();
        for (FilterDef f : globalFilters) if (filterIsApplicable(f)) active.add(f);
        List<JsonNode> rows = new ArrayList<>();
        if (active.isEmpty()) {
            rows.addAll(rawRows);
        } else {
            for (JsonNode row : rawRows) {
                boolean ok = true;
                for (FilterDef f : active) {
                    JsonNode raw = row == null ? null : row.get(f.field);
                    if (raw == null || raw.isMissingNode()) raw = NullNode.getInstance();
                    if (!rowMatchesFilter(raw, f, ds.fieldMap.get(f.field))) {
                        ok = false;
                        break;
                    }
                }
                if (ok) rows.add(row);
            }
        }
        ctx.rows = rows;

        List<CardDef> ordered = new ArrayList<>(effectiveCards);
        List<Integer> indexOf = new ArrayList<>();
        for (int i = 0; i < effectiveCards.size(); i++) indexOf.add(i);
        Integer[] order = new Integer[effectiveCards.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (ia, ib) -> {
            CardDef a = effectiveCards.get(ia);
            CardDef b = effectiveCards.get(ib);
            int c = Integer.compare(a.layout.getY(), b.layout.getY());
            if (c != 0) return c;
            c = Integer.compare(a.layout.getX(), b.layout.getX());
            if (c != 0) return c;
            return Integer.compare(ia, ib);
        });
        List<CardView> cards = new ArrayList<>();
        for (int idx : order) cards.add(buildCard(effectiveCards.get(idx), ctx));

        List<String> changedTypeIds = new ArrayList<>();
        List<String> changedLayoutIds = new ArrayList<>();
        for (CardView c : cards) {
            if (c.isChangedType()) changedTypeIds.add(c.getCardId());
            if (c.isChangedLayout()) changedLayoutIds.add(c.getCardId());
        }
        boolean adjusted = !changedTypeIds.isEmpty() || !changedLayoutIds.isEmpty();

        AdaptiveDashboardExportModel m = new AdaptiveDashboardExportModel();
        m.setTitle(meta.title == null || meta.title.isEmpty() ? "自适应看板" : meta.title);
        m.setSubtitle(meta.subtitle == null ? "" : meta.subtitle);
        m.setAdjusted(adjusted);
        m.setChangedTypeIds(changedTypeIds);
        m.setChangedLayoutIds(changedLayoutIds);
        m.setBindingError(null);
        Binding b = new Binding();
        b.setTurnId(ds.turnId != null ? ds.turnId : (meta.turnId == null ? "" : meta.turnId));
        b.setFingerprint(ds.fingerprint == null ? "" : ds.fingerprint);
        b.setRowCount(rawRows.size());
        b.setColumnCount(ds.columnCount != 0 ? ds.columnCount : ds.fields.size());
        b.setFilteredRowCount(rows.size());
        m.setBinding(b);
        Grid g = new Grid();
        g.setColumns(meta.grid.getColumns() == 0 ? 12 : meta.grid.getColumns());
        g.setRowHeight(meta.grid.getRowHeight() == 0 ? 88 : meta.grid.getRowHeight());
        g.setGap(Double.isFinite(meta.grid.getGap()) ? meta.grid.getGap() : 12);
        m.setGrid(g);
        m.setDataAsOf(meta.dataAsOf == null || meta.dataAsOf.isEmpty() ? null : meta.dataAsOf);
        m.setSources(new ArrayList<>(meta.sources == null ? List.of() : meta.sources));

        List<MeasureCaliberView> measures = new ArrayList<>();
        for (MeasureDef md : meta.measures) {
            MeasureCaliberView mv = new MeasureCaliberView();
            mv.setMeasureId(md.measureId);
            mv.setLabel(md.label);
            mv.setFormula(measureExpression(md));
            mv.setUnit(measureUnitText(md.unit));
            mv.setDecimals(md.decimals);
            String np = md.nullPolicy == null ? "display_unknown" : md.nullPolicy;
            mv.setNullPolicy(np);
            mv.setNullPolicyText("exclude_from_aggregate".equals(np) ? "空值不参与聚合" : "空值显示未知、不补 0");
            measures.add(mv);
        }
        m.setMeasures(measures);

        List<FilterView> filters = new ArrayList<>();
        for (FilterDef f : globalFilters) {
            FilterView fv = new FilterView();
            fv.setField(f.field);
            FieldDef fd = ds.fieldMap.get(f.field);
            fv.setLabel(fd != null && fd.label != null && !fd.label.isEmpty() ? fd.label : f.field);
            String display = f.display == null || f.display.isEmpty() ? fallbackFilterDisplay(f) : f.display;
            fv.setDisplay(display);
            fv.setApplied(filterIsApplicable(f));
            fv.setOperator(f.operator);
            filters.add(fv);
        }
        m.setFilters(filters);
        m.setNotes(new ArrayList<>(meta.notes == null ? List.of() : meta.notes));

        List<DashNotice> quality = new ArrayList<>();
        if (ds.nullCells > 0) {
            quality.add(notice("DATASET_NULLS", "info", "本轮已校验数据含 " + ds.nullCells + " 个空值单元格；图中缺失一律留空/显示“未知”，不按 0 绘制或聚合。"));
        }
        if (ds.conflicts > 0) {
            quality.add(notice("DATASET_CONFLICTS", "info", "本轮数据保留 " + ds.conflicts + " 条冲突记录，按原值并列呈现，不裁决。"));
        }
        if (ds.warnings > 0) {
            quality.add(notice("DATASET_WARNINGS", "info", "本轮数据附带 " + ds.warnings + " 条口径/来源告警，随看板一并保留。"));
        }
        m.setQualityNotices(quality);
        m.setConflicts(new ArrayList<>(ds.conflictDetails));
        m.setDatasetWarnings(new ArrayList<>(ds.warningDetails));
        m.setDatasetUndetermined(new ArrayList<>(ds.undeterminedDetails));
        m.setCards(cards);
        m.setTitleType("看板");
        return m;
    }

    private static DashNotice notice(String code, String level, String text) {
        DashNotice n = new DashNotice();
        n.setCode(code);
        n.setLevel(level);
        n.setText(text);
        return n;
    }

    private static Boolean optBool(CardDef card, String key) {
        if (card.options == null || !card.options.isObject()) return null;
        JsonNode n = card.options.get(key);
        if (n == null || !n.isBoolean()) return null;
        return n.asBoolean();
    }

    private static CardView cardBase(CardDef card, BuildCtx ctx) {
        CardDef baseCard = ctx.baseCards.getOrDefault(card.cardId, card);
        CardView v = new CardView();
        v.setCardId(card.cardId);
        v.setTitle(card.title);
        v.setType(card.type);
        v.setOriginalType(baseCard.type);
        v.setChangedType(!Objects.equals(card.type, baseCard.type));
        v.setChangedLayout(!sameLayout(card.layout, baseCard.layout));
        v.setLayout(copyLayout(card.layout));
        v.setNote(card.note == null ? "" : card.note);
        if (card.fallback != null) {
            FallbackView fb = new FallbackView();
            fb.setType(card.fallback.type);
            fb.setReason(card.fallback.reason);
            v.setFallback(fb);
        }
        v.setState("ready");
        v.setRenderKind("none");
        v.setDegrade(null);
        v.setNotices(new ArrayList<>());
        v.setShowLegend(false);
        v.setLegend(new ArrayList<>());
        v.setChart(null);
        v.setKpi(null);
        v.setTable(null);
        v.setTypeOptions(availableChartTypes(baseCard, ctx.pres, ctx.ds));
        return v;
    }

    private static CardView errorCard(CardView base, String reason) {
        base.setState("error");
        base.setRenderKind("none");
        List<DashNotice> list = new ArrayList<>();
        list.add(notice("CONFIG_ERROR", "warn", reason));
        base.setNotices(list);
        return base;
    }

    private static List<DashNotice> degradedTableNotice(TableView table) {
        List<DashNotice> out = new ArrayList<>();
        if (table.isTruncated()) out.add(notice("TABLE_TRUNCATED", "info", "降级表格仅展示前 " + table.getShownRows() + " 行，共 " + table.getTotalRows() + " 行。"));
        return out;
    }

    private static CardView degradeToTable(CardView base, String reason, TableView table, List<DashNotice> extraNotices) {
        base.setState("degraded");
        base.setRenderKind("table");
        DegradeView dg = new DegradeView();
        dg.setReason(reason);
        dg.setFallbackType("table");
        base.setDegrade(dg);
        base.setTable(table);
        List<DashNotice> notices = new ArrayList<>();
        if (extraNotices != null) notices.addAll(extraNotices);
        notices.addAll(degradedTableNotice(table));
        base.setNotices(notices);
        base.setChart(null);
        base.setShowLegend(false);
        base.setLegend(new ArrayList<>());
        return base;
    }

    // ==================================================================== 表格

    private static List<TableColumnView> tableColumnsFrom(List<String> paths, Map<String, FieldDef> fields) {
        List<String> labels = new ArrayList<>();
        for (String path : paths) {
            FieldDef f = fields.get(path);
            labels.add(f != null && f.label != null && !f.label.isEmpty() ? f.label : path);
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String l : labels) counts.put(l, counts.getOrDefault(l, 0) + 1);
        List<TableColumnView> out = new ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            TableColumnView c = new TableColumnView();
            c.setPath(paths.get(i));
            c.setTitle(paths.get(i));
            c.setLabel(counts.getOrDefault(labels.get(i), 0) > 1 ? paths.get(i) : labels.get(i));
            out.add(c);
        }
        return out;
    }

    private static TableCellView cellFromRaw(JsonNode raw) {
        TableCellView c = new TableCellView();
        if (raw == null || raw.isNull() || raw.isMissingNode()) {
            c.setText(MISSING_TEXT);
            c.setMissing(true);
        } else if (raw.isBoolean()) {
            c.setText(raw.asBoolean() ? "true" : "false");
            c.setMissing(false);
        } else {
            c.setText(jsString(raw));
            c.setMissing(false);
        }
        return c;
    }

    private static TableView buildCustomTable(List<TableColumnView> columns, List<TableRowView> rows) {
        int missing = 0;
        for (TableRowView r : rows) for (TableCellView c : r.getCells()) if (c.isMissing()) missing++;
        TableView t = new TableView();
        t.setColumns(columns);
        t.setRows(rows);
        t.setTotalRows(rows.size());
        t.setShownRows(rows.size());
        t.setTruncated(false);
        t.setMissingCells(missing);
        return t;
    }

    private static TableView buildTableFromRows(List<String> paths, List<JsonNode> rows, Map<String, FieldDef> fields, int limit) {
        List<TableColumnView> columns = tableColumnsFrom(paths, fields);
        int shownCount = Math.min(rows.size(), limit);
        int missing = 0;
        List<TableRowView> out = new ArrayList<>();
        for (int i = 0; i < shownCount; i++) {
            JsonNode row = rows.get(i);
            TableRowView tr = new TableRowView();
            tr.setKey("row:" + i);
            for (TableColumnView col : columns) {
                TableCellView c = cellFromRaw(row == null ? null : row.get(col.getPath()));
                if (c.isMissing()) missing++;
                tr.getCells().add(c);
            }
            out.add(tr);
        }
        TableView t = new TableView();
        t.setColumns(columns);
        t.setRows(out);
        t.setTotalRows(rows.size());
        t.setShownRows(out.size());
        t.setTruncated(rows.size() > out.size());
        t.setMissingCells(missing);
        return t;
    }

    private static CardView buildTableCard(CardDef card, BuildCtx ctx, CardView base) {
        JsonNode rawCols = card.encoding.get("columns");
        if (rawCols == null || !rawCols.isArray() || rawCols.isEmpty()) {
            return errorCard(base, "表格卡片缺少 columns 字段引用，无法渲染表格。");
        }
        List<String> cols = new ArrayList<>();
        for (JsonNode cn : rawCols) {
            if (cn != null && cn.isTextual() && ctx.ds.fieldMap.containsKey(cn.textValue())) cols.add(cn.textValue());
        }
        if (cols.isEmpty()) return errorCard(base, "表格卡片的列未引用已校验字段，无法渲染表格。");
        TableView table = buildTableFromRows(cols, ctx.rows, ctx.ds.fieldMap, MAX_TABLE_ROWS);
        List<DashNotice> notices = new ArrayList<>();
        if (ctx.rows.isEmpty()) notices.add(notice("NO_ROWS", "info", "当前筛选条件下无记录。"));
        if (table.getMissingCells() > 0) notices.add(notice("MISSING_CELLS", "info", "表格中有 " + table.getMissingCells() + " 个空值单元格，显示为“未知”，不补 0。"));
        if (table.isTruncated()) notices.add(notice("TABLE_TRUNCATED", "info", "仅展示前 " + table.getShownRows() + " 行，共 " + table.getTotalRows() + " 行。"));
        base.setRenderKind("table");
        base.setTable(table);
        base.setState(table.getTotalRows() == 0 ? "ready" : base.getState());
        base.setNotices(notices);
        return base;
    }

    // ==================================================================== KPI

    private static CardView buildKpiCard(CardDef card, BuildCtx ctx, CardView base) {
        Ref ref = readRef(card.encoding.get("value"));
        MeasureDef measure = resolveMeasureRef(ref, ctx.measures, ctx.ds.fieldMap);
        if (ref == null || measure == null) return errorCard(base, "指标卡未引用已定义的度量，无法渲染。");
        MeasureResult res = computeMeasureRows(ctx.rows, measure);
        Double value = res.value != null && Double.isFinite(res.value) ? res.value : null;
        String nullPolicy = measure.nullPolicy == null ? "display_unknown" : measure.nullPolicy;
        KpiView kpi = new KpiView();
        kpi.setMeasureId("measure".equals(ref.kind) ? ref.value : null);
        kpi.setLabel(measure.label);
        kpi.setFormula(measureExpression(measure));
        kpi.setValue(value);
        kpi.setValueText(formatNumber(value, measure.decimals));
        kpi.setUnit(measureUnitText(measure.unit));
        kpi.setDecimals(measure.decimals);
        kpi.setNullPolicy(nullPolicy);
        kpi.setNullPolicyText("exclude_from_aggregate".equals(nullPolicy) ? "空值不参与聚合" : "空值显示未知、不补 0");
        kpi.setMissing(value == null);
        kpi.setRowCount(ctx.rows.size());
        kpi.setNonNullCount(res.nonNullCount);
        kpi.setNullCount(res.nullCount);
        kpi.setIgnoredNonNumeric(res.ignoredNonNumeric);
        List<DashNotice> notices = new ArrayList<>();
        if (ctx.rows.isEmpty()) {
            notices.add(notice("NO_ROWS", "info", "当前筛选条件下无记录" + (value == null ? "，指标结果未知。" : "，计数为 " + formatNumber(value, measure.decimals) + "。")));
        }
        if (value == null) {
            notices.add(notice("MISSING_VALUE", "warn", "度量“" + measure.label + "”在已校验数据中无有效数值，显示“未知”，不按 0 显示。"));
        } else if (!"count_rows".equals(measure.op) && (res.nullCount > 0 || res.ignoredNonNumeric > 0)) {
            notices.add(notice("NULLS_EXCLUDED", "info", "有 " + res.nullCount + " 行为空值" + (res.ignoredNonNumeric > 0 ? "、" + res.ignoredNonNumeric + " 行非数值" : "") + "，未参与聚合，不按 0 计。"));
        }
        base.setRenderKind("kpi");
        base.setKpi(kpi);
        base.setNotices(notices);
        base.setState(value == null ? "sparse" : "ready");
        return base;
    }

    // ==================================================================== 柱状 / 折线

    private static final class SeriesSpec {
        String sk;
        String name;
        String color;
    }

    private static final class CategoryBucket {
        String key;
        String label;
        JsonNode raw;
        Double ts;
        List<JsonNode> rows = new ArrayList<>();
        Map<String, List<JsonNode>> seriesRows = new LinkedHashMap<>();
    }

    private static CardView buildCartesianCard(CardDef card, BuildCtx ctx, CardView base, String chartType) {
        ObjectNode enc = card.encoding;
        Ref xRef = readRef(enc.get("x"));
        Ref yRef = readRef(enc.get("y"));
        Ref sRef = readRef(enc.get("seriesBy"));
        MeasureDef measure = resolveMeasureRef(yRef, ctx.measures, ctx.ds.fieldMap);
        String typeCn = "line".equals(chartType) ? "折线图" : "柱状图";
        if (xRef == null || !"field".equals(xRef.kind) || !ctx.ds.fieldMap.containsKey(xRef.value) || yRef == null || measure == null) {
            return errorCard(base, typeCn + "缺少有效的横轴字段或度量引用，无法渲染。");
        }
        FieldDef xMeta = ctx.ds.fieldMap.get(xRef.value);
        if ("line".equals(chartType) && !isTemporal(xMeta.dataType)) {
            TableView table = buildCartesianFallbackTable(card, ctx, chartType, new ArrayList<>(), null, null, null);
            return degradeToTable(base, "折线图横轴字段“" + xMeta.label + "”不是时间类型，无法按时间轴绘制，已降级为基础表格。", table, new ArrayList<>());
        }
        String seriesField = sRef != null && "field".equals(sRef.kind) && ctx.ds.fieldMap.containsKey(sRef.value) ? sRef.value : null;
        Map<String, CategoryBucket> buckets = new LinkedHashMap<>();
        Map<String, String> seriesLabels = new LinkedHashMap<>();
        int invalidTimeCount = 0;

        for (JsonNode row : ctx.rows) {
            String key;
            String label;
            JsonNode raw;
            Double ts = null;
            if ("line".equals(chartType)) {
                Double ms = toTimestamp(row == null ? null : row.get(xRef.value));
                if (ms == null) {
                    invalidTimeCount++;
                    continue;
                }
                ts = ms;
                key = "ts:" + jsNumberToString(ms);
                label = formatTimestampValue(ms);
                raw = row == null ? null : norm(row.get(xRef.value));
            } else {
                JsonNode rv = row == null ? null : norm(row.get(xRef.value));
                raw = rv;
                key = scalarKey(raw);
                label = scalarLabel(raw);
                if (isTemporal(xMeta.dataType) && raw != null) {
                    Double ms = toTimestamp(raw);
                    if (ms != null) label = formatTimestampValue(ms);
                }
            }
            CategoryBucket bucket = buckets.get(key);
            if (bucket == null) {
                bucket = new CategoryBucket();
                bucket.key = key;
                bucket.label = label;
                bucket.raw = raw;
                bucket.ts = ts;
                buckets.put(key, bucket);
            }
            bucket.rows.add(row);
            String sk;
            if (seriesField != null) {
                sk = scalarKey(row == null ? null : norm(row.get(seriesField)));
                if (!seriesLabels.containsKey(sk)) seriesLabels.put(sk, scalarLabel(row == null ? null : norm(row.get(seriesField))));
            } else {
                sk = "__all__";
            }
            bucket.seriesRows.computeIfAbsent(sk, k -> new ArrayList<>()).add(row);
        }

        List<CategoryBucket> bucketsList = new ArrayList<>(buckets.values());
        if ("line".equals(chartType)) {
            bucketsList.sort((a, b) -> {
                int c = Double.compare(a.ts == null ? 0d : a.ts, b.ts == null ? 0d : b.ts);
                if (c != 0) return c;
                return a.key.compareTo(b.key);
            });
        } else if (card.sort != null && card.sort.by != null && !card.sort.by.isEmpty()) {
            String by = card.sort.by;
            int dir = "desc".equals(card.sort.direction) ? -1 : 1;
            MeasureDef sortMeasure = ctx.measures.get(by);
            if (sortMeasure == null && by.equals(measure.measureId)) sortMeasure = measure;
            final MeasureDef sm = sortMeasure;
            final String sortBy = by;
            Map<String, JsonNode> keyCache = new LinkedHashMap<>();
            for (CategoryBucket b : bucketsList) {
                JsonNode kval = null;
                if (sm != null) {
                    Double v = computeMeasureRows(b.rows, sm).value;
                    if (v != null && Double.isFinite(v)) kval = JsonNodeFactory.instance.numberNode(v);
                } else if (sortBy.equals(xRef.value)) {
                    kval = b.raw;
                } else {
                    for (JsonNode r : b.rows) {
                        JsonNode v = r == null ? null : norm(r.get(sortBy));
                        if (v != null) { kval = v; break; }
                    }
                }
                keyCache.put(b.key, kval);
            }
            bucketsList = new ArrayList<>(bucketsList);
            bucketsList.sort((a, b) -> {
                JsonNode ka = keyCache.get(a.key);
                JsonNode kb = keyCache.get(b.key);
                if (ka == null && kb == null) return 0;
                if (ka == null) return 1;
                if (kb == null) return -1;
                return compareNonNull(ka, kb) * dir;
            });
        }

        List<String> rawSeriesKeys = new ArrayList<>();
        if (seriesField != null) rawSeriesKeys.addAll(seriesLabels.keySet());
        else rawSeriesKeys.add("__all__");
        List<SeriesSpec> rawSeries = new ArrayList<>();
        for (int i = 0; i < rawSeriesKeys.size(); i++) {
            String sk = rawSeriesKeys.get(i);
            SeriesSpec s = new SeriesSpec();
            s.sk = sk;
            if (seriesField != null) {
                String nm = seriesLabels.get(sk);
                s.name = nm == null || nm.isEmpty() ? MISSING_TEXT : nm;
            } else {
                s.name = measure.label;
            }
            s.color = CHART_PALETTE[i % CHART_PALETTE.length];
            rawSeries.add(s);
        }

        int invalidNumericCount = 0;
        List<List<Double>> matrixAll = new ArrayList<>();
        for (SeriesSpec s : rawSeries) {
            List<Double> vals = new ArrayList<>();
            for (CategoryBucket b : bucketsList) {
                List<JsonNode> sr = b.seriesRows.get(s.sk);
                if (sr == null || sr.isEmpty()) {
                    vals.add(null);
                    continue;
                }
                MeasureResult res = computeMeasureRows(sr, measure);
                invalidNumericCount += res.ignoredNonNumeric;
                Double v = res.value;
                vals.add(v != null && Double.isFinite(v) ? v : null);
            }
            matrixAll.add(vals);
        }

        List<SeriesSpec> nonEmpty = new ArrayList<>();
        List<List<Double>> nonEmptyVals = new ArrayList<>();
        for (int i = 0; i < rawSeries.size(); i++) {
            boolean any = false;
            for (Double v : matrixAll.get(i)) if (v != null) { any = true; break; }
            if (any) {
                nonEmpty.add(rawSeries.get(i));
                nonEmptyVals.add(matrixAll.get(i));
            }
        }
        int droppedSeries = rawSeries.size() - nonEmpty.size();
        int renderedTotal = bucketsList.size() * nonEmpty.size();
        int validCount = 0;
        for (List<Double> vals : nonEmptyVals) for (Double v : vals) if (v != null) validCount++;
        int renderedMissing = renderedTotal - validCount;
        int validTimePoints;
        if ("line".equals(chartType)) {
            validTimePoints = 0;
            for (int ci = 0; ci < bucketsList.size(); ci++) {
                boolean any = false;
                for (List<Double> vals : nonEmptyVals) if (vals.get(ci) != null) { any = true; break; }
                if (any) validTimePoints++;
            }
        } else {
            validTimePoints = bucketsList.size();
        }
        int maxSeriesValid = 0;
        for (List<Double> vals : nonEmptyVals) {
            int cnt = 0;
            for (Double v : vals) if (v != null) cnt++;
            maxSeriesValid = Math.max(maxSeriesValid, cnt);
        }

        List<DashNotice> notices = new ArrayList<>();
        if (invalidTimeCount > 0) notices.add(notice("INVALID_TIME", "warn", invalidTimeCount + " 条记录的时间无法解析，未参与折线绘制。"));
        if (invalidNumericCount > 0) notices.add(notice("INVALID_VALUES", "warn", invalidNumericCount + " 个数值单元格为非数值，已忽略且不按 0 计入聚合。"));
        if (droppedSeries > 0) notices.add(notice("EMPTY_SERIES", "warn", droppedSeries + " 个系列在全部" + ("line".equals(chartType) ? "时间点" : "分类") + "上均无有效数值，未绘制。"));

        String degradeReason = "";
        if (ctx.rows.isEmpty()) {
            degradeReason = "当前筛选条件下无记录，无法绘制" + typeCn + "，已降级为基础表格。";
        } else if (bucketsList.isEmpty()) {
            degradeReason = ("line".equals(chartType) && invalidTimeCount > 0 ? "全部记录的时间均无法解析" : "没有可用分类") + "，无法绘制" + typeCn + "，已降级为基础表格。";
        } else if (validCount == 0) {
            degradeReason = "全部度量值缺失（或非数值），无法绘制" + typeCn + "，已降级为基础表格。";
        } else if ("line".equals(chartType) && validTimePoints < 2) {
            degradeReason = "有效时间点仅 " + validTimePoints + " 个，无法形成趋势，已降级为基础表格。";
        } else if ("line".equals(chartType) && rawSeries.size() > 1 && maxSeriesValid < 2) {
            degradeReason = "按系列拆分后每个系列均不足 2 个有效时间点，无法形成趋势，已降级为基础表格。";
        }

        if (!degradeReason.isEmpty()) {
            TableView table = buildCartesianFallbackTable(card, ctx, chartType, rawSeries, bucketsList, matrixAll, measure);
            return degradeToTable(base, degradeReason, table, notices);
        }

        String unit = measureUnitText(measure.unit);
        if (renderedMissing > 0) {
            notices.add(notice("MISSING_VALUES", "warn", "line".equals(chartType)
                    ? renderedMissing + " 个时间点×系列位置无有效数值，折线在缺失处断开，不按 0 绘制。"
                    : renderedMissing + " 个分类×系列数据点缺失，柱体留空，不按 0 绘制。"));
        }
        boolean sparse;
        if ("line".equals(chartType)) {
            boolean someSingle = false;
            for (List<Double> vals : nonEmptyVals) {
                int cnt = 0;
                for (Double v : vals) if (v != null) cnt++;
                if (cnt < 2) { someSingle = true; break; }
            }
            sparse = validTimePoints < 3 || renderedMissing / (double) Math.max(1, renderedTotal) >= 0.4 || (nonEmpty.size() > 1 && someSingle);
            if (sparse) {
                notices.add(notice("SPARSE_DATA", "warn", "数据较稀疏：" + validTimePoints + " 个有效时间点、" + validCount + "/" + renderedTotal + " 个有效值"
                        + (nonEmpty.size() > 1 && someSingle ? "，部分系列不足 2 个有效点" : "") + "；趋势仅供参考，缺失处不连线、不补 0。"));
            }
        } else {
            sparse = validCount < 2 || validCount / (double) Math.max(1, renderedTotal) < 0.4;
            if (sparse) {
                notices.add(notice("SPARSE_DATA", "warn", "有效数据点较少（" + validCount + "/" + renderedTotal + "），图形较稀疏，请谨慎解读；缺失处留空、不补 0。"));
            }
        }

        BarLineModel model = new BarLineModel();
        model.setChartType(chartType);
        for (CategoryBucket b : bucketsList) model.getCategories().add(b.label);
        // 与 TS 一致：柱状/类别桶无时间戳时写 0；折线为真实毫秒时间戳
        for (CategoryBucket b : bucketsList) model.getTimestamps().add(b.ts == null ? 0d : b.ts);
        for (int i = 0; i < nonEmpty.size(); i++) {
            SeriesValues sv = new SeriesValues();
            sv.setName(nonEmpty.get(i).name);
            sv.setColor(nonEmpty.get(i).color);
            sv.setValues(new ArrayList<>(nonEmptyVals.get(i)));
            model.getSeries().add(sv);
        }
        model.setCategoryAxisName(axisTitle(xMeta.label == null || xMeta.label.isEmpty() ? xRef.value : xMeta.label, null));
        model.setValueAxisName(axisTitle(measure.label, measure.unit));
        model.setDecimals(measure.decimals);
        model.setUnit(unit.isEmpty() ? null : unit);
        model.setHorizontal("bar".equals(chartType) && Boolean.TRUE.equals(optBool(card, "horizontal")));
        model.setStacked("bar".equals(chartType) && Boolean.TRUE.equals(optBool(card, "stack")));
        model.setShowLabels(Boolean.TRUE.equals(optBool(card, "showLabels")));

        List<LegendItem> legend = new ArrayList<>();
        for (SeriesValues s : model.getSeries()) {
            LegendItem li = new LegendItem();
            li.setName(s.getName());
            li.setColor(s.getColor());
            legend.add(li);
        }
        boolean showLegend = !Boolean.FALSE.equals(optBool(card, "showLegend"));
        base.setState(sparse ? "sparse" : "ready");
        base.setRenderKind("echarts");
        base.setShowLegend(showLegend);
        base.setLegend(legend);
        base.setChart(model);
        base.setNotices(notices);
        return base;
    }

    private static int compareRawNumbers(double a, double b) {
        return a < b ? -1 : a > b ? 1 : 0;
    }

    static int compareNonNull(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) return compareRawNumbers(a.asDouble(), b.asDouble());
        if (a.isBoolean() && b.isBoolean()) return a.asBoolean() == b.asBoolean() ? 0 : (a.asBoolean() ? 1 : -1);
        String sa = jsString(a);
        String sb = jsString(b);
        int c = sa.compareTo(sb);
        return c < 0 ? -1 : c > 0 ? 1 : 0;
    }

    private static TableView buildCartesianFallbackTable(CardDef card, BuildCtx ctx, String chartType,
                                                         List<SeriesSpec> rawSeries, List<CategoryBucket> bucketsList,
                                                         List<List<Double>> matrixAll, MeasureDef measureArg) {
        ObjectNode enc = card.encoding;
        Ref xRef = readRef(enc.get("x"));
        Ref yRef = readRef(enc.get("y"));
        MeasureDef measure = measureArg != null ? measureArg : resolveMeasureRef(yRef, ctx.measures, ctx.ds.fieldMap);
        FieldDef xMeta = xRef != null && "field".equals(xRef.kind) ? ctx.ds.fieldMap.get(xRef.value) : null;
        String unit = measure != null ? measureUnitText(measure.unit) : "";

        List<TableColumnView> columns = new ArrayList<>();
        TableColumnView first = new TableColumnView();
        first.setPath(xRef != null ? xRef.value : "x");
        String xLabel = xMeta != null && xMeta.label != null && !xMeta.label.isEmpty() ? xMeta.label : (xRef != null ? xRef.value : "横轴");
        first.setLabel(xLabel + ("line".equals(chartType) ? "（时间）" : ""));
        first.setTitle(xRef != null ? xRef.value : "x");
        columns.add(first);

        List<SeriesSpec> series = rawSeries == null ? List.of() : rawSeries;
        if (series.isEmpty()) {
            Ref sField = readRef(enc.get("seriesBy"));
            FieldDef groupMeta = sField != null && "field".equals(sField.kind) ? ctx.ds.fieldMap.get(sField.value) : null;
            String measureLabel = measure != null ? measure.label + (!unit.isEmpty() ? " (" + unit + ")" : "") : "度量";
            TableColumnView ycol = new TableColumnView();
            ycol.setPath("y");
            ycol.setLabel(measureLabel);
            ycol.setTitle(measure != null ? (measure.field != null && !measure.field.isEmpty() ? measure.field : measure.measureId) : "y");
            columns.add(ycol);
            if (sField != null && "field".equals(sField.kind)) {
                TableColumnView gcol = new TableColumnView();
                gcol.setPath(sField.value);
                gcol.setLabel(groupMeta != null && groupMeta.label != null && !groupMeta.label.isEmpty() ? groupMeta.label : sField.value);
                gcol.setTitle(sField.value);
                columns.add(gcol);
            }
            int limit = Math.min(ctx.rows.size(), MAX_TABLE_ROWS);
            List<TableRowView> rows = new ArrayList<>();
            for (int i = 0; i < limit; i++) {
                JsonNode row = ctx.rows.get(i);
                JsonNode xraw = row == null ? null : norm(row.get(xRef == null ? "x" : xRef.value));
                JsonNode yraw = measure != null && measure.field != null && !measure.field.isEmpty() && row != null ? norm(row.get(measure.field)) : null;
                TableRowView tr = new TableRowView();
                tr.setKey("row:" + i);
                if ("line".equals(chartType) && xraw != null) {
                    Double ts = toTimestamp(xraw);
                    if (ts != null) {
                        TableCellView cc = new TableCellView();
                        cc.setText(formatTimestampValue(ts));
                        cc.setMissing(false);
                        tr.getCells().add(cc);
                    } else {
                        tr.getCells().add(cellFromRaw(xraw));
                    }
                } else {
                    tr.getCells().add(cellFromRaw(xraw));
                }
                if (yraw == null) {
                    TableCellView cc = new TableCellView();
                    cc.setText(MISSING_TEXT);
                    cc.setMissing(true);
                    tr.getCells().add(cc);
                } else if (yraw.isNumber()) {
                    TableCellView cc = new TableCellView();
                    cc.setText(formatNumber(yraw.asDouble(), measure != null ? measure.decimals : 0));
                    cc.setMissing(false);
                    tr.getCells().add(cc);
                } else {
                    tr.getCells().add(cellFromRaw(yraw));
                }
                if (sField != null && "field".equals(sField.kind)) tr.getCells().add(cellFromRaw(row == null ? null : row.get(sField.value)));
                rows.add(tr);
            }
            TableView t = buildCustomTable(columns, rows);
            t.setTotalRows(ctx.rows.size());
            t.setTruncated(ctx.rows.size() > rows.size());
            return t;
        }

        for (SeriesSpec s : series) {
            TableColumnView sc = new TableColumnView();
            sc.setPath("series:" + s.sk);
            sc.setLabel(s.name + (!unit.isEmpty() ? " (" + unit + ")" : ""));
            sc.setTitle(s.sk);
            columns.add(sc);
        }
        List<CategoryBucket> buckets = bucketsList == null ? List.of() : bucketsList;
        List<List<Double>> matrix = matrixAll == null ? List.of() : matrixAll;
        int limit = Math.min(buckets.size(), MAX_TABLE_ROWS);
        List<TableRowView> rows = new ArrayList<>();
        for (int ci = 0; ci < limit; ci++) {
            CategoryBucket b = buckets.get(ci);
            TableRowView tr = new TableRowView();
            tr.setKey("row:" + ci);
            TableCellView firstCell = new TableCellView();
            firstCell.setText("line".equals(chartType) && b.ts != null ? formatTimestampValue(b.ts) : b.label);
            firstCell.setMissing(b.raw == null && !"line".equals(chartType));
            tr.getCells().add(firstCell);
            for (int si = 0; si < series.size(); si++) {
                Double v = si < matrix.size() && ci < matrix.get(si).size() ? matrix.get(si).get(ci) : null;
                TableCellView cell = new TableCellView();
                if (v == null) {
                    cell.setText(MISSING_TEXT);
                    cell.setMissing(true);
                } else {
                    cell.setText(formatNumber(v, measure != null ? measure.decimals : 0));
                    cell.setMissing(false);
                }
                tr.getCells().add(cell);
            }
            rows.add(tr);
        }
        TableView t = buildCustomTable(columns, rows);
        t.setTotalRows(buckets.size());
        t.setTruncated(buckets.size() > limit);
        return t;
    }

    // ==================================================================== 饼图

    private static final class PieEntry {
        String key;
        String label;
        JsonNode raw;
        Double value;
        int rows;
    }

    private static CardView buildPieCard(CardDef card, BuildCtx ctx, CardView base) {
        ObjectNode enc = card.encoding;
        Ref cRef = readRef(enc.get("category"));
        Ref vRef = readRef(enc.get("value"));
        MeasureDef measure = resolveMeasureRef(vRef, ctx.measures, ctx.ds.fieldMap);
        if (cRef == null || !"field".equals(cRef.kind) || !ctx.ds.fieldMap.containsKey(cRef.value) || vRef == null || measure == null) {
            return errorCard(base, "饼图缺少有效的类别字段或度量引用，无法渲染。");
        }
        FieldDef cMeta = ctx.ds.fieldMap.get(cRef.value);
        String unit = measureUnitText(measure.unit);

        Map<String, List<JsonNode>> groupRows = new LinkedHashMap<>();
        Map<String, String> groupLabels = new LinkedHashMap<>();
        Map<String, JsonNode> groupRaws = new LinkedHashMap<>();
        for (JsonNode row : ctx.rows) {
            JsonNode raw = row == null ? null : norm(row.get(cRef.value));
            String key = scalarKey(raw);
            if (!groupRows.containsKey(key)) {
                groupRows.put(key, new ArrayList<>());
                groupLabels.put(key, scalarLabel(raw));
                groupRaws.put(key, raw);
            }
            groupRows.get(key).add(row);
        }
        List<PieEntry> entries = new ArrayList<>();
        int pieInvalidNumericCount = 0;
        for (Map.Entry<String, List<JsonNode>> e : groupRows.entrySet()) {
            MeasureResult res = computeMeasureRows(e.getValue(), measure);
            pieInvalidNumericCount += res.ignoredNonNumeric;
            PieEntry pe = new PieEntry();
            pe.key = e.getKey();
            pe.label = groupLabels.get(e.getKey());
            pe.raw = groupRaws.get(e.getKey());
            pe.value = res.value != null && Double.isFinite(res.value) ? res.value : null;
            pe.rows = e.getValue().size();
            entries.add(pe);
        }
        if (card.sort != null && card.sort.by != null && !card.sort.by.isEmpty()) {
            String by = card.sort.by;
            int dir = "desc".equals(card.sort.direction) ? -1 : 1;
            entries = new ArrayList<>(entries);
            entries.sort((a, b) -> {
                JsonNode ka;
                JsonNode kb;
                if (by.equals(measure.measureId) || by.equals(vRef.value) || "value".equals(by)) {
                    ka = a.value == null ? null : JsonNodeFactory.instance.numberNode(a.value);
                    kb = b.value == null ? null : JsonNodeFactory.instance.numberNode(b.value);
                } else if (by.equals(cRef.value) || "category".equals(by)) {
                    ka = a.raw;
                    kb = b.raw;
                } else {
                    ka = JsonNodeFactory.instance.textNode(a.label == null ? "" : a.label);
                    kb = JsonNodeFactory.instance.textNode(b.label == null ? "" : b.label);
                }
                if (ka == null && kb == null) return 0;
                if (ka == null) return 1;
                if (kb == null) return -1;
                return compareNonNull(ka, kb) * dir;
            });
        }

        List<PieEntry> missingEntries = new ArrayList<>();
        List<PieEntry> negativeEntries = new ArrayList<>();
        List<PieEntry> zeroEntries = new ArrayList<>();
        List<PieEntry> positiveEntries = new ArrayList<>();
        double positiveTotal = 0;
        for (PieEntry e : entries) {
            if (e.value == null) missingEntries.add(e);
            else if (e.value < 0) negativeEntries.add(e);
            else if (e.value == 0) zeroEntries.add(e);
            else {
                positiveEntries.add(e);
                positiveTotal += e.value;
            }
        }
        List<DashNotice> notices = new ArrayList<>();
        if (pieInvalidNumericCount > 0) notices.add(notice("INVALID_VALUES", "warn", pieInvalidNumericCount + " 个数值单元格为非数值，已忽略且不按 0 计入构成。"));
        if (entries.size() > 8) notices.add(notice("MANY_CATEGORIES", "info", "类别数 " + entries.size() + " 超过 8 个，建议合并“其他”类别并展示口径。"));
        if (!negativeEntries.isEmpty()) notices.add(notice("NEGATIVE_EXCLUDED", "warn", negativeEntries.size() + " 个类别为负值，已从构成图中排除，不按 0 绘制。"));
        if (!missingEntries.isEmpty()) notices.add(notice("MISSING_VALUES", "warn", missingEntries.size() + " 个类别数值缺失，未纳入饼图（不补 0）。"));
        if (!zeroEntries.isEmpty()) notices.add(notice("ZERO_CATEGORIES", "info", zeroEntries.size() + " 个类别数值为 0，不绘制扇区。"));

        String degradeReason = "";
        if (ctx.rows.isEmpty()) {
            degradeReason = "当前筛选条件下无记录，无法绘制饼图，已降级为基础表格。";
        } else if (positiveEntries.isEmpty()) {
            if (!negativeEntries.isEmpty() && missingEntries.isEmpty() && zeroEntries.isEmpty()) {
                degradeReason = "全部类别均为负值，排除后没有可用的构成数值，已降级为基础表格。";
            } else if (!missingEntries.isEmpty() && zeroEntries.isEmpty() && negativeEntries.isEmpty()) {
                degradeReason = "所有类别数值均缺失，无法形成构成图，已降级为基础表格。";
            } else if (!zeroEntries.isEmpty() && missingEntries.isEmpty() && negativeEntries.isEmpty()) {
                degradeReason = "所有类别数值均为 0，无法形成构成图，已降级为基础表格。";
            } else {
                degradeReason = "没有可用的正值类别，无法形成构成图，已降级为基础表格。";
            }
        } else if (positiveEntries.size() == 1) {
            degradeReason = "仅 1 个有效正值类别（其余缺失、为 0 或为负），无法体现构成，已降级为基础表格。";
        }
        if (!degradeReason.isEmpty()) {
            List<TableColumnView> columns = new ArrayList<>();
            TableColumnView c1 = new TableColumnView();
            c1.setPath(cRef.value);
            c1.setLabel(cMeta.label == null || cMeta.label.isEmpty() ? cRef.value : cMeta.label);
            c1.setTitle(cRef.value);
            columns.add(c1);
            TableColumnView c2 = new TableColumnView();
            c2.setPath("value");
            c2.setLabel(measure.label + (!unit.isEmpty() ? " (" + unit + ")" : ""));
            c2.setTitle(measure.field != null && !measure.field.isEmpty() ? measure.field : measure.measureId);
            columns.add(c2);
            int limit = Math.min(entries.size(), MAX_TABLE_ROWS);
            List<TableRowView> rows = new ArrayList<>();
            for (int i = 0; i < limit; i++) {
                PieEntry e = entries.get(i);
                TableRowView tr = new TableRowView();
                tr.setKey("row:" + i);
                tr.getCells().add(cellFromRaw(e.raw));
                TableCellView vc = new TableCellView();
                if (e.value == null) {
                    vc.setText(MISSING_TEXT);
                    vc.setMissing(true);
                } else {
                    vc.setText(formatNumber(e.value, measure.decimals));
                    vc.setMissing(false);
                }
                tr.getCells().add(vc);
                rows.add(tr);
            }
            TableView table = buildCustomTable(columns, rows);
            table.setTotalRows(entries.size());
            table.setTruncated(entries.size() > rows.size());
            return degradeToTable(base, degradeReason, table, notices);
        }

        PieModel model = new PieModel();
        model.setMeasureLabel(measure.label);
        model.setUnit(unit.isEmpty() ? null : unit);
        model.setDecimals(measure.decimals);
        model.setTotal(positiveTotal);
        List<LegendItem> legend = new ArrayList<>();
        for (int i = 0; i < positiveEntries.size(); i++) {
            PieEntry e = positiveEntries.get(i);
            PieSlice s = new PieSlice();
            s.setName(e.label);
            s.setValue(e.value);
            s.setColor(CHART_PALETTE[i % CHART_PALETTE.length]);
            s.setPercent(positiveTotal > 0 ? e.value / positiveTotal * 100 : 0);
            model.getSlices().add(s);
            LegendItem li = new LegendItem();
            li.setName(s.getName());
            li.setColor(s.getColor());
            li.setValueText(formatNumber(s.getValue(), measure.decimals) + (!unit.isEmpty() ? " " + unit : ""));
            li.setPercentText(jsToFixed(s.getPercent(), 1) + "%");
            legend.add(li);
        }
        boolean sparse = model.getSlices().size() == 2;
        if (sparse) notices.add(notice("SPARSE_DATA", "warn", "有效构成类别仅 2 个，构成较简单，请结合指标卡与明细解读。"));
        boolean showLegend = !Boolean.FALSE.equals(optBool(card, "showLegend"));
        base.setState(sparse ? "sparse" : "ready");
        base.setRenderKind("echarts");
        base.setShowLegend(showLegend);
        base.setLegend(legend);
        base.setChart(model);
        base.setNotices(notices);
        return base;
    }

    // ==================================================================== 散点

    private static final class PointInfo {
        String label;
        String unit;
        int decimals;
    }

    private static final class ScatterGroup {
        String name;
        String color;
        List<ScatterPoint> points = new ArrayList<>();
    }

    private static PointInfo infoOf(Ref ref, BuildCtx ctx) {
        if (ref == null) return null;
        PointInfo p = new PointInfo();
        if ("measure".equals(ref.kind)) {
            MeasureDef m = ctx.measures.get(ref.value);
            if (m == null) return null;
            p.label = m.label == null || m.label.isEmpty() ? ref.value : m.label;
            String u = measureUnitText(m.unit);
            p.unit = u.isEmpty() ? null : u;
            p.decimals = m.decimals;
            return p;
        }
        FieldDef f = ctx.ds.fieldMap.get(ref.value);
        if (f == null) return null;
        p.label = f.label == null || f.label.isEmpty() ? f.path : f.label;
        p.unit = null;
        p.decimals = "integer".equals(f.dataType) ? 0 : 2;
        return p;
    }

    private static Double pointValue(Ref ref, JsonNode row, BuildCtx ctx) {
        if ("measure".equals(ref.kind)) {
            MeasureDef def = ctx.measures.get(ref.value);
            if (def == null) return null;
            MeasureResult res = computeMeasureRows(List.of(row), def);
            return res.value != null && Double.isFinite(res.value) ? res.value : null;
        }
        JsonNode raw = row == null ? null : row.get(ref.value);
        if (raw != null && raw.isNumber() && Double.isFinite(raw.asDouble())) return raw.asDouble();
        return null;
    }

    private static CardView buildScatterCard(CardDef card, BuildCtx ctx, CardView base) {
        ObjectNode enc = card.encoding;
        Ref xRef = readRef(enc.get("x"));
        Ref yRef = readRef(enc.get("y"));
        Ref sizeRef = readRef(enc.get("size"));
        Ref seriesRef = readRef(enc.get("seriesBy"));
        Ref colorRef = readRef(enc.get("color"));
        if (xRef == null || yRef == null) return errorCard(base, "散点图缺少 x/y 数值引用，无法渲染。");
        PointInfo xInfo = infoOf(xRef, ctx);
        PointInfo yInfo = infoOf(yRef, ctx);
        if (xInfo == null || yInfo == null) return errorCard(base, "散点图的 x/y 引用了未定义的字段或度量，无法渲染。");
        PointInfo sizeInfo = sizeRef != null ? infoOf(sizeRef, ctx) : null;

        List<String> groupFields = new ArrayList<>();
        String sf = seriesRef != null && "field".equals(seriesRef.kind) ? seriesRef.value : null;
        String cf = colorRef != null && "field".equals(colorRef.kind) ? colorRef.value : null;
        if (sf != null && ctx.ds.fieldMap.containsKey(sf)) groupFields.add(sf);
        if (cf != null && ctx.ds.fieldMap.containsKey(cf) && !groupFields.contains(cf)) groupFields.add(cf);

        List<ScatterGroup> groups = new ArrayList<>();
        Map<String, Integer> groupIndex = new LinkedHashMap<>();
        int skipped = 0;
        int sizeInvalid = 0;
        int validPoints = 0;
        for (JsonNode row : ctx.rows) {
            Double xv = pointValue(xRef, row, ctx);
            Double yv = pointValue(yRef, row, ctx);
            if (xv == null || yv == null) {
                skipped++;
                continue;
            }
            String name = "散点";
            if (!groupFields.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < groupFields.size(); i++) {
                    if (i > 0) sb.append(" / ");
                    sb.append(scalarLabel(row == null ? null : norm(row.get(groupFields.get(i)))));
                }
                name = sb.toString();
            }
            Integer gi = groupIndex.get(name);
            if (gi == null) {
                gi = groups.size();
                groupIndex.put(name, gi);
                ScatterGroup g = new ScatterGroup();
                g.name = name;
                g.color = CHART_PALETTE[gi % CHART_PALETTE.length];
                groups.add(g);
            }
            Double sv = null;
            if (sizeRef != null) {
                sv = pointValue(sizeRef, row, ctx);
                if (sv == null || sv < 0 || !Double.isFinite(sv)) {
                    sizeInvalid++;
                    sv = null;
                }
            }
            ScatterPoint p = new ScatterPoint();
            p.setX(xv);
            p.setY(yv);
            p.setSize(sv);
            groups.get(gi).points.add(p);
            validPoints++;
        }
        Set<String> coordKeys = new LinkedHashSet<>();
        double maxSizeVal = 0;
        for (ScatterGroup g : groups) {
            for (ScatterPoint p : g.points) {
                coordKeys.add(jsNumberToString(p.getX()) + "\u0001" + jsNumberToString(p.getY()));
                if (p.getSize() != null && p.getSize() > maxSizeVal) maxSizeVal = p.getSize();
            }
        }
        boolean hasSize = sizeRef != null && maxSizeVal > 0;

        List<DashNotice> notices = new ArrayList<>();
        if (skipped > 0) notices.add(notice("MISSING_VALUES", "warn", skipped + " 条记录的横轴或纵轴数值缺失/非数值，未绘制散点（不按 0 处理）。"));
        if (sizeRef != null && sizeInvalid > 0) notices.add(notice("SIZE_MISSING", "info", sizeInvalid + " 个有效数据点的大小字段缺失或为负，以默认点大小显示（不按 0 处理）。"));
        if (sizeRef != null && !hasSize) notices.add(notice("SIZE_UNAVAILABLE", "info", "大小字段全部为 0 或缺失，无法编码点大小，已统一使用默认点大小。"));

        String degradeReason = "";
        if (ctx.rows.isEmpty()) {
            degradeReason = "当前筛选条件下无记录，无法绘制散点图，已降级为基础表格。";
        } else if (validPoints == 0) {
            degradeReason = "没有同时具备有效横轴与纵轴数值的数据点，无法绘制散点图，已降级为基础表格。";
        } else if (validPoints == 1) {
            degradeReason = "有效散点仅 1 个，无法形成分布/相关图，已降级为基础表格。";
        } else if (coordKeys.size() == 1) {
            degradeReason = "全部有效散点的坐标完全相同，无法反映分布，已降级为基础表格。";
        }

        if (!degradeReason.isEmpty()) {
            List<TableColumnView> columns = new ArrayList<>();
            TableColumnView c1 = new TableColumnView();
            c1.setPath(xRef.value);
            c1.setLabel(xInfo.label + (xInfo.unit != null ? " (" + xInfo.unit + ")" : ""));
            c1.setTitle(xRef.value);
            columns.add(c1);
            TableColumnView c2 = new TableColumnView();
            c2.setPath(yRef.value);
            c2.setLabel(yInfo.label + (yInfo.unit != null ? " (" + yInfo.unit + ")" : ""));
            c2.setTitle(yRef.value);
            columns.add(c2);
            if (sizeRef != null && sizeInfo != null) {
                TableColumnView c3 = new TableColumnView();
                c3.setPath(sizeRef.value);
                c3.setLabel(sizeInfo.label + (sizeInfo.unit != null ? " (" + sizeInfo.unit + ")" : ""));
                c3.setTitle(sizeRef.value);
                columns.add(c3);
            }
            for (String f : groupFields) {
                FieldDef fm = ctx.ds.fieldMap.get(f);
                TableColumnView gc = new TableColumnView();
                gc.setPath(f);
                gc.setLabel(fm.label == null || fm.label.isEmpty() ? f : fm.label);
                gc.setTitle(f);
                columns.add(gc);
            }
            int limit = Math.min(ctx.rows.size(), MAX_TABLE_ROWS);
            List<TableRowView> rows = new ArrayList<>();
            for (int i = 0; i < limit; i++) {
                JsonNode row = ctx.rows.get(i);
                TableRowView tr = new TableRowView();
                tr.setKey("row:" + i);
                for (Ref ref : new Ref[]{xRef, yRef}) {
                    Double v = pointValue(ref, row, ctx);
                    TableCellView tc = new TableCellView();
                    if (v == null) {
                        tc.setText(MISSING_TEXT);
                        tc.setMissing(true);
                    } else {
                        tc.setText(jsNumberToString(v));
                        tc.setMissing(false);
                    }
                    tr.getCells().add(tc);
                }
                if (sizeRef != null) {
                    Double v = pointValue(sizeRef, row, ctx);
                    TableCellView tc = new TableCellView();
                    if (v == null || v < 0) {
                        tc.setText(MISSING_TEXT);
                        tc.setMissing(true);
                    } else {
                        tc.setText(jsNumberToString(v));
                        tc.setMissing(false);
                    }
                    tr.getCells().add(tc);
                }
                for (String f : groupFields) tr.getCells().add(cellFromRaw(row == null ? null : row.get(f)));
                rows.add(tr);
            }
            TableView table = buildCustomTable(columns, rows);
            table.setTotalRows(ctx.rows.size());
            table.setTruncated(ctx.rows.size() > rows.size());
            return degradeToTable(base, degradeReason, table, notices);
        }

        boolean sparse = validPoints < 3;
        if (sparse) notices.add(notice("SPARSE_DATA", "warn", "有效散点仅 " + validPoints + " 个，分布/相关参考性有限；缺失或无效坐标不补 0。"));

        ScatterModel model = new ScatterModel();
        for (ScatterGroup g : groups) {
            if (g.points.isEmpty()) continue;
            ScatterSeries ss = new ScatterSeries();
            ss.setName(g.name);
            ss.setColor(g.color);
            for (ScatterPoint p : g.points) {
                ScatterPoint out = new ScatterPoint();
                out.setX(p.getX());
                out.setY(p.getY());
                out.setSize(p.getSize());
                double sym = 8;
                if (hasSize && p.getSize() != null && p.getSize() > 0) {
                    sym = 7 + Math.round(Math.sqrt(p.getSize() / maxSizeVal) * 17);
                }
                out.setSymbolSize(sym);
                ss.getPoints().add(out);
            }
            model.getSeries().add(ss);
        }
        model.setXAxisName(axisTitle(xInfo.label, xInfo.unit));
        model.setYAxisName(axisTitle(yInfo.label, yInfo.unit));
        model.setXLabel(xInfo.label);
        model.setYLabel(yInfo.label);
        model.setXUnit(xInfo.unit);
        model.setYUnit(yInfo.unit);
        model.setXDecimals(xInfo.decimals);
        model.setYDecimals(yInfo.decimals);
        model.setSizeLabel(sizeInfo != null ? sizeInfo.label : null);
        model.setSizeUnit(sizeInfo != null ? sizeInfo.unit : null);
        model.setSizeDecimals(sizeInfo != null ? sizeInfo.decimals : 0);
        model.setHasSize(hasSize);
        List<LegendItem> legend = new ArrayList<>();
        for (ScatterSeries ss : model.getSeries()) {
            LegendItem li = new LegendItem();
            li.setName(ss.getName());
            li.setColor(ss.getColor());
            legend.add(li);
        }
        boolean showLegend = !Boolean.FALSE.equals(optBool(card, "showLegend"));
        base.setState(sparse ? "sparse" : "ready");
        base.setRenderKind("echarts");
        base.setShowLegend(showLegend);
        base.setLegend(legend);
        base.setChart(model);
        base.setNotices(notices);
        return base;
    }

    // ==================================================================== dispatch

    private static CardView buildCard(CardDef card, BuildCtx ctx) {
        CardView base = cardBase(card, ctx);
        String ctype = card.type == null ? "" : card.type;
        switch (ctype) {
            case "bar":
            case "line":
                return buildCartesianCard(card, ctx, base, ctype);
            case "pie":
                return buildPieCard(card, ctx, base);
            case "scatter":
                return buildScatterCard(card, ctx, base);
            case "kpi":
                return buildKpiCard(card, ctx, base);
            case "table":
                return buildTableCard(card, ctx, base);
            default:
                return errorCard(base, "不支持的卡片类型：" + ctype);
        }
    }
}
