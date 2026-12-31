package com.starpivot.module.ai.controller.admin.chat;

import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.framework.common.exception.ServiceException;
import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.module.ai.controller.admin.chat.vo.adaptive.AiAdaptiveExportJobRespVO;
import com.starpivot.module.ai.controller.admin.chat.vo.adaptive.AiAdaptiveExportReqVO;
import com.starpivot.module.ai.controller.admin.chat.vo.adaptive.AiAdaptivePdfExportReqVO;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardAdjustments;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveDashboardExportRequest;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveExportFile;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveExportJobView;
import com.starpivot.module.ai.service.adaptive.export.AdaptivePdfExportFile;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveReportExportModel;
import com.starpivot.module.ai.service.adaptive.export.AdaptiveReportExportRequest;
import com.starpivot.module.ai.service.adaptive.AiAdaptiveAccessGuard;
import com.starpivot.module.ai.service.adaptive.export.AiAdaptiveExportService;
import com.starpivot.module.ai.service.adaptive.export.AiAdaptivePdfExportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.starpivot.framework.common.pojo.CommonResult.success;
import static com.starpivot.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * T56 / FR-46：AI 报表当前自适应列表全量导出 XLSX。
 *
 * <p>只导出当前登录用户自己拥有的对话轮次；请求只携带轮次标识与可选排序覆盖，
 * 业务行/列/口径由服务端从该轮 T53 dataset + T54 ReportPresentation 重算，不接受客户端业务数据。
 * 超过同步阈值时同步接口报错，前端改走 POST /ai/adaptive/export/job 并轮询进度（NFR-10）。
 */
@Tag(name = "管理后台 - AI 自适应报表导出")
@RestController
@RequestMapping("/ai/adaptive/export")
public class AiAdaptiveExportController {

    @Resource
    private AiAdaptiveExportService adaptiveExportService;
    @Resource
    private AiAdaptivePdfExportService adaptivePdfExportService;
    @Resource
    private AiAdaptiveAccessGuard accessGuard;

    @Operation(summary = "导出当前自适应列表全量 XLSX（同步，跨全部分页；超过阈值请用后台任务）")
    @GetMapping("/xlsx")
    public void exportXlsx(@RequestParam("conversationId") Long conversationId,
                           @RequestParam("turnId") Long turnId,
                           @RequestParam(value = "kind", required = false, defaultValue = "report") String kind,
                           @RequestParam(value = "sortKey", required = false) String sortKey,
                           @RequestParam(value = "sortDirection", required = false) String sortDirection,
                           @RequestParam(value = "sortNulls", required = false) String sortNulls,
                           HttpServletResponse response) throws IOException {
        AdaptiveReportExportRequest request = new AdaptiveReportExportRequest();
        request.setConversationId(conversationId);
        request.setTurnId(turnId);
        request.setKind(kind);
        if (sortKey != null && !sortKey.isBlank()) {
            AdaptiveReportExportModel.SortView sv = new AdaptiveReportExportModel.SortView();
            sv.setKey(sortKey);
            sv.setDirection(sortDirection);
            sv.setNulls(sortNulls);
            request.setSort(List.of(sv));
        }
        AdaptiveExportFile file = adaptiveExportService.exportReport(request, getLoginUserId());
        writeXlsx(response, file);
    }

    @Operation(summary = "创建后台报表导出任务（超过同步阈值时使用）")
    @PostMapping("/job")
    public CommonResult<AiAdaptiveExportJobRespVO> createJob(@RequestBody @Valid AiAdaptiveExportReqVO reqVO) {
        return success(toJobVO(adaptiveExportService.createExportJob(toExportRequest(reqVO), getLoginUserId())));
    }

    @Operation(summary = "查询后台报表导出任务进度")
    @GetMapping("/job/{jobId}")
    public CommonResult<AiAdaptiveExportJobRespVO> getJob(@PathVariable("jobId") String jobId) {
        accessGuard.checkMenu("report");
        return success(toJobVO(adaptiveExportService.getExportJob(jobId, getLoginUserId())));
    }

