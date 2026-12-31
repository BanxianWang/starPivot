package com.starpivot.module.ai.service.adaptive.export;

import com.fasterxml.jackson.databind.JsonNode;
import com.starpivot.framework.common.exception.ServiceException;
import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptivePlanDO;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptiveTurnDO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatConversationDO;
import com.starpivot.framework.security.core.util.SecurityFrameworkUtils;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptivePlanMapper;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptiveTurnMapper;
import com.starpivot.module.ai.service.adaptive.AiAdaptiveAccessGuard;
import com.starpivot.module.ai.service.chat.AiChatConversationService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * T59 / FR-49 看板导出 PDF 实现。
 *
 * <p>数据只读该轮 T53 已校验 dataset 与 T57 已持久化 DashboardPresentation；服务端用与右栏
 * chartModel.ts 同口径的 {@link AdaptiveDashboardViewModelBuilder} 确定性重算（应用请求携带的
 * 当前查看态类型覆盖/重排矩形），再由 {@link AdaptiveDashboardPdfExporter} 以 PDFBox 矢量绘制
 * A4 版式并嵌入中文字体子集。不接受客户端业务行/图表系列/度量值，不输出对话原文或提示词。
 *
 * <p>NFR-10：点击导出立即给出任务反馈；页数超过
 * {@code starpivot.ai.adaptive.export.pdf-sync-page-threshold}（默认 20 页）时同步接口拒绝，
 * 前端走后台任务并轮询进度。任务与文件仅保存在本进程内存，默认 900 秒后过期；导出审计（T63）后续独立落库。
 */
@Slf4j
@Service
public class AiAdaptivePdfExportServiceImpl implements AiAdaptivePdfExportService {

    private static final String KIND_CHART = "chart";
    private static final DateTimeFormatter EXPORT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Resource
    private AiChatConversationService chatConversationService;
    @Resource
    private AiAdaptiveTurnMapper adaptiveTurnMapper;
    @Resource
    private AiAdaptivePlanMapper adaptivePlanMapper;
    @Resource
    private AiAdaptiveAccessGuard accessGuard;
    @Resource
    private AdaptiveExportAuditSupport auditSupport;

    @Value("${starpivot.ai.adaptive.export.pdf-sync-page-threshold:20}")
    private int syncPageThreshold;
    @Value("${starpivot.ai.adaptive.export.pdf-font-path:}")
    private String fontPath;
    @Value("${starpivot.ai.adaptive.export.job-ttl-seconds:900}")
    private long jobTtlSeconds;

    private final Map<String, ExportJob> jobs = new ConcurrentHashMap<>();
    private ExecutorService executor;

    @PostConstruct
    public void init() {
        executor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "starpivot-adaptive-pdf-export");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void destroy() {
        if (executor != null) executor.shutdownNow();
    }

    private static final class Prepared {
        AdaptiveDashboardExportModel model;
        String fileName;
        int cardCount;
    }

    private static final class ExportJob {
        String jobId;
        Long userId;
        String status;
        int progress;
        String fileName;
        int cardCount;
        Integer pageCount;
        String error;
        long elapsedMs;
        long createdAt;
        byte[] content;
        AdaptiveExportAuditSupport.Recorder audit;
    }

    @Override
    public int getSyncPageThreshold() {
        return syncPageThreshold;
    }

    @Override
    public AdaptivePdfExportFile exportDashboardPdf(AdaptiveDashboardExportRequest request, Long userId) {
        AdaptiveExportAuditSupport.Recorder audit = beginAudit(request, userId, "SYNC");
        try {
            accessGuard.checkMenu("chart");
            Prepared p = prepare(request, userId, audit);
            String exportTime = ZonedDateTime.now(ZONE).format(EXPORT_TIME);
            AdaptiveDashboardPdfExporter.PdfResult result;
            try {
                result = AdaptiveDashboardPdfExporter.export(p.model, exportTime, fontPath);
            } catch (IllegalArgumentException | IllegalStateException e) {
                throw new ServiceException(400, "看板 PDF 生成失败：" + safeMessage(e));
            }
            if (result.getPageCount() > syncPageThreshold) {
                throw new ServiceException(400, "当前看板导出共 " + result.getPageCount() + " 页，超过同步导出阈值 "
                        + syncPageThreshold + " 页，请使用后台导出任务并查看进度");
            }
            log.info("[T59] 看板 PDF 导出成功 sync conversationId={} turnId={} userId={} cards={} pages={} bytes={}",
                    request.getConversationId(), request.getTurnId(), userId, p.cardCount, result.getPageCount(), result.getContent().length);
            audit.setFileName(p.fileName);
            audit.success(null, p.cardCount, result.getPageCount(), result.getContent().length);
            return new AdaptivePdfExportFile(p.fileName, result.getContent(), result.getPageCount(), p.cardCount);
        } catch (RuntimeException | Error e) {
            audit.failure(e);
            throw e;
        }
    }

