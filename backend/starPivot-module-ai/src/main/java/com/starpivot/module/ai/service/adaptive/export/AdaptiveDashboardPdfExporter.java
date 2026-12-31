package com.starpivot.module.ai.service.adaptive.export;

import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.BarLineModel;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.Binding;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.CardView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.ConflictView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.DashNotice;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.EvidenceNoticeView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.FilterView;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportModel.KpiView;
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
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDPageContentStream.AppendMode;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * T59 / FR-49：AI 图表看板 PDF 矢量导出器（Apache PDFBox 3.0.7，本地离线，无公网资源）。
 *
 * <p>版式：A4 纵向；标题/筛选与口径/数据截止时间/来源/导出时间/页码；当前看板全部卡片按生效布局
 * 排布（同排并列与列跨度保持；未占用空栅格行压缩；表格超出一页自动续页）；中文黑体子集嵌入 PDF。
 * 图形（柱/折线/饼/散点）与 KPI/表格全部由导出视图模型直接矢量绘制，不依赖浏览器或在线渲染。
 *
 * <p>安全边界：只接收已校验 dataset + 看板方案确定性重算的视图模型；不输出左侧对话原文、
 * 系统提示词、密钥或当前用户不可见数据；标题与注释均为看板方案自身内容。
 */
public final class AdaptiveDashboardPdfExporter {

    private AdaptiveDashboardPdfExporter() {
    }

    public static final class PdfResult {
        private final byte[] content;
        private final int pageCount;

        public PdfResult(byte[] content, int pageCount) {
            this.content = content;
            this.pageCount = pageCount;
        }

        public byte[] getContent() {
            return content;
        }

        public int getPageCount() {
            return pageCount;
        }
    }

    /** 解析可用中文字体（TTF）。优先配置路径，其次 Windows 常见黑体/等线，再退到 Linux 常见字体。 */
    public static String resolveFontPath(String configured) {
        List<String> candidates = new ArrayList<>();
        if (configured != null && !configured.trim().isEmpty()) candidates.add(configured.trim());
        String windir = System.getenv("WINDIR");
        if (windir == null || windir.isEmpty()) windir = "C:/Windows";
        candidates.add(windir.replace('\\', '/') + "/Fonts/simhei.ttf");
        candidates.add("/c/Windows/Fonts/simhei.ttf");
        candidates.add("C:/Windows/Fonts/simhei.ttf");
        candidates.add(windir.replace('\\', '/') + "/Fonts/Deng.ttf");
        candidates.add("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc");
        candidates.add("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc");
        candidates.add("/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc");
        for (String c : candidates) {
            if (c == null || c.isEmpty()) continue;
            File f = new File(c);
            if (f.isFile() && f.canRead()) return f.getAbsolutePath();
        }
        throw new IllegalStateException("未找到可嵌入的中文字体（请配置 starpivot.ai.adaptive.export.pdf-font-path 指向可用 TTF 字体）");
    }

    public static PdfResult export(AdaptiveDashboardExportModel model, String exportTime) {
        return export(model, exportTime, null);
    }

