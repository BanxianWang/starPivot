package com.starpivot.module.infra.framework.web.config;

import com.starpivot.framework.swagger.config.StarPivotSwaggerAutoConfiguration;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * infra 模块的 web 组件的 Configuration
 *
 * @author 星枢
 */
@Configuration(proxyBeanMethods = false)
public class InfraWebConfiguration {

    /**
     * infra 模块的 API 分组
     */
    @Bean
    public GroupedOpenApi infraGroupedOpenApi() {
        return StarPivotSwaggerAutoConfiguration.buildGroupedOpenApi("infra");
    }

}
