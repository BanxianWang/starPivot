package com.starpivot.module.ai.service.mcp;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.common.util.object.BeanUtils;
import com.starpivot.framework.tenant.core.util.TenantUtils;
import com.starpivot.module.ai.controller.admin.model.vo.mcpclient.*;
import com.starpivot.module.ai.dal.dataobject.model.AiChatRoleDO;
import com.starpivot.module.ai.dal.dataobject.model.AiChatRoleMcpDO;
import com.starpivot.module.ai.dal.dataobject.model.AiMcpClientDO;
import com.starpivot.module.ai.dal.mysql.model.AiChatRoleMapper;
import com.starpivot.module.ai.dal.mysql.model.AiChatRoleMcpMapper;
import com.starpivot.module.ai.dal.mysql.model.AiMcpClientMapper;
import com.starpivot.module.ai.enums.McpClientStatusEnum;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static com.starpivot.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.starpivot.module.ai.enums.ErrorCodeConstants.*;

/**
 * AI MCP 客户端 Service 实现类
 */
@Slf4j
@Service
@Validated
public class AiMcpClientServiceImpl implements AiMcpClientService {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 停用排空上限：需求 FR-36 定 30 秒 */
    private static final long DRAIN_TIMEOUT_MS = 30_000L;

    @Resource
    private AiMcpClientMapper mcpClientMapper;

    @Resource
    private AiChatRoleMcpMapper roleMcpMapper;

    @Resource
    private AiChatRoleMapper chatRoleMapper;

    @Resource
    private McpClientManager clientManager;

    @Resource
    private McpClientAuditLogger auditLogger;

    // ==================== 增删改查 ====================

    @Override
    public Long createMcpClient(AiMcpClientSaveReqVO createReqVO) {
        McpServerConfig config = parseAndValidate(createReqVO.getConfigJson(), createReqVO.getName());
        validateNameUnique(null, config.getName());
        AiMcpClientDO client = BeanUtils.toBean(createReqVO, AiMcpClientDO.class);
        fillDerived(client, config);
        client.setName(config.getName());
        if (client.getDisplayName() == null || client.getDisplayName().trim().isEmpty()) {
            client.setDisplayName(config.getName());
        }
        client.setEnabled(false);
        client.setStatus(McpClientStatusEnum.UNTESTED.getStatus());
        client.setToolCount(0);
        mcpClientMapper.insert(client);
        auditLogger.record("创建", client.getId(),
                "创建 MCP 客户端 " + client.getName() + "（" + client.getTransport() + " " + client.getTarget() + "）");
        return client.getId();
    }

    @Override
    public void updateMcpClient(AiMcpClientSaveReqVO updateReqVO) {
        AiMcpClientDO old = validateExists(updateReqVO.getId());
        McpServerConfig config = parseAndValidate(updateReqVO.getConfigJson(), updateReqVO.getName());
        validateNameUnique(updateReqVO.getId(), config.getName());

        AiMcpClientDO updateObj = BeanUtils.toBean(updateReqVO, AiMcpClientDO.class);
        updateObj.setName(config.getName());
        fillDerived(updateObj, config);
        if (updateObj.getDisplayName() == null || updateObj.getDisplayName().trim().isEmpty()) {
            updateObj.setDisplayName(config.getName());
        }
        mcpClientMapper.updateById(updateObj);
        auditLogger.record("修改", updateReqVO.getId(),
                "修改 MCP 客户端 " + config.getName() + "（" + updateObj.getTransport() + " " + updateObj.getTarget() + "）");

        // 原本启用：按新配置重连，连不上就自动停用，避免"界面显示启用、实际是坏的"
        if (Boolean.TRUE.equals(old.getEnabled())) {
            try {
                AiMcpClientDO latest = mcpClientMapper.selectById(updateReqVO.getId());
                McpClientManager.ConnectionResult result = clientManager.connect(updateReqVO.getId(),
                        parseConfig(latest));
                applyConnected(latest, result);
                mcpClientMapper.updateById(latest);
            } catch (Throwable e) {
                disableAfterFailure(updateReqVO.getId(), e);
                throw exception(MCP_CLIENT_ENABLE_FAIL, McpClientManager.classify(e) + "（已自动停用）");
            }
        }
    }

