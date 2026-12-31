package com.starpivot.mcp.qms.dto;

import com.starpivot.mcp.qms.dto.QmsCommonView.CodeValue;
import com.starpivot.mcp.qms.dto.QmsCommonView.ConflictEntry;
import com.starpivot.mcp.qms.dto.QmsCommonView.DataQualityWarning;
import com.starpivot.mcp.qms.dto.QmsCommonView.RegisteredIssue;
import com.starpivot.mcp.qms.dto.QmsCommonView.Source;
import com.starpivot.mcp.qms.dto.QmsCommonView.TimeField;

import java.util.List;

/**
 * {@code qms_get_ncr} 的返回结构。
 *
 * <p>硬口径：NCR 状态与 CAPA 状态各自独立回显，两者矛盾（NCR OPEN + CAPA CLOSED）只并列、不裁决；
 * 关闭时间早于开具时间原样返回并标 closedBeforeCreated=true；责任部门缺失返回 null，不按来源检验单推断。
 */
public final class NcrView {

    private NcrView() {
    }

    public record Result(boolean found, String query, String message, Detail detail) {
    }

    public record Detail(List<Ncr> ncrs, int ncrCount, List<DataQualityWarning> warnings,
                         List<RegisteredIssue> registeredIssues, List<ConflictEntry> conflicts,
                         Source source) {
    }

    /** 一张不合格品单，附带关联的 8D / CAPA 摘要。 */
    public record Ncr(String ncrNo, String sourceType, String sourceNo, String batchNo,
                      String workOrderNo, String defectDesc, String defectDescLanguage,
                      CodeValue disposition, CodeValue status, String ownerDept,
                      String ownerDeptLanguage, TimeField createdTime, TimeField closedTime,
                      boolean closedBeforeCreated, List<Capa> capas) {
    }

    /**
     * 8D / CAPA 摘要（P1 工具 {@code qms_get_capa} 上线前，NCR 查询也能看到关联报告的关键状态）。
     *
     * <p>rootCause / action / verifyResult 为 NULL 时返回 null 并置 missing=true，不填「暂无」。
     */
    public record Capa(String capaNo, String reportType, CodeValue status, String ownerDept,
                       TimeField createdDate, TimeField closeDate, String verifyResult,
                       boolean verifyResultMissing, String rootCause, boolean rootCauseMissing,
                       String action, boolean actionMissing) {
    }

}
