package com.starpivot.module.ai.dal.mysql.adaptive;

import cn.hutool.core.collection.CollUtil;
import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptivePlanDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/**
 * T54 自适应呈现方案 Mapper。
 */
@Mapper
public interface AiAdaptivePlanMapper extends BaseMapperX<AiAdaptivePlanDO> {

    default AiAdaptivePlanDO selectByTurnKind(Long conversationId, Long turnId, String kind) {
        List<AiAdaptivePlanDO> list = selectList(new LambdaQueryWrapperX<AiAdaptivePlanDO>()
                .eq(AiAdaptivePlanDO::getConversationId, conversationId)
                .eq(AiAdaptivePlanDO::getTurnId, turnId)
                .eq(AiAdaptivePlanDO::getKind, kind)
                .orderByDesc(AiAdaptivePlanDO::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /** T64：取该类型最近的方案（按 update_time 倒序，用于历史会话列表）。 */
    default List<AiAdaptivePlanDO> selectRecentByKind(String kind, int limit) {
        return selectList(new LambdaQueryWrapperX<AiAdaptivePlanDO>()
                .eq(AiAdaptivePlanDO::getKind, kind)
                .orderByDesc(AiAdaptivePlanDO::getUpdateTime)
                .orderByDesc(AiAdaptivePlanDO::getId)
                .last("LIMIT " + Math.max(1, limit)));
    }

    /** 取会话中最近的同类方案（用于同一数据的追问/调整，只作提示词上下文，不作数据来源）。 */
    default AiAdaptivePlanDO selectLatestByConversationKind(Long conversationId, String kind) {
        List<AiAdaptivePlanDO> list = selectList(new LambdaQueryWrapperX<AiAdaptivePlanDO>()
                .eq(AiAdaptivePlanDO::getConversationId, conversationId)
                .eq(AiAdaptivePlanDO::getKind, kind)
                .eq(AiAdaptivePlanDO::getStatus, "OK")
                .isNotNull(AiAdaptivePlanDO::getPresentationJson)
                .orderByDesc(AiAdaptivePlanDO::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    default int deleteByConversationIds(Collection<Long> conversationIds) {
        if (CollUtil.isEmpty(conversationIds)) {
            return 0;
        }
        return delete(new LambdaQueryWrapperX<AiAdaptivePlanDO>()
                .in(AiAdaptivePlanDO::getConversationId, conversationIds));
    }

}
