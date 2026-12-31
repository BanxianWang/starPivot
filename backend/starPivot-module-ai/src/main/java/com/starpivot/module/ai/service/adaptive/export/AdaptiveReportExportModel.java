package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T56 报表导出视图模型（服务端确定性重算，口径与前端 render.ts 对齐）。
 *
 * <p>只承载由同一轮 ValidatedDataset + ReportPresentation 计算出的呈现结果，不含任何 AI 猜测值；
 * 导出 XLSX 与右栏自适应列表共用这一份模型：列、行、分组小计、合计、筛选、口径、冲突/提示。
 */
@Data
public class AdaptiveReportExportModel {

    private String title;
    private String subtitle;
    private String form;
    private String formLabel;
    private String dataAsOfText;
    private String sourceText;
    private List<String> sources = new ArrayList<>();
    private String turnId;
    private String datasetFingerprint;
    private String validatedAt;
    private Integer datasetRowCount;
    private Integer datasetColumnCount;
    private Integer filteredRowCount;
    private Integer leafRowCount;
    private String countText;
    private List<Column> columns = new ArrayList<>();
    /** 当前筛选条件下全部命中行（跨全部分页，而不是当前页切片）。 */
    private List<Row> rows = new ArrayList<>();
    private Row totalRow;
    private Integer pageSize;
    private Integer pageCount;
    private Integer totalRows;
    private List<FilterView> filters = new ArrayList<>();
    private List<ConditionGroup> conditions = new ArrayList<>();
    private List<MeasureCaliber> measures = new ArrayList<>();
    private List<GroupView> groups = new ArrayList<>();
    private TimeBucketView timeBucket;
    private List<SortView> sort = new ArrayList<>();
    private List<ConflictView> conflicts = new ArrayList<>();
    private List<NoticeView> warnings = new ArrayList<>();
    private List<NoticeView> undetermined = new ArrayList<>();
    private List<String> notes = new ArrayList<>();

    // ---- 方案元信息（仅用于导出说明页，由导出服务从持久化方案补充） ----
    private String planStatus;
    private String planStage;
    private Boolean degraded;
    private String degradedReason;
    private String planFingerprint;
    private String planner;
    private String modelId;
    private String promptVersion;
    private Integer attempt;

    @Data
    public static class Column {
        private String columnId;
        private String label;
        private String kind;
        private String field;
        private String measureId;
        private String unit;
        private String formatType;
        private Integer formatDecimals;
        private String align;
        private Boolean sortable;
        private String formula;
        /** 写入表头时使用的列名（含单位），如“MES不良数量（PCS）”。 */
        private String header;
        /** Excel numberFormat 代码：0 / 0.00 / 0.00"%" / General。 */
        private String numberFormat;
    }

    @Data
    public static class Cell {
        private String columnId;
        private String display;
        private Boolean missing;
        private Boolean placeholder;
        private Double numeric;
        private String unit;
    }

    @Data
    public static class Row {
        private String key;
        private String kind;
        private Map<String, Cell> cells = new LinkedHashMap<>();
        private Integer level;
    }

    @Data
    public static class FilterView {
        private String field;
        private String label;
        private String operator;
        private String display;
        private Boolean applied;
    }

    @Data
    public static class ConditionGroup {
        private String key;
        private String label;
        private List<String> items = new ArrayList<>();
        private String emptyText;
    }

    @Data
    public static class MeasureCaliber {
        private String measureId;
        private String label;
        private String op;
        private String opLabel;
        private String formula;
        private String unit;
        private Integer decimals;
        private String nullPolicy;
        private String nullPolicyText;
        private List<String> referencedBy = new ArrayList<>();
    }

    @Data
    public static class GroupView {
        private List<String> by = new ArrayList<>();
        private List<String> labels = new ArrayList<>();
        private Boolean includeSubtotal;
    }

    @Data
    public static class TimeBucketView {
        private String field;
        private String granularity;
        private String label;
        private String text;
    }

    @Data
    public static class SortView {
        private String key;
        private String label;
        private String direction;
        private String nulls;
    }

    @Data
    public static class ConflictView {
        private String topic;
        private String subject;
        private String sideA;
        private String sideB;
        private String action;
        private String tool;
        private String pointer;
    }

    @Data
    public static class NoticeView {
        private String code;
        private String detail;
        private String field;
        private String tool;
        private String pointer;
    }

}
