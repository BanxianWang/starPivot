package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.List;

/**
 * T59 / FR-49：AI 图表看板 PDF 导出视图模型（服务端确定性重算，口径与前端 chartModel.ts 对齐）。
 *
 * <p>只承载由同一轮 ValidatedDataset + 生效 DashboardPresentation 计算出的呈现结果：
 * 卡片顺序/类型/布局/状态、图例、图形系列、指标卡数值、表格行、降级与提示、口径与来源。
 * AI 仅产出声明式方案；导出器不再取数、不补 0、不读取对话原文。
 */
@Data
public class AdaptiveDashboardExportModel {

    private String title;
    private String subtitle;
    private boolean adjusted;
    private List<String> changedTypeIds = new ArrayList<>();
    private List<String> changedLayoutIds = new ArrayList<>();
    /** 非空表示同源校验未通过，拒绝渲染/导出。 */
    private String bindingError;
    private Binding binding = new Binding();
    private Grid grid = new Grid();
    private String dataAsOf;
    private List<String> sources = new ArrayList<>();
    private List<MeasureCaliberView> measures = new ArrayList<>();
    private List<FilterView> filters = new ArrayList<>();
    private List<String> notes = new ArrayList<>();
    private List<DashNotice> qualityNotices = new ArrayList<>();
    /** T62: 冲突逐条并列披露（与右栏 chartModel.conflicts 同构，不裁决）。 */
    private List<ConflictView> conflicts = new ArrayList<>();
    /** T62: 取数警告/未判定逐条原样披露（与右栏 datasetWarnings/datasetUndetermined 同构）。 */
    private List<EvidenceNoticeView> datasetWarnings = new ArrayList<>();
    private List<EvidenceNoticeView> datasetUndetermined = new ArrayList<>();
    private List<CardView> cards = new ArrayList<>();
    private String titleType = "看板";

    // ---- 方案元信息（仅导出说明/降级提示使用，由导出服务从持久化方案补充；不含提示词/密钥） ----
    private boolean degraded;
    private String degradedReason;
    private String planStatus;
    private String planStage;
    private String planFingerprint;

    @Data
    public static class Layout {
        private int x;
        private int y;
        private int w;
        private int h;
    }

    @Data
    public static class Grid {
        private int columns = 12;
        private double rowHeight = 88;
        private double gap = 12;
    }

    @Data
    public static class Binding {
        private String turnId = "";
        private String fingerprint = "";
        private int rowCount;
        private int columnCount;
        private int filteredRowCount;
    }

    @Data
    public static class DashNotice {
        private String code;
        private String level;
        private String text;
    }

    /** T62: 冲突条目（topic/subject + 两侧原值 + 处理口径 + 来源指针）。 */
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

    /** T62: 警告/未判定条目（原样披露，不丢失字段与来源指针）。 */
    @Data
    public static class EvidenceNoticeView {
        private String code;
        private String detail;
        private String field;
        private String tool;
        private String pointer;
    }

    @Data
    public static class LegendItem {
        private String name;
        private String color;
        private String valueText;
        private String percentText;
    }

    @Data
    public static class SeriesValues {
        private String name;
        private String color;
        private List<Double> values = new ArrayList<>();
    }

    @Data
    public static class BarLineModel {
        private String chartType;
        private List<String> categories = new ArrayList<>();
        private List<Double> timestamps = new ArrayList<>();
        private List<SeriesValues> series = new ArrayList<>();
        private String categoryAxisName;
        private String valueAxisName;
        private int decimals;
        private String unit;
        private boolean horizontal;
        private boolean stacked;
        private boolean showLabels;
    }

    @Data
    public static class PieSlice {
        private String name;
        private double value;
        private String color;
        private double percent;
    }

    @Data
    public static class PieModel {
        private String measureLabel;
        private String unit;
        private int decimals;
        private List<PieSlice> slices = new ArrayList<>();
        private double total;
    }

    @Data
    public static class ScatterPoint {
        private double x;
        private double y;
        private Double size;
        private double symbolSize;
    }

    @Data
    public static class ScatterSeries {
        private String name;
        private String color;
        private List<ScatterPoint> points = new ArrayList<>();
    }

    @Data
    public static class ScatterModel {
        @JsonProperty("xAxisName")
        private String xAxisName;
        @JsonProperty("yAxisName")
        private String yAxisName;
        @JsonProperty("xLabel")
        private String xLabel;
        @JsonProperty("yLabel")
        private String yLabel;
        @JsonProperty("xUnit")
        private String xUnit;
        @JsonProperty("yUnit")
        private String yUnit;
        @JsonProperty("xDecimals")
        private int xDecimals;
        @JsonProperty("yDecimals")
        private int yDecimals;
        private String sizeLabel;
        private String sizeUnit;
        private int sizeDecimals;
        private boolean hasSize;
        private List<ScatterSeries> series = new ArrayList<>();
    }

    @Data
    public static class KpiView {
        private String measureId;
        private String label;
        private String formula;
        private Double value;
        private String valueText;
        private String unit;
        private int decimals;
        private String nullPolicy;
        private String nullPolicyText;
        private boolean missing;
        private int rowCount;
        private int nonNullCount;
        private int nullCount;
        private int ignoredNonNumeric;

        public boolean isMissing() { return missing; }
        public void setMissing(boolean missing) { this.missing = missing; }
    }

    @Data
    public static class TableColumnView {
        private String path;
        private String label;
        private String title;
    }

    @Data
    public static class TableCellView {
        private String text;
        private boolean missing;

        public boolean isMissing() { return missing; }
        public void setMissing(boolean missing) { this.missing = missing; }
    }

    @Data
    public static class TableRowView {
        private String key;
        private List<TableCellView> cells = new ArrayList<>();
    }

    @Data
    public static class TableView {
        private List<TableColumnView> columns = new ArrayList<>();
        private List<TableRowView> rows = new ArrayList<>();
        private int totalRows;
        private int shownRows;
        private boolean truncated;
        private int missingCells;
    }

    @Data
    public static class FallbackView {
        private String type;
        private String reason;
    }

    @Data
    public static class DegradeView {
        private String reason;
        private String fallbackType;
    }

    @Data
    public static class CardView {
        private String cardId;
        private String title;
        private String type;
        private String originalType;
        private boolean changedType;
        private boolean changedLayout;
        private Layout layout = new Layout();
        private String note = "";
        private FallbackView fallback;
        /** ready / sparse / degraded / error */
        private String state = "ready";
        /** echarts / kpi / table / none */
        private String renderKind = "none";
        private DegradeView degrade;
        private List<DashNotice> notices = new ArrayList<>();
        private boolean showLegend;
        private List<LegendItem> legend = new ArrayList<>();
        /** BarLineModel | PieModel | ScatterModel */
        private Object chart;
        private KpiView kpi;
        private TableView table;
        private List<String> typeOptions = new ArrayList<>();
    }

    @Data
    public static class MeasureCaliberView {
        private String measureId;
        private String label;
        private String formula;
        private String unit;
        private int decimals;
        private String nullPolicy;
        private String nullPolicyText;
    }

    @Data
    public static class FilterView {
        private String field;
        private String label;
        private String display;
        private boolean applied;
        private String operator;
    }
}
