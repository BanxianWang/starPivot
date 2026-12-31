package com.starpivot.module.ai.service.mcp;

import com.starpivot.framework.common.biz.system.logger.dto.OperateLogCreateReqDTO;
import com.starpivot.framework.common.enums.UserTypeEnum;
import com.starpivot.framework.common.util.json.JsonUtils;
import com.starpivot.framework.common.util.servlet.ServletUtils;
import com.starpivot.framework.security.core.util.SecurityFrameworkUtils;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * MCP 客户端管理操作的审计留痕。
 *
 * <p>需求 FR-34：新增、修改、删除、启用、停用、测试连接、批量导入、角色绑定都要留下操作记录，
 * 记录内容包括谁在什么时候对哪个客户端做了什么、结果如何。
 *
 * <p>审计写入失败不影响业务本身（工具调用的可用性优先于留痕），但会打 WARN 日志。
 */
@Slf4j
@Component
public class McpClientAuditLogger {

    private static final String TYPE = "MCP 客户端";

    @Resource
    private com.starpivot.module.system.api.logger.OperateLogApi operateLogApi;

    public void record(String action, Long bizId, String content) {
        record(action, bizId, content, null);
    }

    public void record(String action, Long bizId, String content, Object extra) {
        try {
            OperateLogCreateReqDTO reqDTO = new OperateLogCreateReqDTO();
            Long userId = SecurityFrameworkUtils.getLoginUserId();
            reqDTO.setUserId(userId != null ? userId : 0L);
            reqDTO.setUserType(UserTypeEnum.ADMIN.getValue());
            reqDTO.setType(TYPE);
            reqDTO.setSubType(action);
            reqDTO.setBizId(bizId != null ? bizId : 0L);
            reqDTO.setAction(content);
            reqDTO.setExtra(extra != null ? JsonUtils.toJsonString(extra) : null);

            HttpServletRequest request = ServletUtils.getRequest();
            if (request != null) {
                reqDTO.setRequestMethod(request.getMethod());
                reqDTO.setRequestUrl(request.getRequestURI());
                reqDTO.setUserIp(ServletUtils.getClientIP(request));
                reqDTO.setUserAgent(ServletUtils.getUserAgent(request));
            } else {
                reqDTO.setRequestMethod("-");
                reqDTO.setRequestUrl("-");
                reqDTO.setUserIp("-");
                reqDTO.setUserAgent("-");
            }
            operateLogApi.createOperateLog(reqDTO);
        } catch (Exception e) {
            log.warn("[record][审计写入失败 action({}) bizId({})]", action, bizId, e);
        }
    }

}
