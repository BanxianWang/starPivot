package com.starpivot.module.ai.service.adaptive.export;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.framework.common.util.json.JsonUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T56 报表导出视图构建器：把同一轮 ValidatedDataset + ReportPresentation 按与前端 render.ts
 * 完全相同的确定性口径重算为“全量行”导出模型（筛选 → 分组/时间分桶 → 度量重算 → 排序 → 小计/合计）。
 *
 * <p>不访问网络/数据库/模型，不修改入参；缺失显示“未知”，空聚合不补 0，冲突只并列不裁决。
 * 这里只做服务端导出用的重算，界面渲染仍以 render.ts 为唯一来源；两侧由 T56 交叉一致性验收对齐。
 */
public final class AdaptiveReportViewModelBuilder {

    private static final ObjectMapper MAPPER = JsonUtils.getObjectMapper();
    private static final Set<String> TEMPORAL_TYPES = Set.of("date", "datetime", "time");
    private static final String MISSING_TEXT = "未知";
    private static final String NOT_RETURNED_TEXT = "未返回";
    private static final String PLACEHOLDER_TEXT = "—";
    private static final Pattern DATE_PREFIX = Pattern.compile("^([0-9]{4})-([0-9]{2})-([0-9]{2})");
    private static final Pattern TIME_PREFIX = Pattern.compile("^[0-9]{2}:[0-9]{2}");
    private static final Map<String, String> FORM_LABELS = new LinkedHashMap<>();
    private static final Map<String, String> OP_LABELS = new LinkedHashMap<>();
    private static final Map<String, String> GRANULARITY_LABELS = Map.of("day", "按天", "week", "按周", "month", "按月");
    static {
        FORM_LABELS.put("detail_table", "明细列表");
        FORM_LABELS.put("grouped_summary", "分组汇总列表");
        FORM_LABELS.put("time_series_table", "时间序列表");
        FORM_LABELS.put("metric_summary", "指标摘要列表");
        FORM_LABELS.put("crosstab", "交叉表");
        OP_LABELS.put("sum", "求和 sum");
        OP_LABELS.put("avg", "平均 avg");
        OP_LABELS.put("min", "最小 min");
        OP_LABELS.put("max", "最大 max");
        OP_LABELS.put("count_rows", "按行计数 count_rows");
        OP_LABELS.put("count_non_null", "非空计数 count_non_null");
        OP_LABELS.put("count_distinct", "去重计数 count_distinct");
    }

    private AdaptiveReportViewModelBuilder() {
    }

    private static final class FieldDef {
        String path;
        String label;
        String dataType;
    }

    private static final class MeasureDef {
        String measureId;
        String label;
        String op;
        String field;
        String unit;
        Integer decimals;
        String nullPolicy;
    }

    private static final class Pair {
        final JsonNode row;
        final int index;
        Pair(JsonNode row, int index) { this.row = row; this.index = index; }
    }

    private static final class WorkingRow {
        String kind;
        String key;
        List<JsonNode> sourceRows = new ArrayList<>();
        JsonNode rawRow;
        int originalIndex;
        Map<String, JsonNode> dimValues = new LinkedHashMap<>();
        List<JsonNode> subKey;
        Integer level;
        String totalLabelColumnId;
        Map<String, Double> measureCache = new HashMap<>();
    }

    private static final class Ctx {
        List<AdaptiveReportExportModel.Column> columns;
        Map<String, MeasureDef> measureDefs;
        Map<String, FieldDef> fields;
        Set<String> dimensionFieldSet = new HashSet<>();
        List<String> subtotalFields = new ArrayList<>();
        String totalLabel;
    }

    private static final class MeasureValue {
        Double value;
        long nonNullCount;
        long nullCount;
        int totalRowCount;
        long ignoredNonNumeric;
    }

    private static final class GroupAcc {
        List<JsonNode> keyVals = new ArrayList<>();
        List<JsonNode> rows = new ArrayList<>();
        int index;
    }

    private static final class TimeSeriesResult {
        List<WorkingRow> leaves = new ArrayList<>();
        Set<String> dimensionFieldSet = new HashSet<>();
    }

    // ==================================================================== 主入口

    public static AdaptiveReportExportModel build(JsonNode dataset, JsonNode presentation,
                                                    List<AdaptiveReportExportModel.SortView> sortOverride) {
        Objects.requireNonNull(dataset, "dataset");
        Objects.requireNonNull(presentation, "presentation");
        AdaptiveReportExportModel out = new AdaptiveReportExportModel();

        List<JsonNode> datasetRows = new ArrayList<>();
        JsonNode rowsNode = dataset.get("rows");
        if (rowsNode != null && rowsNode.isArray()) rowsNode.forEach(datasetRows::add);

        Map<String, FieldDef> fields = new LinkedHashMap<>();
        for (JsonNode f : dataset.path("fields")) {
            FieldDef fd = new FieldDef();
            fd.path = f.path("path").asText("");
            fd.label = f.path("label").asText("");
            fd.dataType = f.path("dataType").asText("string");
            fields.put(fd.path, fd);
        }
        Map<String, MeasureDef> measureDefs = new LinkedHashMap<>();
        for (JsonNode m : presentation.path("measures")) {
            MeasureDef md = new MeasureDef();
            md.measureId = m.path("measureId").asText("");
            md.label = m.path("label").asText("");
            md.op = m.path("op").asText("");
            md.field = t(m, "field");
            md.unit = t(m, "unit");
            JsonNode dec = m.get("decimals");
            if (dec != null && dec.isNumber()) md.decimals = dec.asInt();
            md.nullPolicy = t(m, "nullPolicy");
            measureDefs.put(md.measureId, md);
        }
        List<AdaptiveReportExportModel.Column> columns = buildColumns(presentation, measureDefs, fields);
        String form = presentation.path("form").asText("");

        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < datasetRows.size(); i++) pairs.add(new Pair(datasetRows.get(i), i));
        List<Pair> filteredPairs = applyFilters(pairs, presentation.path("filters"), fields);
        List<JsonNode> filteredRows = new ArrayList<>();
        for (Pair p : filteredPairs) filteredRows.add(p.row);

        List<AdaptiveReportExportModel.FilterView> filters = new ArrayList<>();
        for (JsonNode flt : presentation.path("filters")) {
            AdaptiveReportExportModel.FilterView fv = new AdaptiveReportExportModel.FilterView();
            fv.setField(flt.path("field").asText(""));
            fv.setLabel(fieldLabel(fields, fv.getField()));
            fv.setOperator(flt.path("operator").asText(""));
            String display = t(flt, "display");
            fv.setDisplay(display != null && !display.isEmpty() ? display : filterFallbackDisplay(flt));
            fv.setApplied(filterIsApplicable(flt));
            filters.add(fv);
        }

        Set<String> dimensionFieldSet = new HashSet<>();
        List<String> subtotalFields = new ArrayList<>();
        List<WorkingRow> leaves = new ArrayList<>();
        int leafCount = 0;
        List<AdaptiveReportExportModel.SortView> defaultSort = new ArrayList<>();

