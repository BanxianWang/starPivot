package com.starpivot.module.ai.service.audit;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiChatAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiChatAuditDO;
import com.starpivot.module.ai.dal.mysql.audit.AiChatAuditMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 对话审计 Service 实现（T26 / FR-19）。
 */
@Service
public class AiChatAuditServiceImpl implements AiChatAuditService {

    @Resource
    private AiChatAuditMapper chatAuditMapper;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void saveAudit(AiChatAuditDO audit) {
        chatAuditMapper.insert(audit);
    }

    @Override
    public PageResult<AiChatAuditDO> getAuditPage(AiChatAuditPageReqVO pageReqVO) {
        return chatAuditMapper.selectPage(pageReqVO);
    }

    @Override
    public AiChatAuditDO getAudit(Long id) {
        return chatAuditMapper.selectById(id);
    }

}