    @Operation(summary = "下载已完成的后台报表导出文件")
    @GetMapping("/job/{jobId}/download")
    public void downloadJob(@PathVariable("jobId") String jobId, HttpServletResponse response) throws IOException {
        accessGuard.checkMenu("report");
        AdaptiveExportFile file = adaptiveExportService.downloadExportJob(jobId, getLoginUserId());
        writeXlsx(response, file);
    }

    // ==================================================================== T59 / FR-49：看板导出 PDF

    @Operation(summary = "导出当前 AI 图表看板 PDF（同步；当前自适应布局 / A4 / 中文字体嵌入；超过页数阈值请用后台任务）")
    @GetMapping("/pdf")
    public void exportPdf(@RequestParam("conversationId") Long conversationId,
                          @RequestParam("turnId") Long turnId,
                          @RequestParam(value = "kind", required = false, defaultValue = "chart") String kind,
                          @RequestParam(value = "adjustments", required = false) String adjustments,
                          HttpServletResponse response) throws IOException {
        AdaptiveDashboardExportRequest request = new AdaptiveDashboardExportRequest();
        request.setConversationId(conversationId);
        request.setTurnId(turnId);
        request.setKind(kind);
        if (adjustments != null && !adjustments.trim().isEmpty()) {
            try {
                request.setAdjustments(JsonUtils.parseObject(adjustments, AdaptiveDashboardAdjustments.class));
            } catch (Exception e) {
                ServiceException rejected = new ServiceException(400, "adjustments 格式不正确，应为 {\"types\":{...},\"layouts\":{...}} 的 JSON");
                // T63：格式非法的导出尝试同样写一条失败审计（服务未被调用，无法走服务内部记录）。
                adaptivePdfExportService.auditRejectedRequest(request, getLoginUserId(), rejected);
                throw rejected;
            }
        }
        writePdf(response, adaptivePdfExportService.exportDashboardPdf(request, getLoginUserId()));
    }

    @Operation(summary = "创建后台看板 PDF 导出任务（NFR-10：提交后立即反馈，轮询进度）")
    @PostMapping("/pdf/job")
    public CommonResult<AiAdaptiveExportJobRespVO> createPdfJob(@RequestBody @Valid AiAdaptivePdfExportReqVO reqVO) {
        return success(toJobVO(adaptivePdfExportService.createExportJob(toPdfRequest(reqVO), getLoginUserId())));
    }

    @Operation(summary = "查询后台看板 PDF 导出任务进度")
    @GetMapping("/pdf/job/{jobId}")
    public CommonResult<AiAdaptiveExportJobRespVO> getPdfJob(@PathVariable("jobId") String jobId) {
        accessGuard.checkMenu("chart");
        return success(toJobVO(adaptivePdfExportService.getExportJob(jobId, getLoginUserId())));
    }

    @Operation(summary = "下载已完成的后台看板 PDF 导出文件")
    @GetMapping("/pdf/job/{jobId}/download")
    public void downloadPdfJob(@PathVariable("jobId") String jobId, HttpServletResponse response) throws IOException {
        accessGuard.checkMenu("chart");
        writePdf(response, adaptivePdfExportService.downloadExportJob(jobId, getLoginUserId()));
    }

