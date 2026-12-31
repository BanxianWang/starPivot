package com.starpivot.framework.common.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 文档地址
 *
 * @author 星枢
 */
@Getter
@AllArgsConstructor
public enum DocumentEnum {

    REDIS_INSTALL("https://gitee.com/zhijiantianya/starPivot/issues/I4VCSJ", "Redis 安装文档"),
    TENANT("https://doc.example.com", "SaaS 多租户文档");

    private final String url;
    private final String memo;

}
