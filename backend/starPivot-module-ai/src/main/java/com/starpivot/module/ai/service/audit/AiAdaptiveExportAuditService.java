package com.starpivot.module.ai.service.audit;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiAdaptiveExportAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiAdaptiveExportAuditDO;

/**
 * AI 自适应报表/看板导出审计 Service（T63 / FR-53）。
 */
public interface AiAdaptiveExportAuditService {

    /** 写入一条导出审计（独立事务，失败不影响导出本身）。 */
    void saveAudit(AiAdaptiveExportAuditDO audit);

    PageResult<AiAdaptiveExportAuditDO> getAuditPage(AiAdaptiveExportAuditPageReqVO reqVO);

    AiAdaptiveExportAuditDO getAudit(Long id);

}
