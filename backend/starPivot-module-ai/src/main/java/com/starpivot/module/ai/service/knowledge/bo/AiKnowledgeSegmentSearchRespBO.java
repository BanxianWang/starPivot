package com.starpivot.module.ai.service.knowledge.bo;

import lombok.Data;

/**
 * AI 知识库段落搜索 Response BO
 *
 * @author 星枢
 */
@Data
public class AiKnowledgeSegmentSearchRespBO {

    /**
     * 段落编号
     */
    private Long id;
    /**
     * 文档编号
     */
    private Long documentId;
    /**
     * 知识库编号
     */
    private Long knowledgeId;

    /**
     * 文档名称（文档标识，如 8D-2026-001；用于对话引用与检索结果定位）
     */
    private String documentName;

    /**
     * 内容
     */
    private String content;
    /**
     * 内容长度
     */
    private Integer contentLength;

    /**
     * Token 数量
     */
    private Integer tokens;

    /**
     * 相似度分数
     */
    private Double score;

}
