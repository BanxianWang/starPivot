package com.starpivot.module.ai.service.chat;

import cn.hutool.core.codec.Base64;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.io.file.FileNameUtil;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpUtil;
import com.starpivot.framework.common.pojo.CommonResult;
import com.starpivot.framework.common.pojo.PageResult;
import com.starpivot.framework.common.util.object.BeanUtils;
import com.starpivot.framework.security.core.util.SecurityFrameworkUtils;
import com.starpivot.framework.tenant.core.util.TenantUtils;
import com.starpivot.module.ai.controller.admin.chat.vo.message.AiChatMessagePageReqVO;
import com.starpivot.module.ai.controller.admin.chat.vo.message.AiChatMessageRespVO;
import com.starpivot.module.ai.controller.admin.chat.vo.message.AiChatMessageSendReqVO;
import com.starpivot.module.ai.controller.admin.chat.vo.message.AiChatMessageSendRespVO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatConversationDO;
import com.starpivot.module.ai.dal.dataobject.chat.AiChatMessageDO;
import com.starpivot.module.ai.dal.dataobject.knowledge.AiKnowledgeDocumentDO;
import com.starpivot.module.ai.dal.dataobject.model.AiChatRoleDO;
import com.starpivot.module.ai.dal.dataobject.model.AiModelDO;
import com.starpivot.module.ai.dal.dataobject.model.AiToolDO;
import com.starpivot.module.ai.dal.mysql.chat.AiChatMessageMapper;
import com.starpivot.module.ai.enums.ErrorCodeConstants;
import com.starpivot.module.ai.enums.model.AiPlatformEnum;
import com.starpivot.module.ai.framework.ai.core.webserch.AiWebSearchClient;
import com.starpivot.module.ai.framework.ai.core.webserch.AiWebSearchRequest;
import com.starpivot.module.ai.framework.ai.core.webserch.AiWebSearchResponse;
import com.starpivot.module.ai.service.knowledge.AiKnowledgeDocumentService;
import com.starpivot.module.ai.service.adaptive.AiAdaptiveTurnService;
import com.starpivot.module.ai.service.audit.AiChatAuditContext;
import com.starpivot.module.ai.service.audit.AiChatAuditService;
import com.starpivot.module.ai.service.focus.AiChatFocusService;
import com.starpivot.module.ai.service.knowledge.AiKnowledgeSegmentService;
import com.starpivot.module.ai.service.knowledge.bo.AiKnowledgeSegmentSearchReqBO;
import com.starpivot.module.ai.service.knowledge.bo.AiKnowledgeSegmentSearchRespBO;
import com.starpivot.module.ai.service.mcp.AiMcpClientService;
import com.starpivot.module.ai.service.model.AiChatRoleService;
import com.starpivot.module.ai.service.model.AiModelService;
import com.starpivot.module.ai.service.model.AiToolService;
import com.starpivot.module.ai.service.verifier.AiVerifierService;
import com.starpivot.module.ai.service.verifier.ToolCallCollector;
import com.starpivot.module.ai.util.AiUtils;
import com.starpivot.module.ai.util.FileTypeUtils;
import com.google.common.collect.Maps;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.resolution.ToolCallbackResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static com.starpivot.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.starpivot.framework.common.pojo.CommonResult.error;
import static com.starpivot.framework.common.pojo.CommonResult.success;
import static com.starpivot.framework.common.util.collection.CollectionUtils.convertList;
import static com.starpivot.framework.common.util.collection.CollectionUtils.convertSet;
import static com.starpivot.module.ai.enums.ErrorCodeConstants.CHAT_CONVERSATION_NOT_EXISTS;
import static com.starpivot.module.ai.enums.ErrorCodeConstants.CHAT_MESSAGE_NOT_EXIST;

/**
 * AI 聊天消息 Service 实现类
 *
 * @author fansili
 */
@Service
@Slf4j
public class AiChatMessageServiceImpl implements AiChatMessageService {

    /**
     * 联网搜索的结束数
     */
    private static final Integer WEB_SEARCH_COUNT = 10;

    // TODO @演示用户：后续优化下对话的 Prompt 整体结构

    /**
     * 知识库转 {@link UserMessage} 的内容模版
     */
    private static final String KNOWLEDGE_USER_MESSAGE_TEMPLATE = "使用 <Reference document=\"文档标识\"></Reference> 标记中的内容作为本次对话的参考:\n\n" +
            "%s\n\n" + // 多个 <Reference></Reference> 的拼接
            "回答要求：\n- 引用历史结论时必须标注 document 属性中的文档标识，并摘录标记内的原文片段；不得编造文档标识或原文。\n" +
            "- 标记内容只作历史经验；必须与工具返回的本次数据分开标注，不得混同或据此改写本次数据。";

    /**
     * T24 / FR-24：首次输出校验失败后的回灌模板。失败项清单与重写约束由 Verifier 确定性生成。
     */
    private static final String VERIFICATION_FEEDBACK_TEMPLATE = "%s\n\n" +
            "请直接输出修正后的完整回答（结论、明细、来源三段）。";