    private static AdaptiveDashboardExportRequest toPdfRequest(AiAdaptivePdfExportReqVO vo) {
        AdaptiveDashboardExportRequest request = new AdaptiveDashboardExportRequest();
        request.setConversationId(vo.getConversationId());
        request.setTurnId(vo.getTurnId());
        request.setKind(vo.getKind());
        AdaptiveDashboardAdjustments adj = new AdaptiveDashboardAdjustments();
        if (vo.getAdjustments() != null) {
            if (vo.getAdjustments().getTypes() != null) {
                Map<String, String> types = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : vo.getAdjustments().getTypes().entrySet()) {
                    if (e.getKey() != null) types.put(e.getKey(), e.getValue());
                }
                adj.setTypes(types);
            }
            if (vo.getAdjustments().getLayouts() != null) {
                Map<String, AdaptiveDashboardAdjustments.Rect> layouts = new LinkedHashMap<>();
                for (Map.Entry<String, AiAdaptivePdfExportReqVO.RectSpec> e : vo.getAdjustments().getLayouts().entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    AdaptiveDashboardAdjustments.Rect rect = new AdaptiveDashboardAdjustments.Rect();
                    rect.setX(e.getValue().getX());
                    rect.setY(e.getValue().getY());
                    rect.setW(e.getValue().getW());
                    rect.setH(e.getValue().getH());
                    layouts.put(e.getKey(), rect);
                }
                adj.setLayouts(layouts);
            }
        }
        request.setAdjustments(adj);
        return request;
    }

    private static AdaptiveReportExportRequest toExportRequest(AiAdaptiveExportReqVO vo) {
        AdaptiveReportExportRequest request = new AdaptiveReportExportRequest();
        request.setConversationId(vo.getConversationId());
        request.setTurnId(vo.getTurnId());
        request.setKind(vo.getKind());
        if (vo.getSort() != null) {
            List<AdaptiveReportExportModel.SortView> sorts = new ArrayList<>();
            for (AiAdaptiveExportReqVO.SortSpec sp : vo.getSort()) {
                if (sp == null) { sorts.add(null); continue; }
                AdaptiveReportExportModel.SortView sv = new AdaptiveReportExportModel.SortView();
                sv.setKey(sp.getKey());
                sv.setDirection(sp.getDirection());
                sv.setNulls(sp.getNulls());
                sorts.add(sv);
            }
            request.setSort(sorts);
        }
        return request;
    }

    private static AiAdaptiveExportJobRespVO toJobVO(AdaptiveExportJobView view) {
        AiAdaptiveExportJobRespVO vo = new AiAdaptiveExportJobRespVO();
        vo.setJobId(view.getJobId());
        vo.setStatus(view.getStatus());
        vo.setProgress(view.getProgress());
        vo.setFileName(view.getFileName());
        vo.setRowCount(view.getRowCount());
        vo.setPageCount(view.getPageCount());
        vo.setError(view.getError());
        vo.setElapsedMs(view.getElapsedMs());
        return vo;
    }

    private static void writePdf(HttpServletResponse response, AdaptivePdfExportFile file) throws IOException {
        byte[] bytes = file.getContent();
        String encoded = URLEncoder.encode(file.getFileName(), StandardCharsets.UTF_8).replace("+", "%20");
        // 不能用 reset()：它会清掉 CorsFilter 先前写入的 Access-Control-Allow-Origin 等响应头，
        // 跨源部署（前端 :80、后端 :48080）时浏览器因缺少 CORS 头拦截响应，前端只看到 Network Error。
        // resetBuffer() 只清响应体缓冲，保留 CORS 等过滤器响应头。
        response.resetBuffer();
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/pdf");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + encoded);
        response.setHeader("X-Export-File-Name", encoded);
        response.setHeader("X-Export-Pages", String.valueOf(file.getPageCount()));
        response.setHeader("X-Export-Cards", String.valueOf(file.getCardCount()));
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Access-Control-Expose-Headers", "Content-Disposition, X-Export-File-Name, X-Export-Pages, X-Export-Cards");
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.flushBuffer();
    }

    private static void writeXlsx(HttpServletResponse response, AdaptiveExportFile file) throws IOException {
        byte[] bytes = file.getContent();
        String encoded = URLEncoder.encode(file.getFileName(), StandardCharsets.UTF_8).replace("+", "%20");
        // 同 writePdf：reset() 会清掉 CorsFilter 写入的 CORS 响应头，导致跨源下载被浏览器拦截（Network Error）。
        response.resetBuffer();
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + encoded);
        response.setHeader("X-Export-File-Name", encoded);
        response.setHeader("Access-Control-Expose-Headers", "Content-Disposition, X-Export-File-Name");
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.flushBuffer();
    }

}