    /** T63：新建一条 PDF 导出审计记录器（操作人快照、菜单、格式与触发方式）。 */
    private AdaptiveExportAuditSupport.Recorder beginAudit(AdaptiveDashboardExportRequest request, Long userId, String mode) {
        String nickname = null;
        try {
            nickname = SecurityFrameworkUtils.getLoginUserNickname();
        } catch (Exception ignored) {
        }
        return auditSupport.begin("chart", "AI 图表", "PDF", mode,
                request == null ? null : request.getConversationId(),
                request == null ? null : request.getTurnId(), userId, nickname);
    }

    @Override
    public void auditRejectedRequest(AdaptiveDashboardExportRequest request, Long userId, Throwable error) {
        beginAudit(request, userId, "SYNC").failure(error);
    }

    @Override
    public AdaptiveExportJobView createExportJob(AdaptiveDashboardExportRequest request, Long userId) {
        AdaptiveExportAuditSupport.Recorder audit = beginAudit(request, userId, "ASYNC");
        try {
            accessGuard.checkMenu("chart");
            Prepared p = prepare(request, userId, audit);
            cleanupExpiredJobs();
            ExportJob job = new ExportJob();
            job.jobId = UUID.randomUUID().toString().replace("-", "");
            job.userId = userId;
            job.status = "QUEUED";
            job.progress = 0;
            job.fileName = p.fileName;
            job.cardCount = p.cardCount;
            job.createdAt = System.currentTimeMillis();
            job.audit = audit;
            audit.setJobId(job.jobId);
            audit.setFileName(p.fileName);
            jobs.put(job.jobId, job);
            try {
                executor.submit(() -> runJob(job, p));
            } catch (RejectedExecutionException e) {
                synchronized (job) {
                    job.status = "FAILED";
                    job.error = "导出线程池繁忙，请稍后重试";
                }
                audit.failure(new ServiceException(400, job.error));
            }
            log.info("[T59] 创建后台 PDF 导出任务 jobId={} conversationId={} turnId={} userId={} cards={}",
                    job.jobId, request.getConversationId(), request.getTurnId(), userId, p.cardCount);
            return toView(job);
        } catch (RuntimeException | Error e) {
            audit.failure(e);
            throw e;
        }
    }

    private void runJob(ExportJob job, Prepared p) {
        long start = System.currentTimeMillis();
        if (job.audit != null) {
            job.audit.restartClock();
        }
        try {
            synchronized (job) {
                job.status = "RUNNING";
                job.progress = 10;
            }
            String exportTime = ZonedDateTime.now(ZONE).format(EXPORT_TIME);
            synchronized (job) { job.progress = 35; }
            AdaptiveDashboardPdfExporter.PdfResult result = AdaptiveDashboardPdfExporter.export(p.model, exportTime, fontPath);
            byte[] bytes = result.getContent();
            synchronized (job) {
                job.pageCount = result.getPageCount();
                job.content = bytes;
                job.elapsedMs = System.currentTimeMillis() - start;
                job.status = "SUCCEEDED";
                job.progress = 100;
            }
            if (job.audit != null) {
                job.audit.setFileName(job.fileName);
                job.audit.success(null, p.cardCount, result.getPageCount(), bytes.length);
            }
            log.info("[T59] 后台 PDF 导出任务完成 jobId={} cards={} pages={} bytes={} elapsedMs={}",
                    job.jobId, p.cardCount, result.getPageCount(), bytes.length, job.elapsedMs);
        } catch (Throwable e) {
            log.error("[T59] 后台 PDF 导出任务失败 jobId={} cards={}", job.jobId, p.cardCount, e);
            synchronized (job) {
                job.elapsedMs = System.currentTimeMillis() - start;
                job.status = "FAILED";
                String msg = e.getMessage();
                job.error = msg == null || msg.isEmpty() ? e.getClass().getSimpleName() : msg;
                if (job.error.length() > 500) job.error = job.error.substring(0, 500);
            }
            if (job.audit != null) {
                job.audit.failure(e);
            }
        }
    }