    @Override
    public void deleteMcpClient(Long id) {
        AiMcpClientDO client = validateExists(id);
        if (Boolean.TRUE.equals(client.getEnabled())) {
            throw exception(MCP_CLIENT_ENABLED_CANNOT_DELETE);
        }
        List<AiChatRoleMcpDO> links = roleMcpMapper.selectListByMcpClientId(id);
        if (links != null && !links.isEmpty()) {
            throw exception(MCP_CLIENT_IN_USE, roleNames(links.stream().map(AiChatRoleMcpDO::getRoleId).toList()));
        }
        mcpClientMapper.deleteById(id);
        auditLogger.record("删除", id, "删除 MCP 客户端 " + client.getName());
    }

    @Override
    public AiMcpClientDO getMcpClient(Long id) {
        return validateExists(id);
    }

    @Override
    public PageResult<AiMcpClientDO> getMcpClientPage(AiMcpClientPageReqVO pageReqVO) {
        return mcpClientMapper.selectPage(pageReqVO);
    }

    @Override
    public List<AiMcpClientDO> getEnabledMcpClientList() {
        return mcpClientMapper.selectListByEnabled(true);
    }

    // ==================== 测试 ====================

    @Override
    public AiMcpClientTestRespVO testMcpClient(Long id) {
        AiMcpClientDO client = validateExists(id);
        McpServerConfig config = parseConfig(client);
        McpClientManager.ConnectionResult result = clientManager.test(config);

        AiMcpClientDO updateObj = new AiMcpClientDO();
        updateObj.setId(id);
        updateObj.setLastTestTime(LocalDateTime.now());
        updateObj.setLastTestCostMs((int) result.costMs());
        updateObj.setLastError(result.ok() ? null : truncate(result.error(), 2000));
        if (Boolean.TRUE.equals(client.getEnabled())) {
            // 启用中的连接测不通：标 DEGRADED，但不断开——可能只是临时抖动
            updateObj.setStatus(result.ok() ? McpClientStatusEnum.OK.getStatus() : McpClientStatusEnum.DEGRADED.getStatus());
        } else {
            updateObj.setStatus(result.ok() ? McpClientStatusEnum.OK.getStatus() : McpClientStatusEnum.FAILED.getStatus());
            if (result.ok()) {
                updateObj.setToolCount(result.toolCount());
                updateObj.setToolSnapshotJson(writeTools(result.tools()));
                updateObj.setToolSnapshotTime(LocalDateTime.now());
            }
        }
        mcpClientMapper.updateById(updateObj);
        if (result.ok()) {
            // updateById 会忽略 null 字段，成功时必须显式清空上一次的失败原因，否则页面一直显示旧错误
            clearLastError(id);
        }
        auditLogger.record("测试连接", id,
                "测试 MCP 客户端 " + client.getName() + "：" + (result.ok() ? "成功" : "失败（" + truncate(result.error(), 200) + "）")
                        + "，耗时 " + result.costMs() + "ms，工具 " + result.toolCount() + " 个");
        return toTestResp(result);
    }

    @Override
    public AiMcpClientTestRespVO testMcpClientConfig(String configJson) {
        McpServerConfig config = parseAndValidate(configJson, null);
        return toTestResp(clientManager.test(config));
    }

    // ==================== 启停 ====================

    @Override
    public void enableMcpClient(Long id) {
        AiMcpClientDO client = validateExists(id);
        McpServerConfig config = parseConfig(client);
        try {
            McpClientManager.ConnectionResult result = clientManager.connect(id, config);
            applyConnected(client, result);
            mcpClientMapper.updateById(client);
            clearLastError(id);
            auditLogger.record("启用", id,
                    "启用 MCP 客户端 " + client.getName() + "，工具 " + client.getToolCount() + " 个");
        } catch (Throwable e) {
            disableAfterFailure(id, e);
            throw exception(MCP_CLIENT_ENABLE_FAIL, McpClientManager.classify(e) + "：" + firstLine(e));
        }
    }

