package com.starpivot.module.ai.dal.mysql.model;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.starpivot.module.ai.controller.admin.model.vo.mcpclient.AiMcpClientPageReqVO;
import com.starpivot.module.ai.dal.dataobject.model.AiMcpClientDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * AI MCP 客户端 Mapper
 */
@Mapper
public interface AiMcpClientMapper extends BaseMapperX<AiMcpClientDO> {

    default PageResult<AiMcpClientDO> selectPage(AiMcpClientPageReqVO reqVO) {
        return selectPage(reqVO, new LambdaQueryWrapperX<AiMcpClientDO>()
                .likeIfPresent(AiMcpClientDO::getName, reqVO.getName())
                .likeIfPresent(AiMcpClientDO::getDisplayName, reqVO.getDisplayName())
                .eqIfPresent(AiMcpClientDO::getTransport, reqVO.getTransport())
                .eqIfPresent(AiMcpClientDO::getStatus, reqVO.getStatus())
                .eqIfPresent(AiMcpClientDO::getEnabled, reqVO.getEnabled())
                .orderByAsc(AiMcpClientDO::getSort)
                .orderByAsc(AiMcpClientDO::getId));
    }

    default AiMcpClientDO selectByName(String name) {
        return selectOne(new LambdaQueryWrapperX<AiMcpClientDO>()
                .eq(AiMcpClientDO::getName, name));
    }

    /**
     * 下拉与运行时都只认「已启用」的项
     */
    default List<AiMcpClientDO> selectListByEnabled(Boolean enabled) {
        return selectList(new LambdaQueryWrapperX<AiMcpClientDO>()
                .eq(AiMcpClientDO::getEnabled, enabled)
                .orderByAsc(AiMcpClientDO::getSort)
                .orderByAsc(AiMcpClientDO::getId));
    }

    default List<AiMcpClientDO> selectListByIds(List<Long> ids) {
        return selectByIds(ids);
    }

}
