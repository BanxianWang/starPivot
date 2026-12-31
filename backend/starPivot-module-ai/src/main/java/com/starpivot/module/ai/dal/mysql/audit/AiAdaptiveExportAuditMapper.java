package com.starpivot.module.ai.dal.mysql.audit;

import cn.hutool.core.util.StrUtil;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiAdaptiveExportAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiAdaptiveExportAuditDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 导出审计 Mapper（T63 / FR-53）。
 */
@Mapper
public interface AiAdaptiveExportAuditMapper extends BaseMapperX<AiAdaptiveExportAuditDO> {

    default PageResult<AiAdaptiveExportAuditDO> selectPage(AiAdaptiveExportAuditPageReqVO reqVO) {
        LambdaQueryWrapperX<AiAdaptiveExportAuditDO> wrapper = new LambdaQueryWrapperX<AiAdaptiveExportAuditDO>()
                .eqIfPresent(AiAdaptiveExportAuditDO::getUserId, reqVO.getUserId())
                .eqIfPresent(AiAdaptiveExportAuditDO::getMenuKind, reqVO.getMenuKind())
                .eqIfPresent(AiAdaptiveExportAuditDO::getExportFormat, reqVO.getExportFormat())
                .eqIfPresent(AiAdaptiveExportAuditDO::getStatus, reqVO.getStatus())
                .eqIfPresent(AiAdaptiveExportAuditDO::getConversationId, reqVO.getConversationId())
                .eqIfPresent(AiAdaptiveExportAuditDO::getTurnId, reqVO.getTurnId())
                .betweenIfPresent(AiAdaptiveExportAuditDO::getCreateTime, reqVO.getCreateTime());
        if (StrUtil.isNotBlank(reqVO.getKeyword())) {
            String kw = reqVO.getKeyword().trim();
            wrapper.and(w -> w.like(AiAdaptiveExportAuditDO::getFileName, kw)
                    .or().like(AiAdaptiveExportAuditDO::getUserName, kw)
                    .or().like(AiAdaptiveExportAuditDO::getErrorMessage, kw));
        }
        wrapper.orderByDesc(AiAdaptiveExportAuditDO::getId);
        return selectPage(reqVO, wrapper);
    }

}
