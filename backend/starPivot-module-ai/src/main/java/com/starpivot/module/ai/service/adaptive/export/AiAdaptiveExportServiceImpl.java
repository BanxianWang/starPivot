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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * T56 / FR-46 报表导出 XLSX 实现。
 *
 * <p>数据只读该轮 T53 已校验 dataset 与 T54 已持久化 ReportPresentation；服务端用与右栏
 * render.ts 同口径的 {@link AdaptiveReportViewModelBuilder} 重算全部命中行（跨全部分页），
 * 再由 Apache POI 写出工作簿。请求体不接受任何业务行/列内容，避免第二条数据链路。
 *
 * <p>NFR-10：行数超过 {@code starpivot.ai.adaptive.export.sync-row-threshold}（默认 5000）
 * 时同步接口拒绝，前端改走后台任务并轮询进度。任务与文件只保存在本进程内存，
 * 默认 900 秒后过期；导出审计（T63）后续独立落库。
 */
@Slf4j
@Service
public class AiAdaptiveExportServiceImpl implements AiAdaptiveExportService {

    private static final String KIND_REPORT = "report";
    private static final DateTimeFormatter EXPORT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int MAX_SORT_SPECS = 4;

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

    @Value("${starpivot.ai.adaptive.export.sync-row-threshold:5000}")
    private int syncRowThreshold;
    @Value("${starpivot.ai.adaptive.export.job-ttl-seconds:900}")
    private long jobTtlSeconds;

    private final Map<String, ExportJob> jobs = new ConcurrentHashMap<>();
    private ExecutorService executor;

    @PostConstruct
    public void init() {
        executor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "starpivot-adaptive-export");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void destroy() {
        if (executor != null) executor.shutdownNow();
    }

    @Override
    public int getSyncRowThreshold() {
        return syncRowThreshold;
    }

    private static final class Prepared {
        AdaptiveReportExportModel model;
        String fileName;
        int rowCount;
    }

    private static final class ExportJob {
        String jobId;
        Long userId;
        String status;
        int progress;
        String fileName;
        int rowCount;
        String error;
        long elapsedMs;
        long createdAt;
        byte[] content;
        AdaptiveExportAuditSupport.Recorder audit;
    }

    @Override
    public AdaptiveExportFile exportReport(AdaptiveReportExportRequest request, Long userId) {
        AdaptiveExportAuditSupport.Recorder audit = beginAudit(request, userId, "SYNC");
        try {
            accessGuard.checkMenu("report");
            Prepared p = prepare(request, userId, audit);
            if (p.rowCount > syncRowThreshold) {
                throw new ServiceException(400, "当前报表共 " + p.rowCount + " 行，超过同步导出阈值 " + syncRowThreshold
                        + " 行，请使用后台导出任务并查看进度");
            }
            String exportTime = ZonedDateTime.now(ZONE).format(EXPORT_TIME);
            byte[] bytes = AdaptiveReportXlsxExporter.export(p.model, exportTime);
            log.info("[T56] 报表导出成功 sync conversationId={} turnId={} userId={} rows={} bytes={}",
                    request.getConversationId(), request.getTurnId(), userId, p.rowCount, bytes.length);
            audit.setFileName(p.fileName);
            audit.success(p.rowCount, null, null, bytes.length);
            return new AdaptiveExportFile(p.fileName, bytes, p.rowCount);
        } catch (RuntimeException | Error e) {
            audit.failure(e);
            throw e;
        }
    }

    /** T63：新建一条导出审计记录器（操作人快照、菜单、格式与触发方式）。 */
    private AdaptiveExportAuditSupport.Recorder beginAudit(AdaptiveReportExportRequest request, Long userId, String mode) {
        String nickname = null;
        try {
            nickname = SecurityFrameworkUtils.getLoginUserNickname();
        } catch (Exception ignored) {
        }
        return auditSupport.begin("report", "AI 报表", "XLSX", mode,
                request == null ? null : request.getConversationId(),
                request == null ? null : request.getTurnId(), userId, nickname);
    }

