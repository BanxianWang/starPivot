package com.starpivot.module.ai.service.audit;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiAdaptiveExportAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiAdaptiveExportAuditDO;
import com.starpivot.module.ai.dal.mysql.audit.AiAdaptiveExportAuditMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 导出审计 Service 实现（T63 / FR-53）。
 */
@Service
public class AiAdaptiveExportAuditServiceImpl implements AiAdaptiveExportAuditService {

    @Resource
    private AiAdaptiveExportAuditMapper exportAuditMapper;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void saveAudit(AiAdaptiveExportAuditDO audit) {
        exportAuditMapper.insert(audit);
    }

    @Override
    public PageResult<AiAdaptiveExportAuditDO> getAuditPage(AiAdaptiveExportAuditPageReqVO reqVO) {
        return exportAuditMapper.selectPage(reqVO);
    }

    @Override
    public AiAdaptiveExportAuditDO getAudit(Long id) {
        return exportAuditMapper.selectById(id);
    }

}
