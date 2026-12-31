package com.starpivot.module.ai.dal.mysql.audit;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.common.util.object.BeanUtils;
import com.starpivot.module.ai.controller.admin.chat.vo.audit.AiChatAuditPageReqVO;
import com.starpivot.module.ai.dal.dataobject.audit.AiChatAuditDO;
import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.hutool.core.util.StrUtil;
import org.apache.ibatis.annotations.Mapper;

/**
 * AI 对话审计 Mapper（T26 / FR-19）。
 */
@Mapper
public interface AiChatAuditMapper extends BaseMapperX<AiChatAuditDO> {

    default PageResult<AiChatAuditDO> selectPage(AiChatAuditPageReqVO pageReqVO) {
        LambdaQueryWrapperX<AiChatAuditDO> wrapper = new LambdaQueryWrapperX<AiChatAuditDO>()
                .eqIfPresent(AiChatAuditDO::getUserId, pageReqVO.getUserId())
                .eqIfPresent(AiChatAuditDO::getRoleId, pageReqVO.getRoleId())
                .eqIfPresent(AiChatAuditDO::getConversationId, pageReqVO.getConversationId())
                .eqIfPresent(AiChatAuditDO::getStatus, pageReqVO.getStatus())
                .likeIfPresent(AiChatAuditDO::getToolNames, pageReqVO.getTool())
                .betweenIfPresent(AiChatAuditDO::getCreateTime, pageReqVO.getCreateTime());
        if (StrUtil.isNotBlank(pageReqVO.getKeyword())) {
            String keyword = pageReqVO.getKeyword();
            wrapper.and(w -> w.like(AiChatAuditDO::getQuestion, keyword)
                    .or().like(AiChatAuditDO::getFinalOutput, keyword));
        }
        if (Boolean.TRUE.equals(pageReqVO.getTrimmed())) {
            wrapper.isNotNull(AiChatAuditDO::getTrimming);
        }
        wrapper.orderByDesc(AiChatAuditDO::getId);
        return selectPage(pageReqVO, wrapper);
    }

}
