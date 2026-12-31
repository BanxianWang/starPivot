package com.starpivot.module.ai.dal.dataobject.audit;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 报表/看板导出审计（T63 / FR-53 / AC-12）。
 *
 * <p>每次同步或后台导出（成功或失败）一条记录。包含操作人、菜单、会话/轮次、导出时使用的
 * 自适应呈现定义、筛选、格式、文件名、数量、结果与耗时；不保存完整导出文件/二进制内容。
 */
@TableName("ai_adaptive_export_audit")
@Data
public class AiAdaptiveExportAuditDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** report / chart */
    private String menuKind;

    /** AI 报表 / AI 图表 */
    private String menuName;

    private Long userId;
    private String userName;
    private Long conversationId;
    private Long turnId;

    /** XLSX / PDF */
    private String exportFormat;

    /** SYNC / ASYNC */
    private String triggerMode;

    /** 后台任务编号（同步为 null） */
    private String jobId;

    private String fileName;

    /** 导出时使用的 ReportPresentation / DashboardPresentation 快照（纯声明式方案，无业务行） */
    private String presentationJson;

    /** 生效筛选条件 JSON（report.filters / dashboard.globalFilters） */
    private String filtersJson;

    /** 看板当前查看态调整：types + layouts（仅 chart） */
    private String adjustmentsJson;

    /** 报表导出排序覆盖（仅 report） */
    private String sortJson;

    private Integer rowCount;
    private Integer cardCount;
    private Integer pageCount;
    private Long fileSize;

    /** SUCCESS / FAILED */
    private String status;

    private String errorMessage;
    private Long elapsedMs;
    private LocalDateTime createTime;

}
