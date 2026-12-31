package com.starpivot.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 项目的启动类
 *
 *
 * @author 星枢
 */
@SuppressWarnings("SpringComponentScan") // 忽略 IDEA 无法识别 ${starpivot.info.base-package}
@SpringBootApplication(scanBasePackages = {"${starpivot.info.base-package}.server", "${starpivot.info.base-package}.module"})
public class StarPivotServerApplication {

    public static void main(String[] args) {


        SpringApplication.run(StarPivotServerApplication.class, args);
//        new SpringApplicationBuilder(StarPivotServerApplication.class)
//                .applicationStartup(new BufferingApplicationStartup(20480))
//                .run(args);

    }

}
