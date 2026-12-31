package com.starpivot.module.ai.dal.mysql.focus;

import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.dal.dataobject.focus.AiEntityRuleDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 实体识别规则注册表 Mapper（T27 / FR-28）。
 */
@Mapper
public interface AiEntityRuleMapper extends BaseMapperX<AiEntityRuleDO> {

    default List<AiEntityRuleDO> selectEnabledOrdered() {
        return selectList(new LambdaQueryWrapperX<AiEntityRuleDO>()
                .eq(AiEntityRuleDO::getEnabled, Boolean.TRUE)
                .orderByAsc(AiEntityRuleDO::getPriorityNo)
                .orderByAsc(AiEntityRuleDO::getId));
    }

    default List<AiEntityRuleDO> selectRuleList(String entityType, Boolean enabled) {
        return selectList(new LambdaQueryWrapperX<AiEntityRuleDO>()
                .eqIfPresent(AiEntityRuleDO::getEntityType, entityType)
                .eqIfPresent(AiEntityRuleDO::getEnabled, enabled)
                .orderByAsc(AiEntityRuleDO::getPriorityNo)
                .orderByAsc(AiEntityRuleDO::getId));
    }

    default AiEntityRuleDO selectByRuleCode(String ruleCode) {
        List<AiEntityRuleDO> list = selectList(new LambdaQueryWrapperX<AiEntityRuleDO>()
                .eq(AiEntityRuleDO::getRuleCode, ruleCode)
                .orderByAsc(AiEntityRuleDO::getId));
        return list.isEmpty() ? null : list.get(0);
    }

}