    @Override
    public AdaptiveExportJobView getExportJob(String jobId, Long userId) {
        cleanupExpiredJobs();
        ExportJob job = requireOwnedJob(jobId, userId);
        return toView(job);
    }

    @Override
    public AdaptivePdfExportFile downloadExportJob(String jobId, Long userId) {
        ExportJob job = requireOwnedJob(jobId, userId);
        synchronized (job) {
            if (!"SUCCEEDED".equals(job.status) || job.content == null) {
                throw new ServiceException(400, "导出任务尚未完成或已失败，无法下载");
            }
            return new AdaptivePdfExportFile(job.fileName, job.content, job.pageCount == null ? 0 : job.pageCount, job.cardCount);
        }
    }

    private ExportJob requireOwnedJob(String jobId, Long userId) {
        ExportJob job = jobId == null ? null : jobs.get(jobId);
        if (job == null || userId == null || !Objects.equals(job.userId, userId)) {
            throw new ServiceException(400, "导出任务不存在或已过期");
        }
        return job;
    }

    private AdaptiveExportJobView toView(ExportJob job) {
        AdaptiveExportJobView v = new AdaptiveExportJobView();
        synchronized (job) {
            v.setJobId(job.jobId);
            v.setStatus(job.status);
            v.setProgress(job.progress);
            v.setFileName(job.fileName);
            v.setRowCount(job.cardCount);
            v.setPageCount(job.pageCount);
            v.setError(job.error);
            v.setElapsedMs(job.elapsedMs);
        }
        return v;
    }

