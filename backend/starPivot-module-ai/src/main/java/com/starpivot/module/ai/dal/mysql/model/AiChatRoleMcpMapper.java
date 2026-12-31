package com.starpivot.module.ai.dal.mysql.model;

import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.dal.dataobject.model.AiChatRoleMcpDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/**
 * AI 角色与 MCP 客户端关联 Mapper
 */
@Mapper
public interface AiChatRoleMcpMapper extends BaseMapperX<AiChatRoleMcpDO> {

    default List<AiChatRoleMcpDO> selectListByRoleId(Long roleId) {
        return selectList(new LambdaQueryWrapperX<AiChatRoleMcpDO>()
                .eq(AiChatRoleMcpDO::getRoleId, roleId)
                .orderByAsc(AiChatRoleMcpDO::getSort)
                .orderByAsc(AiChatRoleMcpDO::getId));
    }

    default List<AiChatRoleMcpDO> selectListByRoleIds(Collection<Long> roleIds) {
        return selectList(new LambdaQueryWrapperX<AiChatRoleMcpDO>()
                .in(AiChatRoleMcpDO::getRoleId, roleIds));
    }

    default List<AiChatRoleMcpDO> selectListByMcpClientId(Long mcpClientId) {
        return selectList(new LambdaQueryWrapperX<AiChatRoleMcpDO>()
                .eq(AiChatRoleMcpDO::getMcpClientId, mcpClientId));
    }

    default void deleteByRoleId(Long roleId) {
        delete(new LambdaQueryWrapperX<AiChatRoleMcpDO>()
                .eq(AiChatRoleMcpDO::getRoleId, roleId));
    }

    default void deleteByMcpClientId(Long mcpClientId) {
        delete(new LambdaQueryWrapperX<AiChatRoleMcpDO>()
                .eq(AiChatRoleMcpDO::getMcpClientId, mcpClientId));
    }

}