        if ("detail_table".equals(form)) {
            for (Pair p : filteredPairs) {
                WorkingRow wr = new WorkingRow();
                wr.kind = "detail";
                wr.key = "detail:" + p.index;
                wr.sourceRows.add(p.row);
                wr.rawRow = p.row;
                wr.originalIndex = p.index;
                leaves.add(wr);
            }
            leafCount = leaves.size();
        } else if ("metric_summary".equals(form)) {
            if (!filteredRows.isEmpty()) {
                WorkingRow wr = new WorkingRow();
                wr.kind = "metric";
                wr.key = "metric:summary";
                wr.sourceRows.addAll(filteredRows);
                wr.originalIndex = 0;
                leaves.add(wr);
            }
            leafCount = leaves.size();
        } else if ("grouped_summary".equals(form)) {
            List<String> byFields = new ArrayList<>();
            for (JsonNode g : presentation.path("groups")) for (JsonNode f : g.path("by")) {
                String fs = f.asText("");
                if (!byFields.contains(fs)) byFields.add(fs);
            }
            if (byFields.isEmpty()) {
                for (AdaptiveReportExportModel.Column col : columns) {
                    if ("dimension".equals(col.getKind()) && col.getField() != null && !isTemporal(fields, col.getField())
                            && !byFields.contains(col.getField())) byFields.add(col.getField());
                }
            }
            subtotalFields = new ArrayList<>(byFields);
            dimensionFieldSet.addAll(byFields);
            leaves = buildGroupedLeaves(filteredPairs, byFields);
            leafCount = leaves.size();
        } else if ("time_series_table".equals(form)) {
            List<String> groupByFields = new ArrayList<>();
            for (JsonNode g : presentation.path("groups")) for (JsonNode f : g.path("by")) {
                String fs = f.asText("");
                if (!groupByFields.contains(fs)) groupByFields.add(fs);
            }
            TimeSeriesResult built = buildTimeSeriesLeaves(filteredPairs, presentation, columns, fields, groupByFields);
            leaves = built.leaves;
            dimensionFieldSet = built.dimensionFieldSet;
            subtotalFields = new ArrayList<>(groupByFields);
            leafCount = leaves.size();
            JsonNode presSort = presentation.get("sort");
            if (presSort == null || !presSort.isArray() || presSort.isEmpty()) {
                for (AdaptiveReportExportModel.Column col : columns) {
                    if ("dimension".equals(col.getKind()) && col.getField() != null && isTemporal(fields, col.getField())) {
                        AdaptiveReportExportModel.SortView sv = new AdaptiveReportExportModel.SortView();
                        sv.setKey(col.getColumnId());
                        sv.setDirection("asc");
                        sv.setNulls("last");
                        defaultSort.add(sv);
                        break;
                    }
                }
            }
        } else {
            throw new IllegalArgumentException("unsupported report form: " + form);
        }

        Ctx ctx = new Ctx();
        ctx.columns = columns;
        ctx.measureDefs = measureDefs;
        ctx.fields = fields;
        ctx.dimensionFieldSet = dimensionFieldSet;
        ctx.subtotalFields = subtotalFields;
        ctx.totalLabel = presentation.path("totals").path("label").asText("");

        List<AdaptiveReportExportModel.SortView> effectiveSortInput;
        if (sortOverride != null) {
            effectiveSortInput = new ArrayList<>(sortOverride);
        } else {
            JsonNode presSort = presentation.get("sort");
            if (presSort != null && presSort.isArray() && !presSort.isEmpty()) {
                effectiveSortInput = parseSort(presSort);
            } else {
                effectiveSortInput = defaultSort;
            }
        }
        List<AdaptiveReportExportModel.SortView> effectiveSort = new ArrayList<>();
        for (AdaptiveReportExportModel.SortView s : effectiveSortInput) {
            AdaptiveReportExportModel.SortView n = new AdaptiveReportExportModel.SortView();
            n.setKey(s.getKey());
            n.setDirection(s.getDirection() == null ? "asc" : s.getDirection());
            n.setNulls(s.getNulls() == null ? "last" : s.getNulls());
            n.setLabel(sortLabel(columns, measureDefs, n.getKey()));
            effectiveSort.add(n);
        }
        List<WorkingRow> sortedLeaves = sortWorkingRows(leaves, effectiveSort, ctx);

        List<WorkingRow> ordered = sortedLeaves;
        if ("grouped_summary".equals(form) || "time_series_table".equals(form)) {
            boolean includeSubtotal = false;
            for (JsonNode g : presentation.path("groups")) if (g.path("includeSubtotal").asBoolean(false)) { includeSubtotal = true; break; }
            if (includeSubtotal && subtotalFields.size() > 1) ordered = insertGroupedSubtotals(sortedLeaves, filteredPairs, subtotalFields);
        }

        WorkingRow totalWorking = null;
        JsonNode totals = presentation.get("totals");
        boolean showTotals = totals != null && !totals.isNull() && totals.path("show").asBoolean(false);
        if (showTotals && !"detail_table".equals(form) && !"metric_summary".equals(form)
                && !filteredRows.isEmpty() && !measureDefs.isEmpty()) {
            AdaptiveReportExportModel.Column labelCol = null;
            for (AdaptiveReportExportModel.Column c : columns) if ("dimension".equals(c.getKind())) { labelCol = c; break; }
            if (labelCol != null) {
                totalWorking = new WorkingRow();
                totalWorking.kind = "total";
                totalWorking.key = "total:grand";
                totalWorking.sourceRows.addAll(filteredRows);
                totalWorking.originalIndex = filteredRows.size();
                totalWorking.totalLabelColumnId = labelCol.getColumnId();
            }
        }

        int rawPageSize = presentation.path("pagination").path("pageSize").asInt(20);
        int pageSize = Math.min(200, Math.max(1, rawPageSize));
        int totalRows = ordered.size();
        int pageCount = Math.max(1, (int) Math.ceil((double) totalRows / pageSize));

        // 导出全量：rows 为全部命中视图行（含小计），不做当前页切片。
        for (WorkingRow wr : ordered) out.getRows().add(materializeRow(wr, ctx));
        if (totalWorking != null) out.setTotalRow(materializeRow(totalWorking, ctx));

        List<String> sources = new ArrayList<>();
        for (JsonNode s : presentation.path("sources")) sources.add(s.asText(""));
        JsonNode dataAsOfNode = presentation.get("dataAsOf");
        String dataAsOf = dataAsOfNode == null || dataAsOfNode.isNull() ? null : dataAsOfNode.asText();
        String dataAsOfText = dataAsOf == null || dataAsOf.isEmpty() ? NOT_RETURNED_TEXT : dataAsOf;
        String formLabel = FORM_LABELS.getOrDefault(form, form);

        AdaptiveReportExportModel.TimeBucketView timeBucket = null;
        JsonNode tb = presentation.get("timeBucket");
        if (tb != null && !tb.isNull()) {
            String tbField = tb.path("field").asText("");
            String gran = tb.path("granularity").asText("");
            String label = GRANULARITY_LABELS.getOrDefault(gran, gran);
            String tbColumnLabel = null;
            for (AdaptiveReportExportModel.Column c : columns) {
                if ("dimension".equals(c.getKind()) && tbField.equals(c.getField())) { tbColumnLabel = c.getLabel(); break; }
            }
            if (tbColumnLabel == null || tbColumnLabel.isEmpty()) {
                FieldDef fd = fields.get(tbField);
                tbColumnLabel = fd != null && fd.label != null && !fd.label.isEmpty() ? fd.label : tbField;
            }
            timeBucket = new AdaptiveReportExportModel.TimeBucketView();
            timeBucket.setField(tbField);
            timeBucket.setGranularity(gran);
            timeBucket.setLabel(label);
            timeBucket.setText(tbColumnLabel + " · " + label + "（" + gran + "）");
        }