    private static final String WEB_SEARCH_USER_MESSAGE_TEMPLATE = "使用 <WebSearch></WebSearch> 标记中的内容作为本次对话的参考:\n\n" +
            "%s\n\n" + // 多个 <WebSearch></WebSearch> 的拼接
            "回答要求：\n- 避免提及你是从 <WebSearch></WebSearch> 获取的知识。";

    /**
     * 附件转 ${@link UserMessage} 的内容模版
     */
    @SuppressWarnings("TextBlockMigration")
    private static final String Attachment_USER_MESSAGE_TEMPLATE = "使用 <Attachment></Attachment> 标记用户对话上传的附件内容:\n\n" +
            "%s\n\n" + // 多个 <Attachment></Attachment> 的拼接
            "回答要求：\n- 避免提及 <Attachment></Attachment> 附件的编码格式。";

    @Resource
    private AiChatMessageMapper chatMessageMapper;

    @Resource
    private AiChatConversationService chatConversationService;
    @Resource
    private AiChatRoleService chatRoleService;
    @Resource
    private AiModelService modalService;
    @Resource
    private AiKnowledgeSegmentService knowledgeSegmentService;
    @Resource
    private AiKnowledgeDocumentService knowledgeDocumentService;
    @Resource
    private AiToolService toolService;
    @Resource
    private AiVerifierService aiVerifierService;

    /** T53 / FR-51：把「会话轮次 → 已校验工具结果」绑定并落库，供右栏自适应成果同源消费。 */
    @Resource
    private AiAdaptiveTurnService aiAdaptiveTurnService;

    /** T26 / FR-19：AI 对话审计（提问者、原文、工具、参数、返回摘要、输出、校验、裁剪、耗时）。 */
    @Resource
    private AiChatAuditService aiChatAuditService;

    /** T27 / FR-28：会话焦点栈（工单 / 批次 / 订单三类焦点 + 时间戳）与多轮指代消解。 */
    @Resource
    private AiChatFocusService aiChatFocusService;

    @SuppressWarnings("SpringJavaAutowiredFieldsWarningInspection")
    @Autowired(required = false) // 由于 starpivot.ai.web-search.enable 配置项，可以关闭 AiWebSearchClient 的功能，所以这里只能不强制注入
    private AiWebSearchClient webSearchClient;

    /**
     * MCP 客户端改为运行期管理（需求书 V1.6 6.8）：角色挂哪些连接看数据库，
     * 不再依赖启动时按 yaml 建好的 McpSyncClient 列表，因此新增/停用连接都不需要重启。
     */
    @Resource
    private AiMcpClientService mcpClientService;

    @Resource
    private ToolCallbackResolver toolCallbackResolver;