    @Override
    public void disableMcpClient(Long id) {
        validateExists(id);
        AiMcpClientDO draining = new AiMcpClientDO();
        draining.setId(id);
        draining.setStatus(McpClientStatusEnum.DRAINING.getStatus());
        mcpClientMapper.updateById(draining);

        boolean drained = clientManager.disconnect(id, DRAIN_TIMEOUT_MS);

        AiMcpClientDO updateObj = new AiMcpClientDO();
        updateObj.setId(id);
        updateObj.setEnabled(false);
        updateObj.setStatus(McpClientStatusEnum.UNTESTED.getStatus());
        if (!drained) {
            updateObj.setLastError("停用时有在途调用未在 30 秒内结束，已强制断开");
        }
        mcpClientMapper.updateById(updateObj);
        if (drained) {
            clearLastError(id);
        }
        auditLogger.record("停用", id, "停用 MCP 客户端" + (drained ? "（在途调用已排空）" : "（排空超时，已强制断开）"));
    }

    // ==================== 工具 ====================

    @Override
    public List<AiMcpClientToolRespVO> getMcpClientTools(Long id) {
        AiMcpClientDO client = validateExists(id);
        if (clientManager.isConnected(id)) {
            try {
                return clientManager.call(id, c -> toToolVOs(clientManager.listTools(c)));
            } catch (Throwable e) {
                log.warn("[getMcpClientTools][id({}) 实时读取失败，回退快照]", id, e);
            }
        }
        return readSnapshot(client.getToolSnapshotJson());
    }

    @Override
    public List<AiMcpClientToolRespVO> refreshMcpClientTools(Long id) {
        AiMcpClientDO client = validateExists(id);
        McpServerConfig config = parseConfig(client);
        McpClientManager.ConnectionResult result = clientManager.test(config);
        if (!result.ok()) {
            throw exception(MCP_CLIENT_TEST_FAIL, McpClientManager.classify(
                    new IllegalStateException(result.error())));
        }
        List<AiMcpClientToolRespVO> tools = toToolVOs(result.tools());
        AiMcpClientDO updateObj = new AiMcpClientDO();
        updateObj.setId(id);
        updateObj.setToolCount(tools.size());
        updateObj.setToolSnapshotJson(writeTools(result.tools()));
        updateObj.setToolSnapshotTime(LocalDateTime.now());
        updateObj.setLastTestTime(LocalDateTime.now());
        updateObj.setLastTestCostMs((int) result.costMs());
        updateObj.setLastError(null);
        mcpClientMapper.updateById(updateObj);
        auditLogger.record("刷新工具清单", id, "刷新 MCP 客户端工具清单，共 " + tools.size() + " 个");
        return tools;
    }

    // ==================== 导入与角色 ====================

    @Override
    public int importMcpClients(AiMcpClientImportReqVO importReqVO) {
        List<McpServerConfig> configs = McpServerConfig.parse(importReqVO.getConfigJson());
        boolean overwrite = Boolean.TRUE.equals(importReqVO.getOverwrite());
        int changed = 0;
        for (McpServerConfig config : configs) {
            List<String> errors = config.validate();
            if (!errors.isEmpty()) {
                throw exception(MCP_CLIENT_CONFIG_INVALID, String.join("；", errors));
            }
            AiMcpClientDO exists = mcpClientMapper.selectByName(config.getName());
            if (exists != null && !overwrite) {
                continue;
            }
            String prettyJson = pretty(config);
            if (exists != null) {
                if (Boolean.TRUE.equals(exists.getEnabled())) {
                    // 已启用的不在这里动，避免绕过"启用必须测通"的约束
                    continue;
                }
                AiMcpClientDO updateObj = new AiMcpClientDO();
                updateObj.setId(exists.getId());
                updateObj.setConfigJson(prettyJson);
                fillDerived(updateObj, config);
                mcpClientMapper.updateById(updateObj);
            } else {
                AiMcpClientDO client = new AiMcpClientDO();
                client.setName(config.getName());
                client.setDisplayName(config.getName());
                client.setConfigJson(prettyJson);
                fillDerived(client, config);
                client.setEnabled(false);
                client.setStatus(McpClientStatusEnum.UNTESTED.getStatus());
                client.setToolCount(0);
                client.setSort(99);
                mcpClientMapper.insert(client);
            }
            changed++;
        }
        auditLogger.record("批量导入", 0L, "批量导入 MCP 配置：" + configs.size() + " 个，新增或更新 " + changed + " 个");
        return changed;
    }