    private void cleanupExpiredJobs() {
        long ttlMs = Math.max(30L, jobTtlSeconds) * 1000L;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, ExportJob> e : jobs.entrySet()) {
            ExportJob j = e.getValue();
            synchronized (j) {
                boolean finished = "SUCCEEDED".equals(j.status) || "FAILED".equals(j.status);
                if (finished && now - j.createdAt > ttlMs) jobs.remove(e.getKey(), j);
            }
        }
    }

    private static String safeMessage(Throwable e) {
        String msg = e.getMessage();
        if (msg == null || msg.isEmpty()) return e.getClass().getSimpleName();
        return msg.length() > 300 ? msg.substring(0, 300) : msg;
    }

    // ==================================================================== 数据装载

    private Prepared prepare(AdaptiveDashboardExportRequest request, Long userId, AdaptiveExportAuditSupport.Recorder audit) {
        if (request == null || request.getConversationId() == null || request.getTurnId() == null || userId == null) {
            throw new ServiceException(400, "缺少对话或轮次编号，无法导出");
        }
        String kind = request.getKind() == null || request.getKind().trim().isEmpty()
                ? KIND_CHART : request.getKind().trim().toLowerCase();
        if (!KIND_CHART.equals(kind)) {
            throw new ServiceException(400, "当前仅支持导出 AI 图表看板（chart）的 PDF");
        }
        AiChatConversationDO conversation = chatConversationService.getChatConversation(request.getConversationId());
        if (conversation == null || !Objects.equals(conversation.getUserId(), userId)) {
            throw new ServiceException(400, "对话不存在或无权导出");
        }
        AiAdaptiveTurnDO turn = adaptiveTurnMapper.selectByTurn(request.getConversationId(), request.getTurnId());
        if (turn == null || turn.getDatasetJson() == null || turn.getDatasetJson().trim().isEmpty()) {
            throw new ServiceException(400, "该轮尚未取得已校验数据，无法导出");
        }
        AiAdaptivePlanDO plan = adaptivePlanMapper.selectByTurnKind(request.getConversationId(), request.getTurnId(), KIND_CHART);
        if (plan == null || plan.getPresentationJson() == null || plan.getPresentationJson().trim().isEmpty()) {
            throw new ServiceException(400, "该轮尚未生成可导出的看板方案");
        }
        JsonNode datasetNode;
        JsonNode presNode;
        try {
            datasetNode = JsonUtils.parseTree(turn.getDatasetJson());
            presNode = JsonUtils.parseTree(plan.getPresentationJson());
        } catch (Exception e) {
            throw new ServiceException(400, "看板数据或方案无法解析，无法导出");
        }
        if (datasetNode == null || !datasetNode.isObject() || presNode == null || !presNode.isObject()) {
            throw new ServiceException(400, "看板数据或方案格式不正确，无法导出");
        }
        if (!"dashboard".equals(presNode.path("kind").asText(""))) {
            throw new ServiceException(400, "当前方案不是 AI 图表看板，无法导出 PDF");
        }
        // T61 / FR-52：按对话绑定角色当前的字段授权复检，撤权后的旧成果不得导出。
        accessGuard.checkRoleDatasetScope(turn.getRoleId(), datasetNode, presNode);
        JsonNode filtersNode = presNode.get("globalFilters");
        audit.setPresentation(plan.getPresentationJson(), filtersNode == null ? "[]" : JsonUtils.toJsonString(filtersNode));
        audit.setAdjustmentsJson(JsonUtils.toJsonString(request.getAdjustments() == null
                ? AdaptiveDashboardAdjustments.empty() : request.getAdjustments()));
        AdaptiveDashboardExportModel model;
        try {
            model = AdaptiveDashboardViewModelBuilder.build(datasetNode, presNode, request.getAdjustments());
        } catch (RuntimeException e) {
            throw new ServiceException(400, "看板方案不受支持，无法导出：" + safeMessage(e));
        }
        if (model.getBindingError() != null && !model.getBindingError().isEmpty()) {
            throw new ServiceException(400, "看板方案无法导出：" + model.getBindingError());
        }
        if (model.getCards() == null || model.getCards().isEmpty()) {
            throw new ServiceException(400, "当前看板没有可导出的卡片");
        }
        String generationStage = null;
        if (plan.getGenerationJson() != null && !plan.getGenerationJson().trim().isEmpty()) {
            try {
                Map<String, Object> generation = JsonUtils.parseMap(plan.getGenerationJson());
                if (generation != null && generation.get("stage") != null) generationStage = String.valueOf(generation.get("stage"));
            } catch (Exception ignored) {
            }
        }
        String stage = generationStage != null ? generationStage : plan.getStage();
        model.setPlanStatus(plan.getStatus());
        model.setPlanStage(stage);
        model.setDegraded("INVALID_PLAN".equals(plan.getStatus()) || "DEGRADED".equals(stage));
        model.setDegradedReason(plan.getReason());
        model.setPlanFingerprint(plan.getPlanFingerprint());
        Prepared p = new Prepared();
        p.model = model;
        p.cardCount = model.getCards().size();
        p.fileName = buildPdfFileName(model.getTitle(), ZonedDateTime.now(ZONE));
        audit.setFileName(p.fileName);
        return p;
    }

    /** starPivot_<清洗后的看板标题>_<yyyyMMdd_HHmmss>.pdf，中文文件名经 RFC 5987 编码下传。 */
    static String buildPdfFileName(String title, ZonedDateTime now) {
        StringBuilder sb = new StringBuilder();
        if (title != null) {
            for (int i = 0; i < title.length(); i++) {
                char ch = title.charAt(i);
                if (ch < 32 || ch == 127) continue;
                if ("\\/:*?\"<>|".indexOf(ch) >= 0) continue;
                if (Character.isWhitespace(ch)) ch = ' ';
                sb.append(ch);
            }
        }
        String clean = sb.toString().trim();
        while (clean.contains("  ")) clean = clean.replace("  ", " ");
        if (clean.length() > 40) clean = clean.substring(0, 40).trim();
        if (clean.isEmpty()) clean = "未命名看板";
        return "starPivot_" + clean + "_" + now.format(FILE_TIME) + ".pdf";
    }

}
