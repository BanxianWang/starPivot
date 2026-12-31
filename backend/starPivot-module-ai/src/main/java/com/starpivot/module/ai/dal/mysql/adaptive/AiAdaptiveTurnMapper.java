package com.starpivot.module.ai.dal.mysql.adaptive;

import cn.hutool.core.collection.CollUtil;
import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.dal.dataobject.adaptive.AiAdaptiveTurnDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/**
 * T53 已校验数据集轮次快照 Mapper。
 */
@Mapper
public interface AiAdaptiveTurnMapper extends BaseMapperX<AiAdaptiveTurnDO> {

    default AiAdaptiveTurnDO selectByTurn(Long conversationId, Long turnId) {
        List<AiAdaptiveTurnDO> list = selectList(new LambdaQueryWrapperX<AiAdaptiveTurnDO>()
                .eq(AiAdaptiveTurnDO::getConversationId, conversationId)
                .eq(AiAdaptiveTurnDO::getTurnId, turnId)
                .orderByDesc(AiAdaptiveTurnDO::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    default int deleteByConversationIds(Collection<Long> conversationIds) {
        if (CollUtil.isEmpty(conversationIds)) {
            return 0;
        }
        return delete(new LambdaQueryWrapperX<AiAdaptiveTurnDO>()
                .in(AiAdaptiveTurnDO::getConversationId, conversationIds));
    }

}
