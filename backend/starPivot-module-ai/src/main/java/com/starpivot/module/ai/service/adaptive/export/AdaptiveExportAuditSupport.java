package com.starpivot.module.ai.service.adaptive.export;

import com.starpivot.module.ai.dal.dataobject.audit.AiAdaptiveExportAuditDO;
import com.starpivot.module.ai.service.audit.AiAdaptiveExportAuditService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * T63 / FR-53：导出审计记录器工厂。每个导出请求/后台任务各持有一个 Recorder，
 * 在成功或失败时写一条 ai_adaptive_export_audit（独立事务；写失败只记 WARN 不改变导出结果）。
 */
@Slf4j
@Component
public class AdaptiveExportAuditSupport {

    @Resource
    private AiAdaptiveExportAuditService auditService;

    public Recorder begin(String menuKind, String menuName, String exportFormat, String triggerMode,
                          Long conversationId, Long turnId, Long userId, String userName) {
        return new Recorder(auditService, menuKind, menuName, exportFormat, triggerMode,
                conversationId, turnId, userId, userName);
    }

    public static final class Recorder {

        private final AiAdaptiveExportAuditService auditService;
        private final AiAdaptiveExportAuditDO audit = new AiAdaptiveExportAuditDO();
        private final AtomicBoolean recorded = new AtomicBoolean(false);
        private long startedAtMs = System.currentTimeMillis();

        private Recorder(AiAdaptiveExportAuditService auditService, String menuKind, String menuName,
                         String exportFormat, String triggerMode, Long conversationId, Long turnId,
                         Long userId, String userName) {
            this.auditService = auditService;
            audit.setMenuKind(menuKind);
            audit.setMenuName(menuName);
            audit.setExportFormat(exportFormat);
            audit.setTriggerMode(triggerMode);
            audit.setConversationId(conversationId);
            audit.setTurnId(turnId);
            audit.setUserId(userId);
            audit.setUserName(userName == null || userName.trim().isEmpty() ? "user#" + userId : userName);
        }

        public void restartClock() {
            startedAtMs = System.currentTimeMillis();
        }

        public void setJobId(String jobId) {
            audit.setJobId(jobId);
        }

        public void setPresentation(String presentationJson, String filtersJson) {
            audit.setPresentationJson(presentationJson);
            audit.setFiltersJson(filtersJson);
        }

        public void setAdjustmentsJson(String adjustmentsJson) {
            audit.setAdjustmentsJson(adjustmentsJson);
        }

        public void setSortJson(String sortJson) {
            audit.setSortJson(sortJson);
        }

        public void setFileName(String fileName) {
            audit.setFileName(fileName);
        }

        public void success(Integer rowCount, Integer cardCount, Integer pageCount, long fileSize) {
            if (recorded.get()) {
                return;
            }
            audit.setRowCount(rowCount);
            audit.setCardCount(cardCount);
            audit.setPageCount(pageCount);
            audit.setFileSize(fileSize > 0 ? fileSize : null);
            finish("SUCCESS", null);
        }

        public void failure(Throwable error) {
            if (recorded.get()) {
                return;
            }
            String msg = error == null ? null : error.getMessage();
            if (msg == null || msg.trim().isEmpty()) {
                msg = error == null ? "unknown error" : error.getClass().getSimpleName();
            }
            if (msg.length() > 1000) {
                msg = msg.substring(0, 1000);
            }
            audit.setErrorMessage(msg);
            finish("FAILED", msg);
        }

        private void finish(String status, String errorMessage) {
            if (!recorded.compareAndSet(false, true)) {
                return;
            }
            long elapsed = Math.max(0L, System.currentTimeMillis() - startedAtMs);
            audit.setStatus(status);
            audit.setErrorMessage(errorMessage);
            audit.setElapsedMs(elapsed);
            audit.setCreateTime(LocalDateTime.now());
            try {
                auditService.saveAudit(audit);
            } catch (Exception e) {
                log.warn("[T63] 导出审计落库失败 status={} menu={} conversationId={} turnId={} userId={} error={}",
                        status, audit.getMenuKind(), audit.getConversationId(), audit.getTurnId(),
                        audit.getUserId(), errorMessage, e);
            }
        }
    }
}
