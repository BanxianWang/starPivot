package com.starpivot.module.infra.dal.mysql.db;

import com.starpivot.framework.mybatis.core.mapper.BaseMapperX;
import com.starpivot.module.infra.dal.dataobject.db.DataSourceConfigDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 数据源配置 Mapper
 *
 * @author 星枢
 */
@Mapper
public interface DataSourceConfigMapper extends BaseMapperX<DataSourceConfigDO> {
}