    public static PdfResult export(AdaptiveDashboardExportModel model, String exportTime, String configuredFont) {
        if (model == null) throw new IllegalArgumentException("缺少看板导出视图模型");
        if (model.getBindingError() != null && !model.getBindingError().isEmpty()) {
            throw new IllegalArgumentException(model.getBindingError());
        }
        if (model.getCards() == null || model.getCards().isEmpty()) {
            throw new IllegalArgumentException("当前看板没有可导出的卡片");
        }
        String fontPath = resolveFontPath(configuredFont);
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Renderer renderer = new Renderer(doc, model, exportTime == null ? "" : exportTime, fontPath);
            renderer.build();
            PDDocumentInformation info = doc.getDocumentInformation();
            info.setTitle(model.getTitle() == null ? "自适应看板" : model.getTitle());
            info.setSubject("AI 图表看板导出（A4）");
            info.setAuthor("starPivot");
            info.setCreator("starPivot AI 图表看板导出");
            info.setCreationDate(Calendar.getInstance());
            info.setModificationDate(Calendar.getInstance());
            doc.save(out);
            return new PdfResult(out.toByteArray(), doc.getNumberOfPages());
        } catch (IOException e) {
            throw new IllegalStateException("生成看板 PDF 失败：" + e.getMessage(), e);
        }
    }

    // ==================================================================================== 渲染器

    private static final class Renderer {
        static final float PW = 595.2756f;
        static final float PH = 841.8898f;
        static final float ML = 36f;
        static final float MR = 36f;
        static final float MT = 32f;
        static final float CONTENT_W = PW - ML - MR;
        static final float BOTTOM_LIMIT = PH - 36f;
        static final float ROW_GAP = 6.5f;
        static final float COL_GAP = 6.5f;
        static final float PAD_X = 8f;
        static final float PAD_TOP = 7f;
        static final float PAD_BOTTOM = 7f;

        static final Color C_PRIMARY = new Color(37, 99, 235);
        static final Color C_PRIMARY_BG = new Color(239, 246, 255);
        static final Color C_DARK = new Color(15, 23, 42);
        static final Color C_BODY = new Color(51, 65, 85);
        static final Color C_SECOND = new Color(100, 116, 139);
        static final Color C_MUTED = new Color(148, 163, 184);
        static final Color C_BORDER = new Color(226, 232, 240);
        static final Color C_LIGHT = new Color(248, 250, 252);
        static final Color C_LIGHT2 = new Color(241, 245, 249);
        static final Color C_WARN = new Color(180, 83, 9);
        static final Color C_WARN_BG = new Color(255, 251, 235);
        static final Color C_WARN_BORDER = new Color(253, 230, 138);
        static final Color C_PURPLE = new Color(109, 40, 217);
        static final Color C_PURPLE_BG = new Color(245, 243, 255);
        static final Color C_RED = new Color(185, 28, 28);
        static final Color C_RED_BG = new Color(254, 242, 242);
        static final Color C_RED_BORDER = new Color(254, 202, 202);
        static final Color C_GREEN = new Color(5, 150, 105);
        static final Color C_WHITE = new Color(255, 255, 255);
        static final Color C_GRID = new Color(226, 232, 240);
        static final Color C_AXIS = new Color(148, 163, 184);

        final PDDocument doc;
        final AdaptiveDashboardExportModel model;
        final String exportTime;
        final String fontPath;
        PDType0Font font;
        final List<PDPage> pages = new ArrayList<>();
        PDPageContentStream cs;
        float cursorTop;
        AxisScale _vSc;
        float _vBottom;
        float _vPlotH;

        Renderer(PDDocument doc, AdaptiveDashboardExportModel model, String exportTime, String fontPath) {
            this.doc = doc;
            this.model = model;
            this.exportTime = exportTime;
            this.fontPath = fontPath;
        }

        // ---------------------------------------------------------------------------- 页面/基础绘制

        void build() throws IOException {
            try (InputStream in = new FileInputStream(fontPath)) {
                font = PDType0Font.load(doc, in, true);
            }
            List<Placement> placements = compactPlacements();
            int cols = Math.max(1, model.getGrid().getColumns());
            float colW = (CONTENT_W - (cols - 1) * COL_GAP) / cols;
            float baseUnit = Math.max(42f, (float) model.getGrid().getRowHeight() * 0.62f);
            float unit = baseUnit;
            for (Placement p : placements) {
                p.width = p.w * colW + (p.w - 1) * COL_GAP;
                p.need = measureCard(p.card, p.width);
                float u = (p.need + ROW_GAP) / p.h - ROW_GAP;
                if (u > unit) unit = u;
            }
            unit = Math.min(unit, 400f);
            int maxRows = 0;
            for (Placement p : placements) {
                p.height = p.h * unit + (p.h - 1) * ROW_GAP;
                maxRows = Math.max(maxRows, p.y + p.h);
            }
            Set<Integer> safeSet = new LinkedHashSet<>();
            safeSet.add(0);
            for (Placement p : placements) safeSet.add(p.y + p.h);
            // 仅保留不穿过任何卡片的水平切线
            List<Integer> safe = new ArrayList<>();
            for (int r : safeSet) {
                boolean ok = true;
                for (Placement p : placements) {
                    if (p.y < r && r < p.y + p.h) {
                        ok = false;
                        break;
                    }
                }
                if (ok) safe.add(r);
            }
            Collections.sort(safe);

            newPage(true);
            float pageGridStart = cursorTop;
            int rStart = 0;
            float curUnit = unit;
            while (rStart < maxRows) {
                float avail = BOTTOM_LIMIT - cursorTop;
                int chosen = -1;
                for (int r : safe) {
                    if (r <= rStart) continue;
                    float bh = bandHeight(rStart, r, curUnit);
                    if (bh <= avail + 0.01f) chosen = r;
                }
                boolean shrunk = false;
                if (chosen < 0) {
                    if (cursorTop > pageGridStart + 0.5f) {
                        newPage(false);
                        pageGridStart = cursorTop;
                        curUnit = unit;
                        continue;
                    }
                    chosen = Integer.MAX_VALUE;
                    for (int r : safe) {
                        if (r > rStart) {
                            chosen = r;
                            break;
                        }
                    }
                    if (chosen == Integer.MAX_VALUE) chosen = rStart + 1;
                    int rows = chosen - rStart;
                    float fit = (avail - (rows - 1) * ROW_GAP) / rows;
                    curUnit = Math.max(16f, Math.min(unit, fit));
                    shrunk = true;
                }
                float bandTop = cursorTop;
                float bh = bandHeight(rStart, chosen, curUnit);
                List<Overflow> overflows = new ArrayList<>();
                for (Placement p : placements) {
                    if (p.y < rStart || p.y >= chosen) continue;
                    float top = bandTop + (p.y - rStart) * (curUnit + ROW_GAP);
                    float h = p.h * curUnit + (p.h - 1) * ROW_GAP;
                    float x = ML + p.x * (colW + COL_GAP);
                    Overflow ov = drawCardFrame(p.card, x, top, p.width, h);
                    if (ov != null) overflows.add(ov);
                }
                cursorTop = bandTop + bh + ROW_GAP;
                rStart = chosen;
                if (shrunk) curUnit = unit;
                if (!overflows.isEmpty()) {
                    int idx = 0;
                    while (idx < overflows.size()) {
                        newPage(false);
                        Overflow rem = drawContinuation(overflows.get(idx));
                        if (rem != null) {
                            overflows.set(idx, rem);
                        } else {
                            idx++;
                        }
                    }
                    if (rStart < maxRows) {
                        newPage(false);
                        pageGridStart = cursorTop;
                        curUnit = unit;
                    }
                }
            }
            drawAppendix();
            closeStream();
            appendFooters();
        }

        static final class Placement {
            CardView card;
            int seq;
            int x;
            int y;
            int w;
            int h;
            float width;
            float height;
            float need;
        }

        /**
         * 读取顺序 (y,x) → 压缩未占用空栅格行（保留同排分组、列位置、跨度与卡片顺序）。
         * T57 个别真实方案给出 y=200 之类的大跨度空行；PDF 不应为此输出整页空白。
         */
        List<Placement> compactPlacements() {
            List<Placement> raw = new ArrayList<>();
            int idx = 0;
            for (CardView c : model.getCards()) {
                Placement p = new Placement();
                p.card = c;
                p.x = c.getLayout().getX();
                p.y = c.getLayout().getY();
                p.w = Math.max(1, c.getLayout().getW());
                p.h = Math.max(1, c.getLayout().getH());
                p.seq = idx++;
                raw.add(p);
            }
            raw.sort((a, b) -> {
                int c = Integer.compare(a.y, b.y);
                if (c != 0) return c;
                c = Integer.compare(a.x, b.x);
                if (c != 0) return c;
                return Integer.compare(a.seq, b.seq);
            });
            Map<Integer, List<Placement>> groups = new LinkedHashMap<>();
            for (Placement p : raw) groups.computeIfAbsent(p.y, k -> new ArrayList<>()).add(p);
            List<Placement> placed = new ArrayList<>();
            int prevGroupY = 0;
            for (Map.Entry<Integer, List<Placement>> e : groups.entrySet()) {
                int groupNewY = prevGroupY;
                for (Placement p : e.getValue()) {
                    int cand = 0;
                    for (Placement q : placed) {
                        boolean overlapX = !(p.x + p.w <= q.x || q.x + q.w <= p.x);
                        if (overlapX) cand = Math.max(cand, q.y + q.h);
                    }
                    groupNewY = Math.max(groupNewY, cand);
                }
                prevGroupY = groupNewY;
                for (Placement p : e.getValue()) {
                    p.y = groupNewY;
                    placed.add(p);
                }
            }
            placed.sort((a, b) -> {
                int c = Integer.compare(a.y, b.y);
                if (c != 0) return c;
                c = Integer.compare(a.x, b.x);
                if (c != 0) return c;
                return Integer.compare(a.seq, b.seq);
            });
            return placed;
        }

        static float bandHeight(int rStart, int rEnd, float unit) {
            int rows = rEnd - rStart;
            return rows * unit + (rows - 1) * ROW_GAP;
        }

        void closeStream() throws IOException {
            if (cs != null) {
                cs.close();
                cs = null;
            }
        }

        void newPage(boolean first) throws IOException {
            closeStream();
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            pages.add(page);
            cs = new PDPageContentStream(doc, page);
            cursorTop = MT;
            if (first) drawFirstHeader();
            else drawRunningHeader();
        }

        void drawFirstHeader() throws IOException {
            // 顶部色带
            fillRect(ML, cursorTop, CONTENT_W, 4f, C_PRIMARY);
            cursorTop += 12f;
            textLine("starPivot · AI 图表看板", ML, cursorTop, 7.6f, C_PRIMARY, true);
            cursorTop += 12.5f;
            String title = model.getTitle() == null || model.getTitle().isEmpty() ? "自适应看板" : model.getTitle();
            List<String> titleLines = wrap(title, 18f, CONTENT_W, 4);
            for (String line : titleLines) {
                textLine(line, ML, cursorTop, 18f, C_DARK, true);
                cursorTop += lineHeight(18f);
            }
            if (model.getSubtitle() != null && !model.getSubtitle().isEmpty()) {
                cursorTop += 1.5f;
                for (String line : wrap(model.getSubtitle(), 8.8f, CONTENT_W, 3)) {
                    textLine(line, ML, cursorTop, 8.8f, C_SECOND, false);
                    cursorTop += lineHeight(8.8f);
                }
            }
            cursorTop += 5f;
            // 徽标（与右栏对应）
            List<String> badges = new ArrayList<>();
            badges.add("AI 图表看板");
            badges.add(model.getCards().size() + " 张卡片");
            if (model.isAdjusted()) badges.add("已手动调整");
            if (model.isDegraded()) badges.add("已安全降级");
            if (model.getDataAsOf() == null || model.getDataAsOf().isEmpty()) {
                // 保持“未返回”口径透明，不伪造截止时间
            }
            drawBadgeRow(badges, ML, cursorTop, CONTENT_W, 7.2f, 14.5f, 0, C_PRIMARY, C_PRIMARY_BG);
            cursorTop += 19f;

            // 元信息块
            float boxTop = cursorTop;
            float boxInnerW = CONTENT_W - 16f;
            float fs = 7.4f;
            float lh = lineHeight(fs);
            List<String> metaLines = new ArrayList<>();
            String asOf = model.getDataAsOf() == null || model.getDataAsOf().isEmpty() ? "未返回" : model.getDataAsOf();
            metaLines.add("数据截止时间：" + asOf + "　｜　导出时间：" + safeExportTime());
            String sourceText;
            if (model.getSources() == null || model.getSources().isEmpty()) sourceText = "未返回";
            else {
                String sep = model.getSources().size() == 1 ? "" : "、";
                sourceText = String.join(sep, model.getSources());
            }
            addPrefixedWrapped(metaLines, "来源：", sourceText, fs, boxInnerW);
            addPrefixedWrapped(metaLines, "筛选条件：", filtersText(), fs, boxInnerW);
            Binding b = model.getBinding();
            String binding = "同源绑定：轮次 " + b.getTurnId() + " · 数据指纹 " + b.getFingerprint()
                    + " · 原始返回 " + b.getRowCount() + " 行 × " + b.getColumnCount() + " 列"
                    + (hasActiveFilters() ? " · 筛选后 " + b.getFilteredRowCount() + " 行" : "");
            addPrefixedWrapped(metaLines, "", binding, fs, boxInnerW);
            float boxH = metaLines.size() * lh + 10f;
            roundRect(ML, boxTop, CONTENT_W, boxH, 5f, C_LIGHT, C_BORDER, 0.6f);
            float ty = boxTop + 5f;
            for (String line : metaLines) {
                textLine(line, ML + 8f, ty, fs, C_BODY, false);
                ty += lh;
            }
            cursorTop = boxTop + boxH + 5f;
            if (model.isAdjusted()) {
                String note = "当前导出对应当前查看态：已按你的类型切换 / 卡片重排调整；数据、筛选与同源指纹均未改变。";
                for (String line : wrap(note, 7.4f, CONTENT_W - 8f, 2)) {
                    textLine(line, ML, cursorTop, 7.4f, C_PURPLE, false);
                    cursorTop += lineHeight(7.4f);
                }
                cursorTop += 2f;
            }
            if (model.isDegraded()) {
                String reason = model.getDegradedReason();
                String msg = "看板方案已安全降级" + (reason == null || reason.trim().isEmpty() ? "，以下为降级后的呈现。" : "：" + reason.trim());
                List<String> lines = wrap(msg, 7.4f, CONTENT_W - 12f, 4);
                float bh = lines.size() * lineHeight(7.4f) + 8f;
                roundRect(ML, cursorTop, CONTENT_W, bh, 4f, C_WARN_BG, C_WARN_BORDER, 0.6f);
                float yy = cursorTop + 4f;
                for (String line : lines) {
                    textLine(line, ML + 6f, yy, 7.4f, C_WARN, true);
                    yy += lineHeight(7.4f);
                }
                cursorTop += bh + 5f;
            }
            cursorTop += 2f;
            // 看板卡片区标题
            textLine("自适应看板 · " + model.getCards().size() + " 张卡片", ML, cursorTop, 9.6f, C_DARK, true);
            cursorTop += lineHeight(9.6f) + 4f;
        }

        /** 绘制可换行徽标行（页首“AI 图表看板 / N 张卡片 / 已手动调整 / 已安全降级”）。返回占用高度。 */
        float drawBadgeRow(List<String> badges, float left, float top, float maxWidth, float size, float chipH, int style, Color fg, Color bg) throws IOException {
            float x = left;
            float y = top;
            for (String text : badges) {
                String safe = sanitize(text == null ? "" : text);
                float w = Math.min(maxWidth, textWidth(safe, size) + 10f);
                if (x > left && x + w > left + maxWidth) {
                    x = left;
                    y += chipH + 2f;
                }
                roundRect(x, y, w, chipH, 3.5f, bg, null, 0f);
                textLine(fitSingleLine(safe, size, w - 6f), x + 5f, y + (chipH - size * 1.42f) / 2f + 0.2f, size, fg, true);
                x += w + 4f;
            }
            return y - top + chipH;
        }

        void drawRunningHeader() throws IOException {
            fillRect(ML, cursorTop + 1.5f, 3f, 9f, C_PRIMARY);
            String t = "starPivot · AI 图表看板（续） · " + (model.getTitle() == null ? "" : model.getTitle());
            String line = fitSingleLine(t, 8f, CONTENT_W - 10f);
            textLine(line, ML + 8f, cursorTop, 8f, C_BODY, true);
            cursorTop += 15f;
            strokeLine(ML, cursorTop, PW - MR, cursorTop, C_BORDER, 0.6f);
            cursorTop += 7f;
        }

        String safeExportTime() {
            return exportTime == null || exportTime.isEmpty() ? "" : exportTime;
        }

        String filtersText() {
            List<FilterView> filters = model.getFilters();
            if (filters == null || filters.isEmpty()) return "无（未设置筛选条件）";
            StringBuilder sb = new StringBuilder();
            for (FilterView f : filters) {
                if (sb.length() > 0) sb.append("；");
                sb.append(f.getDisplay());
                if (!f.isApplied()) sb.append("（条件值未提供，未生效）");
            }
            return sb.toString();
        }

        boolean hasActiveFilters() {
            if (model.getFilters() == null) return false;
            for (FilterView f : model.getFilters()) if (f.isApplied()) return true;
            return false;
        }

        void addPrefixedWrapped(List<String> out, String prefix, String text, float size, float width) {
            List<String> lines = wrap(text == null ? "" : text, size, width, Integer.MAX_VALUE);
            // 续行缩进（按前缀宽度）更易读
            float indent = prefix.isEmpty() ? 0f : textWidth(prefix, size);
            if (lines.isEmpty()) {
                out.add(prefix);
                return;
            }
            if (prefix.isEmpty()) {
                out.addAll(lines);
                return;
            }
            // 第一行允许更长；续行加缩进重排
            float firstW = Math.max(20f, width - indent);
            List<String> firstLines = wrap(text, size, firstW, Integer.MAX_VALUE);
            String remaining = text;
            // 简单处理：前缀 + 整体文本（不缩进续行，保留全部内容）
            out.add(prefix + lines.get(0));
            // 重新用宽度 width 从头换取更自然的排版：将前缀计入首行，改用整体换行后拼接更稳妥
            out.remove(out.size() - 1);
            // 将前缀并入首行后按 width 换行；续行不缩进以保证不截断
            List<String> merged = wrap(prefix + text, size, width, Integer.MAX_VALUE);
            out.addAll(merged);
        }

        void appendFooters() throws IOException {
            int total = pages.size();
            for (int i = 0; i < total; i++) {
                PDPage page = pages.get(i);
                try (PDPageContentStream fc = new PDPageContentStream(doc, page, AppendMode.APPEND, true, true)) {
                    float lineY = 21f;
                    setStroke(fc, C_BORDER, 0.6f);
                    fc.moveTo(ML, lineY + 7f);
                    fc.lineTo(PW - MR, lineY + 7f);
                    fc.stroke();
                    String left = "starPivot · AI 图表看板";
                    textAt(fc, left, ML, 8f, 6.8f, C_SECOND, false);
                    String mid = "导出时间：" + safeExportTime();
                    float mw = textWidth(mid, 6.8f);
                    textAt(fc, mid, (PW - mw) / 2f, 8f, 6.8f, C_SECOND, false);
                    String pg = "第 " + (i + 1) + " / " + total + " 页";
                    float pw = textWidth(pg, 6.8f);
                    textAt(fc, pg, PW - MR - pw, 8f, 6.8f, C_BODY, true);
                }
            }
        }

        // ---------------------------------------------------------------------------- 文字基础

        final Map<Integer, Boolean> glyphCache = new HashMap<>();

        String sanitize(String s) {
            if (s == null) return "";
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\n') { sb.append('\n'); continue; }
                if (cp == '\r' || cp == '\t') { sb.append(' '); continue; }
                if (cp < 32 || cp == 127) continue;
                if (cp == 0x00A0 || cp == 0x2007 || cp == 0x202F) { sb.append(' '); continue; }
                if (cp == 0x200B || cp == 0x200C || cp == 0x200D || cp == 0xFEFF) continue;
                Boolean ok = glyphCache.get(cp);
                if (ok == null) {
                    try {
                        font.getStringWidth(new String(Character.toChars(cp)));
                        ok = Boolean.TRUE;
                    } catch (Exception e) {
                        ok = Boolean.FALSE;
                    }
                    glyphCache.put(cp, ok);
                }
                if (ok) sb.appendCodePoint(cp);
                else if (cp == 0x2022 || cp == 0x25CF || cp == 0x25AA || cp == 0x2023 || cp == 0x25A0) sb.append('·');
                else if ((cp >= 0xFE00 && cp <= 0xFE0F) || cp == 0x200D || cp >= 0x1F000) { /* 忽略变体选择符/emoji 修饰 */ }
                else if (cp == 0x26A0 || cp == 0x2757 || cp == 0x2755 || cp == 0x2139) sb.append('!');
                else sb.append('?');
            }
            return sb.toString();
        }

        float textWidth(String s, float size) {
            try {
                return font.getStringWidth(sanitize(s)) / 1000f * size;
            } catch (Exception e) {
                return 0f;
            }
        }

        static float lineHeight(float size) {
            return size * 1.42f;
        }

        float baselineOffset(float size) {
            float asc = font.getFontDescriptor().getAscent() / 1000f * size;
            float desc = -font.getFontDescriptor().getDescent() / 1000f * size;
            float lh = lineHeight(size);
            float lead = Math.max(0f, lh - (asc + desc));
            return lead / 2f + asc;
        }

        void textLine(String text, float x, float top, float size, Color color, boolean bold) throws IOException {
            textAt(cs, text, x, top, size, color, bold);
        }

        /** top 为行框顶部（top-down），转换为 PDF 基线坐标。 */
        void textAt(PDPageContentStream stream, String text, float x, float top, float size, Color color, boolean bold) throws IOException {
            if (text == null || text.isEmpty()) return;
            String safe = sanitize(text);
            float baseline = PH - (top + baselineOffset(size));
            textAtBaseline(stream, safe, x, baseline, size, color, bold);
        }

        /** 直接以 PDF 基线坐标 (y 向上) 绘制文本；供旋转标题等已变换坐标系复用。 */
        void textAtBaseline(PDPageContentStream stream, String text, float x, float baseline, float size, Color color, boolean bold) throws IOException {
            if (text == null || text.isEmpty()) return;
            String safe = sanitize(text);
            setFill(stream, color);
            if (bold) {
                setStroke(stream, color, Math.max(0.14f, size * 0.028f));
                stream.setLineJoinStyle(1);
            }
            stream.beginText();
            stream.setFont(font, size);
            stream.setRenderingMode(bold ? RenderingMode.FILL_STROKE : RenderingMode.FILL);
            stream.newLineAtOffset(x, baseline);
            stream.showText(safe);
            stream.endText();
            if (bold) stream.setRenderingMode(RenderingMode.FILL);
        }

        void drawRotatedText(String text, float x, float yBaselinePdf, float angleDeg, float size, Color color, boolean bold) throws IOException {
            if (text == null || text.isEmpty()) return;
            cs.saveGraphicsState();
            cs.transform(Matrix.getTranslateInstance(x, yBaselinePdf));
            cs.transform(Matrix.getRotateInstance(Math.toRadians(angleDeg), 0f, 0f));
            textAtBaseline(cs, text, 0f, 0f, size, color, bold);
            cs.restoreGraphicsState();
        }

        List<String> wrap(String text, float size, float maxWidth, int maxLines) {
            List<String> out = new ArrayList<>();
            if (text == null) return out;
            String safe = sanitize(text);
            if (safe.isEmpty()) return out;
            String[] paragraphs = safe.split("\n", -1);
            float wLimit = Math.max(4f, maxWidth);
            for (int pi = 0; pi < paragraphs.length; pi++) {
                String para = paragraphs[pi];
                if (para.isEmpty()) {
                    if (out.size() < maxLines) out.add("");
                    continue;
                }
                StringBuilder cur = new StringBuilder();
                for (int i = 0; i < para.length(); ) {
                    int cp = para.codePointAt(i);
                    i += Character.charCount(cp);
                    String ch = new String(Character.toChars(cp));
                    if (cur.length() == 0 && ch.equals(" ")) continue;
                    float w = textWidth(cur.toString() + ch, size);
                    if (w > wLimit && cur.length() > 0) {
                        out.add(cur.toString());
                        cur.setLength(0);
                        if (ch.equals(" ")) continue;
                        if (out.size() >= maxLines) break;
                    }
                    cur.append(ch);
                }
                if (out.size() >= maxLines) break;
                if (cur.length() > 0) out.add(cur.toString());
            }
            if (maxLines != Integer.MAX_VALUE && out.size() > maxLines) {
                out = new ArrayList<>(out.subList(0, maxLines));
            }
            if (maxLines != Integer.MAX_VALUE && out.size() == maxLines && needsMoreLines(text, size, wLimit, out)) {
                String last = out.get(maxLines - 1);
                while (last.length() > 1 && textWidth(last + "…", size) > wLimit) last = last.substring(0, last.length() - 1);
                out.set(maxLines - 1, last + "…");
            }
            return out;
        }

        boolean needsMoreLines(String original, float size, float wLimit, List<String> shown) {
            // 快速判断：所有段落字符总宽是否明显超过已展示容量
            String safe = sanitize(original);
            float total = 0f;
            for (int i = 0; i < safe.length(); ) {
                int cp = safe.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\n') { total += wLimit; continue; }
                total += textWidth(new String(Character.toChars(cp)), size);
            }
            float capacity = 0f;
            for (String l : shown) capacity += wLimit;
            // 该启发式仅在明显超出时返回 true，避免误加省略号
            return total > capacity * 1.08f + size * 2f;
        }

        String fitSingleLine(String text, float size, float maxWidth) {
            String safe = sanitize(text == null ? "" : text);
            if (textWidth(safe, size) <= maxWidth) return safe;
            String s = safe;
            while (s.length() > 1 && textWidth(s + "…", size) > maxWidth) s = s.substring(0, s.length() - 1);
            return s + "…";
        }

        // ---------------------------------------------------------------------------- 图形基础

        static void setFill(PDPageContentStream s, Color c) throws IOException {
            s.setNonStrokingColor(c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f);
        }

        static void setStroke(PDPageContentStream s, Color c, float width) throws IOException {
            s.setStrokingColor(c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f);
            s.setLineWidth(width);
        }

        void fillRect(float left, float top, float w, float h, Color color) throws IOException {
            float y = PH - top - h;
            setFill(cs, color);
            cs.addRect(left, y, w, h);
            cs.fill();
        }

        void strokeLine(float x1, float top1, float x2, float top2, Color color, float width) throws IOException {
            setStroke(cs, color, width);
            cs.moveTo(x1, PH - top1);
            cs.lineTo(x2, PH - top2);
            cs.stroke();
        }

        void strokeLinePdf(float x1, float y1, float x2, float y2, Color color, float width) throws IOException {
            setStroke(cs, color, width);
            cs.moveTo(x1, y1);
            cs.lineTo(x2, y2);
            cs.stroke();
        }

        static final float KAPPA = 0.5522847498f;

        void roundRectPath(float left, float top, float w, float h, float r) throws IOException {
            float x = left;
            float y = PH - top - h;
            float rr = Math.min(Math.min(r, w / 2f), h / 2f);
            if (rr <= 0.01f) {
                cs.addRect(x, y, w, h);
                return;
            }
            float k = rr * KAPPA;
            cs.moveTo(x + rr, y);
            cs.lineTo(x + w - rr, y);
            cs.curveTo(x + w - rr + k, y, x + w, y + rr - k, x + w, y + rr);
            cs.lineTo(x + w, y + h - rr);
            cs.curveTo(x + w, y + h - rr + k, x + w - rr + k, y + h, x + w - rr, y + h);
            cs.lineTo(x + rr, y + h);
            cs.curveTo(x + rr - k, y + h, x, y + h - rr + k, x, y + h - rr);
            cs.lineTo(x, y + rr);
            cs.curveTo(x, y + rr - k, x + rr - k, y, x + rr, y);
            cs.closePath();
        }

        void roundRect(float left, float top, float w, float h, float r, Color fill, Color border, float borderW) throws IOException {
            roundRectPath(left, top, w, h, r);
            setFill(cs, fill);
            if (border != null) {
                setStroke(cs, border, borderW);
                cs.fillAndStroke();
            } else {
                cs.fill();
            }
        }

        void circlePdf(float cx, float cy, float r, Color color) throws IOException {
            float k = r * KAPPA;
            setFill(cs, color);
            cs.moveTo(cx + r, cy);
            cs.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
            cs.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
            cs.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
            cs.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
            cs.closePath();
            cs.fill();
        }

        void roundedBarPdf(float x, float y, float w, float h, float r, Color color) throws IOException {
            if (w <= 0 || Math.abs(h) <= 0.01f) return;
            // y 为 PDF 坐标系中的柱体底边；转换为 top-down 后绘制
            float top = PH - (y + h);
            roundRect(x, top, w, Math.abs(h), Math.min(r, Math.min(w / 2f, Math.abs(h) / 2f)), color, null, 0f);
        }

        Color hex(String s, Color fallback) {
            if (s == null) return fallback;
            try {
                String h = s.trim();
                if (h.startsWith("#")) h = h.substring(1);
                if (h.length() == 3) h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
                if (h.length() < 6) return fallback;
                return new Color(Integer.parseInt(h.substring(0, 2), 16), Integer.parseInt(h.substring(2, 4), 16), Integer.parseInt(h.substring(4, 6), 16));
            } catch (Exception e) {
                return fallback;
            }
        }

        static String typeLabel(String type) {
            if (type == null) return "";
            switch (type) {
                case "bar": return "柱状图";
                case "line": return "折线图";
                case "pie": return "饼图";
                case "scatter": return "散点图";
                case "kpi": return "指标卡";
                case "table": return "数据表";
                default: return type;
            }
        }

        // ---------------------------------------------------------------------------- 卡片布局：构建 parts（测量与绘制共用）

        static final class Chip {
            String text;
            int style; // 0 默认蓝, 1 紫(已切换), 2 橙(已降级), 3 灰(显式表格)
            float width;
        }

        static final class HeaderLayout {
            List<List<Chip>> chipRows = new ArrayList<>();
            List<String> titleLines = new ArrayList<>();
            float height;
        }

        static final class LegendPiece {
            String color;
            List<String> lines = new ArrayList<>();
            float width;
        }

        static final class LegendRow {
            List<LegendPiece> pieces = new ArrayList<>();
            float height;
        }

        static final class LegendLayout {
            List<LegendRow> rows = new ArrayList<>();
            float height;
        }

        static final class NoticeBlock {
            String level;
            List<String> lines = new ArrayList<>();
            float height;
        }

        static final class FooterLine {
            String text;
            Color color;
        }

        static final class FooterLayout {
            List<FooterLine> lines = new ArrayList<>();
            float height;
        }

        static final class ErrorBoxLayout {
            List<String> lines = new ArrayList<>();
            float height;
        }

        static final class KpiLayout {
            List<String> labelLines = new ArrayList<>();
            String valueText = "";
            String unit = "";
            float valueSize = 22f;
            float valueWidth;
            boolean valueSingleLine = true;
            List<String> valueLines = new ArrayList<>();
            List<String> metaLines = new ArrayList<>();
            float height;
        }

        static final class CardParts {
            HeaderLayout header;
            LegendLayout legend;
            List<NoticeBlock> notices = new ArrayList<>();
            FooterLayout footer;
            ErrorBoxLayout errorBox;
            KpiLayout kpi;
            List<String> degradeLines = new ArrayList<>();
            float degradeHeight;
            float legendH;
            float noticesH;
            float footerH;
            float bodyMin;
            float requiredHeight;
        }

        final float fsChip = 6.2f;
        final float fsTitle = 9.2f;
        final float fsLegend = 7.0f;
        final float fsNotice = 6.9f;
        final float fsFooter = 6.9f;
        final float fsKpiLabel = 7.8f;
        final float fsKpiMeta = 6.8f;

        CardParts buildParts(CardView card, float width) {
            CardParts p = new CardParts();
            float innerW = Math.max(20f, width - 2 * PAD_X);
            p.header = layoutHeader(card, innerW);
            p.legend = null;
            p.legendH = 0f;
            if ("echarts".equals(card.getRenderKind()) && card.isShowLegend() && card.getLegend() != null && !card.getLegend().isEmpty()) {
                p.legend = layoutLegend(card.getLegend(), innerW);
                if (!p.legend.rows.isEmpty()) p.legendH = p.legend.height + 4f;
            }
            p.notices = new ArrayList<>();
            p.noticesH = 0f;
            if (!("none".equals(card.getRenderKind()) && "error".equals(card.getState()))) {
                if (card.getNotices() != null) {
                    for (DashNotice n : card.getNotices()) {
                        NoticeBlock b = layoutNotice(n.getLevel(), n.getText(), innerW);
                        p.notices.add(b);
                    }
                }
                if (!p.notices.isEmpty()) {
                    float h = 0f;
                    for (NoticeBlock b : p.notices) h += b.height + 2f;
                    p.noticesH = h - 2f + 4f;
                }
            }
            p.footer = layoutFooter(card, innerW);
            p.footerH = p.footer.height > 0 ? p.footer.height + 4f : 0f;
            p.errorBox = null;
            p.kpi = null;
            p.degradeLines = new ArrayList<>();
            p.degradeHeight = 0f;
            String rk = card.getRenderKind() == null ? "none" : card.getRenderKind();
            if ("echarts".equals(rk) && card.getChart() != null) {
                p.bodyMin = 122f;
            } else if ("kpi".equals(rk) && card.getKpi() != null) {
                p.kpi = layoutKpi(card.getKpi(), innerW);
                p.bodyMin = p.kpi.height;
            } else if ("table".equals(rk)) {
                if (card.getDegrade() != null) {
                    p.degradeLines = wrap("已降级为基础表格：" + (card.getDegrade().getReason() == null ? "" : card.getDegrade().getReason()), 6.9f, innerW - 8f, 8);
                    p.degradeHeight = p.degradeLines.size() * lineHeight(6.9f) + 9f + 4f;
                }
                p.bodyMin = 60f + p.degradeHeight;
            } else {
                // none/error
                List<String> lines = new ArrayList<>();
                lines.add("该卡片暂无法渲染");
                if (card.getNotices() != null) {
                    for (DashNotice n : card.getNotices()) lines.addAll(wrap(n.getText(), 7.2f, innerW - 10f, 6));
                }
                p.errorBox = new ErrorBoxLayout();
                p.errorBox.lines = lines;
                p.errorBox.height = lines.size() * lineHeight(7.2f) + 12f;
                p.bodyMin = p.errorBox.height;
                p.notices = new ArrayList<>();
                p.noticesH = 0f;
            }
            float total = PAD_TOP + p.header.height + 4f + p.legendH + p.bodyMin + p.noticesH + p.footerH + PAD_BOTTOM;
            // noticesH/footerH 已含上间距 4
            p.requiredHeight = total;
            return p;
        }

        float measureCard(CardView card, float width) {
            return buildParts(card, width).requiredHeight;
        }

        HeaderLayout layoutHeader(CardView card, float innerW) {
            HeaderLayout h = new HeaderLayout();
            List<Chip> chips = new ArrayList<>();
            Chip t = new Chip();
            t.text = typeLabel(card.getType());
            t.style = 0;
            chips.add(t);
            if (card.isChangedType()) {
                Chip c = new Chip();
                c.text = "已切换（原" + typeLabel(card.getOriginalType()) + "）";
                c.style = 1;
                chips.add(c);
            }
            if (card.getDegrade() != null) {
                Chip c = new Chip();
                c.text = "已降级";
                c.style = 2;
                chips.add(c);
            } else if (card.getFallback() != null) {
                Chip c = new Chip();
                c.text = "显式表格";
                c.style = 3;
                chips.add(c);
            }
            float x = 0f;
            List<Chip> row = new ArrayList<>();
            float chipH = 12.5f;
            for (Chip c : chips) {
                c.width = Math.min(innerW, textWidth(c.text, fsChip) + 8f);
                if (!row.isEmpty() && x + c.width > innerW) {
                    h.chipRows.add(row);
                    row = new ArrayList<>();
                    x = 0f;
                }
                row.add(c);
                x += c.width + 3f;
            }
            if (!row.isEmpty()) h.chipRows.add(row);
            float chipBlock = h.chipRows.size() * chipH + (h.chipRows.size() - 1) * 2f;
            h.titleLines = wrap(card.getTitle() == null ? "" : card.getTitle(), fsTitle, innerW, 6);
            float titleBlock = h.titleLines.size() * lineHeight(fsTitle);
            h.height = chipBlock + (h.titleLines.isEmpty() ? 0f : 2.5f + titleBlock);
            return h;
        }

        LegendLayout layoutLegend(List<LegendItem> items, float innerW) {
            LegendLayout out = new LegendLayout();
            LegendRow row = new LegendRow();
            float x = 0f;
            float padX = 5f;
            float usable = innerW - 2 * padX;
            float maxPiece = Math.max(20f, usable);
            for (LegendItem item : items) {
                StringBuilder text = new StringBuilder();
                text.append(item.getName() == null ? "" : item.getName());
                if (item.getValueText() != null && !item.getValueText().isEmpty()) text.append(" ").append(item.getValueText());
                if (item.getPercentText() != null && !item.getPercentText().isEmpty()) text.append(" · ").append(item.getPercentText());
                LegendPiece piece = new LegendPiece();
                piece.color = item.getColor();
                piece.lines = wrap(text.toString(), fsLegend, maxPiece - 10f, 4);
                float w = 10f;
                for (String l : piece.lines) w = Math.max(w, 10f + textWidth(l, fsLegend));
                piece.width = Math.min(maxPiece, w);
                if (!row.pieces.isEmpty() && x + piece.width > usable) {
                    row.height = rowHeight(row);
                    out.rows.add(row);
                    row = new LegendRow();
                    x = 0f;
                }
                row.pieces.add(piece);
                x += piece.width + 8f;
            }
            if (!row.pieces.isEmpty()) {
                row.height = rowHeight(row);
                out.rows.add(row);
            }
            float h = 0f;
            for (LegendRow r : out.rows) h += r.height + 1.5f;
            out.height = out.rows.isEmpty() ? 0f : h - 1.5f + 7f;
            return out;
        }

        float rowHeight(LegendRow row) {
            int maxLines = 1;
            for (LegendPiece p : row.pieces) maxLines = Math.max(maxLines, Math.max(1, p.lines.size()));
            return maxLines * lineHeight(fsLegend) + 1.0f;
        }

        NoticeBlock layoutNotice(String level, String text, float innerW) {
            NoticeBlock b = new NoticeBlock();
            b.level = "warn".equals(level) ? "warn" : "info";
            b.lines = wrap(text == null ? "" : text, fsNotice, innerW - 12f, 12);
            if (b.lines.isEmpty()) b.lines.add("");
            b.height = b.lines.size() * lineHeight(fsNotice) + 7f;
            return b;
        }

        FooterLayout layoutFooter(CardView card, float innerW) {
            FooterLayout f = new FooterLayout();
            if (card.getFallback() != null) {
                for (String line : wrap("显式降级说明：" + (card.getFallback().getReason() == null ? "" : card.getFallback().getReason()), fsFooter, innerW, 6)) {
                    FooterLine fl = new FooterLine();
                    fl.text = line;
                    fl.color = C_WARN;
                    f.lines.add(fl);
                }
            }
            if (card.getNote() != null && !card.getNote().trim().isEmpty()) {
                for (String line : wrap(card.getNote(), fsFooter, innerW, 6)) {
                    FooterLine fl = new FooterLine();
                    fl.text = line;
                    fl.color = C_SECOND;
                    f.lines.add(fl);
                }
            }
            if (!f.lines.isEmpty()) f.height = f.lines.size() * lineHeight(fsFooter) + 4f;
            return f;
        }

        KpiLayout layoutKpi(KpiView k, float innerW) {
            KpiLayout out = new KpiLayout();
            out.labelLines = wrap(k.getLabel() == null ? "" : k.getLabel(), fsKpiLabel, innerW, 3);
            out.valueText = k.getValueText() == null ? "未知" : k.getValueText();
            out.unit = k.getUnit() == null ? "" : k.getUnit();
            float pref = k.isMissing() ? 18f : 22f;
            float size = pref;
            String combined = out.valueText + (!out.unit.isEmpty() ? " " + out.unit : "");
            while (size > 10f && textWidth(combined, size) > innerW) size -= 1f;
            out.valueSize = size;
            out.valueSingleLine = textWidth(combined, size) <= innerW + 0.01f;
            if (out.valueSingleLine) {
                out.valueWidth = textWidth(out.valueText, size);
                out.valueLines = new ArrayList<>();
                out.valueLines.add(out.valueText);
            } else {
                out.valueLines = wrap(combined, size, innerW, 4);
                float wmax = 0f;
                for (String l : out.valueLines) wmax = Math.max(wmax, textWidth(l, size));
                out.valueWidth = wmax;
            }
            String meta = (k.getFormula() == null ? "" : k.getFormula()) + " · " + (k.getNullPolicyText() == null ? "" : k.getNullPolicyText())
                    + " · " + k.getRowCount() + " 行重算";
            out.metaLines = wrap(meta, fsKpiMeta, innerW, 4);
            float h = out.labelLines.size() * lineHeight(fsKpiLabel) + 2f
                    + Math.max(1, out.valueLines.size()) * lineHeight(size)
                    + 3f + out.metaLines.size() * lineHeight(fsKpiMeta);
            out.height = h;
            return out;
        }

        // ---------------------------------------------------------------------------- 卡片绘制

        static final class Overflow {
            CardView card;
            float left;
            float width;
            int startRow;
        }

        Overflow drawCardFrame(CardView card, float left, float top, float width, float height) throws IOException {
            CardParts p = buildParts(card, width);
            Color border = "degraded".equals(card.getState()) ? C_WARN_BORDER : ("error".equals(card.getState()) ? C_RED_BORDER : C_BORDER);
            roundRect(left, top, width, height, 7f, C_WHITE, border, 0.7f);
            float innerLeft = left + PAD_X;
            float innerW = width - 2 * PAD_X;
            float y = top + PAD_TOP;
            drawHeader(card, p.header, innerLeft, y, innerW);
            y += p.header.height + 4f;
            if (p.legend != null && p.legendH > 0) {
                drawLegend(p.legend, innerLeft, y, innerW);
                y += p.legendH;
            }
            float footerTop = top + height - PAD_BOTTOM - p.footer.height;
            float noticesTop = footerTop - (p.footer.height > 0 ? 4f : 0f) - Math.max(0f, p.noticesH - 4f);
            if (p.noticesH > 0) noticesTop = footerTop - (p.footer.height > 0 ? 4f : 0f) - (p.noticesH - 4f);
            float bodyTop = y;
            float bodyBottom = (p.noticesH > 0 ? noticesTop - 4f : (p.footer.height > 0 ? footerTop - 4f : footerTop)) - (p.noticesH == 0 && p.footer.height == 0 ? 0f : 0f);
            if (p.noticesH == 0 && p.footer.height == 0) bodyBottom = top + height - PAD_BOTTOM;
            else if (p.noticesH == 0) bodyBottom = footerTop - 4f;
            else bodyBottom = noticesTop - 4f;
            float bodyH = Math.max(10f, bodyBottom - bodyTop);
            Overflow overflow = null;
            String rk = card.getRenderKind() == null ? "none" : card.getRenderKind();
            if ("echarts".equals(rk) && card.getChart() != null) {
                drawChart(card.getChart(), innerLeft, bodyTop, innerW, bodyH);
            } else if ("kpi".equals(rk) && p.kpi != null) {
                float kpiTop = bodyTop + Math.max(0f, (bodyH - p.kpi.height) / 2f);
                drawKpi(p.kpi, card.getKpi(), innerLeft, kpiTop, innerW);
            } else if ("table".equals(rk) && card.getTable() != null) {
                float tableTop = bodyTop;
                if (p.degradeHeight > 0) {
                    drawDegradeBox(p.degradeLines, p.degradeHeight, innerLeft, tableTop, innerW);
                    tableTop += p.degradeHeight;
                }
                overflow = drawTable(card.getTable(), card, innerLeft, tableTop, innerW, bodyBottom, 0);
            } else if (p.errorBox != null) {
                drawErrorBox(p.errorBox, innerLeft, bodyTop, innerW, bodyH);
            }
            if (p.noticesH > 0) {
                float ny = noticesTop;
                for (NoticeBlock b : p.notices) {
                    drawNotice(b, innerLeft, ny, innerW);
                    ny += b.height + 2f;
                }
            }
            if (p.footer.height > 0) drawFooter(p.footer, innerLeft, footerTop, innerW);
            return overflow;
        }

        Overflow drawContinuation(Overflow ov) throws IOException {
            CardView card = ov.card;
            float top = cursorTop;
            float bottom = BOTTOM_LIMIT;
            float height = bottom - top;
            float left = ov.left;
            float width = ov.width;
            roundRect(left, top, width, height, 7f, C_WHITE, C_BORDER, 0.7f);
            float innerLeft = left + PAD_X;
            float innerW = width - 2 * PAD_X;
            float y = top + PAD_TOP;
            // 续页标题
            Chip c = new Chip();
            c.text = "数据表（续）";
            float cw = textWidth(c.text, fsChip) + 8f;
            roundRect(innerLeft, y, cw, 12.5f, 3f, C_PRIMARY_BG, null, 0f);
            textLine(c.text, innerLeft + 4f, y + 2.2f, fsChip, C_PRIMARY, true);
            y += 15f;
            List<String> titleLines = wrap((card.getTitle() == null ? "" : card.getTitle()) + "（续）", fsTitle, innerW, 3);
            for (String line : titleLines) {
                textLine(line, innerLeft, y, fsTitle, C_DARK, true);
                y += lineHeight(fsTitle);
            }
            y += 4f;
            return drawTable(card.getTable(), card, innerLeft, y, innerW, bottom - PAD_BOTTOM, ov.startRow);
        }

        void drawHeader(CardView card, HeaderLayout h, float x, float y, float innerW) throws IOException {
            float chipH = 12.5f;
            for (List<Chip> row : h.chipRows) {
                float cx = x;
                for (Chip c : row) {
                    Color fg = C_PRIMARY;
                    Color bg = C_PRIMARY_BG;
                    if (c.style == 1) { fg = C_PURPLE; bg = C_PURPLE_BG; }
                    else if (c.style == 2) { fg = C_WARN; bg = C_WARN_BG; }
                    else if (c.style == 3) { fg = C_SECOND; bg = C_LIGHT2; }
                    roundRect(cx, y, c.width, chipH, 3f, bg, null, 0f);
                    textLine(fitSingleLine(c.text, fsChip, c.width - 6f), cx + 4f, y + 2.3f, fsChip, fg, true);
                    cx += c.width + 3f;
                }
                y += chipH + 2f;
            }
            if (!h.chipRows.isEmpty()) y += 0.5f;
            for (String line : h.titleLines) {
                textLine(line, x, y, fsTitle, C_DARK, true);
                y += lineHeight(fsTitle);
            }
        }

        void drawLegend(LegendLayout l, float x, float y, float innerW) throws IOException {
            float boxH = l.height;
            roundRect(x, y, innerW, boxH, 4f, C_LIGHT2, null, 0f);
            float ry = y + 3.5f;
            float px = x + 5f;
            for (LegendRow row : l.rows) {
                float cx = px;
                for (LegendPiece p : row.pieces) {
                    Color color = hex(p.color, C_PRIMARY);
                    float dotYpdf = PH - (ry + 4.2f);
                    circlePdf(cx + 3f, dotYpdf, 2.4f, color);
                    float ly = ry;
                    for (String line : p.lines) {
                        textLine(line, cx + 9f, ly, fsLegend, C_BODY, false);
                        ly += lineHeight(fsLegend);
                    }
                    cx += p.width + 8f;
                }
                ry += row.height + 1.5f;
            }
        }

        void drawNotice(NoticeBlock b, float x, float y, float innerW) throws IOException {
            boolean warn = "warn".equals(b.level);
            roundRect(x, y, innerW, b.height, 3.5f, warn ? C_WARN_BG : C_LIGHT2, warn ? C_WARN_BORDER : null, 0.5f);
            float ty = y + 3.5f;
            for (String line : b.lines) {
                textLine(line, x + 6f, ty, fsNotice, warn ? C_WARN : C_BODY, false);
                ty += lineHeight(fsNotice);
            }
        }

        void drawFooter(FooterLayout f, float x, float y, float innerW) throws IOException {
            strokeLine(x, y, x + innerW, y, C_BORDER, 0.5f);
            float ty = y + 3f;
            for (FooterLine fl : f.lines) {
                textLine(fl.text, x, ty, fsFooter, fl.color, false);
                ty += lineHeight(fsFooter);
            }
        }

        void drawDegradeBox(List<String> lines, float height, float x, float y, float innerW) throws IOException {
            float boxH = height - 4f;
            roundRect(x, y, innerW, boxH, 4f, C_WARN_BG, C_WARN_BORDER, 0.5f);
            float ty = y + 4f;
            for (int i = 0; i < lines.size(); i++) {
                textLine(lines.get(i), x + 4f, ty, 6.9f, i == 0 ? C_WARN : new Color(146, 64, 14), i == 0);
                ty += lineHeight(6.9f);
            }
        }

        void drawErrorBox(ErrorBoxLayout e, float x, float y, float innerW, float availH) throws IOException {
            float boxH = Math.min(availH, Math.max(e.height, 28f));
            roundRect(x, y, innerW, boxH, 4f, C_RED_BG, C_RED_BORDER, 0.5f);
            float ty = y + 5f;
            for (int i = 0; i < e.lines.size(); i++) {
                if (ty + lineHeight(7.2f) > y + boxH + 0.5f) break;
                textLine(e.lines.get(i), x + 5f, ty, 7.2f, C_RED, i == 0);
                ty += lineHeight(7.2f);
            }
        }

        void drawKpi(KpiLayout k, KpiView src, float x, float y, float innerW) throws IOException {
            float ty = y;
            for (String line : k.labelLines) {
                textLine(line, x, ty, fsKpiLabel, C_SECOND, false);
                ty += lineHeight(fsKpiLabel);
            }
            ty += 2f;
            Color valueColor = src.isMissing() ? C_MUTED : C_DARK;
            float valueSize = k.valueSize;
            if (k.valueLines != null && !k.valueLines.isEmpty() && k.valueSingleLine) {
                textLine(k.valueText, x, ty, valueSize, valueColor, !src.isMissing());
                if (!k.unit.isEmpty()) {
                    float unitSize = 8.2f;
                    float ux = x + textWidth(k.valueText, valueSize) + 4f;
                    if (ux + textWidth(k.unit, unitSize) > x + innerW) ux = Math.max(x, x + innerW - textWidth(k.unit, unitSize));
                    float baselineShift = lineHeight(valueSize) - lineHeight(unitSize) - 1.5f;
                    textLine(k.unit, ux, ty + baselineShift, unitSize, C_SECOND, false);
                }
                ty += lineHeight(valueSize);
            } else {
                for (String line : k.valueLines) {
                    textLine(line, x, ty, valueSize, valueColor, !src.isMissing());
                    ty += lineHeight(valueSize);
                }
            }
            ty += 3f;
            for (String line : k.metaLines) {
                textLine(line, x, ty, fsKpiMeta, C_SECOND, false);
                ty += lineHeight(fsKpiMeta);
            }
        }

        // ---------------------------------------------------------------------------- 表格（分页续页）

        float[] columnWidths(TableView table, float innerW) {
            int n = table.getColumns().size();
            if (n <= 0) return new float[0];
            float pad = 7f;
            float fs = 6.8f;
            float[] headerMin = new float[n];
            float[] desired = new float[n];
            float headerSum = 0f;
            for (int i = 0; i < n; i++) {
                TableColumnView col = table.getColumns().get(i);
                String label = col.getLabel() == null ? "" : col.getLabel();
                float hw = textWidth(label, fs) + pad;
                // 短列名完整保留；超长列名允许换行（封顶 34% 内宽）
                headerMin[i] = Math.max(14f, Math.min(hw, Math.max(36f, innerW * 0.34f)));
                float contentW = 0f;
                for (TableRowView r : table.getRows()) {
                    if (i < r.getCells().size()) {
                        String t = r.getCells().get(i).getText();
                        float w = textWidth(t == null ? "" : t, fs);
                        contentW = Math.max(contentW, Math.min(w, 190f));
                    }
                }
                desired[i] = Math.max(headerMin[i], Math.min(190f, contentW + pad));
                headerSum += headerMin[i];
            }
            float[] out = new float[n];
            if (headerSum >= innerW) {
                // 极端多列：按表头最小宽度等比缩放，表头换行展示
                for (int i = 0; i < n; i++) out[i] = headerMin[i] * innerW / headerSum;
                return out;
            }
            float remaining = innerW - headerSum;
            float weightSum = 0f;
            for (int i = 0; i < n; i++) weightSum += Math.max(0f, desired[i] - headerMin[i]);
            for (int i = 0; i < n; i++) {
                if (weightSum > 0f) {
                    out[i] = headerMin[i] + remaining * Math.max(0f, desired[i] - headerMin[i]) / weightSum;
                } else {
                    out[i] = headerMin[i] + remaining / n;
                }
            }
            float total = 0f;
            for (float w : out) total += w;
            if (total > 0f) for (int i = 0; i < n; i++) out[i] = out[i] * innerW / total;
            return out;
        }

        Overflow drawTable(TableView table, CardView card, float x, float top, float innerW, float bottom, int startRow) throws IOException {
            List<TableColumnView> cols = table.getColumns();
            if (cols == null || cols.isEmpty()) return null;
            float[] widths = columnWidths(table, innerW);
            float fs = 6.8f;
            float lh = lineHeight(fs);
            float padY = 2.6f;
            float padX = 3f;
            int n = cols.size();
            // 表头
            List<List<String>> headLines = new ArrayList<>();
            float headH = 0f;
            for (int i = 0; i < n; i++) {
                List<String> lines = wrap(cols.get(i).getLabel() == null ? "" : cols.get(i).getLabel(), fs, widths[i] - 2 * padX, 4);
                if (lines.isEmpty()) lines.add("");
                headLines.add(lines);
                headH = Math.max(headH, lines.size() * lh + 2 * padY);
            }
            float y = top;
            if (startRow == 0) {
                fillRect(x, y, innerW, headH, C_LIGHT2);
                float ty = y + padY;
                float cx = x;
                for (int i = 0; i < n; i++) {
                    float ly = ty;
                    for (String line : headLines.get(i)) {
                        textLine(line, cx + padX, ly, fs, C_DARK, true);
                        ly += lh;
                    }
                    cx += widths[i];
                }
                strokeLine(x, y + headH, x + innerW, y + headH, C_BORDER, 0.5f);
                y += headH;
            }
            List<TableRowView> rows = table.getRows();
            if (rows == null || rows.isEmpty()) {
                if (startRow == 0) {
                    String empty = "当前筛选条件下无记录";
                    float w = textWidth(empty, 7.2f);
                    textLine(empty, x + Math.max(4f, (innerW - w) / 2f), y + 8f, 7.2f, C_MUTED, false);
                }
                return null;
            }
            int idx = startRow;
            while (idx < rows.size()) {
                TableRowView r = rows.get(idx);
                List<List<String>> cellLines = new ArrayList<>();
                float rowH = 0f;
                for (int i = 0; i < n; i++) {
                    TableCellView cell = i < r.getCells().size() ? r.getCells().get(i) : null;
                    String text = cell == null ? "" : (cell.getText() == null ? "" : cell.getText());
                    List<String> lines = wrap(text, fs, widths[i] - 2 * padX, 12);
                    if (lines.isEmpty()) lines.add("");
                    cellLines.add(lines);
                    rowH = Math.max(rowH, lines.size() * lh + 2 * padY);
                }
                if (y + rowH > bottom + 0.01f) {
                    return overflowOf(card, x - PAD_X, innerW + 2 * PAD_X, idx);
                }
                if ((idx % 2) == 1) fillRect(x, y, innerW, rowH, new Color(250, 251, 252));
                float cx = x;
                float ty = y + padY;
                for (int i = 0; i < n; i++) {
                    boolean missing = i < r.getCells().size() && r.getCells().get(i).isMissing();
                    float ly = ty;
                    for (String line : cellLines.get(i)) {
                        textLine(line, cx + padX, ly, fs, missing ? C_MUTED : C_BODY, false);
                        ly += lh;
                    }
                    cx += widths[i];
                }
                strokeLine(x, y + rowH, x + innerW, y + rowH, C_BORDER, 0.4f);
                y += rowH;
                idx++;
            }
            return null;
        }

        Overflow overflowOf(CardView card, float left, float width, int startRow) {
            Overflow ov = new Overflow();
            ov.card = card;
            ov.left = left;
            ov.width = width;
            ov.startRow = startRow;
            return ov;
        }

        // ---------------------------------------------------------------------------- 图表绘制

        static final class AxisScale {
            double min;
            double max;
            double step;
            List<Double> ticks = new ArrayList<>();
        }

        static double niceNum(double range, boolean round) {
            if (range <= 0 || !Double.isFinite(range)) return 1d;
            double exp = Math.floor(Math.log10(range));
            double f = range / Math.pow(10, exp);
            double nf;
            if (round) {
                if (f < 1.5) nf = 1;
                else if (f < 3) nf = 2;
                else if (f < 7) nf = 5;
                else nf = 10;
            } else {
                if (f <= 1) nf = 1;
                else if (f <= 2) nf = 2;
                else if (f <= 5) nf = 5;
                else nf = 10;
            }
            return nf * Math.pow(10, exp);
        }

        AxisScale niceScale(double min, double max, int maxTicks) {
            if (!Double.isFinite(min) || !Double.isFinite(max)) {
                min = 0;
                max = 1;
            }
            if (min > max) {
                double t = min;
                min = max;
                max = t;
            }
            if (min == max) {
                if (min == 0) {
                    max = 1;
                } else {
                    double pad = Math.abs(min) * 0.2 + 0.1;
                    min -= pad;
                    max += pad;
                }
            }
            double range = niceNum(max - min, false);
            double step = niceNum(range / Math.max(1, maxTicks - 1), true);
            if (step <= 0 || !Double.isFinite(step)) step = 1;
            double niceMin = Math.floor(min / step) * step;
            double niceMax = Math.ceil(max / step) * step;
            AxisScale s = new AxisScale();
            s.min = niceMin;
            s.max = niceMax;
            s.step = step;
            int guard = 0;
            for (double v = niceMin; v <= niceMax + step * 0.001 && guard < 40; v += step, guard++) {
                double vv = Math.abs(v) < step * 1e-6 ? 0 : v;
                s.ticks.add(vv);
            }
            if (s.ticks.size() < 2) {
                s.ticks.clear();
                s.ticks.add(niceMin);
                s.ticks.add(niceMax);
            }
            return s;
        }

        String fmtTick(double v, int decimals) {
            if (Math.abs(v) < 1e-9) v = 0d;
            int d = Math.max(0, Math.min(6, decimals));
            double r = Math.rint(v * Math.pow(10, d)) / Math.pow(10, d);
            return String.format(Locale.ROOT, "%." + d + "f", r == 0 ? 0d : r);
        }

        static String[] splitAxis(String name) {
            if (name == null || name.trim().isEmpty()) return new String[0];
            String[] parts = name.split("\n");
            List<String> out = new ArrayList<>();
            for (String s : parts) if (s != null && !s.trim().isEmpty()) out.add(s.trim());
            return out.toArray(new String[0]);
        }

        float maxTextWidth(String[] lines, float size) {
            float w = 0f;
            for (String s : lines) w = Math.max(w, textWidth(s, size));
            return w;
        }

        /** 在 PDF 坐标 (cx, baselineY) 居中绘制文字。 */
        void drawCenteredAtPdf(String text, float cx, float baselinePdfY, float size, Color color, boolean bold) throws IOException {
            float w = textWidth(text, size);
            textAt(cs, text, cx - w / 2f, PH - baselinePdfY - baselineOffset(size), size, color, bold);
        }

        /** 画旋转的坐标轴标题（-90°，沿绘图区垂直居中）；返回占用宽度 */
        float drawRotatedAxisTitle(String[] lines, float xStart, float centerYpdf, float plotH, float size, Color color) throws IOException {
            if (lines == null || lines.length == 0) return 0f;
            float lh = lineHeight(size);
            float xx = xStart;
            for (String raw : lines) {
                String text = raw;
                float fs = size;
                while (fs > 4.6f && textWidth(text, fs) > plotH) fs -= 0.25f;
                float w = textWidth(text, fs);
                float startY = centerYpdf - w / 2f;
                if (startY < PH - (BOTTOM_LIMIT)) startY = Math.max(4f, startY);
                drawRotatedText(text, xx + fs * 0.92f, startY, -90f, fs, color, false);
                xx += lh;
            }
            return xx - xStart;
        }

        void drawChart(Object chart, float left, float top, float width, float height) throws IOException {
            if (chart instanceof BarLineModel) drawBarLine((BarLineModel) chart, left, top, width, height);
            else if (chart instanceof PieModel) drawPie((PieModel) chart, left, top, width, height);
            else if (chart instanceof ScatterModel) drawScatter((ScatterModel) chart, left, top, width, height);
        }

        // ---------------------------------------------------------------------------- 柱状图 / 折线图

        float valueToY(double v) {
            return _vBottom + (float) ((v - _vSc.min) / (_vSc.max - _vSc.min)) * _vPlotH;
        }

        void drawBarLine(BarLineModel m, float left, float top, float width, float height) throws IOException {
            List<String> cats = m.getCategories();
            List<SeriesValues> series = m.getSeries();
            if (cats == null || cats.isEmpty() || series == null || series.isEmpty()) return;
            if (m.isHorizontal() && "bar".equals(m.getChartType())) {
                drawHorizontalBar(m, left, top, width, height);
                return;
            }
            int nCat = cats.size();
            int nSer = series.size();
            boolean line = "line".equals(m.getChartType());
            boolean stacked = m.isStacked() && !line;
            // 值域
            double dmin = 0;
            double dmax = 0;
            if (stacked) {
                for (int ci = 0; ci < nCat; ci++) {
                    double pos = 0;
                    double neg = 0;
                    for (SeriesValues s : series) {
                        Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                        if (v == null) continue;
                        if (v >= 0) pos += v;
                        else neg += v;
                    }
                    dmax = Math.max(dmax, pos);
                    dmin = Math.min(dmin, neg);
                }
            } else {
                for (SeriesValues s : series) {
                    for (Double v : s.getValues()) {
                        if (v == null) continue;
                        dmax = Math.max(dmax, v);
                        dmin = Math.min(dmin, v);
                    }
                }
            }
            AxisScale sc = niceScale(dmin, dmax, 5);
            float tickFs = 6.1f;
            float titleFs = 6.7f;
            float[] yTickW = new float[1];
            List<String> yTicks = new ArrayList<>();
            for (double t : sc.ticks) {
                String s = fmtTick(t, m.getDecimals());
                yTicks.add(s);
                yTickW[0] = Math.max(yTickW[0], textWidth(s, tickFs));
            }
            String[] yTitle = splitAxis(m.getValueAxisName());
            String[] xTitle = splitAxis(m.getCategoryAxisName());
            float yTitleBlockW = yTitle.length == 0 ? 0f : yTitle.length * lineHeight(titleFs) + 1f;
            float xTitleBlockH = xTitle.length == 0 ? 0f : xTitle.length * lineHeight(titleFs);

            float topPad = 2f;
            float rightPad = 3f;
            float chartLeft = left + yTitleBlockW + yTickW[0] + 9f;
            float chartRight = left + width - rightPad;
            float plotW = Math.max(10f, chartRight - chartLeft);
            float bandW = plotW / nCat;

            // X 轴类别标签排版（柱状图逐项；折线图自动抽稀避免重叠）
            float catFs = 6.3f;
            float maxLabelW = 0f;
            for (String c : cats) maxLabelW = Math.max(maxLabelW, textWidth(c == null ? "" : c, catFs));
            int labelStep = 1;
            List<List<String>> catLines = new ArrayList<>();
            float catBlockH;
            if (line) {
                float slot = bandW;
                labelStep = Math.max(1, (int) Math.ceil((maxLabelW + 5f) / Math.max(1f, slot)));
                if (maxLabelW > plotW) {
                    // 单个标签比绘图区还宽：缩小字号
                    catFs = Math.max(4.8f, catFs * plotW / maxLabelW);
                    maxLabelW = textWidth("1999-99-99 99:99", catFs);
                    labelStep = Math.max(1, (int) Math.ceil((maxLabelW + 5f) / Math.max(1f, slot)));
                }
                catBlockH = lineHeight(catFs);
            } else {
                catFs = bandW < 18 ? 5.2f : (bandW < 28 ? 5.8f : 6.3f);
                float wrapW = Math.max(8f, bandW * 0.92f);
                int maxLines = 3;
                int maxFound = 0;
                for (String c : cats) {
                    List<String> ls = wrap(c == null ? "" : c, catFs, wrapW, maxLines);
                    if (ls.isEmpty()) ls.add("");
                    catLines.add(ls);
                    maxFound = Math.max(maxFound, ls.size());
                }
                catBlockH = Math.max(1, maxFound) * lineHeight(catFs);
            }
            float bottomBlock = 3f + catBlockH + (xTitleBlockH > 0 ? 2f + xTitleBlockH : 0f) + 2f;
            float plotTopTop = top + topPad;
            float plotBottomTop = top + height - bottomBlock;
            float plotH = Math.max(18f, plotBottomTop - plotTopTop);
            float bottomPdf = PH - plotBottomTop;
            float topPdf = PH - plotTopTop;
            float plotLeft = chartLeft;
            float plotRight = chartRight;

            // 网格与 Y 轴刻度
            for (int i = 0; i < sc.ticks.size(); i++) {
                double t = sc.ticks.get(i);
                float y = bottomPdf + (float) ((t - sc.min) / (sc.max - sc.min)) * plotH;
                strokeLinePdf(plotLeft, y, plotRight, y, i == 0 ? new Color(203, 213, 225) : new Color(236, 240, 245), i == 0 ? 0.6f : 0.45f);
                String label = yTicks.get(i);
                float ty = PH - y - baselineOffset(tickFs) / 1.0f;
                // 垂直居中对齐刻度：top = PH - y - baselineOffset + 0.5*size? 调整到视觉居中
                ty = PH - y - baselineOffset(tickFs) + tickFs * 0.33f;
                textAt(cs, label, plotLeft - 4f - textWidth(label, tickFs), ty, tickFs, C_SECOND, false);
            }
            // Y 轴标题（旋转）
            float centerYPdf = bottomPdf + plotH / 2f;
            if (yTitle.length > 0) {
                drawRotatedAxisTitle(yTitle, left + 0.5f, centerYPdf, plotH, titleFs, C_SECOND);
            }
            float yZero = bottomPdf + (float) ((0 - sc.min) / (sc.max - sc.min)) * plotH;
            // X 轴类别标签
            if (line) {
                for (int ci = 0; ci < nCat; ci += labelStep) {
                    String label = cats.get(ci);
                    float x = plotLeft + (ci + 0.5f) * bandW;
                    float tw = textWidth(label, catFs);
                    float tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, x - tw / 2f));
                    textLine(label, tx, plotBottomTop + 3f, catFs, C_SECOND, false);
                }
            } else {
                for (int ci = 0; ci < nCat; ci++) {
                    float cx = plotLeft + (ci + 0.5f) * bandW;
                    float ty = plotBottomTop + 3f;
                    for (String ln : catLines.get(ci)) {
                        float tw = textWidth(ln, catFs);
                        float tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, cx - tw / 2f));
                        textLine(ln, tx, ty, catFs, C_SECOND, false);
                        ty += lineHeight(catFs);
                    }
                }
            }
            // X 轴标题
            if (xTitle.length > 0) {
                float ty = plotBottomTop + 3f + catBlockH + 2f;
                for (String ln : xTitle) {
                    float tw = textWidth(ln, titleFs);
                    float tx = plotLeft + Math.max(0f, (plotW - tw) / 2f);
                    tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, tx));
                    textLine(ln, tx, ty, titleFs, C_SECOND, false);
                    ty += lineHeight(titleFs);
                }
            }

            _vSc = sc;
            _vBottom = bottomPdf;
            _vPlotH = plotH;
            if (line) {
                // 折线：缺失处断开、不补 0
                for (SeriesValues s : series) {
                    Color color = hex(s.getColor(), C_PRIMARY);
                    boolean started = false;
                    for (int ci = 0; ci < nCat; ci++) {
                        Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                        if (v == null) {
                            started = false;
                            continue;
                        }
                        float x = plotLeft + (ci + 0.5f) * bandW;
                        float y = valueToY(v);
                        if (!started) {
                            cs.moveTo(x, y);
                            started = true;
                        } else {
                            cs.lineTo(x, y);
                        }
                        if (ci + 1 >= nCat || s.getValues().get(ci + 1) == null) {
                            setStroke(cs, color, 1.5f);
                            cs.stroke();
                            started = false;
                        }
                    }
                    for (int ci = 0; ci < nCat; ci++) {
                        Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                        if (v == null) continue;
                        float x = plotLeft + (ci + 0.5f) * bandW;
                        float y = valueToY(v);
                        circlePdf(x, y, 1.9f, color);
                    }
                    if (m.isShowLabels()) {
                        for (int ci = 0; ci < nCat; ci++) {
                            Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                            if (v == null) continue;
                            String txt = fmtTick(v, m.getDecimals());
                            float x = plotLeft + (ci + 0.5f) * bandW;
                            float y = valueToY(v);
                            float tw = textWidth(txt, 5.4f);
                            float tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, x - tw / 2f));
                            float tyPdf = y + 3f;
                            if (tyPdf + baselineOffset(5.4f) > topPdf) tyPdf = y - 7f;
                            textAt(cs, txt, tx, PH - tyPdf - baselineOffset(5.4f), 5.4f, C_BODY, false);
                        }
                    }
                }
            } else {
                // 柱状图（分组 / 堆叠）
                for (int ci = 0; ci < nCat; ci++) {
                    float bandLeft = plotLeft + ci * bandW;
                    if (stacked) {
                        double posBase = 0;
                        double negBase = 0;
                        float groupW = Math.min(bandW * 0.62f, 46f);
                        float bx = bandLeft + (bandW - groupW) / 2f;
                        for (SeriesValues s : series) {
                            Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                            if (v == null || v == 0) continue;
                            Color color = hex(s.getColor(), C_PRIMARY);
                            if (v > 0) {
                                float y0 = valueToY(posBase);
                                double next = posBase + v;
                                float y1 = valueToY(next);
                                roundedBarPdf(bx, y0, groupW, Math.abs(y0 - y1), 1.2f, color);
                                posBase = next;
                            } else {
                                float y0 = valueToY(negBase);
                                double next = negBase + v;
                                float y1 = valueToY(next);
                                roundedBarPdf(bx, y1, groupW, Math.abs(y1 - y0), 1.2f, color);
                                negBase = next;
                            }
                        }
                    } else {
                        float groupW = bandW * 0.72f;
                        float baseX = bandLeft + (bandW - groupW) / 2f;
                        float slot = groupW / nSer;
                        float bw = Math.max(1.2f, slot * 0.82f);
                        for (int si = 0; si < nSer; si++) {
                            SeriesValues s = series.get(si);
                            Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                            if (v == null) continue; // 缺失留空，不画 0
                            Color color = hex(s.getColor(), C_PRIMARY);
                            float x = baseX + si * slot + (slot - bw) / 2f;
                            float y0 = valueToY(0);
                            float y1 = valueToY(v);
                            float topY = Math.max(y0, y1);
                            float h = Math.abs(y0 - y1);
                            float bottomY = Math.min(y0, y1);
                            if (h > 0.05f) roundedBarPdf(x, bottomY, bw, h, 1.4f, color);
                            if (m.isShowLabels()) {
                                String txt = fmtTick(v, m.getDecimals());
                                float fs = 5.6f;
                                float tw = textWidth(txt, fs);
                                if (tw <= Math.max(24f, bandW * nSer * 0.6f)) {
                                    float tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, x + bw / 2f - tw / 2f));
                                    float tyPdf = topY + 2f + fs * 0.8f;
                                    if (tyPdf + fs * 0.3f > topPdf + 1f) tyPdf = topY - 3.2f;
                                    textAt(cs, txt, tx, PH - tyPdf - baselineOffset(fs), fs, C_BODY, false);
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---------------------------------------------------------------------------- 横向柱状图

        void drawHorizontalBar(BarLineModel m, float left, float top, float width, float height) throws IOException {
            List<String> cats = m.getCategories();
            List<SeriesValues> series = m.getSeries();
            if (cats == null || cats.isEmpty() || series == null || series.isEmpty()) return;
            int nCat = cats.size();
            int nSer = series.size();
            double dmax = 0;
            double dmin = 0;
            for (SeriesValues s : series) {
                for (Double v : s.getValues()) {
                    if (v == null) continue;
                    dmax = Math.max(dmax, v);
                    dmin = Math.min(dmin, v);
                }
            }
            AxisScale sc = niceScale(dmin, dmax, 5);
            float tickFs = 6.0f;
            float titleFs = 6.7f;
            String[] xTitle = splitAxis(m.getValueAxisName());
            String[] yTitle = splitAxis(m.getCategoryAxisName());
            float maxTickW = 0f;
            List<String> ticks = new ArrayList<>();
            for (double t : sc.ticks) {
                String s = fmtTick(t, m.getDecimals());
                ticks.add(s);
                maxTickW = Math.max(maxTickW, textWidth(s, tickFs));
            }
            // 类别标签列宽
            float catColW = Math.min(width * 0.42f, 82f);
            float catFs = 6.2f;
            List<List<String>> catLines = new ArrayList<>();
            int maxCatLines = 0;
            for (String c : cats) {
                List<String> ls = wrap(c == null ? "" : c, catFs, Math.max(16f, catColW - 5f), 3);
                if (ls.isEmpty()) ls.add("");
                catLines.add(ls);
                maxCatLines = Math.max(maxCatLines, ls.size());
            }
            float titleTopH = yTitle.length == 0 ? 0f : lineHeight(6.6f) + 1.5f;
            float bottomBlock = 3f + lineHeight(tickFs) + (xTitle.length == 0 ? 0f : 2f + xTitle.length * lineHeight(titleFs)) + 2f;
            float plotLeft = left + catColW + 6f;
            float plotRight = left + width - 4f;
            float plotTopTop = top + 2f + titleTopH;
            float plotBottomTop = top + height - bottomBlock;
            float plotW = Math.max(16f, plotRight - plotLeft);
            float plotH = Math.max(18f, plotBottomTop - plotTopTop);
            float bottomPdf = PH - plotBottomTop;
            float rowH = plotH / nCat;
            // 顶部类别字段标题
            if (yTitle.length > 0) {
                String t = String.join(" ", yTitle);
                textLine(fitSingleLine(t, 6.6f, catColW), left + 1f, top + 1f, 6.6f, C_SECOND, false);
            }
            // 垂直网格与刻度
            for (int i = 0; i < sc.ticks.size(); i++) {
                double t = sc.ticks.get(i);
                float x = plotLeft + (float) ((t - sc.min) / (sc.max - sc.min)) * plotW;
                strokeLinePdf(x, bottomPdf, x, bottomPdf + plotH, i == 0 ? new Color(203, 213, 225) : new Color(236, 240, 245), i == 0 ? 0.6f : 0.45f);
                String label = ticks.get(i);
                float tw = textWidth(label, tickFs);
                float tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, x - tw / 2f));
                textLine(label, tx, plotBottomTop + 3f, tickFs, C_SECOND, false);
            }
            // X 轴标题
            if (xTitle.length > 0) {
                float ty = plotBottomTop + 3f + lineHeight(tickFs) + 2f;
                for (String ln : xTitle) {
                    float tw = textWidth(ln, titleFs);
                    float tx = plotLeft + Math.max(0f, (plotW - tw) / 2f);
                    tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, tx));
                    textLine(ln, tx, ty, titleFs, C_SECOND, false);
                    ty += lineHeight(titleFs);
                }
            }
            float xZero = plotLeft + (float) ((0 - sc.min) / (sc.max - sc.min)) * plotW;
            strokeLinePdf(xZero, bottomPdf, xZero, bottomPdf + plotH, new Color(148, 163, 184), 0.7f);
            // 柱体与类别标签
            for (int ci = 0; ci < nCat; ci++) {
                float rowTop = plotTopTop + ci * rowH;
                float groupH = rowH * 0.68f;
                float yBase = rowTop + (rowH - groupH) / 2f;
                float slot = groupH / nSer;
                float bh = Math.max(1.5f, slot * 0.8f);
                for (int si = 0; si < nSer; si++) {
                    SeriesValues s = series.get(si);
                    Double v = ci < s.getValues().size() ? s.getValues().get(ci) : null;
                    if (v == null) continue;
                    float x1 = plotLeft + (float) ((v - sc.min) / (sc.max - sc.min)) * plotW;
                    float xL = Math.min(xZero, x1);
                    float w = Math.abs(x1 - xZero);
                    float barTop = yBase + si * slot + (slot - bh) / 2f;
                    Color color = hex(s.getColor(), C_PRIMARY);
                    if (w > 0.05f) roundedBarPdf(xL, PH - (barTop + bh), w, bh, 1.4f, color);
                    if (m.isShowLabels() && nSer <= 2) {
                        String txt = fmtTick(v, m.getDecimals());
                        float fs = 5.6f;
                        float tw = textWidth(txt, fs);
                        float tx = (v >= 0 ? x1 + 2.5f : xL - tw - 2.5f);
                        if (v >= 0 && tx + tw > left + width - 1f) tx = Math.min(x1 - tw - 2f, left + width - tw - 1f);
                        if (v < 0 && tx < left + 1f) tx = xL + 2f;
                        textAt(cs, txt, tx, PH - (barTop + bh / 2f) - baselineOffset(fs) + fs * 0.33f, fs, C_BODY, false);
                    }
                }
                List<String> ls = catLines.get(ci);
                float totalH = ls.size() * lineHeight(catFs);
                float ly = rowTop + (rowH - totalH) / 2f;
                for (String ln : ls) {
                    float tw = textWidth(ln, catFs);
                    float tx = Math.max(left + 1f, left + catColW - tw);
                    textLine(ln, tx, ly, catFs, C_BODY, false);
                    ly += lineHeight(catFs);
                }
            }
        }

        // ---------------------------------------------------------------------------- 饼图

        void drawPie(PieModel m, float left, float top, float width, float height) throws IOException {
            List<PieSlice> slices = m.getSlices();
            if (slices == null || slices.isEmpty()) return;
            double total = m.getTotal();
            if (total <= 0) {
                for (PieSlice s : slices) total += Math.max(0, s.getValue());
            }
            if (total <= 0) return;
            float cx = left + width / 2f;
            float cyTop = top + height / 2f;
            float cy = PH - cyTop;
            float r = Math.max(12f, Math.min(width, height) * 0.46f - 2f);
            double startDeg = 90.0;
            for (PieSlice s : slices) {
                double sweepDeg = -360.0 * s.getValue() / total;
                if (sweepDeg >= -1e-9) continue;
                Color color = hex(s.getColor(), C_PRIMARY);
                drawPieSlice(cx, cy, r, startDeg, sweepDeg, color);
                // 扇区内百分比（扇区足够宽时，白色小字）
                if (Math.abs(sweepDeg) >= 15.0) {
                    double mid = Math.toRadians(startDeg + sweepDeg / 2.0);
                    float px = cx + (float) (Math.cos(mid) * r * 0.62);
                    float py = cy + (float) (Math.sin(mid) * r * 0.62);
                    String pct = String.format(Locale.ROOT, "%.1f%%", s.getPercent());
                    if (textWidth(pct, 6.2f) <= r * 0.75f) {
                        drawCenteredAtPdf(pct, px, py + 2.2f, 6.2f, C_WHITE, true);
                    }
                }
                startDeg += sweepDeg;
            }
        }

        void drawPieSlice(float cx, float cy, float r, double startDeg, double sweepDeg, Color color) throws IOException {
            double a0 = Math.toRadians(startDeg);
            double a1 = Math.toRadians(startDeg + sweepDeg);
            float sx = cx + (float) (Math.cos(a0) * r);
            float sy = cy + (float) (Math.sin(a0) * r);
            setFill(cs, color);
            setStroke(cs, C_WHITE, 0.8f);
            cs.moveTo(cx, cy);
            cs.lineTo(sx, sy);
            int segs = Math.max(1, (int) Math.ceil(Math.abs(sweepDeg) / 90.0));
            double delta = Math.toRadians(sweepDeg) / segs;
            double angle = a0;
            for (int i = 0; i < segs; i++) {
                double next = angle + delta;
                float x0 = cx + (float) (Math.cos(angle) * r);
                float y0 = cy + (float) (Math.sin(angle) * r);
                float x1 = cx + (float) (Math.cos(next) * r);
                float y1 = cy + (float) (Math.sin(next) * r);
                float k = (float) (4.0 / 3.0 * Math.tan(delta / 4.0)) * r;
                float c1x = x0 + k * (float) (-Math.sin(angle));
                float c1y = y0 + k * (float) (Math.cos(angle));
                float c2x = x1 - k * (float) (-Math.sin(next));
                float c2y = y1 - k * (float) (Math.cos(next));
                cs.curveTo(c1x, c1y, c2x, c2y, x1, y1);
                angle = next;
            }
            cs.closePath();
            cs.fillAndStroke();
        }

        // ---------------------------------------------------------------------------- 散点图

        void drawScatter(ScatterModel m, float left, float top, float width, float height) throws IOException {
            List<ScatterSeries> series = m.getSeries();
            if (series == null || series.isEmpty()) return;
            double xmin = Double.POSITIVE_INFINITY, xmax = Double.NEGATIVE_INFINITY;
            double ymin = Double.POSITIVE_INFINITY, ymax = Double.NEGATIVE_INFINITY;
            int count = 0;
            for (ScatterSeries s : series) {
                for (ScatterPoint p : s.getPoints()) {
                    xmin = Math.min(xmin, p.getX());
                    xmax = Math.max(xmax, p.getX());
                    ymin = Math.min(ymin, p.getY());
                    ymax = Math.max(ymax, p.getY());
                    count++;
                }
            }
            if (count == 0 || !Double.isFinite(xmin) || !Double.isFinite(ymin)) return;
            double xpad = xmax == xmin ? Math.max(1.0, Math.abs(xmax) * 0.1) : (xmax - xmin) * 0.06;
            double ypad = ymax == ymin ? Math.max(1.0, Math.abs(ymax) * 0.1) : (ymax - ymin) * 0.08;
            AxisScale xs = niceScale(xmin - xpad, xmax + xpad, 5);
            AxisScale ys = niceScale(ymin - ypad, ymax + ypad, 5);
            float tickFs = 6.0f;
            float titleFs = 6.7f;
            List<String> xTicks = new ArrayList<>();
            List<String> yTicks = new ArrayList<>();
            float maxXTickW = 0f;
            float maxYTickW = 0f;
            for (double t : xs.ticks) {
                String s = fmtTick(t, m.getXDecimals());
                xTicks.add(s);
                maxXTickW = Math.max(maxXTickW, textWidth(s, tickFs));
            }
            for (double t : ys.ticks) {
                String s = fmtTick(t, m.getYDecimals());
                yTicks.add(s);
                maxYTickW = Math.max(maxYTickW, textWidth(s, tickFs));
            }
            String[] xTitle = splitAxis(m.getXAxisName());
            String[] yTitle = splitAxis(m.getYAxisName());
            float yTitleBlockW = yTitle.length == 0 ? 0f : yTitle.length * lineHeight(titleFs) + 1f;
            float xTitleBlockH = xTitle.length == 0 ? 0f : xTitle.length * lineHeight(titleFs);
            float bottomBlock = 3f + lineHeight(tickFs) + (xTitleBlockH > 0 ? 2f + xTitleBlockH : 0f) + 2f;
            float chartLeft = left + yTitleBlockW + maxYTickW + 8f;
            float chartRight = left + width - 5f;
            float plotTopTop = top + 3f;
            float plotBottomTop = top + height - bottomBlock;
            float plotW = Math.max(16f, chartRight - chartLeft);
            float plotH = Math.max(18f, plotBottomTop - plotTopTop);
            float bottomPdf = PH - plotBottomTop;
            float topPdf = PH - plotTopTop;
            float plotLeft = chartLeft;
            float plotRight = chartRight;
            // 网格
            for (int i = 0; i < ys.ticks.size(); i++) {
                double t = ys.ticks.get(i);
                float y = bottomPdf + (float) ((t - ys.min) / (ys.max - ys.min)) * plotH;
                strokeLinePdf(plotLeft, y, plotRight, y, new Color(236, 240, 245), 0.45f);
                String label = yTicks.get(i);
                float ty = PH - y - baselineOffset(tickFs) + tickFs * 0.33f;
                textAt(cs, label, plotLeft - 4f - textWidth(label, tickFs), ty, tickFs, C_SECOND, false);
            }
            for (int i = 0; i < xs.ticks.size(); i++) {
                double t = xs.ticks.get(i);
                float x = plotLeft + (float) ((t - xs.min) / (xs.max - xs.min)) * plotW;
                strokeLinePdf(x, bottomPdf, x, bottomPdf + plotH, new Color(240, 243, 247), 0.45f);
                String label = xTicks.get(i);
                float tw = textWidth(label, tickFs);
                float tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, x - tw / 2f));
                textLine(label, tx, plotBottomTop + 3f, tickFs, C_SECOND, false);
            }
            strokeLinePdf(plotLeft, bottomPdf, plotRight, bottomPdf, new Color(203, 213, 225), 0.6f);
            strokeLinePdf(plotLeft, bottomPdf, plotLeft, topPdf, new Color(203, 213, 225), 0.6f);
            if (yTitle.length > 0) {
                drawRotatedAxisTitle(yTitle, left + 0.5f, bottomPdf + plotH / 2f, plotH, titleFs, C_SECOND);
            }
            if (xTitle.length > 0) {
                float ty = plotBottomTop + 3f + lineHeight(tickFs) + 2f;
                for (String ln : xTitle) {
                    float tw = textWidth(ln, titleFs);
                    float tx = plotLeft + Math.max(0f, (plotW - tw) / 2f);
                    tx = Math.max(left + 1f, Math.min(left + width - tw - 1f, tx));
                    textLine(ln, tx, ty, titleFs, C_SECOND, false);
                    ty += lineHeight(titleFs);
                }
            }
            // 散点
            for (ScatterSeries s : series) {
                Color color = hex(s.getColor(), C_PRIMARY);
                for (ScatterPoint p : s.getPoints()) {
                    float x = plotLeft + (float) ((p.getX() - xs.min) / (xs.max - xs.min)) * plotW;
                    float y = bottomPdf + (float) ((p.getY() - ys.min) / (ys.max - ys.min)) * plotH;
                    float r = Math.max(2.2f, Math.min(6.5f, (float) p.getSymbolSize() * 0.36f));
                    drawCircleWithStroke(x, y, r, color);
                }
            }
        }

        void drawCircleWithStroke(float cx, float cy, float r, Color fill) throws IOException {
            float k = r * KAPPA;
            setFill(cs, fill);
            setStroke(cs, C_WHITE, 0.45f);
            cs.moveTo(cx + r, cy);
            cs.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
            cs.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
            cs.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
            cs.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
            cs.closePath();
            cs.fillAndStroke();
        }

        // ---------------------------------------------------------------------------- 附录（口径/筛选/质量/说明）

        void drawAppendix() throws IOException {
            // 先保证至少可容纳标题与几十个字符的内容行
            if (cursorTop > BOTTOM_LIMIT - 46f) newPage(false);
            drawAppendixHeading("口径与说明");
            // 指标口径
            appendSubHeading("指标口径");
            List<MeasureCaliberView> measures = model.getMeasures();
            if (measures == null || measures.isEmpty()) {
                drawFlowParagraph("本方案未声明聚合度量（明细表格或显式降级，不编造指标卡数值）。", 7.4f, C_BODY, 0f);
            } else {
                for (MeasureCaliberView mc : measures) {
                    StringBuilder sb = new StringBuilder("· ");
                    sb.append(mc.getLabel() == null ? "" : mc.getLabel());
                    if (mc.getMeasureId() != null) sb.append("（").append(mc.getMeasureId()).append("）");
                    sb.append(" · 口径：").append(mc.getFormula() == null ? "" : mc.getFormula());
                    if (mc.getUnit() != null && !mc.getUnit().isEmpty()) sb.append(" · 单位：").append(mc.getUnit());
                    sb.append(" · ").append(mc.getNullPolicyText() == null ? "" : mc.getNullPolicyText());
                    drawFlowParagraph(sb.toString(), 7.4f, C_BODY, 0f);
                }
            }
            // 全局筛选
            appendSubHeading("全局筛选");
            List<FilterView> filters = model.getFilters();
            if (filters == null || filters.isEmpty()) {
                drawFlowParagraph("未指定全局筛选。", 7.4f, C_BODY, 0f);
            } else {
                for (FilterView f : filters) {
                    drawFlowParagraph("· " + f.getDisplay() + (f.isApplied() ? "" : "（条件值未提供，未生效）"), 7.4f, C_BODY, 0f);
                }
            }
            // 数据质量提示
            if (model.getQualityNotices() != null && !model.getQualityNotices().isEmpty()) {
                appendSubHeading("数据质量提示");
                for (DashNotice n : model.getQualityNotices()) {
                    drawFlowParagraph("· " + (n.getText() == null ? "" : n.getText()), 7.4f, C_BODY, 0f);
                }
            }
            // T62: 冲突并列披露（FR-15 / FR-51 / AC-11），两侧原值 + 来源不裁决
            List<ConflictView> conflicts = model.getConflicts();
            if (conflicts != null && !conflicts.isEmpty()) {
                appendSubHeading("冲突并列披露（两侧原样保留，不裁决）");
                for (ConflictView c : conflicts) {
                    StringBuilder sb = new StringBuilder("· ");
                    sb.append(c.getTopic() == null ? "冲突" : c.getTopic());
                    if (c.getSubject() != null && !c.getSubject().isEmpty()) sb.append(" · ").append(c.getSubject());
                    sb.append(" ｜ 来源 A：").append(c.getSideA() == null ? "—" : c.getSideA());
                    sb.append(" ｜ 来源 B：").append(c.getSideB() == null ? "—" : c.getSideB());
                    if (c.getAction() != null && !c.getAction().isEmpty()) sb.append(" ｜ 处理口径：").append(c.getAction());
                    if (c.getTool() != null && !c.getTool().isEmpty()) sb.append(" ｜ 来源：").append(c.getTool());
                    if (c.getPointer() != null && !c.getPointer().isEmpty()) sb.append(" ").append(c.getPointer());
                    drawFlowParagraph(sb.toString(), 7.2f, C_BODY, 0f);
                }
            }
            // T62: 取数提示（警告/未判定）逐条原样披露
            List<EvidenceNoticeView> warningDetails = model.getDatasetWarnings();
            List<EvidenceNoticeView> undeterminedDetails = model.getDatasetUndetermined();
            if ((warningDetails != null && !warningDetails.isEmpty()) || (undeterminedDetails != null && !undeterminedDetails.isEmpty())) {
                appendSubHeading("取数提示（原样披露）");
                if (warningDetails != null) {
                    for (EvidenceNoticeView n : warningDetails) drawFlowParagraph(evidenceLine("警告", n), 7.2f, C_BODY, 0f);
                }
                if (undeterminedDetails != null) {
                    for (EvidenceNoticeView n : undeterminedDetails) drawFlowParagraph(evidenceLine("未判定", n), 7.2f, C_BODY, 0f);
                }
            }
            // 方案说明
            if (model.getNotes() != null && !model.getNotes().isEmpty()) {
                appendSubHeading("方案说明");
                for (String note : model.getNotes()) {
                    drawFlowParagraph("· " + (note == null ? "" : note), 7.4f, C_BODY, 0f);
                }
            }
            // 导出说明
            appendSubHeading("导出说明");
            drawFlowParagraph("本 PDF 由 starPivot 基于该轮已校验数据集与看板方案在服务端确定性重算并矢量绘制（A4，内嵌中文字体）；"
                    + "数据截止时间与来源见页首元信息；缺失值留空或显示“未知”、不补 0；仅包含当前用户可见的看板内容与口径，不含左侧对话原文、系统提示词或密钥。", 7.4f, C_SECOND, 0f);
        }

        String evidenceLine(String tag, EvidenceNoticeView n) {
            StringBuilder sb = new StringBuilder("· ");
            sb.append(tag).append(" ").append(n.getCode() == null ? "提示" : n.getCode());
            if (n.getField() != null && !n.getField().isEmpty()) sb.append(" · ").append(n.getField());
            if (n.getDetail() != null && !n.getDetail().isEmpty()) sb.append("：").append(n.getDetail());
            if (n.getTool() != null && !n.getTool().isEmpty()) sb.append(" ｜ 来源：").append(n.getTool());
            if (n.getPointer() != null && !n.getPointer().isEmpty()) sb.append(" ").append(n.getPointer());
            return sb.toString();
        }

        void drawAppendixHeading(String title) throws IOException {
            if (cursorTop > BOTTOM_LIMIT - 28f) newPage(false);
            fillRect(ML, cursorTop + 1.2f, 3.2f, 10.5f, C_PRIMARY);
            textLine(title, ML + 7f, cursorTop, 10.5f, C_DARK, true);
            cursorTop += lineHeight(10.5f) + 4f;
            strokeLine(ML, cursorTop, PW - MR, cursorTop, C_BORDER, 0.6f);
            cursorTop += 6f;
        }

        void appendSubHeading(String title) throws IOException {
            if (cursorTop > BOTTOM_LIMIT - (lineHeight(8.2f) + 14f)) newPage(false);
            textLine(title, ML, cursorTop, 8.2f, C_DARK, true);
            cursorTop += lineHeight(8.2f) + 1.5f;
        }

        void drawFlowParagraph(String text, float size, Color color, float indent) throws IOException {
            float w = CONTENT_W - indent;
            List<String> lines = wrap(text == null ? "" : text, size, w, Integer.MAX_VALUE);
            if (lines.isEmpty()) return;
            float lh = lineHeight(size);
            for (String line : lines) {
                if (cursorTop + lh > BOTTOM_LIMIT + 0.01f) newPage(false);
                textLine(line, ML + indent, cursorTop, size, color, false);
                cursorTop += lh;
            }
            cursorTop += 1.6f;
        }
    }
}