        List<AdaptiveReportExportModel.GroupView> groups = new ArrayList<>();
        for (JsonNode g : presentation.path("groups")) {
            AdaptiveReportExportModel.GroupView gv = new AdaptiveReportExportModel.GroupView();
            for (JsonNode f : g.path("by")) gv.getBy().add(f.asText(""));
            for (String f : gv.getBy()) {
                FieldDef fd = fields.get(f);
                gv.getLabels().add(fd != null && fd.label != null && !fd.label.isEmpty() ? fd.label : f);
            }
            gv.setIncludeSubtotal(g.path("includeSubtotal").asBoolean(false));
            groups.add(gv);
        }

        List<AdaptiveReportExportModel.MeasureCaliber> measures = new ArrayList<>();
        for (JsonNode m : presentation.path("measures")) {
            MeasureDef md = measureDefs.get(m.path("measureId").asText(""));
            AdaptiveReportExportModel.MeasureCaliber mc = new AdaptiveReportExportModel.MeasureCaliber();
            String mid = m.path("measureId").asText("");
            mc.setMeasureId(mid);
            mc.setLabel(m.path("label").asText(""));
            mc.setOp(m.path("op").asText(""));
            mc.setOpLabel(OP_LABELS.getOrDefault(mc.getOp(), mc.getOp()));
            mc.setFormula(measureFormula(md));
            String unit = t(m, "unit");
            mc.setUnit(unit != null ? unit : (md != null ? md.unit : null));
            JsonNode dec = m.get("decimals");
            if (dec != null && dec.isNumber()) mc.setDecimals(dec.asInt());
            String nullPolicy = t(m, "nullPolicy");
            mc.setNullPolicy(nullPolicy != null ? nullPolicy : "display_unknown");
            mc.setNullPolicyText("exclude_from_aggregate".equals(nullPolicy) ? "空值不参与聚合" : "空值显示未知，不补 0");
            for (AdaptiveReportExportModel.Column c : columns) {
                if ("measure".equals(c.getKind()) && mid.equals(c.getMeasureId())) mc.getReferencedBy().add(c.getLabel());
            }
            measures.add(mc);
        }

        List<AdaptiveReportExportModel.ConflictView> conflicts = new ArrayList<>();
        for (JsonNode env : dataset.path("conflicts")) conflicts.add(conflictFromEnvelope(env));
        List<AdaptiveReportExportModel.NoticeView> warnings = new ArrayList<>();
        for (JsonNode env : dataset.path("warnings")) warnings.add(noticeFromEnvelope(env));
        List<AdaptiveReportExportModel.NoticeView> undetermined = new ArrayList<>();
        for (JsonNode env : dataset.path("undetermined")) undetermined.add(noticeFromEnvelope(env));

        int datasetRowCount = datasetRows.size();
        int filteredRowCount = filteredRows.size();
        String countText;
        if ("detail_table".equals(form)) {
            countText = "筛选后 " + filteredRowCount + " 行（原始返回 " + datasetRowCount + " 行）";
        } else if ("metric_summary".equals(form)) {
            countText = "基于筛选后 " + filteredRowCount + " 条返回行重算（原始返回 " + datasetRowCount + " 行）";
        } else {
            countText = "筛选后 " + filteredRowCount + " 条返回行 → 汇总 " + leafCount + " 行"
                    + (totalRows > leafCount ? "（含 " + (totalRows - leafCount) + " 行小计）" : "")
                    + "（原始返回 " + datasetRowCount + " 行）";
        }