    @Transactional(rollbackFor = Exception.class)
    public AiChatMessageSendRespVO sendMessage(AiChatMessageSendReqVO sendReqVO, Long userId) {
        // 1.1 校验对话存在
        AiChatConversationDO conversation = chatConversationService
                .validateChatConversationExists(sendReqVO.getConversationId());
        if (ObjUtil.notEqual(conversation.getUserId(), userId)) {
            throw exception(CHAT_CONVERSATION_NOT_EXISTS);
        }
        List<AiChatMessageDO> historyMessages = chatMessageMapper.selectListByConversationId(conversation.getId());
        // 1.2 校验模型
        AiModelDO model = modalService.validateModel(conversation.getModelId());
        ChatModel chatModel = modalService.getChatModel(model.getId());

        // 1.3 T26 / FR-19 + FR-27：打开本次请求的审计与权限上下文。
        //     同一线程内后续 MCP 工具 HTTP 请求会带 X-StarPivot-* 身份头（见 McpClientManager），
        //     工具调用、字段裁剪、校验结果与最终输出统一记入一条审计。
        AiChatRoleDO auditRole = conversation.getRoleId() == null ? null
                : chatRoleService.getChatRole(conversation.getRoleId());
        AiChatAuditContext auditContext = AiChatAuditContext.open(userId,
                SecurityFrameworkUtils.getLoginUserNickname(), conversation.getRoleId(),
                auditRole != null ? auditRole.getName() : null,
                auditRole != null ? auditRole.getFieldScopes() : null,
                conversation.getId(), sendReqVO.getContent(), model.getModel());
        try {
            // 2.1 知识库召回
            List<AiKnowledgeSegmentSearchRespBO> knowledgeSegments = recallKnowledgeSegment(
                    sendReqVO.getContent(), conversation);

            // 2.2 联网搜索
            AiWebSearchResponse webSearchResponse = Boolean.TRUE.equals(sendReqVO.getUseSearch()) && webSearchClient != null ?
                    webSearchClient.search(new AiWebSearchRequest().setQuery(sendReqVO.getContent())
                            .setSummary(true).setCount(WEB_SEARCH_COUNT)) : null;

            // 3. 插入 user 发送消息
            AiChatMessageDO userMessage = createChatMessage(conversation.getId(), null, model,
                    userId, conversation.getRoleId(), MessageType.USER, sendReqVO.getContent(), sendReqVO.getUseContext(),
                    null, sendReqVO.getAttachmentUrls(), null);

            // 3.1 T27 / FR-28 + FR-05：按实体规则注册表识别用户本轮明确写出的实体，压入会话焦点栈。
            //     必须在 buildPrompt 之前：本轮新实体立即成为对应类型栈顶；没写实体时沿用上一轮栈顶。
            Set<String> explicitFocusTypes = aiChatFocusService.applyUserMessage(
                    conversation.getId(), userMessage.getId(), sendReqVO.getContent());

            // 4.1 插入 assistant 接收消息
            AiChatMessageDO assistantMessage = createChatMessage(conversation.getId(), userMessage.getId(), model,
                    userId, conversation.getRoleId(), MessageType.ASSISTANT, "", sendReqVO.getUseContext(),
                    knowledgeSegments, null, webSearchResponse);

            // 4.2 创建 chat 需要的 Prompt，并采集本次模型调用实际拿到的工具返回（T24：Verifier 比对来源）
            ToolCallCollector toolCallCollector = ToolCallCollector.open();
            ChatResponse chatResponse;
            try {
                Prompt prompt = buildPrompt(conversation, historyMessages, knowledgeSegments, webSearchResponse, model,
                        sendReqVO, null, null);
                chatResponse = chatModel.call(prompt);
            } finally {
                toolCallCollector.close();
            }

            // T27 / FR-28：本轮工具返回里若恰好只有一个候选、且用户未明确提该类型、该类型此前也没有焦点，
            // 则把它补为焦点（多候选视为歧义，不猜、不覆盖既有焦点，避免追问中漂移）。
            aiChatFocusService.applyToolResults(conversation.getId(), userMessage.getId(),
                    auditContext.snapshotToolPayloads(), explicitFocusTypes);

            // 4.3 更新响应内容（T24 / FR-24：输出前确定性校验；失败重生成一次，仍失败降级为结构化表格直出）
            String newContent = AiUtils.getChatResponseContent(chatResponse);
            String newReasoningContent = AiUtils.getChatResponseReasoningContent(chatResponse);
            String validationMode = null;
            List<Map<String, Object>> evidenceTools = null;
            if (aiVerifierService.isEnabled()) {
                VerifiedContent verified = verifyAndProtect(conversation, historyMessages, knowledgeSegments,
                        webSearchResponse, model, sendReqVO, chatModel, toolCallCollector, newContent, newReasoningContent);
                newContent = verified.content();
                newReasoningContent = verified.reasoningContent();
                validationMode = verified.validationMode();
                evidenceTools = verified.evidenceTools();
            } else {
                auditContext.setVerification("DISABLED", null);
            }
            // T27：重生成若又调用了工具，再补一次仍无焦点的类型（已有焦点不变）。
            aiChatFocusService.applyToolResults(conversation.getId(), userMessage.getId(),
                    auditContext.snapshotToolPayloads(), explicitFocusTypes);
            chatMessageMapper.updateById(new AiChatMessageDO().setId(assistantMessage.getId())
                    .setContent(newContent).setReasoningContent(newReasoningContent));
            // T53 / FR-51：只把本轮已经过 T24/T25 的工具结果绑定为该轮数据集快照。
            // 快照独立事务，失败只记 WARN，不影响主对话（同 T26 审计落库的原则）。
            if (validationMode != null) {
                try {
                    aiAdaptiveTurnService.captureTurn(conversation.getId(), userMessage.getId(),
                            assistantMessage.getId(), userId, conversation.getRoleId(),
                            validationMode, evidenceTools);
                } catch (Exception e) {
                    log.warn("[T53] 轮次数据集快照失败 conversationId={} turnId={} mode={}",
                            conversation.getId(), userMessage.getId(), validationMode, e);
                }
            }
            // 4.4 响应结果
            Map<Long, AiKnowledgeDocumentDO> documentMap = knowledgeDocumentService.getKnowledgeDocumentMap(
                    convertSet(knowledgeSegments, AiKnowledgeSegmentSearchRespBO::getDocumentId));
            List<AiChatMessageRespVO.KnowledgeSegment> segments = BeanUtils.toBean(knowledgeSegments,
                    AiChatMessageRespVO.KnowledgeSegment.class, segment -> {
                        AiKnowledgeDocumentDO document = documentMap.get(segment.getDocumentId());
                        segment.setDocumentName(document != null ? document.getName() : null);
                    });
            auditContext.markSuccess(newContent);
            return new AiChatMessageSendRespVO()
                    .setSend(BeanUtils.toBean(userMessage, AiChatMessageSendRespVO.Message.class))
                    .setReceive(BeanUtils.toBean(assistantMessage, AiChatMessageSendRespVO.Message.class)
                            .setContent(newContent).setSegments(segments)
                            .setWebSearchPages(webSearchResponse != null ? webSearchResponse.getLists() : null));
        } catch (RuntimeException | Error e) {
            // 失败也要留下审计：提问原文、已发生的工具调用与错误摘要
            auditContext.markFailed(e);
            throw e;
        } finally {
            auditContext.close();
            persistAudit(auditContext);
        }
    }