    @Override
    public List<AiMcpClientRoleRespVO> getMcpClientRoles(Long id) {
        validateExists(id);
        List<AiChatRoleMcpDO> links = roleMcpMapper.selectListByMcpClientId(id);
        if (links == null || links.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> roleIds = links.stream().map(AiChatRoleMcpDO::getRoleId).toList();
        List<AiChatRoleDO> roles = chatRoleMapper.selectBatchIds(roleIds);
        List<AiMcpClientRoleRespVO> result = new ArrayList<>();
        for (AiChatRoleDO role : roles) {
            AiMcpClientRoleRespVO vo = new AiMcpClientRoleRespVO();
            vo.setId(role.getId());
            vo.setName(role.getName());
            vo.setPublicStatus(role.getPublicStatus());
            result.add(vo);
        }
        return result;
    }

    @Override
    public void assignMcpClientRoles(AiMcpClientAssignRolesReqVO reqVO) {
        AiMcpClientDO client = validateExists(reqVO.getId());
        Set<Long> roleIds = new LinkedHashSet<>(reqVO.getRoleIds() == null ? Collections.emptyList() : reqVO.getRoleIds());
        roleIds.remove(null);
        if (!roleIds.isEmpty()) {
            if (!Boolean.TRUE.equals(client.getEnabled())) {
                throw exception(MCP_CLIENT_DISABLED, client.getName());
            }
            List<AiChatRoleDO> roles = chatRoleMapper.selectBatchIds(roleIds);
            if (roles.size() != roleIds.size()) {
                throw exception(MCP_CLIENT_CONFIG_INVALID, "存在不存在的角色编号");
            }
        }
        roleMcpMapper.deleteByMcpClientId(reqVO.getId());
        int sort = 0;
        for (Long roleId : roleIds) {
            AiChatRoleMcpDO link = new AiChatRoleMcpDO();
            link.setRoleId(roleId);
            link.setMcpClientId(reqVO.getId());
            link.setSort(sort++);
            roleMcpMapper.insert(link);
        }
        auditLogger.record("绑定角色", reqVO.getId(),
                "设置 MCP 客户端 " + client.getName() + " 的角色：" + (roleIds.isEmpty() ? "（清空）" : roleIds));
    }

    @Override
    public List<ToolCallback> getToolCallbacksByMcpClientIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<ToolCallback> result = new ArrayList<>();
        for (Long id : new HashSet<>(ids)) {
            List<ToolCallback> callbacks = clientManager.toolCallbacks(id);
            if (callbacks.isEmpty()) {
                log.warn("[getToolCallbacksByMcpClientIds][id({}) 未连接，跳过]", id);
                continue;
            }
            result.addAll(callbacks);
        }
        return result;
    }

    @Override
    public List<ToolCallback> getToolCallbacksByMcpClientNames(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> ids = new ArrayList<>();
        for (String name : names) {
            if (name == null || name.trim().isEmpty()) {
                continue;
            }
            AiMcpClientDO client = mcpClientMapper.selectByName(name.trim());
            if (client != null && Boolean.TRUE.equals(client.getEnabled())) {
                ids.add(client.getId());
            }
        }
        return getToolCallbacksByMcpClientIds(ids);
    }

    @Override
    public List<Long> getMcpClientIdsByRoleId(Long roleId) {
        List<AiChatRoleMcpDO> links = roleMcpMapper.selectListByRoleId(roleId);
        if (links == null || links.isEmpty()) {
            return Collections.emptyList();
        }
        return links.stream().map(AiChatRoleMcpDO::getMcpClientId).toList();
    }

    @Override
    public List<Long> getMcpClientIdsByNames(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> ids = new ArrayList<>();
        for (String name : names) {
            if (name == null || name.trim().isEmpty()) {
                continue;
            }
            AiMcpClientDO client = mcpClientMapper.selectByName(name.trim());
            if (client != null) {
                ids.add(client.getId());
            }
        }
        return ids;
    }