        out.setTitle(presentation.path("title").asText(""));
        out.setSubtitle(presentation.path("subtitle").asText(""));
        out.setForm(form);
        out.setFormLabel(formLabel);
        out.setDataAsOfText(dataAsOfText);
        out.setSources(sources);
        out.setSourceText(sources.isEmpty() ? NOT_RETURNED_TEXT : String.join("、", sources));
        JsonNode dataRef = dataset.path("dataRef");
        out.setTurnId(dataRef.path("turnId").asText(""));
        out.setDatasetFingerprint(dataRef.path("datasetFingerprint").asText(""));
        out.setValidatedAt(t(dataRef, "validatedAt"));
        out.setDatasetRowCount(datasetRowCount);
        out.setDatasetColumnCount(dataset.path("columnCount").asInt(dataset.path("fields").size()));
        out.setFilteredRowCount(filteredRowCount);
        out.setLeafRowCount(leafCount);
        out.setCountText(countText);
        out.setColumns(columns);
        out.setPageSize(pageSize);
        out.setPageCount(pageCount);
        out.setTotalRows(totalRows);
        out.setFilters(filters);
        out.setMeasures(measures);
        out.setGroups(groups);
        out.setTimeBucket(timeBucket);
        out.setConditions(buildConditions(presentation, columns, filters, fields, timeBucket));
        out.setSort(effectiveSort);
        out.setConflicts(conflicts);
        out.setWarnings(warnings);
        out.setUndetermined(undetermined);
        for (JsonNode n : presentation.path("notes")) out.getNotes().add(n.asText(""));
        return out;
    }


    // ==================================================================== 列 / 格式

    private static List<AdaptiveReportExportModel.Column> buildColumns(JsonNode presentation,
            Map<String, MeasureDef> measureDefs, Map<String, FieldDef> fields) {
        List<AdaptiveReportExportModel.Column> cols = new ArrayList<>();
        for (JsonNode col : presentation.path("columns")) {
            AdaptiveReportExportModel.Column c = new AdaptiveReportExportModel.Column();
            c.setColumnId(col.path("columnId").asText(""));
            c.setLabel(col.path("label").asText(""));
            c.setKind(col.path("kind").asText(""));
            c.setField(t(col, "field"));
            c.setMeasureId(t(col, "measureId"));
            String unit = t(col, "unit");
            MeasureDef m = "measure".equals(c.getKind()) && c.getMeasureId() != null ? measureDefs.get(c.getMeasureId()) : null;
            if (unit == null && m != null) unit = m.unit;
            c.setUnit(unit);
            JsonNode fmt = col.get("format");
            if (fmt != null && !fmt.isNull()) {
                c.setFormatType(t(fmt, "type"));
                JsonNode d = fmt.get("decimals");
                if (d != null && d.isNumber()) c.setFormatDecimals(d.asInt());
            }
            String align = t(col, "align");
            if (align == null || align.isEmpty()) align = "measure".equals(c.getKind()) ? "right" : "left";
            c.setAlign(align);
            JsonNode sortable = col.get("sortable");
            c.setSortable(sortable == null || sortable.isNull() ? Boolean.TRUE : !(sortable.isBoolean() && !sortable.asBoolean()));
            c.setFormula(m != null ? measureFormula(m) : null);
            c.setHeader(c.getLabel() + (unit != null && !unit.isEmpty() ? "（" + unit + "）" : ""));
            c.setNumberFormat(numberFormat(c, m, fields));
            cols.add(c);
        }
        return cols;
    }

    private static String measureFormula(MeasureDef m) {
        if (m == null) return null;
        if ("count_rows".equals(m.op)) return "count_rows（全部返回行）";
        return m.op + "(" + (m.field == null ? "" : m.field) + ")";
    }

    private static String numberFormat(AdaptiveReportExportModel.Column c, MeasureDef m, Map<String, FieldDef> fields) {
        String type = c.getFormatType();
        Integer decimals = c.getFormatDecimals();
        FieldDef fd = c.getField() != null ? fields.get(c.getField()) : null;
        if ("measure".equals(c.getKind())) {
            if (type == null) type = "number";
            if (decimals == null && m != null) decimals = m.decimals;
        } else {
            if (type == null) type = fd != null && "integer".equals(fd.dataType) ? "integer" : "number";
        }
        if ("percent".equals(type)) {
            int d = decimals == null ? 2 : Math.max(0, decimals);
            return d <= 0 ? "0\"%\"" : "0." + "0".repeat(d) + "\"%\"";
        }
        if ("integer".equals(type)) {
            int d = decimals == null ? 0 : Math.max(0, decimals);
            return d <= 0 ? "0" : "0." + "0".repeat(d);
        }
        if (decimals != null) return decimals <= 0 ? "0" : "0." + "0".repeat(decimals);
        return "General";
    }

    private static String formatNumber(double value, String type, Integer decimals) {
        if ("percent".equals(type)) return fixed(value, decimals == null ? 2 : decimals) + "%";
        if ("integer".equals(type)) return fixed(value, decimals == null ? 0 : decimals);
        if (decimals != null) return fixed(value, decimals);
        return jsNumberToString(value);
    }

    private static String fixed(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }

    private static String formatScalar(JsonNode raw, AdaptiveReportExportModel.Column col, Map<String, FieldDef> fields) {
        if (raw.isNumber()) {
            String type = col.getFormatType();
            FieldDef fd = col.getField() != null ? fields.get(col.getField()) : null;
            if (type == null) type = fd != null && "integer".equals(fd.dataType) ? "integer" : "number";
            return formatNumber(raw.doubleValue(), type, col.getFormatDecimals());
        }
        if (raw.isBoolean()) return raw.asBoolean() ? "true" : "false";
        return raw.asText();
    }

    // ==================================================================== 单元格 / 行

    private static AdaptiveReportExportModel.Cell placeholderCell(AdaptiveReportExportModel.Column col, String text) {
        AdaptiveReportExportModel.Cell c = new AdaptiveReportExportModel.Cell();
        c.setColumnId(col.getColumnId());
        c.setDisplay(text);
        c.setMissing(false);
        c.setPlaceholder(true);
        c.setNumeric(null);
        c.setUnit(col.getUnit());
        return c;
    }

    private static AdaptiveReportExportModel.Cell dimensionCell(AdaptiveReportExportModel.Column col, JsonNode raw,
            Map<String, FieldDef> fields) {
        AdaptiveReportExportModel.Cell c = new AdaptiveReportExportModel.Cell();
        c.setColumnId(col.getColumnId());
        c.setUnit(col.getUnit());
        c.setPlaceholder(false);
        if (raw == null || raw.isNull()) {
            c.setDisplay(MISSING_TEXT);
            c.setMissing(true);
            c.setNumeric(null);
            return c;
        }
        c.setDisplay(formatScalar(raw, col, fields));
        c.setMissing(false);
        c.setNumeric(raw.isNumber() ? raw.doubleValue() : null);
        return c;
    }

    private static AdaptiveReportExportModel.Cell buildCell(WorkingRow row, AdaptiveReportExportModel.Column col, Ctx ctx) {
        if ("measure".equals(col.getKind())) {
            String mid = col.getMeasureId() == null ? "" : col.getMeasureId();
            Double value = rowMeasureValue(row, mid, ctx);
            AdaptiveReportExportModel.Cell c = new AdaptiveReportExportModel.Cell();
            c.setColumnId(col.getColumnId());
            c.setUnit(col.getUnit());
            if (value == null) {
                c.setDisplay(MISSING_TEXT);
                c.setMissing(true);
                c.setPlaceholder(false);
                c.setNumeric(null);
                return c;
            }
            String type = col.getFormatType() != null ? col.getFormatType() : "number";
            Integer decimals = col.getFormatDecimals();
            if (decimals == null) {
                MeasureDef md = ctx.measureDefs.get(mid);
                if (md != null) decimals = md.decimals;
            }
            c.setDisplay(formatNumber(value, type, decimals));
            c.setMissing(false);
            c.setPlaceholder(false);
            c.setNumeric(value);
            return c;
        }
        String field = col.getField() == null ? "" : col.getField();
        if ("detail".equals(row.kind)) {
            JsonNode raw = row.rawRow == null ? null : row.rawRow.get(field);
            return dimensionCell(col, raw, ctx.fields);
        }
        if ("metric".equals(row.kind)) return placeholderCell(col, PLACEHOLDER_TEXT);
        if ("group".equals(row.kind)) {
            if (!ctx.dimensionFieldSet.contains(field)) return placeholderCell(col, PLACEHOLDER_TEXT);
            return dimensionCell(col, row.dimValues.get(field), ctx.fields);
        }
        if ("subtotal".equals(row.kind)) {
            int index = ctx.subtotalFields.indexOf(field);
            if (index >= 0 && row.level != null) {
                if (index < row.level) return dimensionCell(col, row.dimValues.get(field), ctx.fields);
                if (index == row.level) return placeholderCell(col, "小计");
            }
            return placeholderCell(col, PLACEHOLDER_TEXT);
        }
        if ("total".equals(row.kind)) {
            if (col.getColumnId().equals(row.totalLabelColumnId)) {
                String label = ctx.totalLabel != null && !ctx.totalLabel.isEmpty() ? ctx.totalLabel : "合计";
                return placeholderCell(col, label);
            }
            return placeholderCell(col, PLACEHOLDER_TEXT);
        }
        return placeholderCell(col, PLACEHOLDER_TEXT);
    }

    private static AdaptiveReportExportModel.Row materializeRow(WorkingRow row, Ctx ctx) {
        AdaptiveReportExportModel.Row out = new AdaptiveReportExportModel.Row();
        out.setKey(row.key);
        out.setKind(row.kind);
        for (AdaptiveReportExportModel.Column col : ctx.columns) {
            out.getCells().put(col.getColumnId(), buildCell(row, col, ctx));
        }
        if (row.level != null) out.setLevel(row.level);
        return out;
    }

    // ==================================================================== 度量重算

    private static MeasureValue computeMeasureRows(List<JsonNode> rows, MeasureDef def) {
        MeasureValue mv = new MeasureValue();
        mv.totalRowCount = rows.size();
        String op = def.op;
        if ("count_rows".equals(op)) {
            mv.value = (double) rows.size();
            mv.nonNullCount = rows.size();
            mv.nullCount = 0;
            return mv;
        }
        if (def.field == null) {
            mv.nullCount = rows.size();
            return mv;
        }
        long nonNull = 0;
        long nullCount = 0;
        long ignored = 0;
        List<Double> numeric = new ArrayList<>();
        Set<String> distinct = new HashSet<>();
        for (JsonNode row : rows) {
            JsonNode v = row.get(def.field);
            if (v == null || v.isNull()) { nullCount++; continue; }
            nonNull++;
            distinct.add(typeName(v) + ":" + jsonScalarKey(v));
            if (v.isNumber()) numeric.add(v.doubleValue()); else ignored++;
        }
        mv.nonNullCount = nonNull;
        mv.nullCount = nullCount;
        mv.ignoredNonNumeric = ignored;
        if ("count_non_null".equals(op)) { mv.value = (double) nonNull; return mv; }
        if ("count_distinct".equals(op)) { mv.value = (double) distinct.size(); return mv; }
        if (numeric.isEmpty()) { mv.value = null; return mv; }
        double value;
        if ("sum".equals(op)) { value = 0; for (Double d : numeric) value += d; }
        else if ("avg".equals(op)) { value = 0; for (Double d : numeric) value += d; value = value / numeric.size(); }
        else if ("min".equals(op)) { value = numeric.get(0); for (Double d : numeric) if (d < value) value = d; }
        else if ("max".equals(op)) { value = numeric.get(0); for (Double d : numeric) if (d > value) value = d; }
        else { mv.ignoredNonNumeric = ignored + numeric.size(); mv.value = null; return mv; }
        mv.value = value;
        return mv;
    }

    private static Double rowMeasureValue(WorkingRow row, String measureId, Ctx ctx) {
        if (row.measureCache.containsKey(measureId)) return row.measureCache.get(measureId);
        MeasureDef def = ctx.measureDefs.get(measureId);
        Double value = def == null ? null : computeMeasureRows(row.sourceRows, def).value;
        row.measureCache.put(measureId, value);
        return value;
    }

    private static String typeName(JsonNode v) {
        if (v.isNumber()) return "number";
        if (v.isBoolean()) return "boolean";
        if (v.isTextual()) return "string";
        return "object";
    }

    // ==================================================================== 分组 / 时间序列 / 小计

    private static List<WorkingRow> buildGroupedLeaves(List<Pair> pairs, List<String> byFields) {
        LinkedHashMap<String, GroupAcc> groups = new LinkedHashMap<>();
        for (Pair p : pairs) {
            List<JsonNode> keyVals = new ArrayList<>();
            for (String f : byFields) {
                JsonNode raw = p.row.get(f);
                keyVals.add(raw == null || raw.isNull() ? null : raw);
            }
            String key = scalarKey(keyVals);
            GroupAcc acc = groups.get(key);
            if (acc == null) { acc = new GroupAcc(); acc.keyVals = keyVals; acc.index = p.index; groups.put(key, acc); }
            acc.rows.add(p.row);
        }
        List<WorkingRow> leaves = new ArrayList<>();
        for (Map.Entry<String, GroupAcc> e : groups.entrySet()) {
            GroupAcc g = e.getValue();
            WorkingRow wr = new WorkingRow();
            wr.kind = "group";
            wr.key = "group:" + e.getKey();
            wr.sourceRows = new ArrayList<>(g.rows);
            wr.originalIndex = g.index;
            for (int i = 0; i < byFields.size(); i++) wr.dimValues.put(byFields.get(i), g.keyVals.get(i));
            wr.subKey = new ArrayList<>(g.keyVals);
            leaves.add(wr);
        }
        return leaves;
    }

    private static TimeSeriesResult buildTimeSeriesLeaves(List<Pair> pairs, JsonNode presentation,
            List<AdaptiveReportExportModel.Column> columns, Map<String, FieldDef> fields, List<String> groupByFields) {
        JsonNode tb = presentation.get("timeBucket");
        boolean hasTb = tb != null && !tb.isNull();
        String tbField = hasTb ? tb.path("field").asText("") : null;
        String gran = hasTb ? tb.path("granularity").asText("") : null;
        List<String> axisFields = new ArrayList<>();
        if (hasTb) {
            axisFields.add(tbField);
        } else {
            for (AdaptiveReportExportModel.Column c : columns) {
                if ("dimension".equals(c.getKind()) && c.getField() != null && isTemporal(fields, c.getField())
                        && !axisFields.contains(c.getField())) axisFields.add(c.getField());
            }
        }
        List<String> allFields = new ArrayList<>(axisFields);
        for (String f : groupByFields) if (!allFields.contains(f)) allFields.add(f);
        LinkedHashMap<String, GroupAcc> groups = new LinkedHashMap<>();
        for (Pair p : pairs) {
            List<JsonNode> keyVals = new ArrayList<>();
            for (String f : axisFields) {
                JsonNode raw = p.row.get(f);
                JsonNode val;
                if (hasTb && f.equals(tbField)) val = bucketTemporalValue(raw == null || raw.isNull() ? null : raw, gran);
                else val = raw == null || raw.isNull() ? null : raw;
                keyVals.add(val);
            }
            for (String f : groupByFields) {
                if (axisFields.contains(f)) continue;
                JsonNode raw = p.row.get(f);
                keyVals.add(raw == null || raw.isNull() ? null : raw);
            }
            String key = scalarKey(keyVals);
            GroupAcc acc = groups.get(key);
            if (acc == null) { acc = new GroupAcc(); acc.keyVals = keyVals; acc.index = p.index; groups.put(key, acc); }
            acc.rows.add(p.row);
        }
        TimeSeriesResult result = new TimeSeriesResult();
        for (Map.Entry<String, GroupAcc> e : groups.entrySet()) {
            GroupAcc g = e.getValue();
            WorkingRow wr = new WorkingRow();
            wr.kind = "group";
            wr.key = "series:" + e.getKey();
            wr.sourceRows = new ArrayList<>(g.rows);
            wr.originalIndex = g.index;
            JsonNode first = g.rows.isEmpty() ? null : g.rows.get(0);
            for (String f : allFields) {
                JsonNode raw = first == null ? null : first.get(f);
                JsonNode val;
                if (hasTb && f.equals(tbField)) val = bucketTemporalValue(raw == null || raw.isNull() ? null : raw, gran);
                else val = raw == null || raw.isNull() ? null : raw;
                wr.dimValues.put(f, val);
            }
            List<JsonNode> subKey = new ArrayList<>();
            for (String f : groupByFields) subKey.add(wr.dimValues.get(f));
            wr.subKey = subKey;
            result.leaves.add(wr);
        }
        result.dimensionFieldSet.addAll(allFields);
        return result;
    }

    private static List<WorkingRow> insertGroupedSubtotals(List<WorkingRow> leaves, List<Pair> pairs, List<String> byFields) {
        int n = byFields.size();
        if (n <= 1) return leaves;
        Map<String, List<JsonNode>> prefixRows = new HashMap<>();
        for (Pair p : pairs) {
            List<JsonNode> vals = new ArrayList<>();
            for (String f : byFields) {
                JsonNode raw = p.row.get(f);
                vals.add(raw == null || raw.isNull() ? null : raw);
            }
            for (int level = 1; level < n; level++) {
                String k = level + ":" + scalarKey(new ArrayList<>(vals.subList(0, level)));
                List<JsonNode> list = prefixRows.get(k);
                if (list == null) { list = new ArrayList<>(); prefixRows.put(k, list); }
                list.add(p.row);
            }
        }
        Map<String, Integer> lastIndex = new HashMap<>();
        for (int i = 0; i < leaves.size(); i++) {
            List<JsonNode> keyVals = leaves.get(i).subKey != null ? leaves.get(i).subKey : new ArrayList<>();
            for (int level = 1; level < n; level++) {
                lastIndex.put(level + ":" + scalarKey(new ArrayList<>(keyVals.subList(0, level))), i);
            }
        }
        List<WorkingRow> result = new ArrayList<>();
        for (int i = 0; i < leaves.size(); i++) {
            WorkingRow leaf = leaves.get(i);
            result.add(leaf);
            List<JsonNode> keyVals = leaf.subKey != null ? leaf.subKey : new ArrayList<>();
            for (int level = n - 1; level >= 1; level--) {
                String pk = level + ":" + scalarKey(new ArrayList<>(keyVals.subList(0, level)));
                Integer li = lastIndex.get(pk);
                if (li != null && li == i) {
                    WorkingRow st = new WorkingRow();
                    st.kind = "subtotal";
                    st.key = "subtotal:" + pk;
                    List<JsonNode> src = prefixRows.get(pk);
                    st.sourceRows = src == null ? new ArrayList<>() : src;
                    st.originalIndex = i;
                    st.level = level;
                    for (int idx = 0; idx < level; idx++) st.dimValues.put(byFields.get(idx), keyVals.get(idx));
                    result.add(st);
                }
            }
        }
        return result;
    }

    // ==================================================================== 筛选

    private static boolean isTemporal(Map<String, FieldDef> fields, String field) {
        FieldDef fd = fields.get(field);
        return fd != null && TEMPORAL_TYPES.contains(fd.dataType);
    }

    private static String fieldLabel(Map<String, FieldDef> fields, String field) {
        FieldDef fd = fields.get(field);
        if (fd == null) return field;
        return fd.label != null && !fd.label.isEmpty() ? fd.label : field;
    }

    private static boolean filterIsApplicable(JsonNode flt) {
        if (flt == null || !flt.has("value")) return false;
        JsonNode v = flt.get("value");
        String op = flt.path("operator").asText("");
        switch (op) {
            case "in": return v.isArray();
            case "between": return v.isArray() && v.size() >= 2;
            case "gte": case "lte": case "contains": return !v.isNull();
            case "eq": case "neq": return !v.isArray();
            default: return false;
        }
    }

    private static List<Pair> applyFilters(List<Pair> pairs, JsonNode filtersNode, Map<String, FieldDef> fields) {
        List<JsonNode> active = new ArrayList<>();
        if (filtersNode != null && filtersNode.isArray()) {
            for (JsonNode flt : filtersNode) if (filterIsApplicable(flt)) active.add(flt);
        }
        if (active.isEmpty()) return new ArrayList<>(pairs);
        List<Pair> out = new ArrayList<>();
        for (Pair p : pairs) {
            boolean ok = true;
            for (JsonNode flt : active) {
                String field = flt.path("field").asText("");
                JsonNode raw = p.row.get(field);
                if (raw == null || raw.isNull()) raw = null;
                if (!rowMatchesFilter(raw, flt, fields.get(field))) { ok = false; break; }
            }
            if (ok) out.add(p);
        }
        return out;
    }

    private static boolean rowMatchesFilter(JsonNode raw, JsonNode flt, FieldDef field) {
        JsonNode value = flt.get("value");
        String op = flt.path("operator").asText("");
        switch (op) {
            case "eq": return looseEqual(raw, value, field);
            case "neq":
                if (value == null || value.isNull()) return raw != null;
                return raw != null && !looseEqual(raw, value, field);
            case "in":
                if (value == null || !value.isArray()) return false;
                for (JsonNode item : value) if (looseEqual(raw, item, field)) return true;
                return false;
            case "contains":
                return raw != null && value != null && !value.isNull() && jsString(raw).contains(jsString(value));
            case "between": {
                if (value == null || !value.isArray() || value.size() < 2) return false;
                Integer ge = orderedCompare(raw, value.get(0), field);
                Integer le = orderedCompare(raw, value.get(1), field);
                return ge != null && le != null && ge >= 0 && le <= 0;
            }
            case "gte": { Integer cmp = orderedCompare(raw, value, field); return cmp != null && cmp >= 0; }
            case "lte": { Integer cmp = orderedCompare(raw, value, field); return cmp != null && cmp <= 0; }
            default: return false;
        }
    }

    private static boolean looseEqual(JsonNode raw, JsonNode target, FieldDef field) {
        if (target == null || target.isNull()) return raw == null;
        if (raw == null) return false;
        if (field != null && ("integer".equals(field.dataType) || "number".equals(field.dataType))) {
            if (raw.isBoolean() || target.isBoolean()) return false;
            Double a = jsToNumber(raw);
            Double b = jsToNumber(target);
            return a != null && b != null && !a.isNaN() && !b.isNaN() && a.doubleValue() == b.doubleValue();
        }
        if (field != null && "boolean".equals(field.dataType)) return jsString(raw).equals(jsString(target));
        if (field != null && "string".equals(field.dataType)) return jsString(raw).equals(jsString(target));
        if (raw.isNumber() && target.isNumber()) return raw.doubleValue() == target.doubleValue();
        if (raw.isBoolean() && target.isBoolean()) return raw.asBoolean() == target.asBoolean();
        if (raw.isTextual() && target.isTextual()) return raw.asText().equals(target.asText());
        return false;
    }

    private static Double jsToNumber(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return n.doubleValue();
        if (n.isTextual()) {
            String s = n.asText().trim();
            if (s.isEmpty()) return 0d;
            try { return Double.parseDouble(s); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    private static Integer orderedCompare(JsonNode raw, JsonNode target, FieldDef field) {
        if (raw == null || target == null || target.isNull()) return null;
        if (raw.isNumber() && target.isNumber()) return Double.compare(raw.doubleValue(), target.doubleValue());
        if (field != null && ("integer".equals(field.dataType) || "number".equals(field.dataType))) {
            if (raw.isBoolean() || target.isBoolean()) return null;
            Double a = jsToNumber(raw);
            Double b = jsToNumber(target);
            if (a == null || b == null || a.isNaN() || b.isNaN() || a.isInfinite() || b.isInfinite()) return null;
            return Double.compare(a, b);
        }
        String rawText = jsString(raw);
        String targetText = jsString(target);
        if (field != null && TEMPORAL_TYPES.contains(field.dataType)) {
            Long ta = parseDateMillis(rawText);
            Long tb = parseDateMillis(targetText);
            if (ta != null && tb != null) return Long.compare(ta, tb);
        }
        return Integer.valueOf(rawText.compareTo(targetText));
    }

    private static String filterFallbackDisplay(JsonNode flt) {
        String field = flt.path("field").asText("");
        String op = flt.path("operator").asText("");
        if (!flt.has("value")) return field + " " + op;
        return field + " " + op + " " + jsJsonValue(flt.get("value"));
    }

    // ==================================================================== 排序

    private static List<AdaptiveReportExportModel.SortView> parseSort(JsonNode arr) {
        List<AdaptiveReportExportModel.SortView> list = new ArrayList<>();
        for (JsonNode s : arr) {
            AdaptiveReportExportModel.SortView sv = new AdaptiveReportExportModel.SortView();
            sv.setKey(s.path("key").asText(s.path("columnId").asText("")));
            sv.setDirection(s.path("direction").asText("asc"));
            String nulls = t(s, "nulls");
            sv.setNulls(nulls == null ? "last" : nulls);
            list.add(sv);
        }
        return list;
    }

    private static String sortLabel(List<AdaptiveReportExportModel.Column> columns, Map<String, MeasureDef> measureDefs, String key) {
        for (AdaptiveReportExportModel.Column c : columns) if (c.getColumnId().equals(key)) return c.getLabel();
        MeasureDef m = measureDefs.get(key);
        return m != null ? m.label : key;
    }

    private static List<WorkingRow> sortWorkingRows(List<WorkingRow> rows, List<AdaptiveReportExportModel.SortView> sort, Ctx ctx) {
        List<WorkingRow> sorted = new ArrayList<>(rows);
        sorted.sort((a, b) -> {
            for (AdaptiveReportExportModel.SortView spec : sort) {
                int cmp = compareWithSpec(sortKeyValue(a, spec.getKey(), ctx), sortKeyValue(b, spec.getKey(), ctx), spec,
                        sortKeyTemporal(spec.getKey(), ctx));
                if (cmp != 0) return cmp;
            }
            return Integer.compare(a.originalIndex, b.originalIndex);
        });
        return sorted;
    }

    private static int compareWithSpec(Object a, Object b, AdaptiveReportExportModel.SortView spec, boolean temporal) {
        boolean am = a == null;
        boolean bm = b == null;
        if (am && bm) return 0;
        if (am) return "first".equals(spec.getNulls()) ? -1 : 1;
        if (bm) return "first".equals(spec.getNulls()) ? 1 : -1;
        int cmp = compareScalar(a, b, temporal);
        return "desc".equals(spec.getDirection()) ? -cmp : cmp;
    }

    private static int compareScalar(Object a, Object b, boolean temporal) {
        if (a instanceof Double && b instanceof Double) return Double.compare((Double) a, (Double) b);
        if (a instanceof Boolean && b instanceof Boolean) return Boolean.compare((Boolean) a, (Boolean) b);
        String sa = jsStringOf(a);
        String sb = jsStringOf(b);
        if (temporal) {
            Long ta = parseDateMillis(sa);
            Long tb = parseDateMillis(sb);
            if (ta != null && tb != null) return Long.compare(ta, tb);
        }
        return Integer.valueOf(sa.compareTo(sb));
    }

    private static String jsStringOf(Object v) {
        if (v == null) return "null";
        if (v instanceof Double) return jsNumberToString((Double) v);
        if (v instanceof Boolean) return ((Boolean) v) ? "true" : "false";
        return String.valueOf(v);
    }

    private static Object sortKeyValue(WorkingRow row, String key, Ctx ctx) {
        AdaptiveReportExportModel.Column col = null;
        for (AdaptiveReportExportModel.Column c : ctx.columns) if (c.getColumnId().equals(key)) { col = c; break; }
        if (col != null) {
            if ("measure".equals(col.getKind())) return rowMeasureValue(row, col.getMeasureId() == null ? "" : col.getMeasureId(), ctx);
            String field = col.getField() == null ? "" : col.getField();
            if ("detail".equals(row.kind)) {
                JsonNode raw = row.rawRow == null ? null : row.rawRow.get(field);
                return raw == null || raw.isNull() ? null : scalarOf(raw);
            }
            JsonNode v = row.dimValues.get(field);
            return v == null || v.isNull() ? null : scalarOf(v);
        }
        if (ctx.measureDefs.containsKey(key)) return rowMeasureValue(row, key, ctx);
        return null;
    }

    private static Object scalarOf(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return n.doubleValue();
        if (n.isBoolean()) return n.asBoolean();
        if (n.isTextual()) return n.asText();
        return n.toString();
    }

    private static boolean sortKeyTemporal(String key, Ctx ctx) {
        for (AdaptiveReportExportModel.Column c : ctx.columns) {
            if (c.getColumnId().equals(key)) {
                if ("dimension".equals(c.getKind()) && c.getField() != null) {
                    FieldDef fd = ctx.fields.get(c.getField());
                    return fd != null && TEMPORAL_TYPES.contains(fd.dataType);
                }
                return false;
            }
        }
        MeasureDef m = ctx.measureDefs.get(key);
        if (m != null && m.field != null) {
            FieldDef fd = ctx.fields.get(m.field);
            return fd != null && TEMPORAL_TYPES.contains(fd.dataType);
        }
        return false;
    }

    // ==================================================================== 时间

    private static JsonNode bucketTemporalValue(JsonNode value, String granularity) {
        int[] p = temporalParts(value);
        if (p == null) return null;
        String key;
        if ("day".equals(granularity)) key = p[0] + "-" + pad2(p[1]) + "-" + pad2(p[2]);
        else if ("month".equals(granularity)) key = p[0] + "-" + pad2(p[1]);
        else key = isoWeekKey(p[0], p[1], p[2]);
        return com.fasterxml.jackson.databind.node.TextNode.valueOf(key);
    }

    private static String pad2(int n) { return n < 10 ? "0" + n : String.valueOf(n); }

    private static String isoWeekKey(int y, int m, int d) {
        LocalDate dt = LocalDate.of(y, m, d);
        int dow = dt.getDayOfWeek().getValue();
        LocalDate thursday = dt.plusDays(4 - dow);
        int week = (thursday.getDayOfYear() - 1) / 7 + 1;
        return thursday.getYear() + "-W" + pad2(week);
    }

    private static int[] temporalParts(JsonNode value) {
        if (value == null || value.isNull()) return null;
        if (value.isNumber()) {
            double d = value.doubleValue();
            if (!Double.isFinite(d)) return null;
            try {
                LocalDate ld = Instant.ofEpochMilli((long) d).atZone(ZoneOffset.UTC).toLocalDate();
                return new int[]{ld.getYear(), ld.getMonthValue(), ld.getDayOfMonth()};
            } catch (Exception e) { return null; }
        }
        if (!value.isTextual()) return null;
        String text = value.asText().trim();
        Matcher m = DATE_PREFIX.matcher(text);
        if (m.find()) {
            int y = Integer.parseInt(m.group(1));
            int mo = Integer.parseInt(m.group(2));
            int da = Integer.parseInt(m.group(3));
            try {
                LocalDate.of(y, mo, da);
                return new int[]{y, mo, da};
            } catch (Exception ignored) { }
        }
        if (TIME_PREFIX.matcher(text).find()) return new int[]{1970, 1, 1};
        Long parsed = parseDateMillis(text);
        if (parsed != null) {
            LocalDate ld = Instant.ofEpochMilli(parsed).atZone(ZoneOffset.UTC).toLocalDate();
            return new int[]{ld.getYear(), ld.getMonthValue(), ld.getDayOfMonth()};
        }
        return null;
    }

    private static Long parseDateMillis(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.isEmpty()) return null;
        try { return Instant.parse(s).toEpochMilli(); } catch (Exception ignored) { }
        try { return OffsetDateTime.parse(s).toInstant().toEpochMilli(); } catch (Exception ignored) { }
        try { return OffsetDateTime.parse(s.replace(' ', 'T')).toInstant().toEpochMilli(); } catch (Exception ignored) { }
        try { return LocalDateTime.parse(s.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli(); } catch (Exception ignored) { }
        try { return LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(); } catch (Exception ignored) { }
        return null;
    }

    // ==================================================================== JS 标量语义

    private static String t(JsonNode n) {
        return n == null || n.isNull() ? null : n.asText();
    }

    private static String t(JsonNode obj, String field) {
        return obj == null ? null : t(obj.get(field));
    }

    private static String jsString(JsonNode n) {
        if (n == null) return "null";
        if (n.isNull()) return "null";
        if (n.isTextual()) return n.asText();
        if (n.isBoolean()) return n.asBoolean() ? "true" : "false";
        if (n.isNumber()) return jsNumberToString(n.doubleValue());
        return n.toString();
    }

    private static String quote(String s) {
        try { return MAPPER.writeValueAsString(s); } catch (Exception e) { return "\"" + s + "\""; }
    }

    private static String jsJsonValue(JsonNode n) {
        if (n == null || n.isNull()) return "null";
        if (n.isTextual()) return quote(n.asText());
        if (n.isNumber()) return jsNumberToString(n.doubleValue());
        if (n.isBoolean()) return n.asBoolean() ? "true" : "false";
        if (n.isArray()) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < n.size(); i++) { if (i > 0) sb.append(','); sb.append(jsJsonValue(n.get(i))); }
            return sb.append(']').toString();
        }
        return JsonUtils.toJsonString(n);
    }

    private static String jsonScalarKey(JsonNode n) {
        if (n == null || n.isNull()) return "null";
        if (n.isTextual()) return quote(n.asText());
        if (n.isNumber()) return jsNumberToString(n.doubleValue());
        if (n.isBoolean()) return n.asBoolean() ? "true" : "false";
        return jsJsonValue(n);
    }

    private static String scalarKey(List<JsonNode> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(jsonScalarKey(values.get(i)));
        }
        return sb.append(']').toString();
    }

    /** 模拟 JS Number.prototype.toString / JSON.stringify(number) 的常见输出。 */
    static String jsNumberToString(double v) {
        if (Double.isNaN(v)) return "NaN";
        if (Double.isInfinite(v)) return v > 0 ? "Infinity" : "-Infinity";
        if (v == 0) return "0";
        double abs = Math.abs(v);
        if (abs >= 1e-6 && abs < 1e21) {
            String s = new BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString();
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

    // ==================================================================== 冲突 / 提示

    private static String firstNonNullText(JsonNode v, String... fields) {
        if (v == null || !v.isObject()) return null;
        for (String f : fields) {
            JsonNode x = v.get(f);
            if (x != null && !x.isNull()) return jsString(x);
        }
        return null;
    }

    private static String orDefault(String s, String fallback) { return s == null ? fallback : s; }

    private static String sideText(JsonNode value) {
        if (value == null || value.isNull()) return PLACEHOLDER_TEXT;
        if (value.isTextual()) return value.asText();
        if (value.isNumber() || value.isBoolean()) return jsString(value);
        return JsonUtils.toJsonString(value);
    }

    private static AdaptiveReportExportModel.ConflictView conflictFromEnvelope(JsonNode env) {
        JsonNode value = env == null ? null : env.get("value");
        AdaptiveReportExportModel.ConflictView cv = new AdaptiveReportExportModel.ConflictView();
        if (value != null && value.isObject()) {
            boolean hasSide = value.has("sideA") || value.has("sideB");
            cv.setTopic(orDefault(firstNonNullText(value, "topic", "code", "type"), "冲突"));
            if (hasSide) {
                cv.setSubject(orDefault(firstNonNullText(value, "subject", "field"), ""));
                cv.setSideA(sideText(value.get("sideA")));
                cv.setSideB(sideText(value.get("sideB")));
                cv.setAction(orDefault(firstNonNullText(value, "action", "detail", "note"), ""));
            } else {
                cv.setSubject(orDefault(firstNonNullText(value, "subject", "field"), ""));
                cv.setSideA(sideText(value));
                cv.setSideB(PLACEHOLDER_TEXT);
                cv.setAction(orDefault(firstNonNullText(value, "action", "detail"), ""));
            }
        } else {
            cv.setTopic("冲突");
            cv.setSubject("");
            cv.setSideA(sideText(value));
            cv.setSideB(PLACEHOLDER_TEXT);
            cv.setAction("");
        }
        cv.setTool(t(env, "tool") == null ? "" : t(env, "tool"));
        cv.setPointer(t(env, "pointer") == null ? "" : t(env, "pointer"));
        return cv;
    }

    private static AdaptiveReportExportModel.NoticeView noticeFromEnvelope(JsonNode env) {
        JsonNode value = env == null ? null : env.get("value");
        AdaptiveReportExportModel.NoticeView nv = new AdaptiveReportExportModel.NoticeView();
        if (value != null && value.isObject()) {
            nv.setCode(orDefault(firstNonNullText(value, "code", "topic", "type"), "提示"));
            nv.setDetail(orDefault(firstNonNullText(value, "detail", "message", "action"), JsonUtils.toJsonString(value)));
            nv.setField(orDefault(firstNonNullText(value, "field", "subject"), ""));
        } else {
            nv.setCode("提示");
            nv.setDetail(value == null ? "" : jsString(value));
            nv.setField("");
        }
        nv.setTool(t(env, "tool") == null ? "" : t(env, "tool"));
        nv.setPointer(t(env, "pointer") == null ? "" : t(env, "pointer"));
        return nv;
    }

    // ==================================================================== 生效条件

    private static List<AdaptiveReportExportModel.ConditionGroup> buildConditions(JsonNode presentation,
            List<AdaptiveReportExportModel.Column> columns, List<AdaptiveReportExportModel.FilterView> filters,
            Map<String, FieldDef> fields, AdaptiveReportExportModel.TimeBucketView timeBucket) {
        Map<String, String> fieldLabels = new HashMap<>();
        for (FieldDef f : fields.values()) fieldLabels.put(f.path, f.label != null && !f.label.isEmpty() ? f.label : f.path);
        for (AdaptiveReportExportModel.Column col : columns) {
            if ("dimension".equals(col.getKind()) && col.getField() != null) fieldLabels.put(col.getField(), col.getLabel());
        }
        Set<String> temporalFields = new HashSet<>();
        for (FieldDef f : fields.values()) if (TEMPORAL_TYPES.contains(f.dataType)) temporalFields.add(f.path);
        List<String> metrics = new ArrayList<>();
        for (JsonNode m : presentation.path("measures")) {
            String op = m.path("op").asText("");
            String unit = t(m, "unit");
            metrics.add(m.path("label").asText("") + "（" + OP_LABELS.getOrDefault(op, op)
                    + (unit != null && !unit.isEmpty() ? " · " + unit : "") + "）");
        }
        List<String> dimItems = new ArrayList<>();
        for (AdaptiveReportExportModel.Column col : columns) {
            if (!"dimension".equals(col.getKind()) || col.getField() == null) continue;
            if (temporalFields.contains(col.getField())) continue;
            if (!dimItems.contains(col.getLabel())) dimItems.add(col.getLabel());
        }
        List<String> timeItems = new ArrayList<>();
        for (AdaptiveReportExportModel.Column col : columns) {
            if (!"dimension".equals(col.getKind()) || col.getField() == null) continue;
            if (!temporalFields.contains(col.getField())) continue;
            String bucket = timeBucket != null && timeBucket.getField().equals(col.getField()) ? " · " + timeBucket.getLabel() + "分桶" : "";
            String text = labelOf(fieldLabels, col.getField()) + bucket;
            if (!timeItems.contains(text)) timeItems.add(text);
        }
        JsonNode tb = presentation.get("timeBucket");
        if (tb != null && !tb.isNull()) {
            String tbField = tb.path("field").asText("");
            boolean covered = false;
            for (AdaptiveReportExportModel.Column c : columns) {
                if ("dimension".equals(c.getKind()) && tbField.equals(c.getField())) { covered = true; break; }
            }
            if (!covered) {
                String gran = tb.path("granularity").asText("");
                String text = labelOf(fieldLabels, tbField) + " · " + GRANULARITY_LABELS.getOrDefault(gran, gran) + "分桶";
                if (!timeItems.contains(text)) timeItems.add(text);
            }
        }
        List<String> filterItems = new ArrayList<>();
        for (AdaptiveReportExportModel.FilterView flt : filters) {
            String text = flt.getDisplay() != null && !flt.getDisplay().isEmpty() ? flt.getDisplay() : flt.getField() + " " + flt.getOperator();
            if (temporalFields.contains(flt.getField())) {
                if (!timeItems.contains(text)) timeItems.add(text);
            } else if (!filterItems.contains(text)) {
                filterItems.add(text);
            }
        }
        List<AdaptiveReportExportModel.ConditionGroup> out = new ArrayList<>();
        out.add(condition("metrics", "指标", metrics, "无聚合度量（原始明细）"));
        out.add(condition("dimensions", "维度", dimItems, "无分组维度"));
        out.add(condition("time", "时间", timeItems, "未指定时间范围或分桶"));
        out.add(condition("filters", "筛选", filterItems, "无附加筛选条件"));
        return out;
    }

    private static AdaptiveReportExportModel.ConditionGroup condition(String key, String label, List<String> items, String emptyText) {
        AdaptiveReportExportModel.ConditionGroup cg = new AdaptiveReportExportModel.ConditionGroup();
        cg.setKey(key);
        cg.setLabel(label);
        cg.setItems(items);
        cg.setEmptyText(emptyText);
        return cg;
    }

    private static String labelOf(Map<String, String> fieldLabels, String path) {
        String v = fieldLabels.get(path);
        if (v != null && !v.isEmpty()) return v;
        int dot = path.lastIndexOf('.');
        String last = dot >= 0 ? path.substring(dot + 1) : path;
        return last.isEmpty() ? path : last;
    }

}
