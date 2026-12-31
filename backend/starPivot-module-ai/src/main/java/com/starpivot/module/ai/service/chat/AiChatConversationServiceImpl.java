package com.starpivot.module.ai.service.chat;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Assert;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.ObjectUtil;
import com.starpivot.module.ai.enums.model.AiModelTypeEnum;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.common.util.object.BeanUtils;
import com.starpivot.module.ai.controller.admin.chat.vo.conversation.AiChatConversationCreateMyReqVO;
import com.starpivot.module.ai.controller.admin.chat.vo.conversation.AiChatConversationPageReqVO;
import com.starpivot.module.ai.controller.admin.chat.vo.conversation.AiChatConversationUpdateMyReqVO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatConversationDO;
import com.starpivot.module.ai.dal.dataobject.model.AiModelDO;
import com.starpivot.module.ai.dal.dataobject.model.AiChatRoleDO;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptivePlanMapper;
import com.starpivot.module.ai.dal.mysql.adaptive.AiAdaptiveTurnMapper;
import com.starpivot.module.ai.dal.mysql.chat.AiChatConversationMapper;
import com.starpivot.module.ai.dal.mysql.chat.AiChatMessageMapper;
import com.starpivot.module.ai.dal.mysql.focus.AiChatFocusMapper;
import com.starpivot.module.ai.service.knowledge.AiKnowledgeService;
import com.starpivot.module.ai.service.model.AiModelService;
import com.starpivot.module.ai.service.model.AiChatRoleService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

import static com.starpivot.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.starpivot.framework.common.util.collection.CollectionUtils.convertList;
import static com.starpivot.module.ai.enums.ErrorCodeConstants.CHAT_CONVERSATION_MODEL_ERROR;
import static com.starpivot.module.ai.enums.ErrorCodeConstants.CHAT_CONVERSATION_NOT_EXISTS;

/**
 * AI 聊天对话 Service 实现类
 *
 * @author fansili
 */
@Service
@Validated
@Slf4j
public class AiChatConversationServiceImpl implements AiChatConversationService {

    @Resource
    private AiChatConversationMapper chatConversationMapper;

    @Resource
    private AiModelService modalService;
    @Resource
    private AiChatRoleService chatRoleService;
    @Resource
    private AiKnowledgeService knowledgeService;
    @Resource
    private AiChatMessageMapper chatMessageMapper;
    @Resource
    private AiAdaptiveTurnMapper adaptiveTurnMapper;
    @Resource
    private AiAdaptivePlanMapper adaptivePlanMapper;
    @Resource
    private AiChatFocusMapper chatFocusMapper;

    @Override
    public Long createChatConversationMy(AiChatConversationCreateMyReqVO createReqVO, Long userId) {
        // 1.1 获得 AiChatRoleDO 聊天角色
        AiChatRoleDO role = createReqVO.getRoleId() != null ? chatRoleService.validateChatRole(createReqVO.getRoleId()) : null;
        // 1.2 获得 AiModelDO 聊天模型
        AiModelDO model;
        if (createReqVO.getModelId() != null) {
            // 显式选择的模型优先于角色默认模型，并由会话表 model_id/model 持久化
            model = modalService.validateModel(createReqVO.getModelId());
        } else if (role != null && role.getModelId() != null) {
            model = modalService.validateModel(role.getModelId());
        } else {
            model = modalService.getRequiredDefaultModel(AiModelTypeEnum.CHAT.getType());
        }
        Assert.notNull(model, "必须找到默认模型");
        validateChatModel(model);

        // 1.3 校验知识库
        if (Objects.nonNull(createReqVO.getKnowledgeId())) {
            knowledgeService.validateKnowledgeExists(createReqVO.getKnowledgeId());
        }

        // 2. 创建 AiChatConversationDO 聊天对话
        AiChatConversationDO conversation = new AiChatConversationDO().setUserId(userId).setPinned(false)
                .setModelId(model.getId()).setModel(model.getModel())
                .setTemperature(model.getTemperature()).setMaxTokens(model.getMaxTokens()).setMaxContexts(model.getMaxContexts());
        if (role != null) {
            conversation.setTitle(role.getName()).setRoleId(role.getId()).setSystemMessage(role.getSystemMessage());
        } else {
            conversation.setTitle(AiChatConversationDO.TITLE_DEFAULT);
        }
        chatConversationMapper.insert(conversation);
        return conversation.getId();
    }