    @Override
    public AdaptiveExportJobView createExportJob(AdaptiveReportExportRequest request, Long userId) {
        AdaptiveExportAuditSupport.Recorder audit = beginAudit(request, userId, "ASYNC");
        try {
            accessGuard.checkMenu("report");
            Prepared p = prepare(request, userId, audit);
            cleanupExpiredJobs();
            ExportJob job = new ExportJob();
            job.jobId = UUID.randomUUID().toString().replace("-", "");
            job.userId = userId;
            job.status = "QUEUED";
            job.progress = 0;
            job.fileName = p.fileName;
            job.rowCount = p.rowCount;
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
            log.info("[T56] 创建后台导出任务 jobId={} conversationId={} turnId={} userId={} rows={}",
                    job.jobId, request.getConversationId(), request.getTurnId(), userId, p.rowCount);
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
            synchronized (job) { job.status = "RUNNING"; job.progress = 10; }
            String exportTime = ZonedDateTime.now(ZONE).format(EXPORT_TIME);
            synchronized (job) { job.progress = 40; }
            byte[] bytes = AdaptiveReportXlsxExporter.export(p.model, exportTime);
            synchronized (job) { job.progress = 90; }
            synchronized (job) {
                job.content = bytes;
                job.elapsedMs = System.currentTimeMillis() - start;
                job.status = "SUCCEEDED";
                job.progress = 100;
            }
            if (job.audit != null) {
                job.audit.setFileName(job.fileName);
                job.audit.success(p.rowCount, null, null, bytes.length);
            }
            log.info("[T56] 后台导出任务完成 jobId={} rows={} bytes={} elapsedMs={}",
                    job.jobId, p.rowCount, bytes.length, job.elapsedMs);
        } catch (Throwable e) {
            log.error("[T56] 后台导出任务失败 jobId={} rows={}", job.jobId, p.rowCount, e);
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
    public AdaptiveExportFile downloadExportJob(String jobId, Long userId) {
        ExportJob job = requireOwnedJob(jobId, userId);
        synchronized (job) {
            if (!"SUCCEEDED".equals(job.status) || job.content == null) {
                throw new ServiceException(400, "导出任务尚未完成或已失败，无法下载");
            }
            return new AdaptiveExportFile(job.fileName, job.content, job.rowCount);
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
            v.setRowCount(job.rowCount);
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

    // ==================================================================== 数据装载 + 服务端重算

    private Prepared prepare(AdaptiveReportExportRequest request, Long userId, AdaptiveExportAuditSupport.Recorder audit) {
        if (request == null || request.getConversationId() == null || request.getTurnId() == null || userId == null) {
            throw new ServiceException(400, "缺少对话或轮次编号，无法导出");
        }
        String kind = request.getKind() == null || request.getKind().trim().isEmpty()
                ? KIND_REPORT : request.getKind().trim().toLowerCase();
        if (!KIND_REPORT.equals(kind)) {
            throw new ServiceException(400, "当前仅支持导出 AI 报表（report）成果");
        }
        AiChatConversationDO conversation = chatConversationService.getChatConversation(request.getConversationId());
        if (conversation == null || !Objects.equals(conversation.getUserId(), userId)) {
            throw new ServiceException(400, "对话不存在或无权导出");
        }
        AiAdaptiveTurnDO turn = adaptiveTurnMapper.selectByTurn(request.getConversationId(), request.getTurnId());
        if (turn == null || turn.getDatasetJson() == null || turn.getDatasetJson().trim().isEmpty()) {
            throw new ServiceException(400, "该轮尚未取得已校验数据，无法导出");
        }
        AiAdaptivePlanDO plan = adaptivePlanMapper.selectByTurnKind(request.getConversationId(), request.getTurnId(), KIND_REPORT);
        if (plan == null || plan.getPresentationJson() == null || plan.getPresentationJson().trim().isEmpty()) {
            throw new ServiceException(400, "该轮尚未生成可导出的报表方案");
        }
        JsonNode datasetNode;
        JsonNode presNode;
        try {
            datasetNode = JsonUtils.parseTree(turn.getDatasetJson());
            presNode = JsonUtils.parseTree(plan.getPresentationJson());
        } catch (Exception e) {
            throw new ServiceException(400, "报表数据或方案无法解析，无法导出");
        }
        if (datasetNode == null || !datasetNode.isObject() || presNode == null || !presNode.isObject()) {
            throw new ServiceException(400, "报表数据或方案格式不正确，无法导出");
        }
        if (!KIND_REPORT.equals(presNode.path("kind").asText(""))) {
            throw new ServiceException(400, "当前方案不是 AI 报表，无法导出 XLSX");
        }
        // T61 / FR-52：按对话绑定角色当前的字段授权复检，撤权后的旧成果不得导出。
        accessGuard.checkRoleDatasetScope(turn.getRoleId(), datasetNode, presNode);
        JsonNode filtersNode = presNode.get("filters");
        audit.setPresentation(plan.getPresentationJson(), filtersNode == null ? "[]" : JsonUtils.toJsonString(filtersNode));
        List<AdaptiveReportExportModel.SortView> sort = normalizeSort(request.getSort());
        audit.setSortJson(sort == null ? "[]" : JsonUtils.toJsonString(sort));
        AdaptiveReportExportModel model;
        try {
            model = AdaptiveReportViewModelBuilder.build(datasetNode, presNode, sort);
        } catch (IllegalArgumentException e) {
            throw new ServiceException(400, "报表方案不受支持，无法导出：" + e.getMessage());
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
        model.setPlanner(plan.getPlanner());
        model.setModelId(plan.getModelId());
        model.setPromptVersion(plan.getPromptVersion());
        model.setAttempt(plan.getAttempt());
        Prepared p = new Prepared();
        p.model = model;
        p.rowCount = model.getTotalRows() == null ? 0 : model.getTotalRows();
        p.fileName = buildFileName(model.getTitle(), ZonedDateTime.now(ZONE));
        audit.setFileName(p.fileName);
        return p;
    }

    private List<AdaptiveReportExportModel.SortView> normalizeSort(List<AdaptiveReportExportModel.SortView> sort) {
        if (sort == null || sort.isEmpty()) return null;
        if (sort.size() > MAX_SORT_SPECS) throw new ServiceException(400, "排序覆盖最多 " + MAX_SORT_SPECS + " 个键");
        List<AdaptiveReportExportModel.SortView> out = new ArrayList<>();
        for (AdaptiveReportExportModel.SortView s : sort) {
            if (s == null || s.getKey() == null || s.getKey().trim().isEmpty()) {
                throw new ServiceException(400, "排序键不能为空");
            }
            String key = s.getKey().trim();
            if (key.length() > 64) throw new ServiceException(400, "排序键过长");
            String dir = s.getDirection() == null || s.getDirection().trim().isEmpty()
                    ? "asc" : s.getDirection().trim().toLowerCase();
            if (!"asc".equals(dir) && !"desc".equals(dir)) {
                throw new ServiceException(400, "排序方向仅支持 asc/desc");
            }
            String nulls = s.getNulls() == null || s.getNulls().trim().isEmpty()
                    ? "last" : s.getNulls().trim().toLowerCase();
            if (!"first".equals(nulls) && !"last".equals(nulls)) {
                throw new ServiceException(400, "空值位置仅支持 first/last");
            }
            AdaptiveReportExportModel.SortView sv = new AdaptiveReportExportModel.SortView();
            sv.setKey(key);
            sv.setDirection(dir);
            sv.setNulls(nulls);
            out.add(sv);
        }
        return out;
    }

    /** starPivot_<清洗后的报表标题>_<yyyyMMdd_HHmmss>.xlsx，中文文件名经 RFC 5987 编码下传。 */
    static String buildFileName(String title, ZonedDateTime now) {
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
        if (clean.isEmpty()) clean = "未命名报表";
        return "starPivot_" + clean + "_" + now.format(FILE_TIME) + ".xlsx";
    }

}
