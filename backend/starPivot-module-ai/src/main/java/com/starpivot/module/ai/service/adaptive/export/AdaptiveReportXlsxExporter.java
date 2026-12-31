package com.starpivot.module.ai.service.adaptive.export;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * T56 报表导出 XLSX 写出器（Apache POI 5.5.1 / poi-ooxml）。
 *
 * <p>Sheet1「报表」= 当前自适应列表全量数据行（与右栏同列结构/列序/单位/分组/小计/合计）；
 * Sheet2「口径与说明」= 标题、筛选、数据截止时间、来源、同源绑定、列口径、指标公式、
 * 冲突并列、取数提示、限制说明和导出边界。工作簿不含对话原文、提示词或密钥。
 */
public final class AdaptiveReportXlsxExporter {

    private static final String SHEET_REPORT = "报表";
    private static final String SHEET_INFO = "口径与说明";
    private static final int INFO_COLS = 11;

    private AdaptiveReportXlsxExporter() {
    }

    public static byte[] export(AdaptiveReportExportModel model, String exportTime) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles styles = new Styles(wb);
            writeReportSheet(wb, styles, model, exportTime);
            writeInfoSheet(wb, styles, model, exportTime);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成 XLSX 失败: " + e.getMessage(), e);
        }
    }

    // ==================================================================== Sheet1 报表

    private static void writeReportSheet(XSSFWorkbook wb, Styles s, AdaptiveReportExportModel m, String exportTime) {
        XSSFSheet sheet = wb.createSheet(SHEET_REPORT);
        int colCount = Math.max(1, m.getColumns().size());
        int lastCol = colCount - 1;
        XSSFCellStyle titleStyle = s.get("title", true, 16, rgb("1F2D3D"), null, HorizontalAlignment.LEFT, false, false, null);
        XSSFCellStyle subtitleStyle = s.get("subtitle", false, 11, rgb("555555"), null, HorizontalAlignment.LEFT, false, false, null);
        XSSFCellStyle metaStyle = s.get("meta", false, 10, rgb("333333"), null, HorizontalAlignment.LEFT, true, false, null);
        XSSFCellStyle headerStyle = s.get("header", true, 10, rgb("FFFFFF"), rgb("1F4E79"), HorizontalAlignment.CENTER, true, false, null);

        int r = 0;
        XSSFRow titleRow = sheet.createRow(r);
        titleRow.setHeightInPoints(27f);
        setText(titleRow, 0, safe(m.getTitle()), titleStyle);
        merge(sheet, r, 0, lastCol);
        r++;
        if (m.getSubtitle() != null && !m.getSubtitle().isEmpty()) {
            XSSFRow subRow = sheet.createRow(r);
            setText(subRow, 0, m.getSubtitle(), subtitleStyle);
            merge(sheet, r, 0, lastCol);
            r++;
        }

        r = mergedLine(sheet, r, lastCol, "数据截止时间：" + safe(m.getDataAsOfText())
                + "　｜　报表形态：" + safe(m.getFormLabel())
                + "　｜　导出时间：" + safe(exportTime), metaStyle);
        r = mergedLine(sheet, r, lastCol, "来源：" + safe(m.getSourceText()), metaStyle);
        r = mergedLine(sheet, r, lastCol, "筛选条件：" + filtersText(m), metaStyle);
        r = mergedLine(sheet, r, lastCol, "当前行集：" + safe(m.getCountText()), metaStyle);
        r = mergedLine(sheet, r, lastCol, "同源绑定：轮次 " + safe(m.getTurnId())
                + " · 数据指纹 " + safe(m.getDatasetFingerprint())
                + " · 原始返回 " + m.getDatasetRowCount() + " 行 × " + m.getDatasetColumnCount() + " 列", metaStyle);
        r++; // 空行

        int headerRowIdx = r;
        XSSFRow header = sheet.createRow(headerRowIdx);
        header.setHeightInPoints(22f);
        for (int i = 0; i < m.getColumns().size(); i++) {
            setText(header, i, safe(m.getColumns().get(i).getHeader()), headerStyle);
        }
        r++;

        for (AdaptiveReportExportModel.Row mr : m.getRows()) {
            writeDataRow(sheet, r++, mr, m, s);
        }
        if (m.getTotalRow() != null) {
            writeDataRow(sheet, r++, m.getTotalRow(), m, s);
        }
        sheet.createFreezePane(0, headerRowIdx + 1);
        sheet.setZoom(90);

        for (int i = 0; i < m.getColumns().size(); i++) {
            int width = visualWidth(m.getColumns().get(i).getHeader());
            for (AdaptiveReportExportModel.Row mr : m.getRows()) {
                AdaptiveReportExportModel.Cell c = mr.getCells().get(m.getColumns().get(i).getColumnId());
                if (c != null) width = Math.max(width, visualWidth(c.getDisplay()));
            }
            if (m.getTotalRow() != null) {
                AdaptiveReportExportModel.Cell c = m.getTotalRow().getCells().get(m.getColumns().get(i).getColumnId());
                if (c != null) width = Math.max(width, visualWidth(c.getDisplay()));
            }
            int chars = Math.max(8, Math.min(56, width + 2));
            sheet.setColumnWidth(i, Math.min(255, chars) * 256);
        }
    }

    private static int mergedLine(XSSFSheet sheet, int rowIdx, int lastCol, String text, XSSFCellStyle style) {
        XSSFRow row = sheet.createRow(rowIdx);
        setText(row, 0, text, style);
        merge(sheet, rowIdx, 0, lastCol);
        return rowIdx + 1;
    }

    private static void merge(XSSFSheet sheet, int rowIdx, int firstCol, int lastCol) {
        if (lastCol > firstCol) sheet.addMergedRegion(new CellRangeAddress(rowIdx, rowIdx, firstCol, lastCol));
    }

    private static void setText(XSSFRow row, int col, String text, XSSFCellStyle style) {
        XSSFCell cell = row.createCell(col);
        cell.setCellValue(text == null ? "" : text);
        cell.setCellStyle(style);
    }

    private static String filtersText(AdaptiveReportExportModel m) {
        if (m.getFilters() == null || m.getFilters().isEmpty()) return "无（未设置筛选条件）";
        List<String> parts = new ArrayList<>();
        for (AdaptiveReportExportModel.FilterView f : m.getFilters()) {
            parts.add(safe(f.getDisplay()) + (Boolean.TRUE.equals(f.getApplied()) ? "" : "（仅描述，未参与过滤）"));
        }
        return String.join("；", parts);
    }

    private static void writeDataRow(XSSFSheet sheet, int rowIdx, AdaptiveReportExportModel.Row mr,
                                     AdaptiveReportExportModel model, Styles s) {
        XSSFRow row = sheet.createRow(rowIdx);
        String kind = mr.getKind();
        boolean bold = "group".equals(kind) || "metric".equals(kind) || "total".equals(kind);
        String fill = null;
        if ("subtotal".equals(kind)) fill = "F2F2F2";
        else if ("metric".equals(kind)) fill = "EAF2FF";
        else if ("total".equals(kind)) fill = "DDEBF7";
        boolean topMedium = "total".equals(kind);
        List<AdaptiveReportExportModel.Column> cols = model.getColumns();
        for (int i = 0; i < cols.size(); i++) {
            AdaptiveReportExportModel.Column col = cols.get(i);
            AdaptiveReportExportModel.Cell mc = mr.getCells().get(col.getColumnId());
            XSSFCell cell = row.createCell(i);
            if (mc == null) { cell.setBlank(); continue; }
            boolean missing = Boolean.TRUE.equals(mc.getMissing());
            boolean placeholder = Boolean.TRUE.equals(mc.getPlaceholder());
            if (mc.getNumeric() != null && !missing && !placeholder) cell.setCellValue(mc.getNumeric());
            else cell.setCellValue(mc.getDisplay() == null ? "" : mc.getDisplay());
            String align = col.getAlign() == null ? "left" : col.getAlign();
            String font = missing ? "C55A11" : (placeholder ? "808080" : null);
            String numFmt = col.getNumberFormat() == null ? "General" : col.getNumberFormat();
            String key = "data|" + align + "|" + bold + "|" + fill + "|" + font + "|" + topMedium + "|" + numFmt;
            XSSFCellStyle st = s.get(key, bold, 10, font == null ? rgb("1F2D3D") : rgb(font),
                    fill == null ? null : rgb(fill), alignOf(align), false, topMedium, numFmt);
            cell.setCellStyle(st);
        }
    }

    // ==================================================================== Sheet2 口径与说明

    private static void writeInfoSheet(XSSFWorkbook wb, Styles s, AdaptiveReportExportModel m, String exportTime) {
        XSSFSheet sheet = wb.createSheet(SHEET_INFO);
        XSSFCellStyle titleStyle = s.get("infoTitle", true, 15, rgb("1F2D3D"), null, HorizontalAlignment.LEFT, false, false, null);
        XSSFCellStyle keyStyle = s.get("infoKey", true, 10, rgb("1F2D3D"), rgb("F2F2F2"), HorizontalAlignment.LEFT, true, false, null);
        XSSFCellStyle valueStyle = s.get("infoValue", false, 10, rgb("222222"), null, HorizontalAlignment.LEFT, true, false, null);
        XSSFCellStyle cellStyle = s.get("infoCell", false, 10, rgb("222222"), null, HorizontalAlignment.LEFT, true, false, null);
        int r = 0;
        XSSFRow trow = sheet.createRow(r);
        trow.setHeightInPoints(25f);
        setText(trow, 0, "口径与说明 · " + safe(m.getTitle()), titleStyle);
        merge(sheet, r, 0, INFO_COLS - 1);
        r += 2;

        // 一、基本信息
        r = section(s, sheet, r, "一、基本信息");
        r = kv(sheet, s, r, "报表标题", m.getTitle(), keyStyle, valueStyle);
        if (m.getSubtitle() != null && !m.getSubtitle().isEmpty()) r = kv(sheet, s, r, "副标题", m.getSubtitle(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "报表形态", safe(m.getFormLabel()) + "（" + safe(m.getForm()) + "）", keyStyle, valueStyle);
        r = kv(sheet, s, r, "方案状态", safe(m.getPlanStatus()) + (m.getPlanStage() == null ? "" : " · " + m.getPlanStage()), keyStyle, valueStyle);
        r = kv(sheet, s, r, "校验阶段", Boolean.TRUE.equals(m.getDegraded()) ? "安全降级" : "方案已校验", keyStyle, valueStyle);
        if (Boolean.TRUE.equals(m.getDegraded()) && m.getDegradedReason() != null && !m.getDegradedReason().isEmpty()) {
            r = kv(sheet, s, r, "降级原因", m.getDegradedReason(), keyStyle, valueStyle);
        }
        r = kv(sheet, s, r, "数据截止时间", m.getDataAsOfText(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "导出时间", exportTime, keyStyle, valueStyle);
        r = kv(sheet, s, r, "来源", m.getSourceText(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "同源轮次", m.getTurnId(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "数据指纹", m.getDatasetFingerprint(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "数据集快照时间", m.getValidatedAt(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "原始返回", m.getDatasetRowCount() + " 行 × " + m.getDatasetColumnCount() + " 列", keyStyle, valueStyle);
        r = kv(sheet, s, r, "筛选后返回行", String.valueOf(m.getFilteredRowCount()), keyStyle, valueStyle);
        r = kv(sheet, s, r, "当前行集", m.getCountText(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "分页声明", "每页 " + m.getPageSize() + " 行 · 共 " + m.getPageCount() + " 页（界面分页）；本文件导出全部 "
                + m.getTotalRows() + " 行视图行（跨全部分页）", keyStyle, valueStyle);
        if (m.getPlanFingerprint() != null && !m.getPlanFingerprint().isEmpty()) {
            r = kv(sheet, s, r, "方案指纹", m.getPlanFingerprint(), keyStyle, valueStyle);
        }
        if (m.getPlanner() != null || m.getModelId() != null || m.getPromptVersion() != null) {
            r = kv(sheet, s, r, "生成配置", "planner=" + safe(m.getPlanner()) + " · model=" + safe(m.getModelId())
                    + " · prompt=" + safe(m.getPromptVersion()) + " · attempt=" + (m.getAttempt() == null ? 0 : m.getAttempt()), keyStyle, valueStyle);
        }
        r++;

        // 二、当前生效条件
        r = section(s, sheet, r, "二、当前生效条件");
        for (AdaptiveReportExportModel.ConditionGroup g : m.getConditions()) {
            String v = g.getItems() == null || g.getItems().isEmpty() ? g.getEmptyText() : String.join("；", g.getItems());
            r = kv(sheet, s, r, g.getLabel(), v, keyStyle, valueStyle);
        }
        r++;

        // 三、筛选条件
        r = section(s, sheet, r, "三、筛选条件（当前生效条件）");
        if (m.getFilters().isEmpty()) {
            r = merged(sheet, s, r, "无筛选条件", cellStyle);
        } else {
            r = tableHeader(sheet, s, r, new String[]{"字段", "操作符", "条件说明", "是否参与过滤"});
            for (AdaptiveReportExportModel.FilterView f : m.getFilters()) {
                r = tableRow(sheet, s, r, new String[]{safe(f.getLabel()) + "（" + safe(f.getField()) + "）", safe(f.getOperator()),
                        safe(f.getDisplay()), Boolean.TRUE.equals(f.getApplied()) ? "是（按值过滤）" : "否（仅描述，不删行）"}, cellStyle);
            }
        }
        r++;

        // 四、列结构
        r = section(s, sheet, r, "四、列结构（与右栏自适应列表一致：列、列序、单位）");
        r = tableHeader(sheet, s, r, new String[]{"序号", "列ID", "列名", "单位", "表头（含单位）", "列类型", "字段/度量引用", "数字格式", "对齐", "可排序", "公式"});
        int seq = 1;
        for (AdaptiveReportExportModel.Column c : m.getColumns()) {
            String ref = "dimension".equals(c.getKind()) ? safe(c.getField()) : ("measure".equals(c.getKind()) ? safe(c.getMeasureId()) : "");
            r = tableRow(sheet, s, r, new String[]{String.valueOf(seq++), safe(c.getColumnId()), safe(c.getLabel()), safe(c.getUnit()),
                    safe(c.getHeader()), safe(c.getKind()), ref, safe(c.getNumberFormat()), safe(c.getAlign()),
                    Boolean.FALSE.equals(c.getSortable()) ? "否" : "是", safe(c.getFormula())}, cellStyle);
        }
        r++;

        // 五、指标口径
        r = section(s, sheet, r, "五、指标口径（仅由同源 ValidatedDataset.rows 确定性重算）");
        if (m.getMeasures().isEmpty()) {
            r = merged(sheet, s, r, "无聚合度量：明细列表按原始返回字段逐行展示，空值显示“未知”、不补 0。", cellStyle);
        } else {
            r = tableHeader(sheet, s, r, new String[]{"指标", "公式", "操作", "单位", "小数位", "空值策略", "引用列"});
            for (AdaptiveReportExportModel.MeasureCaliber mc : m.getMeasures()) {
                r = tableRow(sheet, s, r, new String[]{safe(mc.getLabel()), safe(mc.getFormula()), safe(mc.getOpLabel()),
                        safe(mc.getUnit()), String.valueOf(mc.getDecimals()), safe(mc.getNullPolicyText()),
                        String.join("、", mc.getReferencedBy())}, cellStyle);
            }
        }
        r++;

        // 六、分组 / 时间 / 排序
        r = section(s, sheet, r, "六、分组 / 时间 / 排序");
        r = kv(sheet, s, r, "分组", groupText(m), keyStyle, valueStyle);
        r = kv(sheet, s, r, "时间分桶", m.getTimeBucket() == null ? "无" : m.getTimeBucket().getText(), keyStyle, valueStyle);
        r = kv(sheet, s, r, "生效排序", sortText(m), keyStyle, valueStyle);
        r = kv(sheet, s, r, "分页", "每页 " + m.getPageSize() + " 行 · 共 " + m.getPageCount() + " 页；本文件不分页、导出全部命中行", keyStyle, valueStyle);
        List<String> labels = new ArrayList<>();
        for (AdaptiveReportExportModel.Column c : m.getColumns()) labels.add(c.getLabel());
        r = kv(sheet, s, r, "列序", String.join(" → ", labels), keyStyle, valueStyle);
        r++;

        // 七、冲突并列披露
        r = section(s, sheet, r, "七、冲突并列披露（两侧原样并列，不裁决、不合并）");
        if (m.getConflicts().isEmpty()) {
            r = merged(sheet, s, r, "无冲突", cellStyle);
        } else {
            r = tableHeader(sheet, s, r, new String[]{"主题", "对象", "来源 A", "来源 B", "处理口径", "工具", "指针"});
            for (AdaptiveReportExportModel.ConflictView c : m.getConflicts()) {
                r = tableRow(sheet, s, r, new String[]{safe(c.getTopic()), safe(c.getSubject()), safe(c.getSideA()), safe(c.getSideB()),
                        safe(c.getAction()), safe(c.getTool()), safe(c.getPointer())}, cellStyle);
            }
        }
        r++;

        // 八、取数提示
        r = section(s, sheet, r, "八、取数提示（原样披露：警告 " + m.getWarnings().size() + " 条 · 未判定 " + m.getUndetermined().size() + " 条）");
        if (m.getWarnings().isEmpty() && m.getUndetermined().isEmpty()) {
            r = merged(sheet, s, r, "无取数警告或未判定项", cellStyle);
        } else {
            r = tableHeader(sheet, s, r, new String[]{"类别", "代码", "字段", "说明", "工具", "指针"});
            for (AdaptiveReportExportModel.NoticeView n : m.getWarnings()) r = noticeRow(sheet, s, r, "警告", n, cellStyle);
            for (AdaptiveReportExportModel.NoticeView n : m.getUndetermined()) r = noticeRow(sheet, s, r, "未判定", n, cellStyle);
        }
        r++;

        // 九、口径与限制说明
        r = section(s, sheet, r, "九、口径与限制说明");
        if (m.getNotes().isEmpty()) {
            r = merged(sheet, s, r, "无", cellStyle);
        } else {
            for (int i = 0; i < m.getNotes().size(); i++) r = merged(sheet, s, r, (i + 1) + ". " + m.getNotes().get(i), cellStyle);
        }
        r++;

        // 十、导出边界
        r = section(s, sheet, r, "十、导出边界");
        r = merged(sheet, s, r, "本文件由服务端基于同一轮已校验 ValidatedDataset + ReportPresentation 按与右栏相同的确定性口径重算生成；AI 只提供呈现方案，不提供业务数值。", cellStyle);
        r = merged(sheet, s, r, "导出范围为当前筛选条件下命中的全部视图行（跨全部分页，含多级小计与合计），列结构、列序、单位与右栏当前自适应列表一致。", cellStyle);
        r = merged(sheet, s, r, "“未知”表示原值为 null 或聚合无数值，未以 0 填充；冲突两侧并列不裁决；本文件不含对话原文、系统提示词或密钥。", cellStyle);

        int[] widths = {18, 24, 24, 14, 24, 14, 22, 16, 10, 10, 26};
        for (int i = 0; i < widths.length; i++) sheet.setColumnWidth(i, widths[i] * 256);
        sheet.setZoom(90);
    }

    private static XSSFRow rowWithStyle(XSSFSheet sheet, int rowIdx, XSSFCellStyle style, int cols) {
        XSSFRow row = sheet.createRow(rowIdx);
        for (int i = 0; i < cols; i++) { XSSFCell c = row.createCell(i); c.setCellStyle(style); }
        return row;
    }

    private static int section(Styles s, XSSFSheet sheet, int rowIdx, String text) {
        XSSFCellStyle style = s.get("section", true, 12, rgb("1F2D3D"), rgb("D9E2F3"), HorizontalAlignment.LEFT, false, false, null);
        XSSFRow row = rowWithStyle(sheet, rowIdx, style, INFO_COLS);
        row.setHeightInPoints(20f);
        row.getCell(0).setCellValue(text);
        merge(sheet, rowIdx, 0, INFO_COLS - 1);
        return rowIdx + 1;
    }

    private static int kv(XSSFSheet sheet, Styles s, int rowIdx, String key, String value, XSSFCellStyle keyStyle, XSSFCellStyle valueStyle) {
        XSSFRow row = sheet.createRow(rowIdx);
        XSSFCell kc = row.createCell(0);
        kc.setCellValue(key == null ? "" : key);
        kc.setCellStyle(keyStyle);
        XSSFCell vc = row.createCell(1);
        vc.setCellValue(value == null ? "" : value);
        vc.setCellStyle(valueStyle);
        for (int i = 2; i < INFO_COLS; i++) row.createCell(i).setCellStyle(valueStyle);
        merge(sheet, rowIdx, 1, INFO_COLS - 1);
        return rowIdx + 1;
    }

    private static int merged(XSSFSheet sheet, Styles s, int rowIdx, String text, XSSFCellStyle style) {
        XSSFRow row = rowWithStyle(sheet, rowIdx, style, INFO_COLS);
        row.getCell(0).setCellValue(text == null ? "" : text);
        merge(sheet, rowIdx, 0, INFO_COLS - 1);
        return rowIdx + 1;
    }

    private static int tableHeader(XSSFSheet sheet, Styles s, int rowIdx, String[] headers) {
        XSSFCellStyle style = s.get("tableHeader", true, 10, rgb("FFFFFF"), rgb("4472C4"), HorizontalAlignment.CENTER, true, false, null);
        XSSFRow row = sheet.createRow(rowIdx);
        for (int i = 0; i < headers.length; i++) setText(row, i, headers[i], style);
        return rowIdx + 1;
    }

    private static int tableRow(XSSFSheet sheet, Styles s, int rowIdx, String[] values, XSSFCellStyle style) {
        XSSFRow row = sheet.createRow(rowIdx);
        for (int i = 0; i < values.length; i++) setText(row, i, values[i], style);
        return rowIdx + 1;
    }

    private static int noticeRow(XSSFSheet sheet, Styles s, int rowIdx, String kind, AdaptiveReportExportModel.NoticeView n, XSSFCellStyle style) {
        return tableRow(sheet, s, rowIdx, new String[]{kind, safe(n.getCode()), safe(n.getField()), safe(n.getDetail()),
                safe(n.getTool()), safe(n.getPointer())}, style);
    }

    private static String groupText(AdaptiveReportExportModel m) {
        if (m.getGroups() == null || m.getGroups().isEmpty()) return "不分组";
        List<String> parts = new ArrayList<>();
        for (AdaptiveReportExportModel.GroupView g : m.getGroups()) {
            parts.add(String.join(" × ", g.getLabels()) + (Boolean.TRUE.equals(g.getIncludeSubtotal()) ? "（含小计）" : ""));
        }
        return String.join("；", parts);
    }

    private static String sortText(AdaptiveReportExportModel m) {
        if (m.getSort() == null || m.getSort().isEmpty()) return "未指定（按数据返回顺序）";
        List<String> parts = new ArrayList<>();
        for (AdaptiveReportExportModel.SortView sv : m.getSort()) {
            parts.add((sv.getLabel() == null ? sv.getKey() : sv.getLabel()) + ("desc".equals(sv.getDirection()) ? " ↓" : " ↑")
                    + ("first".equals(sv.getNulls()) ? "（空值在前）" : ""));
        }
        return String.join("，", parts);
    }

    // ==================================================================== 小工具

    private static String safe(String s) { return s == null ? "" : s; }

    private static HorizontalAlignment alignOf(String align) {
        if ("right".equals(align)) return HorizontalAlignment.RIGHT;
        if ("center".equals(align)) return HorizontalAlignment.CENTER;
        return HorizontalAlignment.LEFT;
    }

    private static byte[] rgb(String hex) {
        return new byte[]{(byte) Integer.parseInt(hex.substring(0, 2), 16),
                (byte) Integer.parseInt(hex.substring(2, 4), 16),
                (byte) Integer.parseInt(hex.substring(4, 6), 16)};
    }

    private static int visualWidth(String text) {
        if (text == null) return 0;
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (cp == '\n' || cp == '\r') { width = Math.max(width, 0); }
            else if (cp >= 0x2E80) width += 2;
            else width += 1;
            i += Character.charCount(cp);
        }
        return width;
    }

    private static final class Styles {
        private final XSSFWorkbook wb;
        private final Map<String, XSSFCellStyle> cache = new HashMap<>();
        private final Map<String, Short> formats = new HashMap<>();

        Styles(XSSFWorkbook wb) { this.wb = wb; }

        short fmt(String f) {
            Short cached = formats.get(f);
            if (cached != null) return cached;
            short idx = wb.createDataFormat().getFormat(f);
            formats.put(f, idx);
            return idx;
        }

        XSSFCellStyle get(String key, boolean bold, int fontSize, byte[] fontRgb, byte[] fillRgb,
                          HorizontalAlignment align, boolean wrap, boolean topMedium, String format) {
            XSSFCellStyle cached = cache.get(key);
            if (cached != null) return cached;
            XSSFCellStyle st = wb.createCellStyle();
            XSSFFont font = wb.createFont();
            font.setBold(bold);
            font.setFontHeightInPoints((short) fontSize);
            if (fontRgb != null) font.setColor(new XSSFColor(fontRgb, null));
            st.setFont(font);
            if (fillRgb != null) {
                st.setFillForegroundColor(new XSSFColor(fillRgb, null));
                st.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
            st.setAlignment(align);
            st.setVerticalAlignment(VerticalAlignment.CENTER);
            st.setWrapText(wrap);
            st.setBorderLeft(BorderStyle.THIN);
            st.setBorderRight(BorderStyle.THIN);
            st.setBorderBottom(BorderStyle.THIN);
            byte[] border = rgb("BFBFBF");
            st.setLeftBorderColor(new XSSFColor(border, null));
            st.setRightBorderColor(new XSSFColor(border, null));
            st.setBottomBorderColor(new XSSFColor(border, null));
            if (topMedium) {
                st.setBorderTop(BorderStyle.MEDIUM);
                st.setTopBorderColor(new XSSFColor(rgb("1F4E79"), null));
            } else {
                st.setBorderTop(BorderStyle.THIN);
                st.setTopBorderColor(new XSSFColor(border, null));
            }
            if (format != null && !"General".equals(format)) st.setDataFormat(fmt(format));
            cache.put(key, st);
            return st;
        }
    }
}