    @Override
    public void updateChatConversationMy(AiChatConversationUpdateMyReqVO updateReqVO, Long userId) {
        // 1.1 校验对话是否存在
        AiChatConversationDO conversation = validateChatConversationExists(updateReqVO.getId());
        if (ObjUtil.notEqual(conversation.getUserId(), userId)) {
            throw exception(CHAT_CONVERSATION_NOT_EXISTS);
        }
        // 1.2 校验模型是否存在（修改模型的情况）
        AiModelDO model = null;
        if (updateReqVO.getModelId() != null) {
            model = modalService.validateModel(updateReqVO.getModelId());
        }

        // 1.3 校验知识库是否存在
        if (updateReqVO.getKnowledgeId() != null) {
            knowledgeService.validateKnowledgeExists(updateReqVO.getKnowledgeId());
        }

        // 2. 更新对话信息
        AiChatConversationDO updateObj = BeanUtils.toBean(updateReqVO, AiChatConversationDO.class);
        if (Boolean.TRUE.equals(updateReqVO.getPinned())) {
            updateObj.setPinnedTime(LocalDateTime.now());
        }
        if (model != null) {
            validateChatModel(model);
            updateObj.setModel(model.getModel());
            // 仅传 modelId 时同步模型默认参数，避免沿用旧模型的温度/Token/上下文设置
            if (updateReqVO.getTemperature() == null) {
                updateObj.setTemperature(model.getTemperature());
            }
            if (updateReqVO.getMaxTokens() == null) {
                updateObj.setMaxTokens(model.getMaxTokens());
            }
            if (updateReqVO.getMaxContexts() == null) {
                updateObj.setMaxContexts(model.getMaxContexts());
            }
        }
        chatConversationMapper.updateById(updateObj);
    }

    @Override
    public List<AiChatConversationDO> getChatConversationListByUserId(Long userId) {
        return chatConversationMapper.selectListByUserId(userId);
    }

    @Override
    public AiChatConversationDO getChatConversation(Long id) {
        return chatConversationMapper.selectById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteChatConversationMy(Long id, Long userId) {
        // 1. 校验对话是否存在
        AiChatConversationDO conversation = validateChatConversationExists(id);
        if (conversation == null || ObjUtil.notEqual(conversation.getUserId(), userId)) {
            throw exception(CHAT_CONVERSATION_NOT_EXISTS);
        }
        // 2. 执行删除
        deleteConversationData(List.of(id));
        chatConversationMapper.deleteById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteChatConversationByAdmin(Long id) {
        // 1. 校验对话是否存在
        AiChatConversationDO conversation = validateChatConversationExists(id);
        if (conversation == null) {
            throw exception(CHAT_CONVERSATION_NOT_EXISTS);
        }
        // 2. 执行删除
        deleteConversationData(List.of(id));
        chatConversationMapper.deleteById(id);
    }

    private void validateChatModel(AiModelDO model) {
        if (!AiModelTypeEnum.CHAT.getType().equals(model.getType())) {
            Assert.equals(model.getType(), AiModelTypeEnum.CHAT.getType(), "模型类型不正确：" + model);
        }
        if (ObjectUtil.isAllNotEmpty(model.getTemperature(), model.getMaxTokens(), model.getMaxContexts())) {
            return;
        }
        throw exception(CHAT_CONVERSATION_MODEL_ERROR);
    }

    public AiChatConversationDO validateChatConversationExists(Long id) {
        AiChatConversationDO conversation = chatConversationMapper.selectById(id);
        if (conversation == null) {
            throw exception(CHAT_CONVERSATION_NOT_EXISTS);
        }
        return conversation;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteChatConversationMyByUnpinned(Long userId) {
        List<AiChatConversationDO> list = chatConversationMapper.selectListByUserIdAndPinned(userId, false);
        if (CollUtil.isEmpty(list)) {
            return;
        }
        List<Long> conversationIds = convertList(list, AiChatConversationDO::getId);
        deleteConversationData(conversationIds);
        chatConversationMapper.deleteByIds(conversationIds);
    }

    @Override
    public PageResult<AiChatConversationDO> getChatConversationPage(AiChatConversationPageReqVO pageReqVO) {
        return chatConversationMapper.selectChatConversationPage(pageReqVO);
    }

    /**
     * 删除会话的从属数据。审计记录不在此处删除，保留合规追溯。
     */
    private void deleteConversationData(Collection<Long> conversationIds) {
        if (CollUtil.isEmpty(conversationIds)) {
            return;
        }
        chatMessageMapper.deleteByConversationIds(conversationIds);
        adaptiveTurnMapper.deleteByConversationIds(conversationIds);
        adaptivePlanMapper.deleteByConversationIds(conversationIds);
        chatFocusMapper.deleteByConversationIds(conversationIds);
    }

}