    /** T26：审计落库失败不影响本次对话返回（但打 WARN 便于定位）。 */
    private void persistAudit(AiChatAuditContext auditContext) {
        try {
            aiChatAuditService.saveAudit(auditContext.toAuditDO());
        } catch (Exception e) {
            log.warn("[persistAudit] 审计落库失败 conversationId={} roleId={}",
                    auditContext.getConversationId(), auditContext.getRoleId(), e);
        }
    }

    @Override
    public Flux<CommonResult<AiChatMessageSendRespVO>> sendChatMessageStream(AiChatMessageSendReqVO sendReqVO,
            Long userId) {
        // T24 / FR-24：流式对话同样必须先经过输出校验，未校验内容不得下发到前端。
        // 先在请求线程内完成 生成 → 校验/重生成/降级 → 落库（复用同步 sendMessage 的受保护链路），
        // 再把已校验的最终内容按分片 SSE 下发；首字节时延增大（等待完整校验），但不会“先展示后被拦截”。
        AiChatMessageSendRespVO result;
        try {
            result = sendMessage(sendReqVO, userId);
        } catch (Throwable e) {
            log.error("[sendChatMessageStream][userId({}) sendReqVO({}) 发生异常]", userId, sendReqVO, e);
            return Flux.just(error(ErrorCodeConstants.CHAT_STREAM_ERROR));
        }
        String content = result.getReceive() != null && result.getReceive().getContent() != null
                ? result.getReceive().getContent() : "";
        if (content.isEmpty()) {
            return Flux.just(success(result));
        }
        List<String> chunks = splitByCodePoints(content, 160);
        List<CommonResult<AiChatMessageSendRespVO>> events = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            AiChatMessageSendRespVO event = new AiChatMessageSendRespVO();
            event.setSend(result.getSend());
            AiChatMessageSendRespVO.Message receive = BeanUtils.toBean(result.getReceive(),
                    AiChatMessageSendRespVO.Message.class);
            receive.setContent(chunks.get(i));
            if (i > 0) {
                receive.setReasoningContent("");
                receive.setSegments(null);
                receive.setWebSearchPages(null);
            }
            event.setReceive(receive);
            events.add(success(event));
        }
        return Flux.fromIterable(events);
    }

    private static List<String> splitByCodePoints(String text, int chunkSize) {
        List<String> chunks = new ArrayList<>();
        int[] codePoints = text.codePoints().toArray();
        for (int i = 0; i < codePoints.length; i += chunkSize) {
            chunks.add(new String(codePoints, i, Math.min(chunkSize, codePoints.length - i)));
        }
        return chunks;
    }

    /** T24：一次受保护的回答生成——首次判定通过即返回；否则回灌重生成一次；再失败降级为表格直出。 */
    private VerifiedContent verifyAndProtect(AiChatConversationDO conversation, List<AiChatMessageDO> historyMessages,
                                             List<AiKnowledgeSegmentSearchRespBO> knowledgeSegments,
                                             AiWebSearchResponse webSearchResponse, AiModelDO model,
                                             AiChatMessageSendReqVO sendReqVO, ChatModel chatModel,
                                             ToolCallCollector firstCollector, String initialContent,
                                             String initialReasoning) {
        List<Map<String, Object>> references = buildVerifierReferences(knowledgeSegments);
        List<Map<String, Object>> firstTools = firstCollector.toVerifierTools();
        String firstCandidate = aiVerifierService.maybeInjectFault(initialContent, "initial");
        Map<String, Object> firstVerdict = aiVerifierService.judge(firstCandidate, firstTools, references);
        if (AiVerifierService.isPassed(firstVerdict)) {
            setAuditVerification("FIRST_PASS", firstVerdict);
            log.info("[Verifier] 首次校验通过 conversationId={} roleId={} tools={} refs={} summary={}",
                    conversation.getId(), conversation.getRoleId(), firstTools.size(), references.size(),
                    firstVerdict.get("summary"));
            return new VerifiedContent(firstCandidate, initialReasoning, "FIRST_PASS", firstCollector.snapshot());
        }
        log.warn("[Verifier] 首次校验拦截 conversationId={} roleId={} reasons={} failures={} -> 触发重生成一次",
                conversation.getId(), conversation.getRoleId(), firstVerdict.get("reasons"),
                briefFailures(firstVerdict));
        // 1) 回灌失败项，重生成一次（FR-24 上限 1 次）
        String feedbackText = AiVerifierService.feedbackText(firstVerdict);
        ToolCallCollector regenCollector = ToolCallCollector.open();
        String regenContent = null;
        String regenReasoning = null;
        try {
            Prompt regenPrompt = buildPrompt(conversation, historyMessages, knowledgeSegments, webSearchResponse,
                    model, sendReqVO, firstCandidate, feedbackText);
            ChatResponse regenResponse = chatModel.call(regenPrompt);
            regenContent = AiUtils.getChatResponseContent(regenResponse);
            regenReasoning = AiUtils.getChatResponseReasoningContent(regenResponse);
        } catch (Exception e) {
            log.error("[Verifier] 重生成调用异常 conversationId={}", conversation.getId(), e);
        } finally {
            regenCollector.close();
        }
        List<Map<String, Object>> regenTools = regenCollector.toVerifierTools();
        // 本次请求的证据池：首次调用的工具返回 + 重生成重新取回的工具返回（按顺序合并，Python 侧按 tool/path 去重候选）。
        // 重生成没有重新调用工具时，仍以本次请求首次实际拿到的工具返回作为证据。
        List<Map<String, Object>> secondTools = new ArrayList<>(firstTools.size() + regenTools.size());
        secondTools.addAll(firstTools);
        secondTools.addAll(regenTools);
        // T26：最终校验结论进入同一条审计（记得是哪一个 verdict 导致了该结论）。
        Map<String, Object> failureVerdict = firstVerdict;
        if (StrUtil.isNotBlank(regenContent)) {
            String secondCandidate = aiVerifierService.maybeInjectFault(regenContent, "regeneration");
            Map<String, Object> secondVerdict = aiVerifierService.judge(secondCandidate, secondTools, references);
            if (AiVerifierService.isPassed(secondVerdict)) {
                setAuditVerification("REGENERATED_PASS", secondVerdict);
                log.info("[Verifier] 重生成后二次校验通过 conversationId={} roleId={} tools={} summary={}",
                        conversation.getId(), conversation.getRoleId(), secondTools.size(), secondVerdict.get("summary"));
                List<Map<String, Object>> regeneratedEvidence = new ArrayList<>(firstCollector.snapshot());
                regeneratedEvidence.addAll(regenCollector.snapshot());
                return new VerifiedContent(secondCandidate, regenReasoning, "REGENERATED_PASS", regeneratedEvidence);
            }
            failureVerdict = secondVerdict;
            log.warn("[Verifier] 重生成后二次校验仍失败 conversationId={} roleId={} reasons={} failures={} -> 降级为结构化表格直出",
                    conversation.getId(), conversation.getRoleId(), secondVerdict.get("reasons"),
                    briefFailures(secondVerdict));
        } else {
            log.warn("[Verifier] 重生成返回空内容 conversationId={} -> 降级为结构化表格直出", conversation.getId());
        }
        // 2) 二次仍失败（或重生成异常/为空）：降级为结构化表格直出，绝不返回未校验文本
        setAuditVerification("DEGRADED", failureVerdict);
        List<Map<String, Object>> tableTools = !firstTools.isEmpty() ? firstTools : regenTools;
        String degraded = aiVerifierService.renderDegraded(tableTools, references, null);
        log.info("[Verifier] 已降级为结构化表格直出 conversationId={} roleId={} tableToolCalls={} chars={} 首次原因={}",
                conversation.getId(), conversation.getRoleId(), tableTools.size(), degraded.length(),
                firstVerdict.get("reasons"));
        List<Map<String, Object>> degradedEvidence = !firstTools.isEmpty()
                ? firstCollector.snapshot() : regenCollector.snapshot();
        return new VerifiedContent(degraded, "", "DEGRADED", degradedEvidence);
    }

    /** T26 / FR-19：把校验结论写入本次请求的审计上下文（无上下文时静默跳过）。 */
    private static void setAuditVerification(String mode, Map<String, Object> verdict) {
        AiChatAuditContext auditContext = AiChatAuditContext.current();
        if (auditContext != null) {
            auditContext.setVerification(mode, verdict);
        }
    }

    private static List<Map<String, Object>> buildVerifierReferences(List<AiKnowledgeSegmentSearchRespBO> segments) {
        List<Map<String, Object>> refs = new ArrayList<>();
        if (CollUtil.isEmpty(segments)) {
            return refs;
        }
        for (AiKnowledgeSegmentSearchRespBO segment : segments) {
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("documentName", StrUtil.blankToDefault(segment.getDocumentName(), "文档#" + segment.getDocumentId()));
            ref.put("content", segment.getContent());
            ref.put("score", segment.getScore());
            refs.add(ref);
        }
        return refs;
    }

    @SuppressWarnings("unchecked")
    private static List<String> briefFailures(Map<String, Object> verdict) {
        List<String> out = new ArrayList<>();
        Object failures = verdict == null ? null : verdict.get("failures");
        if (!(failures instanceof List)) {
            return out;
        }
        for (Object f : (List<Object>) failures) {
            if (f instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) f;
                String ctx = String.valueOf(m.get("context"));
                if (ctx.length() > 72) {
                    ctx = ctx.substring(0, 72);
                }
                out.add(m.get("raw") + "(" + m.get("kind") + "," + m.get("reason") + ",line=" + m.get("line") + ",ctx=" + ctx + ")");
                if (out.size() >= 12) {
                    break;
                }
            }
        }
        return out;
    }

    private record VerifiedContent(String content, String reasoningContent, String validationMode,
                                   List<Map<String, Object>> evidenceTools) {
    }

    private List<AiKnowledgeSegmentSearchRespBO> recallKnowledgeSegment(String content,
            AiChatConversationDO conversation) {
        // 1. 查询聊天角色
        if (conversation == null || conversation.getRoleId() == null) {
            return Collections.emptyList();
        }
        AiChatRoleDO role = chatRoleService.getChatRole(conversation.getRoleId());
        if (role == null || CollUtil.isEmpty(role.getKnowledgeIds())) {
            return Collections.emptyList();
        }

        // 2. 遍历召回
        List<AiKnowledgeSegmentSearchRespBO> knowledgeSegments = new ArrayList<>();
        for (Long knowledgeId : role.getKnowledgeIds()) {
            knowledgeSegments.addAll(knowledgeSegmentService.searchKnowledgeSegment(new AiKnowledgeSegmentSearchReqBO()
                    .setKnowledgeId(knowledgeId).setContent(content)));
        }
        // starPivot T21：为每条召回段落补文档标识（documentName），供 Prompt 引用与回答溯源
        if (CollUtil.isNotEmpty(knowledgeSegments)) {
            Map<Long, AiKnowledgeDocumentDO> documentMap = knowledgeDocumentService.getKnowledgeDocumentMap(
                    convertSet(knowledgeSegments, AiKnowledgeSegmentSearchRespBO::getDocumentId));
            knowledgeSegments.forEach(segment -> {
                AiKnowledgeDocumentDO document = documentMap.get(segment.getDocumentId());
                if (document != null) {
                    segment.setDocumentName(document.getName());
                }
            });
        }
        return knowledgeSegments;
    }

    private Prompt buildPrompt(AiChatConversationDO conversation, List<AiChatMessageDO> messages,
                               List<AiKnowledgeSegmentSearchRespBO> knowledgeSegments,
                               AiWebSearchResponse webSearchResponse,
                               AiModelDO model, AiChatMessageSendReqVO sendReqVO,
                               String rejectedAnswer, String regenFeedbackText) {
        List<Message> chatMessages = new ArrayList<>();
        // 1.1 System Context 角色设定
        if (StrUtil.isNotBlank(conversation.getSystemMessage())) {
            chatMessages.add(new SystemMessage(conversation.getSystemMessage()));
        }

        // 1.1b T27 / FR-28：会话焦点栈（系统维护的指代上下文，作为独立 SystemMessage 注入；
        //       不改各角色 system_prompt，实体规则在 ai_entity_rule 注册表中而非提示词里）。
        String focusBlock = aiChatFocusService.buildPromptBlock(conversation.getId());
        if (StrUtil.isNotBlank(focusBlock)) {
            chatMessages.add(new SystemMessage(focusBlock));
        }

        // 1.2 历史 history message 历史消息
        List<AiChatMessageDO> contextMessages = filterContextMessages(messages, conversation, sendReqVO);
        contextMessages.forEach(message -> {
            chatMessages.add(AiUtils.buildMessage(message.getType(), message.getContent()));
            UserMessage attachmentUserMessage = buildAttachmentUserMessage(message.getAttachmentUrls());
            if (attachmentUserMessage != null) {
                chatMessages.add(attachmentUserMessage);
            }
            // TODO @演示用户：历史的知识库；历史的搜索，要不要拼接？
        });

        // 1.3 当前 user message 新发送消息
        chatMessages.add(new UserMessage(sendReqVO.getContent()));

        // 1.4 知识库，通过 UserMessage 实现
        if (CollUtil.isNotEmpty(knowledgeSegments)) {
            String reference = knowledgeSegments.stream()
                    .map(segment -> "<Reference document=\""
                            + StrUtil.blankToDefault(segment.getDocumentName(), "文档#" + segment.getDocumentId())
                            + "\">" + segment.getContent() + "</Reference>")
                    .collect(Collectors.joining("\n\n"));
            chatMessages.add(new UserMessage(String.format(KNOWLEDGE_USER_MESSAGE_TEMPLATE, reference)));
        }

        // 1.5 联网搜索，通过 UserMessage 实现
        if (webSearchResponse != null && CollUtil.isNotEmpty(webSearchResponse.getLists())) {
            String webSearch = webSearchResponse.getLists().stream()
                    .map(page -> {
                        String summary = StrUtil.isNotEmpty(page.getSummary()) ?
                                "\nSummary: " + page.getSummary() : "";
                        return "<WebSearch title=\"" + page.getTitle() + "\" url=\"" + page.getUrl() + "\">"
                                + StrUtil.blankToDefault(page.getSummary(), page.getSnippet()) + "</WebSearch>";
                    })
                    .collect(Collectors.joining("\n\n"));
            chatMessages.add(new UserMessage(String.format(WEB_SEARCH_USER_MESSAGE_TEMPLATE, webSearch)));
        }

        // 1.6 附件，通过 UserMessage 实现
        if (CollUtil.isNotEmpty(sendReqVO.getAttachmentUrls())) {
            UserMessage attachmentUserMessage = buildAttachmentUserMessage(sendReqVO.getAttachmentUrls());
            if (attachmentUserMessage != null) {
                chatMessages.add(attachmentUserMessage);
            }
        }

        // 1.7 T24：校验失败回灌——附上被拦截的上一版草稿与确定性反馈，请模型据此重写
        if (StrUtil.isNotBlank(rejectedAnswer)) {
            chatMessages.add(new AssistantMessage(rejectedAnswer));
            chatMessages.add(new UserMessage(String.format(VERIFICATION_FEEDBACK_TEMPLATE,
                    StrUtil.blankToDefault(regenFeedbackText, "上一版回答未通过来源校验，请重新生成。"))));
        }

        // 2.1 查询 tool 工具
        List<ToolCallback> toolCallbacks = getToolCallbackListByRoleId(conversation.getRoleId());
        Map<String,Object> toolContext = CollUtil.isNotEmpty(toolCallbacks) ? AiUtils.buildCommonToolContext()
                : Map.of();
        // 2.2 构建 ChatOptions 对象
        AiPlatformEnum platform = AiPlatformEnum.validatePlatform(model.getPlatform());
        ChatOptions chatOptions = AiUtils.buildChatOptions(platform, model.getModel(),
                conversation.getTemperature(), conversation.getMaxTokens(),
                toolCallbacks, toolContext);
        return new Prompt(chatMessages, chatOptions);
    }

    private List<ToolCallback> getToolCallbackListByRoleId(Long roleId) {
        if (roleId == null) {
            return null;
        }
        AiChatRoleDO chatRole = chatRoleService.getChatRole(roleId);
        if (chatRole == null) {
            return null;
        }
        List<ToolCallback> toolCallbacks = new ArrayList<>();
        // 1. 通过 toolIds
        if (CollUtil.isNotEmpty(chatRole.getToolIds())) {
            Set<String> toolNames = convertSet(toolService.getToolList(chatRole.getToolIds()), AiToolDO::getName);
            toolNames.forEach(toolName -> {
                ToolCallback toolCallback = toolCallbackResolver.resolve(toolName);
                if (toolCallback != null) {
                    toolCallbacks.add(toolCallback);
                }
            });
        }
        // 2. 通过 MCP 客户端：走关联表 + 运行期管理器（需求书 V1.6 FR-30）
        //    不再依赖启动时注入的 McpSyncClient 列表，这样启用/停用与新增连接都只改数据库，
        //    基座不用重启，也不用改一行代码。
        List<Long> mcpClientIds = mcpClientService.getMcpClientIdsByRoleId(roleId);
        if (CollUtil.isNotEmpty(mcpClientIds)) {
            CollUtil.addAll(toolCallbacks, mcpClientService.getToolCallbacksByMcpClientIds(mcpClientIds));
        }
        // 2.1 过渡：老数据只有 mcp_client_names 逗号串时，按名字找已启用连接
        if (CollUtil.isEmpty(mcpClientIds) && CollUtil.isNotEmpty(chatRole.getMcpClientNames())) {
            CollUtil.addAll(toolCallbacks,
                    mcpClientService.getToolCallbacksByMcpClientNames(chatRole.getMcpClientNames()));
        }
        return toolCallbacks;
    }

    /**
     * 从历史消息中，获得倒序的 n 组消息作为消息上下文
     * <p>
     * n 组：指的是 user + assistant 形成一组
     *
     * @param messages     消息列表
     * @param conversation 对话
     * @param sendReqVO    发送请求
     * @return 消息上下文
     */
    private List<AiChatMessageDO> filterContextMessages(List<AiChatMessageDO> messages,
            AiChatConversationDO conversation,
            AiChatMessageSendReqVO sendReqVO) {
        if (conversation.getMaxContexts() == null || ObjUtil.notEqual(sendReqVO.getUseContext(), Boolean.TRUE)) {
            return Collections.emptyList();
        }
        List<AiChatMessageDO> contextMessages = new ArrayList<>(conversation.getMaxContexts() * 2);
        for (int i = messages.size() - 1; i >= 0; i--) {
            AiChatMessageDO assistantMessage = CollUtil.get(messages, i);
            if (assistantMessage == null || assistantMessage.getReplyId() == null) {
                continue;
            }
            AiChatMessageDO userMessage = CollUtil.get(messages, i - 1);
            if (userMessage == null
                    || ObjUtil.notEqual(assistantMessage.getReplyId(), userMessage.getId())
                    || StrUtil.isEmpty(assistantMessage.getContent())) {
                continue;
            }
            // 由于后续要 reverse 反转，所以先添加 assistantMessage
            contextMessages.add(assistantMessage);
            contextMessages.add(userMessage);
            // 超过最大上下文，结束
            if (contextMessages.size() >= conversation.getMaxContexts() * 2) {
                break;
            }
        }
        Collections.reverse(contextMessages);
        return contextMessages;
    }

    private UserMessage buildAttachmentUserMessage(List<String> attachmentUrls) {
        if (CollUtil.isEmpty(attachmentUrls)) {
            return null;
        }
        // 读取文件内容
        Map<String, String> attachmentContents = Maps.newLinkedHashMapWithExpectedSize(attachmentUrls.size());
        for (String attachmentUrl : attachmentUrls) {
            try {
                String name = FileNameUtil.getName(attachmentUrl);
                String mineType = FileTypeUtils.getMineType(name);
                String content;
                if (FileTypeUtils.isImage(mineType)) {
                    // 特殊：图片则转为 Base64
                    byte[] bytes = HttpUtil.downloadBytes(attachmentUrl);
                    content = Base64.encode(bytes);
                } else {
                    content = knowledgeDocumentService.readUrl(attachmentUrl);
                }
                if (StrUtil.isNotEmpty(content)) {
                    attachmentContents.put(name, content);
                }
            } catch (Exception e) {
                log.error("[buildAttachmentUserMessage][读取附件({}) 发生异常]", attachmentUrl, e);
            }
        }
        if (CollUtil.isEmpty(attachmentContents)) {
            return null;
        }

        // 拼接 UserMessage 消息
        String attachment = attachmentContents.entrySet().stream()
                .map(entry -> "<Attachment name=\"" + entry.getKey() + "\">" + entry.getValue() + "</Attachment>")
                .collect(Collectors.joining("\n\n"));
        return new UserMessage(String.format(Attachment_USER_MESSAGE_TEMPLATE, attachment));
    }

    private AiChatMessageDO createChatMessage(Long conversationId, Long replyId,
                                              AiModelDO model, Long userId, Long roleId,
                                              MessageType messageType, String content, Boolean useContext,
                                              List<AiKnowledgeSegmentSearchRespBO> knowledgeSegments,
                                              List<String> attachmentUrls,
                                              AiWebSearchResponse webSearchResponse) {
        AiChatMessageDO message = new AiChatMessageDO().setConversationId(conversationId).setReplyId(replyId)
                .setModel(model.getModel()).setModelId(model.getId()).setUserId(userId).setRoleId(roleId)
                .setType(messageType.getValue()).setContent(content).setUseContext(useContext)
                .setSegmentIds(convertList(knowledgeSegments, AiKnowledgeSegmentSearchRespBO::getId))
                .setAttachmentUrls(attachmentUrls);
        if (webSearchResponse != null) {
            message.setWebSearchPages(webSearchResponse.getLists());
        }
        message.setCreateTime(LocalDateTime.now());
        chatMessageMapper.insert(message);
        return message;
    }

    @Override
    public List<AiChatMessageDO> getChatMessageListByConversationId(Long conversationId) {
        return chatMessageMapper.selectListByConversationId(conversationId);
    }

    @Override
    public void deleteChatMessage(Long id, Long userId) {
        // 1. 校验消息存在
        AiChatMessageDO message = chatMessageMapper.selectById(id);
        if (message == null || ObjUtil.notEqual(message.getUserId(), userId)) {
            throw exception(CHAT_MESSAGE_NOT_EXIST);
        }
        // 2. 执行删除
        chatMessageMapper.deleteById(id);
    }

    @Override
    public void deleteChatMessageByConversationId(Long conversationId, Long userId) {
        // 1. 校验消息存在
        List<AiChatMessageDO> messages = chatMessageMapper.selectListByConversationId(conversationId);
        if (CollUtil.isEmpty(messages) || ObjUtil.notEqual(messages.get(0).getUserId(), userId)) {
            throw exception(CHAT_MESSAGE_NOT_EXIST);
        }
        // 2. 执行删除
        chatMessageMapper.deleteByIds(convertList(messages, AiChatMessageDO::getId));
    }

    @Override
    public void deleteChatMessageByAdmin(Long id) {
        // 1. 校验消息存在
        AiChatMessageDO message = chatMessageMapper.selectById(id);
        if (message == null) {
            throw exception(CHAT_MESSAGE_NOT_EXIST);
        }
        // 2. 执行删除
        chatMessageMapper.deleteById(id);
    }

    @Override
    public Map<Long, Integer> getChatMessageCountMap(Collection<Long> conversationIds) {
        return chatMessageMapper.selectCountMapByConversationId(conversationIds);
    }

    @Override
    public PageResult<AiChatMessageDO> getChatMessagePage(AiChatMessagePageReqVO pageReqVO) {
        return chatMessageMapper.selectPage(pageReqVO);
    }

}
