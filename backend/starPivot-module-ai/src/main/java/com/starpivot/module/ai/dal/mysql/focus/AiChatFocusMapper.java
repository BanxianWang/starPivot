package com.starpivot.module.ai.dal.mysql.focus;

import cn.hutool.core.collection.CollUtil;
import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.dal.dataobject.focus.AiChatFocusDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/**
 * 会话焦点栈 Mapper（T27 / FR-28）。
 */
@Mapper
public interface AiChatFocusMapper extends BaseMapperX<AiChatFocusDO> {

    default List<AiChatFocusDO> selectByConversationId(Long conversationId) {
        return selectList(new LambdaQueryWrapperX<AiChatFocusDO>()
                .eq(AiChatFocusDO::getConversationId, conversationId)
                .orderByAsc(AiChatFocusDO::getEntityType)
                .orderByDesc(AiChatFocusDO::getStackOrder)
                .orderByDesc(AiChatFocusDO::getId));
    }

    default List<AiChatFocusDO> selectByConversationAndType(Long conversationId, String entityType) {
        return selectList(new LambdaQueryWrapperX<AiChatFocusDO>()
                .eq(AiChatFocusDO::getConversationId, conversationId)
                .eq(AiChatFocusDO::getEntityType, entityType)
                .orderByDesc(AiChatFocusDO::getStackOrder)
                .orderByDesc(AiChatFocusDO::getId));
    }

    default AiChatFocusDO selectByValue(Long conversationId, String entityType, String entityValue) {
        List<AiChatFocusDO> list = selectList(new LambdaQueryWrapperX<AiChatFocusDO>()
                .eq(AiChatFocusDO::getConversationId, conversationId)
                .eq(AiChatFocusDO::getEntityType, entityType)
                .eq(AiChatFocusDO::getEntityValue, entityValue)
                .orderByDesc(AiChatFocusDO::getId));
        return list.isEmpty() ? null : list.get(0);
    }

    default long nextStackOrder(Long conversationId) {
        List<AiChatFocusDO> list = selectList(new LambdaQueryWrapperX<AiChatFocusDO>()
                .eq(AiChatFocusDO::getConversationId, conversationId)
                .orderByDesc(AiChatFocusDO::getStackOrder)
                .orderByDesc(AiChatFocusDO::getId)
                .last("LIMIT 1"));
        if (list.isEmpty() || list.get(0).getStackOrder() == null) {
            return 1L;
        }
        return list.get(0).getStackOrder() + 1L;
    }

    default int deleteByConversationIds(Collection<Long> conversationIds) {
        if (CollUtil.isEmpty(conversationIds)) {
            return 0;
        }
        return delete(new LambdaQueryWrapperX<AiChatFocusDO>()
                .in(AiChatFocusDO::getConversationId, conversationIds));
    }

}
