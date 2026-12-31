package com.starpivot.module.ai.service.mcp;

import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.module.ai.controller.admin.model.vo.mcpclient.*;
import com.starpivot.module.ai.dal.dataobject.model.AiMcpClientDO;
import org.springframework.ai.tool.ToolCallback;

import java.util.Collection;
import java.util.List;

/**
 * AI MCP 客户端 Service 接口
 *
 * 说明：启用/停用/测试都会真的建连或断连，所以这些方法**不加事务**，
 * 避免把网络等待和子进程启停关在数据库事务里。
 */
public interface AiMcpClientService {

    /** 创建（默认未启用、未测试） */
    Long createMcpClient(AiMcpClientSaveReqVO createReqVO);

    /** 修改；若原本已启用，会按新配置重连，重连失败则自动停用并报错 */
    void updateMcpClient(AiMcpClientSaveReqVO updateReqVO);

    /** 删除；启用中或仍被角色引用时拒绝 */
    void deleteMcpClient(Long id);

    AiMcpClientDO getMcpClient(Long id);

    PageResult<AiMcpClientDO> getMcpClientPage(AiMcpClientPageReqVO pageReqVO);

    /** 下拉用：只返回已启用项 */
    List<AiMcpClientDO> getEnabledMcpClientList();

    /** 测试已保存的配置，并回写测试结果 */
    AiMcpClientTestRespVO testMcpClient(Long id);

    /** 测试尚未保存的配置（表单里"测试连接"按钮） */
    AiMcpClientTestRespVO testMcpClientConfig(String configJson);

    /** 启用：先测通，再建连（FR-35） */
    void enableMcpClient(Long id);

    /** 停用：排空在途调用后再断开（FR-36） */
    void disableMcpClient(Long id);

    /** 读工具清单：已连接读实时，未连接读快照 */
    List<AiMcpClientToolRespVO> getMcpClientTools(Long id);

    /** 重新拉取并保存工具快照 */
    List<AiMcpClientToolRespVO> refreshMcpClientTools(Long id);

    /** 批量导入 mcpServers JSON，全部按未启用落库 */
    int importMcpClients(AiMcpClientImportReqVO importReqVO);

    /** 该连接被哪些角色引用 */
    List<AiMcpClientRoleRespVO> getMcpClientRoles(Long id);

    /** 覆盖式绑定角色（FR-38：只有已启用项才能绑） */
    void assignMcpClientRoles(AiMcpClientAssignRolesReqVO reqVO);

    /** 按 MCP 客户端编号取工具回调，供角色装配（FR-30） */
    List<ToolCallback> getToolCallbacksByMcpClientIds(Collection<Long> ids);

    /** 过渡用：按连接名取工具回调（老数据只有 mcp_client_names 逗号串时） */
    List<ToolCallback> getToolCallbacksByMcpClientNames(Collection<String> names);

    /** 某个角色挂了哪些 MCP 客户端 */
    List<Long> getMcpClientIdsByRoleId(Long roleId);

    /** 按连接名换编号（兼容老前端只传名字） */
    List<Long> getMcpClientIdsByNames(Collection<String> names);

    /** 覆盖式保存某个角色的 MCP 客户端绑定 */
    void saveRoleMcpClients(Long roleId, List<Long> mcpClientIds);

    /** 角色删除/改绑时清理关联 */
    void deleteMcpClientsByRoleId(Long roleId);

    /** 启动时异步加载全部已启用项（FR-39） */
    void loadEnabledClients();

}
