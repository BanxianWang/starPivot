package com.starpivot.module.infra.framework.file.config;

import com.starpivot.module.infra.framework.file.core.client.FileClientFactory;
import com.starpivot.module.infra.framework.file.core.client.FileClientFactoryImpl;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 文件配置类
 *
 * @author 星枢
 */
@Configuration(proxyBeanMethods = false)
public class StarPivotFileAutoConfiguration {

    @Bean
    public FileClientFactory fileClientFactory() {
        return new FileClientFactoryImpl();
    }

}
