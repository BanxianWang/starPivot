package com.starpivot.module.ai.service.audit;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiChatAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiChatAuditDO;

/**
 * AI 对话审计 Service（T26 / FR-19）。
 */
public interface AiChatAuditService {

    /** 写入一条审计记录（独立事务，失败不影响对话本身）。 */
    void saveAudit(AiChatAuditDO audit);

    /** 分页检索审计记录。 */
    PageResult<AiChatAuditDO> getAuditPage(AiChatAuditPageReqVO pageReqVO);

    /** 按编号取一条审计记录。 */
    AiChatAuditDO getAudit(Long id);

}
