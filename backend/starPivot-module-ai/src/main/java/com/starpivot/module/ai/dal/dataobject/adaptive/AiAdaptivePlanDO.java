package com.starpivot.module.ai.dal.dataobject.adaptive;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 自适应呈现方案与生成配置（T54 / FR-44）。
 *
 * <p>只保存 AI 输出的声明式呈现方案（字段引用、列、分组、排序、时间分桶与条件）和生成配置；
 * 不保存业务数据行、不保存业务数值，数据值始终来自同一轮 T53 ValidatedDataset。
 * 表见 {@code sql/mysql/starpivot-t54-adaptive-plan.sql}。
 */
@TableName("ai_adaptive_plan")
@Data
public class AiAdaptivePlanDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 对话编号 */
    private Long conversationId;

    /** 轮次号 = 用户消息编号 ai_chat_message.id */
    private Long turnId;

    /** 成果类型：report / chart */
    private String kind;

    /** OK / INVALID_PLAN / EMPTY_RESULT / QUERY_FAILED / TOOL_MISSING */
    private String status;

    /** 绑定数据集的 rows SHA-256（与 T53 datasetFingerprint 相同） */
    private String datasetFingerprint;

    /** 呈现方案规范 JSON 的 SHA-256（与数据指纹独立） */
    private String planFingerprint;

    /** DATASET_CAPTURED / VALIDATED / DEGRADED */
    private String stage;

    /** 规划器标识 */
    private String planner;

    /** 实际调用模型标识 */
    private String modelId;

    /** 提示词版本 */
    private String promptVersion;

    /** 规划尝试次数 */
    private Integer attempt;

    /** ReportPresentation v1.1 等纯引用方案 JSON；未产出为 null */
    private String presentationJson;

    /** AdaptiveResult.generation 生成配置 JSON */
    private String generationJson;

    /** 降级 / 无方案可读原因 */
    private String reason;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

}