    @Override
    public void saveRoleMcpClients(Long roleId, List<Long> mcpClientIds) {
        roleMcpMapper.deleteByRoleId(roleId);
        if (mcpClientIds == null || mcpClientIds.isEmpty()) {
            return;
        }
        int sort = 0;
        for (Long mcpClientId : new LinkedHashSet<>(mcpClientIds)) {
            if (mcpClientId == null) {
                continue;
            }
            AiMcpClientDO client = mcpClientMapper.selectById(mcpClientId);
            if (client == null) {
                throw exception(MCP_CLIENT_NOT_EXISTS);
            }
            if (!Boolean.TRUE.equals(client.getEnabled())) {
                throw exception(MCP_CLIENT_DISABLED, client.getName());
            }
            AiChatRoleMcpDO link = new AiChatRoleMcpDO();
            link.setRoleId(roleId);
            link.setMcpClientId(mcpClientId);
            link.setSort(sort++);
            roleMcpMapper.insert(link);
        }
    }

    @Override
    public void deleteMcpClientsByRoleId(Long roleId) {
        roleMcpMapper.deleteByRoleId(roleId);
    }

    @Override
    public void loadEnabledClients() {
        // 启动阶段没有租户上下文，必须忽略租户过滤，否则会抛 TenantContextHolder 为空
        List<AiMcpClientDO> clients = TenantUtils.executeIgnore(() -> mcpClientMapper.selectListByEnabled(true));
        if (clients == null || clients.isEmpty()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            for (AiMcpClientDO client : clients) {
                try {
                    McpClientManager.ConnectionResult result = clientManager.connect(client.getId(),
                            parseConfig(client));
                    AiMcpClientDO updateObj = new AiMcpClientDO();
                    updateObj.setId(client.getId());
                    updateObj.setStatus(McpClientStatusEnum.OK.getStatus());
                    updateObj.setToolCount(result.toolCount());
                    updateObj.setToolSnapshotJson(writeTools(result.tools()));
                    updateObj.setToolSnapshotTime(LocalDateTime.now());
                    updateObj.setLastError(null);
                    TenantUtils.executeIgnore(() -> mcpClientMapper.updateById(updateObj));
                    TenantUtils.executeIgnore(() -> clearLastError(client.getId()));
                    log.info("[loadEnabledClients][{} 加载成功，工具 {} 个]", client.getName(), result.toolCount());
                } catch (Throwable e) {
                    // 单条失败只标记异常，不影响应用启动（FR-39）
                    AiMcpClientDO updateObj = new AiMcpClientDO();
                    updateObj.setId(client.getId());
                    updateObj.setStatus(McpClientStatusEnum.FAILED.getStatus());
                    updateObj.setLastError(truncate(McpClientManager.describe(e), 2000));
                    TenantUtils.executeIgnore(() -> mcpClientMapper.updateById(updateObj));
                    log.warn("[loadEnabledClients][{} 加载失败]", client.getName(), e);
                }
            }
        }).exceptionally(e -> {
            log.warn("[loadEnabledClients][异步加载异常]", e);
            return null;
        });
    }

    // ==================== 内部 ====================

    private AiMcpClientDO validateExists(Long id) {
        AiMcpClientDO client = mcpClientMapper.selectById(id);
        if (client == null) {
            throw exception(MCP_CLIENT_NOT_EXISTS);
        }
        return client;
    }

    private void validateNameUnique(Long id, String name) {
        AiMcpClientDO exists = mcpClientMapper.selectByName(name);
        if (exists != null && !exists.getId().equals(id)) {
            throw exception(MCP_CLIENT_NAME_DUPLICATE, name);
        }
    }

    private McpServerConfig parseAndValidate(String configJson, String expectedName) {
        McpServerConfig config;
        try {
            List<McpServerConfig> configs = McpServerConfig.parse(configJson);
            if (configs.size() != 1) {
                throw new IllegalArgumentException("一个客户端只填一个 server，当前有 " + configs.size() + " 个");
            }
            config = configs.get(0);
        } catch (IllegalArgumentException e) {
            throw exception(MCP_CLIENT_CONFIG_INVALID, e.getMessage());
        }
        if (expectedName != null && !expectedName.trim().isEmpty()) {
            config.setName(expectedName.trim());
        }
        List<String> errors = config.validate();
        if (!errors.isEmpty()) {
            throw exception(MCP_CLIENT_CONFIG_INVALID, String.join("；", errors));
        }
        return config;
    }

    private McpServerConfig parseConfig(AiMcpClientDO client) {
        try {
            List<McpServerConfig> configs = McpServerConfig.parse(client.getConfigJson());
            McpServerConfig config = configs.get(0);
            config.setName(client.getName());
            config.validate();
            return config;
        } catch (RuntimeException e) {
            throw exception(MCP_CLIENT_CONFIG_INVALID, e.getMessage());
        }
    }

    /**
     * 显式把 last_error 置空。
     * <p>MyBatis-Plus 的 updateById 默认忽略 null 字段，直接 setLastError(null) 不会写库，
     * 页面上会一直挂着上一次的失败原因。这里用 UpdateWrapper 强制 set null。
     */
    private void clearLastError(Long id) {
        mcpClientMapper.update(null, new LambdaUpdateWrapper<AiMcpClientDO>()
                .eq(AiMcpClientDO::getId, id)
                .set(AiMcpClientDO::getLastError, null));
    }

    private String firstLine(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
        msg = msg.replace("\r", " ").replace("\n", " ").trim();
        return msg.length() > 300 ? msg.substring(0, 300) + "…" : msg;
    }

    private void fillDerived(AiMcpClientDO client, McpServerConfig config) {
        client.setTransport(config.deriveTransport());
        client.setTarget(config.deriveTarget());
    }

    private void applyConnected(AiMcpClientDO client, McpClientManager.ConnectionResult result) {
        client.setEnabled(true);
        client.setStatus(McpClientStatusEnum.OK.getStatus());
        client.setToolCount(result.toolCount());
        client.setToolSnapshotJson(writeTools(result.tools()));
        client.setToolSnapshotTime(LocalDateTime.now());
        client.setLastTestTime(LocalDateTime.now());
        client.setLastTestCostMs((int) result.costMs());
        client.setLastError(null);
    }

    private void disableAfterFailure(Long id, Throwable e) {
        clientManager.disconnect(id, 0);
        AiMcpClientDO updateObj = new AiMcpClientDO();
        updateObj.setId(id);
        updateObj.setEnabled(false);
        updateObj.setStatus(McpClientStatusEnum.FAILED.getStatus());
        updateObj.setLastError(truncate(McpClientManager.describe(e), 2000));
        mcpClientMapper.updateById(updateObj);
    }

    private AiMcpClientTestRespVO toTestResp(McpClientManager.ConnectionResult result) {
        AiMcpClientTestRespVO vo = new AiMcpClientTestRespVO();
        vo.setOk(result.ok());
        vo.setCostMs(result.costMs());
        vo.setToolCount(result.toolCount());
        vo.setErrorType(result.errorType());
        vo.setError(result.error());
        vo.setTools(toToolVOs(result.tools()));
        return vo;
    }

    private List<AiMcpClientToolRespVO> toToolVOs(List<McpClientManager.ToolItem> items) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        List<AiMcpClientToolRespVO> result = new ArrayList<>(items.size());
        for (McpClientManager.ToolItem item : items) {
            AiMcpClientToolRespVO vo = new AiMcpClientToolRespVO();
            vo.setName(item.name());
            vo.setTitle(item.title());
            vo.setDescription(item.description());
            vo.setInputSchema(item.inputSchema());
            result.add(vo);
        }
        return result;
    }

    private String writeTools(List<McpClientManager.ToolItem> items) {
        try {
            return JSON.writeValueAsString(items == null ? Collections.emptyList() : items);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<AiMcpClientToolRespVO> readSnapshot(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            List<McpClientManager.ToolItem> items = JSON.readValue(json,
                    new TypeReference<List<McpClientManager.ToolItem>>() {
                    });
            return toToolVOs(items);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private String pretty(McpServerConfig config) {
        try {
            return JSON.writeValueAsString(java.util.Map.of("mcpServers",
                    java.util.Map.of(config.getName(), config)));
        } catch (Exception e) {
            return "{}";
        }
    }

    private String roleNames(Collection<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return "";
        }
        List<AiChatRoleDO> roles = chatRoleMapper.selectBatchIds(roleIds);
        return roles.stream().map(AiChatRoleDO::getName).reduce((a, b) -> a + "、" + b).orElse("");
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

}
