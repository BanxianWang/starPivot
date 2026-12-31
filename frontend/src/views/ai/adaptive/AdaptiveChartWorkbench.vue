<template>
  <section
    class="ai-workbench ai-workbench--chart"
    data-kind="chart"
    data-testid="ai-workbench"
    :data-conversation-id="conversationId ?? ''"
    :data-history-count="history.length"
    aria-label="AI 图表：左侧对话，右侧自适应看板方案"
  >
    <!-- 左栏：真实 AI 对话（本轮取数经 T24/T25 校验后驱动右栏规划） -->
    <section class="ai-pane ai-pane--left" data-testid="workbench-left" aria-label="AI 图表对话">
      <header class="ai-pane__header ai-pane__header--conversation">
        <div class="ai-pane__heading">
          <span class="ai-pane__badge"><Icon :icon="copy.leftIcon" /></span>
          <div class="ai-pane__titles">
            <div class="ai-pane__title">{{ copy.leftTitle }}</div>
            <div class="ai-pane__subtitle">{{ copy.leftSubtitle }}</div>
          </div>
        </div>
        <AdaptiveConversationToolbar
          kind="chart"
          :history="history"
          :history-loading="historyLoading"
          :roles="roles"
          :selected-role-id="selectedRoleId"
          :models="models"
          :selected-model-id="selectedModelId"
          :conversation-id="conversationId"
          :disabled="busy || restoring"
          @new-conversation="handleNewConversation"
          @select-history="handleHistorySelect"
          @delete-history="handleHistoryDelete"
          @select-role="handleRoleChange"
          @select-model="handleModelChange"
        />
      </header>

      <div ref="chatScrollRef" class="ai-pane__body ai-pane__body--chat" data-testid="left-scroll">
        <div v-if="roleError" class="inline-error" role="alert">{{ roleError }}</div>
        <div v-if="modelError" class="inline-error" role="alert">{{ modelError }}</div>
        <div v-if="messages.length === 0" class="ai-chat-empty" data-testid="chat-empty">
          <div class="ai-chat-empty__icon"><Icon icon="ep:tickets" /></div>
          <h3 class="ai-chat-empty__title">{{ copy.welcomeTitle }}</h3>
          <p class="ai-chat-empty__text">{{ copy.welcomeText }}</p>
          <div class="ai-examples">
            <div class="ai-examples__title"><Icon icon="ep:magic-stick" /><span>{{ copy.examplesTitle }}</span></div>
            <button
              v-for="example in copy.examples"
              :key="example"
              type="button"
              class="ai-example"
              :disabled="busy"
              @click="useExample(example)"
            >
              <span>{{ example }}</span>
              <Icon icon="ep:right" />
            </button>
          </div>
        </div>

        <div v-else class="ai-messages" data-testid="chat-messages">
          <div
            v-for="item in messages"
            :key="item.id"
            class="ai-message"
            :class="['ai-message--' + item.role, { 'ai-message--error': item.error }]"
            :data-role="item.role"
          >
            <div class="ai-message__avatar"><Icon :icon="item.role === 'user' ? 'ep:user' : 'ep:data-analysis'" /></div>
            <div class="ai-message__main">
              <div class="ai-message__role">{{ item.role === 'user' ? '我' : 'AI 助手' }}</div>
              <div class="ai-message__bubble" :class="{ 'ai-message__bubble--pending': item.pending }">
                {{ item.pending ? (chatLoading ? '正在调用工具取数并进行来源校验…' : '正在生成回复…') : item.content }}
              </div>
            </div>
          </div>
        </div>
      </div>

      <footer class="ai-pane__footer">
        <div class="ai-composer">
          <textarea
            ref="composerRef"
            v-model="draft"
            class="ai-composer__input"
            rows="3"
            :placeholder="copy.composerPlaceholder"
            :aria-label="copy.title + '输入问题'"
            :disabled="busy"
            data-testid="composer-input"
            @keydown="handleComposerKeydown"
            @compositionstart="composing = true"
            @compositionend="composing = false"
          ></textarea>
          <div class="ai-composer__bar">
            <span class="ai-composer__hint">Enter 发送 · Shift + Enter 换行 · 只读取数并校验后生成右栏自适应看板方案</span>
            <el-button
              type="primary"
              size="small"
              :disabled="!canSend"
              :loading="busy"
              data-testid="composer-send"
              @click="handleSend"
            >
              发送
            </el-button>
          </div>
        </div>
      </footer>
    </section>

    <!-- 右栏：T57 看板方案（同一轮已校验 dataset + DashboardPresentation v1.0；图形与数值渲染归 T58） -->
    <section class="ai-pane ai-pane--right" data-testid="workbench-right" aria-label="AI 图表成果区">
      <header class="ai-pane__header">
        <div class="ai-pane__heading">
          <span class="ai-pane__badge"><Icon :icon="copy.resultIcon" /></span>
          <div class="ai-pane__titles">
            <div class="ai-pane__title">{{ copy.resultTitle }}</div>
            <div class="ai-pane__subtitle">{{ copy.resultSubtitle }}</div>
          </div>
        </div>
        <span class="ai-pane__status" :class="'ai-pane__status--' + statusTone" data-testid="plan-status">
          <i class="ai-pane__status-dot"></i>{{ statusLabel }}
        </span>
      </header>

      <div ref="resultScrollRef" class="ai-pane__body ai-pane__body--result" data-testid="right-scroll">
        <div class="dashboard-result" data-testid="chart-result">
          <!-- T64：从页面快照/历史会话恢复中，先显示加载状态，不展示旧成果 -->
          <div v-if="restoring" class="result-state" data-testid="restoring-state">
            <div class="result-state__spinner"></div>
            <h3 class="result-state__title">正在恢复历史会话…</h3>
            <p class="result-state__text">正在从服务端重新读取对话、已校验成果、生成配置与当前看板调整。</p>
          </div>
          <template v-else>
          <p v-if="regenError" class="regen-error" role="alert" data-testid="regenerate-error">{{ regenError }}</p>
          <!-- 未提问：保持 T52 双栏空态，不模拟业务数据 -->
          <div v-if="!planResult && !planning && !planError" class="ai-result-empty">
            <div class="ai-result-preview" aria-hidden="true">
              <div class="chart-preview">
                <div class="chart-preview__bars">
                  <i v-for="n in 6" :key="n" :style="{ height: previewBars[n - 1] + '%' }"></i>
                </div>
                <div class="chart-preview__legend"><span></span><span></span><span></span></div>
              </div>
            </div>
            <h3 class="ai-result-empty__title">{{ copy.emptyTitle }}</h3>
            <p class="ai-result-empty__text">{{ copy.emptyText }}</p>
            <div class="ai-capabilities">
              <span class="ai-capabilities__label">{{ copy.capabilitiesLabel }}</span>
              <div class="ai-capabilities__tags">
                <span v-for="capability in copy.capabilities" :key="capability" class="ai-capability">{{ capability }}</span>
              </div>
            </div>
            <div class="ai-result-empty__note"><Icon icon="ep:lock" /><span>{{ copy.safetyNote }}</span></div>
          </div>

          <!-- 正在对话取数 / 规划：先清空旧成果，避免把上一轮冒充本次 -->
          <div v-else-if="(chatLoading || planning) && !planError" class="result-state" data-testid="plan-loading">
            <div class="result-state__spinner"></div>
            <h3 class="result-state__title">{{ planning ? '正在生成自适应看板方案…' : '正在取数并校验本轮数据…' }}</h3>
            <p class="result-state__text">
              {{ planning ? 'AI 只决定图表类型、字段编码与卡片布局；数据值仍来自本轮已校验工具返回。' : '左侧完成取数与来源校验后，右栏将按本轮已校验数据形态规划。' }}
            </p>
          </div>

          <div v-else-if="planError" class="result-state result-state--error" data-testid="plan-error">
            <div class="result-state__icon"><Icon icon="ep:warning-filled" /></div>
            <h3 class="result-state__title">本轮未生成看板方案</h3>
            <p class="result-state__text">{{ planError }}</p>
            <p class="result-state__hint">右栏不会复用上一次结果或渲染空图；请检查后重新提问。</p>
          </div>

          <template v-else-if="planResult">
            <!-- 数据集非 OK 或未产出方案：明确状态与原因，不显示空图/旧结果 -->
            <div v-if="!presentation" class="result-state result-state--error" data-testid="plan-unavailable">
              <div class="result-state__icon"><Icon icon="ep:warning-filled" /></div>
              <h3 class="result-state__title">{{ unavailableTitle }}</h3>
              <p class="result-state__text">{{ planResult.reason || '本轮没有可呈现的已校验数据，未生成看板方案。' }}</p>
              <p class="result-state__hint">数据状态：{{ planResult.status }} · 不会复用上一轮数据或方案。</p>
            </div>

            <AdaptiveDashboardPlan
              v-else
              :result="planResult"
              :regenerating="regenerating"
              :regenerate-enabled="lastTurnId != null"
              :conversation-id="conversationId"
              :turn-id="lastTurnId"
              :initial-adjustments="initialAdjustments"
              @regenerate="handleRegenerate"
              @adjustments-change="handleAdjustmentsChange"
            />
          </template>
          </template>
        </div>
      </div>
    </section>
  </section>
</template>

<script setup lang="ts">
import { ChatConversationApi, type ChatConversationVO } from '@/api/ai/chat/conversation'
import { ChatMessageApi } from '@/api/ai/chat/message'
import { ChatRoleApi, type ChatRoleVO } from '@/api/ai/model/chatRole'
import { ModelApi, type ModelVO } from '@/api/ai/model/model'
import { AdaptiveApi, type AdaptiveHistoryItem } from '@/api/ai/adaptive'
import type { AdaptivePlanResult, AiAdaptiveTurnResult, DashboardPresentation } from '@/api/ai/adaptive/types'
import { AiModelTypeEnum } from '@/views/ai/utils/constants'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ADAPTIVE_WORKBENCH_COPY } from './workbenchConfig'
import AdaptiveDashboardPlan from './AdaptiveDashboardPlan.vue'
import AdaptiveConversationToolbar from './AdaptiveConversationToolbar.vue'
import type { DashboardAdjustments } from './chartModel'
import {
  currentUserId,
  clearWorkbenchSnapshot,
  loadWorkbenchSnapshot,
  saveWorkbenchSnapshot,
  type AdaptiveWorkbenchMessage,
  type AdaptiveWorkbenchSnapshot
} from './useAdaptiveWorkbenchState'

defineOptions({ name: 'AdaptiveChartWorkbench' })

interface WorkbenchMessage extends AdaptiveWorkbenchMessage {
  pending?: boolean
}

const KIND = 'chart' as const
const USER_ID = currentUserId()
const copy = ADAPTIVE_WORKBENCH_COPY.chart
const chatScrollRef = ref<HTMLElement>()
const resultScrollRef = ref<HTMLElement>()
const composerRef = ref<HTMLTextAreaElement>()
const draft = ref('')
const composing = ref(false)
const messages = ref<WorkbenchMessage[]>([])
const roles = ref<ChatRoleVO[]>([])
const selectedRoleId = ref<number>()
const roleError = ref('')
const models = ref<ModelVO[]>([])
const selectedModelId = ref<number>()
const modelError = ref('')
const conversationId = ref<number | null>(null)
const chatLoading = ref(false)
const planning = ref(false)
const planResult = ref<AdaptivePlanResult | null>(null)
const planError = ref('')
const regenerating = ref(false)
const regenError = ref('')
const lastTurnId = ref<number | null>(null)
const history = ref<AdaptiveHistoryItem[]>([])
const historyLoading = ref(false)
const restoring = ref(false)
const initialAdjustments = ref<DashboardAdjustments | null>(null)
const chartAdjustments = ref<DashboardAdjustments | null>(null)
let messageSeq = 0
let initialized = false
let disposed = false
let restoreSeq = 0
let persistTimer: ReturnType<typeof setTimeout> | null = null
const previewBars = [38, 72, 54, 90, 46, 66]

const busy = computed(() => chatLoading.value || planning.value || regenerating.value || restoring.value)
const canSend = computed(() => draft.value.trim().length > 0 && !busy.value && !!selectedRoleId.value)
const presentation = computed<DashboardPresentation | null>(() => {
  const p: any = planResult.value?.presentation
  return p && p.kind === 'dashboard' ? p : null
})

const STATUS_LABELS: Record<string, string> = {
  OK: '已生成',
  EMPTY_RESULT: '空结果',
  QUERY_FAILED: '查询失败',
  FORBIDDEN: '无权访问',
  TOOL_MISSING: '缺少取数结果',
  INVALID_PLAN: '已降级',
  STALE_RESULT: '结果失效'
}
const statusLabel = computed(() => {
  if (restoring.value) return '恢复中'
  if (planError.value) return '规划失败'
  if (regenerating.value) return '方案重生成中'
  if (planning.value) return '规划中'
  if (chatLoading.value) return '取数校验中'
  if (!planResult.value) return '尚未生成'
  return STATUS_LABELS[planResult.value.status] || planResult.value.status
})
const statusTone = computed(() => {
  if (restoring.value) return 'busy'
  if (planError.value) return 'error'
  if (chatLoading.value || planning.value || regenerating.value) return 'busy'
  if (!planResult.value) return 'idle'
  if (planResult.value.status === 'OK') return 'ok'
  if (planResult.value.status === 'INVALID_PLAN') return 'warn'
  return 'error'
})
const unavailableTitle = computed(() => {
  const status = planResult.value?.status
  if (status === 'EMPTY_RESULT') return '本次查询结果为空'
  if (status === 'QUERY_FAILED') return '本次查询失败，未生成看板'
  if (status === 'TOOL_MISSING') return '本轮没有可用的已校验数据'
  if (status === 'FORBIDDEN') return '当前角色无权查看该数据'
  if (status === 'STALE_RESULT') return '结果已失效，请重新提问'
  return '本轮未产出可用方案'
})

const extractError = (err: any) => err?.msg || err?.message || '请求失败，请稍后重试'
function mapServerMessages(raw: any): WorkbenchMessage[] {
  const out: WorkbenchMessage[] = []
  if (!Array.isArray(raw)) return out
  for (const m of raw) {
    const t = String(m?.type || '').toLowerCase()
    if (t !== 'user' && t !== 'assistant') continue
    out.push({
      id: Number(m.id) || out.length + 1,
      role: t === 'user' ? 'user' : 'assistant',
      content: String(m?.content ?? '') || (t === 'assistant' ? '（本轮回复为空）' : '')
    })
  }
  return out
}

function toPlanResult(raw: AiAdaptiveTurnResult): AdaptivePlanResult {
  return {
    schemaVersion: '1.1',
    kind: 'chart',
    status: raw.status,
    dataRef: raw.dataset?.dataRef,
    dataset: raw.dataset,
    presentation: raw.presentation,
    generation: raw.generation,
    reason: raw.reason
  } as AdaptivePlanResult
}

async function refreshHistory() {
  historyLoading.value = true
  try {
    const res: any = await AdaptiveApi.getHistory(KIND)
    if (Array.isArray(res)) history.value = res
  } catch {
    // 历史列表加载失败不影响当前对话与成果。
  } finally {
    historyLoading.value = false
  }
}

function buildSnapshot() {
  return {
    conversationId: conversationId.value,
    lastTurnId: lastTurnId.value,
    roleId: selectedRoleId.value ?? null,
    modelId: selectedModelId.value ?? null,
    messages: messages.value
      .filter((m) => !m.pending)
      .map((m) => ({ id: m.id, role: m.role, content: m.content, error: m.error ? true : undefined })),
    planResult: planResult.value,
    planError: planError.value,
    draft: draft.value,
    chartAdjustments: chartAdjustments.value
  } as Omit<AdaptiveWorkbenchSnapshot, 'version' | 'kind' | 'userId' | 'savedAt'>
}

function persistNow() {
  if (!initialized || disposed) return
  saveWorkbenchSnapshot(KIND, USER_ID, buildSnapshot())
}

function schedulePersist() {
  if (!initialized) return
  if (persistTimer) clearTimeout(persistTimer)
  persistTimer = setTimeout(() => {
    persistTimer = null
    persistNow()
  }, 250)
}

const focusComposer = () => {
  nextTick(() => composerRef.value?.focus())
}
const scrollChatToBottom = () => {
  nextTick(() => {
    const el = chatScrollRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}
const scrollResultToTop = () => {
  nextTick(() => {
    if (resultScrollRef.value) resultScrollRef.value.scrollTop = 0
  })
}
const selectAvailableModel = (preferredId?: number | null) => {
  if (!models.value.length) return
  const available = new Set(models.value.map((m) => m.id))
  const roleModelId = roles.value.find((r) => r.id === selectedRoleId.value)?.modelId
  const candidates = [preferredId, selectedModelId.value, roleModelId, models.value[0]?.id]
  const next = candidates.find((id) => id != null && available.has(Number(id)))
  selectedModelId.value = next == null ? undefined : Number(next)
}
const loadModels = async () => {
  modelError.value = ''
  try {
    const res: any = await ModelApi.getModelSimpleList(AiModelTypeEnum.CHAT)
    models.value = Array.isArray(res) ? res : []
  } catch (err: any) {
    modelError.value = '模型列表加载失败：' + (err?.msg || err?.message || '请稍后重试')
  }
}
const loadRoles = async () => {
  roleError.value = ''
  try {
    const res: any = await ChatRoleApi.getMyPage({ pageNo: 1, pageSize: 100, publicStatus: true })
    roles.value = res?.list || []
    if (!roles.value.length) {
      roleError.value = '当前账号没有可用的公开分析角色，无法发起取数对话。'
      return
    }
    if (!selectedRoleId.value || !roles.value.some((r) => r.id === selectedRoleId.value)) {
      const preferred = roles.value.find((r) => r.name === '跨系统追溯') || roles.value[0]
      selectedRoleId.value = preferred.id
    }
    roleError.value = ''
    selectAvailableModel()
  } catch (err: any) {
    roleError.value = '分析角色加载失败：' + (err?.msg || err?.message || '请稍后重试')
  }
}

function resetConversation(clearDraft: boolean) {
  restoreSeq += 1
  conversationId.value = null
  lastTurnId.value = null
  messages.value = []
  messageSeq = 0
  planResult.value = null
  planError.value = ''
  regenError.value = ''
  initialAdjustments.value = null
  chartAdjustments.value = null
  if (clearDraft) draft.value = ''
  persistNow()
}

const handleNewConversation = () => {
  if (busy.value) return
  resetConversation(true)
  focusComposer()
}

const handleRoleChange = (roleId: number) => {
  if (busy.value) return
  if (!roles.value.some((role) => role.id === roleId)) return
  if (roleId === selectedRoleId.value) return
  selectedRoleId.value = roleId
  resetConversation(false)
  focusComposer()
}

const handleModelChange = async (modelId: number) => {
  if (busy.value) return
  if (!models.value.some((model) => model.id === modelId)) return
  if (modelId === selectedModelId.value) return
  const previous = selectedModelId.value
  selectedModelId.value = modelId
  modelError.value = ''
  if (conversationId.value == null) {
    persistNow()
    return
  }
  try {
    await ChatConversationApi.updateChatConversationMy({
      id: conversationId.value,
      modelId
    } as ChatConversationVO)
    const item = history.value.find((h) => h.conversationId === conversationId.value)
    if (item) item.modelId = modelId
    persistNow()
  } catch (err: any) {
    selectedModelId.value = previous
    modelError.value = '模型切换保存失败：' + extractError(err)
  }
}

function handleAdjustmentsChange(value: DashboardAdjustments) {
  chartAdjustments.value = value || null
  schedulePersist()
}

async function handleHistorySelect(value: number | string | undefined) {
  if (busy.value || restoring.value) return
  const id = Number(value)
  const item = history.value.find((h) => h.conversationId === id)
  if (!item) return
  if (item.conversationId === conversationId.value) return
  const snap = loadWorkbenchSnapshot(KIND, USER_ID)
  const currentSnap = snap && snap.conversationId === item.conversationId ? snap : null
  await restoreConversation(item.conversationId, item.lastTurnId, currentSnap, item.roleId, item.modelId)
}

async function handleHistoryDelete(id: number) {
  if (busy.value || restoring.value) return
  const item = history.value.find((h) => h.conversationId === id)
  if (!item) return
  try {
    await ElMessageBox.confirm(
      `确定删除历史会话「${item.title || '未命名会话'}」吗？删除后其对话消息与已生成成果将一并清除，且不可恢复。`,
      '删除历史会话',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger'
      }
    )
  } catch {
    return
  }
  if (busy.value || restoring.value) return
  try {
    await ChatConversationApi.deleteChatConversationMy(id)
    const otherKind = 'report' as const
    const otherSnap = loadWorkbenchSnapshot(otherKind, USER_ID)
    if (otherSnap?.conversationId === id) clearWorkbenchSnapshot(otherKind, USER_ID)
    if (conversationId.value === id) resetConversation(false)
    history.value = history.value.filter((h) => h.conversationId !== id)
    ElMessage.success('历史会话已删除')
    void refreshHistory()
  } catch (err: any) {
    ElMessage.error('删除历史会话失败：' + extractError(err))
    void refreshHistory()
  }
}

async function restoreConversation(targetConversationId: number, targetTurnId: number,
                                   snapshot?: AdaptiveWorkbenchSnapshot | null,
                                   targetRoleId?: number | null,
                                   targetModelId?: number | null) {
  if (busy.value || restoring.value) return
  restoring.value = true
  regenError.value = ''
  planResult.value = null
  planError.value = ''
  const seq = ++restoreSeq
  let rawMessages: any = null
  let rawResult: any = null
  let resultError: any = null
  try {
    try {
      rawMessages = await ChatMessageApi.getChatMessageListByConversationId(targetConversationId)
    } catch {
      rawMessages = null
    }
    try {
      rawResult = await AdaptiveApi.getTurnResult(targetConversationId, targetTurnId, KIND)
    } catch (e) {
      resultError = e
    }
    if (seq !== restoreSeq || disposed) return
    conversationId.value = targetConversationId
    lastTurnId.value = targetTurnId
    const mapped = mapServerMessages(rawMessages)
    messages.value = mapped
    messageSeq = mapped.reduce((m, x) => Math.max(m, Number(x.id) || 0), mapped.length)
    const roleId = snapshot?.roleId ?? targetRoleId
    if (roleId && roles.value.some((r) => r.id === roleId)) selectedRoleId.value = roleId
    const modelId = targetModelId ?? snapshot?.modelId
    if (modelId != null) selectAvailableModel(modelId)
    if (typeof snapshot?.draft === 'string') draft.value = snapshot.draft
    planError.value = ''
    regenerating.value = false
    initialAdjustments.value = snapshot?.chartAdjustments ?? null
    chartAdjustments.value = snapshot?.chartAdjustments ?? null
    if (rawResult) {
      planResult.value = toPlanResult(rawResult as AiAdaptiveTurnResult)
    } else {
      planResult.value = null
      planError.value = resultError
        ? '恢复历史会话成果失败：' + extractError(resultError)
        : '该轮尚未生成可恢复的看板成果（可能未完成规划或数据不可呈现），可回到左侧重新提问。'
    }
    initialized = true
    await refreshHistory()
    persistNow()
  } catch (err: any) {
    if (seq !== restoreSeq || disposed) return
    planResult.value = null
    planError.value = '恢复历史会话失败：' + extractError(err)
    initialized = true
    persistNow()
  } finally {
    if (seq === restoreSeq) restoring.value = false
  }
}

async function initialize() {
  await Promise.all([loadRoles(), loadModels(), refreshHistory()])
  selectAvailableModel()
  const snapshot = USER_ID ? loadWorkbenchSnapshot(KIND, USER_ID) : null
  if (snapshot) {
    if (snapshot.roleId && roles.value.some((r) => r.id === snapshot.roleId)) selectedRoleId.value = snapshot.roleId
    if (snapshot.modelId != null) selectAvailableModel(snapshot.modelId)
    if (typeof snapshot.draft === 'string') draft.value = snapshot.draft
    if (snapshot.conversationId && snapshot.lastTurnId) {
      await restoreConversation(snapshot.conversationId, snapshot.lastTurnId, snapshot)
      return
    }
    const restoredMessages = Array.isArray(snapshot.messages) ? snapshot.messages : []
    messages.value = restoredMessages.map((m) => ({ ...m }))
    messageSeq = restoredMessages.reduce((m, x) => Math.max(m, Number(x.id) || 0), restoredMessages.length)
    planError.value = snapshot.planError || ''
    initialAdjustments.value = snapshot.chartAdjustments ?? null
    chartAdjustments.value = snapshot.chartAdjustments ?? null
    initialized = true
    persistNow()
    return
  }
  initialized = true
}

const handleSend = async () => {
  const text = draft.value.trim()
  if (!text || busy.value) return
  if (!selectedRoleId.value) {
    roleError.value = roleError.value || '请先选择分析角色。'
    return
  }
  const roleId = selectedRoleId.value
  draft.value = ''
  planResult.value = null
  planError.value = ''
  regenError.value = ''
  lastTurnId.value = null
  initialAdjustments.value = null
  chartAdjustments.value = null
  messageSeq += 1
  messages.value.push({ id: messageSeq, role: 'user', content: text })
  const assistantIndex = messages.value.length
  messages.value.push({ id: messageSeq + 1, role: 'assistant', content: '', pending: true })
  scrollChatToBottom()
  scrollResultToTop()
  try {
    if (conversationId.value == null) {
      const created: any = await ChatConversationApi.createChatConversationMy({
        roleId,
        modelId: selectedModelId.value
      } as unknown as ChatConversationVO)
      conversationId.value = typeof created === 'object' && created ? created.id : created
    }
    if (conversationId.value == null) throw new Error('创建对话失败')
    chatLoading.value = true
    const reply: any = await ChatMessageApi.sendChatMessage(conversationId.value!, text)
    const send = reply?.send || {}
    const receive = reply?.receive || {}
    const assistant = messages.value[assistantIndex]
    if (assistant) {
      assistant.id = receive.id || assistant.id
      assistant.content = receive.content || '（本轮回复为空）'
      assistant.pending = false
    }
    chatLoading.value = false
    scrollChatToBottom()
    if (send.id == null) throw new Error('对话响应缺少本轮轮次编号，无法绑定已校验数据')
    lastTurnId.value = Number(send.id)
    planning.value = true
    scrollResultToTop()
    const result = await AdaptiveApi.planChart(conversationId.value!, send.id)
    if (!result) {
      planError.value = '未取得本轮已校验数据快照（可能是校验未启用或该轮没有可用数据），因此未生成看板方案。'
      return
    }
    initialAdjustments.value = null
    chartAdjustments.value = null
    planResult.value = result
    void refreshHistory()
  } catch (err: any) {
    const assistant = messages.value[assistantIndex]
    if (assistant) {
      assistant.pending = false
      if (!assistant.content) assistant.content = '本轮请求失败，未取得回复。'
      assistant.error = true
    }
    planError.value = '本轮对话或规划请求失败：' + extractError(err)
  } finally {
    chatLoading.value = false
    planning.value = false
    scrollChatToBottom()
    focusComposer()
    persistNow()
  }
}

const handleRegenerate = async () => {
  if (busy.value || regenerating.value) return
  const convId = conversationId.value
  const turnId = lastTurnId.value
  if (convId == null || turnId == null) {
    regenError.value = '当前没有可重新生成的已校验轮次，请先发起提问。'
    return
  }
  regenError.value = ''
  regenerating.value = true
  try {
    const result = await AdaptiveApi.planChart(convId, turnId)
    if (!result || !result.presentation) {
      regenError.value = '重新生成未返回可用方案，已保留当前看板（数据与筛选不变）。'
      return
    }
    // 与 T58 一致：重新生成成功的新方案回到 AI 原始布局（清除旧的手动调整与恢复态）。
    initialAdjustments.value = null
    chartAdjustments.value = null
    planResult.value = result
  } catch (err: any) {
    regenError.value = '重新生成失败：' + extractError(err) + '；已保留当前看板，数据与筛选不变。'
  } finally {
    regenerating.value = false
    persistNow()
  }
}

const useExample = async (example: string) => {
  if (busy.value) return
  if (!selectedRoleId.value) await loadRoles()
  if (!selectedRoleId.value || busy.value) return
  draft.value = example
  await handleSend()
}

const handleComposerKeydown = (event: KeyboardEvent) => {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing || composing.value) return
  event.preventDefault()
  handleSend()
}

watch(draft, () => { schedulePersist() })
watch(chartAdjustments, () => { schedulePersist() }, { deep: true })

onMounted(() => { void initialize() })

onDeactivated(() => {
  if (persistTimer) { clearTimeout(persistTimer); persistTimer = null }
  persistNow()
})

onBeforeUnmount(() => {
  if (persistTimer) { clearTimeout(persistTimer); persistTimer = null }
  if (initialized && !disposed) {
    saveWorkbenchSnapshot(KIND, USER_ID, buildSnapshot())
  }
  disposed = true
  restoreSeq += 1
})
</script>

<style scoped lang="scss">
.ai-workbench {
  --ai-accent: #2563eb;
  --ai-accent-soft: rgba(37, 99, 235, 0.1);
  --ai-border: var(--el-border-color-lighter);
  display: flex;
  align-items: stretch;
  gap: 16px;
  width: 100%;
  height: calc(100vh - var(--top-tool-height) - var(--tags-view-height) - var(--app-content-padding) - var(--app-content-padding));
  min-height: 440px;
  overflow: hidden;
  box-sizing: border-box;
}
.ai-pane { display: flex; flex-direction: column; min-width: 0; min-height: 0; height: 100%; overflow: hidden; box-sizing: border-box; border: 1px solid var(--ai-border); border-radius: 14px; background: var(--el-bg-color); box-shadow: 0 6px 22px rgba(15, 23, 42, 0.05); }
.ai-pane--left { flex: 0 0 clamp(340px, 36%, 520px); width: clamp(340px, 36%, 520px); }
.ai-pane--right { flex: 1 1 0; min-width: 0; }
.ai-pane__header { flex: 0 0 auto; display: flex; align-items: center; justify-content: space-between; gap: 12px; min-height: 62px; padding: 10px 16px; box-sizing: border-box; border-bottom: 1px solid var(--ai-border); background: linear-gradient(180deg, var(--el-fill-color-light) 0%, var(--el-bg-color) 100%); }
.ai-pane__header--conversation { flex-direction: column; align-items: stretch; justify-content: flex-start; gap: 8px; }
.ai-pane__heading { display: flex; align-items: center; gap: 10px; min-width: 0; }
.ai-pane__badge { display: inline-flex; flex: 0 0 auto; align-items: center; justify-content: center; width: 34px; height: 34px; border-radius: 10px; color: var(--ai-accent); background: var(--ai-accent-soft); font-size: 18px; }
.ai-pane__titles { min-width: 0; }
.ai-pane__title { overflow: hidden; color: var(--el-text-color-primary); font-size: 15px; font-weight: 600; line-height: 22px; text-overflow: ellipsis; white-space: nowrap; }
.ai-pane__subtitle { overflow: hidden; color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; text-overflow: ellipsis; white-space: nowrap; }
.ai-pane__status { display: inline-flex; flex: 0 0 auto; align-items: center; gap: 6px; color: var(--el-text-color-secondary); font-size: 12px; white-space: nowrap; }
.ai-pane__status-dot { display: inline-block; width: 6px; height: 6px; border-radius: 50%; background: var(--el-color-info-light-5); }
.ai-pane__status--ok .ai-pane__status-dot { background: var(--el-color-success); }
.ai-pane__status--warn .ai-pane__status-dot { background: var(--el-color-warning); }
.ai-pane__status--error .ai-pane__status-dot { background: var(--el-color-danger); }
.ai-pane__status--busy .ai-pane__status-dot { background: var(--el-color-primary); }
.ai-pane__body { flex: 1 1 auto; min-height: 0; overflow-x: hidden; overflow-y: auto; overscroll-behavior: contain; scrollbar-gutter: stable; box-sizing: border-box; padding: 16px; }
.ai-pane__body--chat { display: flex; flex-direction: column; background: var(--el-bg-color-page); }
.ai-pane__body--result { display: flex; flex-direction: column; background: radial-gradient(circle at 100% 0%, var(--ai-accent-soft) 0, transparent 34%), var(--el-bg-color); }
.ai-pane__footer { flex: 0 0 auto; padding: 12px 16px; border-top: 1px solid var(--ai-border); background: var(--el-bg-color); }
.inline-error { margin-bottom: 10px; padding: 8px 10px; border-radius: 8px; color: var(--el-color-danger); background: var(--el-color-danger-light-9); font-size: 12px; line-height: 18px; }
.ai-chat-empty { display: flex; flex-direction: column; flex: 0 0 auto; gap: 10px; margin: auto 0; padding: 8px 2px; }
.ai-chat-empty__icon { display: inline-flex; align-items: center; justify-content: center; width: 42px; height: 42px; border-radius: 12px; color: var(--ai-accent); background: var(--ai-accent-soft); font-size: 22px; }
.ai-chat-empty__title { margin: 0; color: var(--el-text-color-primary); font-size: 18px; font-weight: 600; line-height: 26px; }
.ai-chat-empty__text { margin: 0; color: var(--el-text-color-regular); font-size: 13px; line-height: 22px; }
.ai-examples { display: flex; flex-direction: column; gap: 8px; margin-top: 6px; }
.ai-examples__title { display: flex; align-items: center; gap: 6px; color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; }
.ai-example { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; padding: 10px 12px; border: 1px solid var(--ai-border); border-radius: 10px; color: var(--el-text-color-regular); background: var(--el-bg-color); font: inherit; font-size: 13px; line-height: 20px; text-align: left; cursor: pointer; transition: border-color 0.2s ease, color 0.2s ease, background 0.2s ease; }
.ai-example:hover:not(:disabled) { border-color: var(--ai-accent); color: var(--ai-accent); background: var(--ai-accent-soft); }
.ai-example:disabled { cursor: not-allowed; opacity: 0.6; }
.ai-example span { min-width: 0; }
.ai-example .el-icon, .ai-example svg { flex: 0 0 auto; }
.ai-messages { display: flex; flex-direction: column; flex: 0 0 auto; gap: 16px; }
.ai-message { display: flex; align-items: flex-start; gap: 8px; }
.ai-message--user { flex-direction: row-reverse; }
.ai-message__avatar { display: inline-flex; flex: 0 0 auto; align-items: center; justify-content: center; width: 28px; height: 28px; border-radius: 50%; color: var(--ai-accent); background: var(--ai-accent-soft); font-size: 15px; }
.ai-message--user .ai-message__avatar { color: var(--el-color-white); background: var(--ai-accent); }
.ai-message__main { max-width: calc(100% - 44px); min-width: 0; }
.ai-message--user .ai-message__main { display: flex; flex-direction: column; align-items: flex-end; }
.ai-message__role { margin-bottom: 4px; color: var(--el-text-color-secondary); font-size: 11px; line-height: 16px; }
.ai-message__bubble { padding: 9px 12px; border: 1px solid var(--ai-border); border-radius: 4px 12px 12px 12px; color: var(--el-text-color-primary); background: var(--el-bg-color); font-size: 13px; line-height: 21px; word-break: break-word; white-space: pre-wrap; }
.ai-message--user .ai-message__bubble { border-color: transparent; border-radius: 12px 4px 12px 12px; color: var(--el-color-white); background: var(--ai-accent); }
.ai-message__bubble--pending { color: var(--el-text-color-secondary); font-style: italic; }
.ai-message--error .ai-message__bubble { border-color: var(--el-color-danger-light-5); }
.ai-composer { border: 1px solid var(--el-border-color); border-radius: 12px; background: var(--el-bg-color); transition: border-color 0.2s ease; }
.ai-composer:focus-within { border-color: var(--ai-accent); }
.ai-composer__input { display: block; width: 100%; min-height: 66px; max-height: 132px; padding: 10px 12px 4px; border: none; outline: none; resize: none; box-sizing: border-box; color: var(--el-text-color-primary); background: transparent; font: inherit; font-size: 13px; line-height: 20px; }
.ai-composer__input::placeholder { color: var(--el-text-color-placeholder); }
.ai-composer__bar { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 6px 8px 8px 12px; }
.ai-composer__hint { overflow: hidden; color: var(--el-text-color-placeholder); font-size: 11px; line-height: 16px; text-overflow: ellipsis; white-space: nowrap; }
.dashboard-result { display: flex; flex-direction: column; gap: 14px; width: 100%; max-width: 860px; margin: 0 auto; flex: 0 0 auto; }
.regen-error { margin: 0; padding: 8px 10px; border-radius: 8px; color: var(--el-color-danger-dark-2, #b91c1c); background: var(--el-color-danger-light-9, #fef2f2); border: 1px solid var(--el-color-danger-light-5, #fecaca); font-size: 12px; line-height: 18px; overflow-wrap: anywhere; }
.ai-result-empty { display: flex; flex-direction: column; flex: 0 0 auto; align-items: center; width: 100%; max-width: 620px; margin: auto; padding: 8px; box-sizing: border-box; text-align: center; }
.ai-result-preview { width: 100%; max-width: 460px; margin-bottom: 22px; padding: 16px; box-sizing: border-box; border: 1px solid var(--ai-border); border-radius: 14px; background: var(--el-bg-color); box-shadow: 0 12px 32px rgba(15, 23, 42, 0.06); }
.report-preview { display: flex; flex-direction: column; gap: 14px; }
.report-preview__head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.report-preview__title, .report-preview__meta, .report-preview__row i { display: block; border-radius: 999px; background: linear-gradient(90deg, var(--el-fill-color) 0%, var(--ai-accent-soft) 100%); }
.report-preview__title { width: 38%; height: 10px; }
.report-preview__meta { width: 26%; height: 8px; opacity: 0.8; }
.report-preview__table { display: flex; flex-direction: column; gap: 8px; padding: 12px; border-radius: 10px; background: var(--el-fill-color-lighter); }
.report-preview__row { display: grid; grid-template-columns: 1.5fr 1fr 1fr 0.8fr; gap: 10px; }
.report-preview__row i { height: 8px; background: var(--el-fill-color-dark); }
.report-preview__row--head i { height: 9px; background: var(--ai-accent); opacity: 0.45; }
.ai-result-empty__title { margin: 0 0 8px; color: var(--el-text-color-primary); font-size: 20px; font-weight: 600; line-height: 28px; }
.ai-result-empty__text { margin: 0; max-width: 460px; color: var(--el-text-color-regular); font-size: 13px; line-height: 22px; }
.ai-capabilities { display: flex; flex-direction: column; align-items: center; gap: 10px; margin-top: 20px; }
.ai-capabilities__label { color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; }
.ai-capabilities__tags { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; }
.ai-capability { display: inline-flex; align-items: center; padding: 4px 10px; border: 1px solid var(--ai-border); border-radius: 999px; color: var(--el-text-color-regular); background: var(--el-bg-color); font-size: 12px; line-height: 18px; }
.ai-result-empty__note { display: inline-flex; align-items: center; gap: 6px; max-width: 100%; margin-top: 18px; padding: 8px 12px; border-radius: 8px; color: var(--el-text-color-secondary); background: var(--el-fill-color-lighter); font-size: 12px; line-height: 18px; text-align: left; }
.ai-result-empty__note .el-icon, .ai-result-empty__note svg { flex: 0 0 auto; color: var(--ai-accent); }
.result-state { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; min-height: 280px; padding: 24px; text-align: center; }
.result-state__spinner { width: 30px; height: 30px; border: 3px solid var(--ai-accent-soft); border-top-color: var(--ai-accent); border-radius: 50%; animation: ai-spin 0.9s linear infinite; }
.result-state__icon { display: inline-flex; align-items: center; justify-content: center; width: 46px; height: 46px; border-radius: 12px; color: var(--el-color-danger); background: var(--el-color-danger-light-9); font-size: 24px; }
.result-state__title { margin: 6px 0 0; color: var(--el-text-color-primary); font-size: 16px; font-weight: 600; }
.result-state__text { max-width: 560px; margin: 0; color: var(--el-text-color-regular); font-size: 13px; line-height: 22px; word-break: break-word; }
.result-state__hint { margin: 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; }
@keyframes ai-spin { to { transform: rotate(360deg); } }
.result-banner { display: flex; align-items: flex-start; gap: 10px; padding: 10px 12px; border-radius: 10px; font-size: 12px; line-height: 20px; }
.result-banner--warn { color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); border: 1px solid var(--el-color-warning-light-5); }
.result-banner p { margin: 2px 0 0; word-break: break-word; }
.plan-card { padding: 16px 18px; border: 1px solid var(--ai-border); border-radius: 14px; background: var(--el-bg-color); box-shadow: 0 6px 20px rgba(15, 23, 42, 0.04); }
.plan-card__top { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
.plan-card__title { margin: 0; color: var(--el-text-color-primary); font-size: 18px; font-weight: 600; line-height: 26px; }
.plan-card__subtitle { margin: 4px 0 0; color: var(--el-text-color-regular); font-size: 13px; line-height: 20px; }
.plan-card__badges { display: flex; flex: 0 0 auto; flex-wrap: wrap; justify-content: flex-end; gap: 6px; }
.plan-card__binding { margin: 12px 0 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; word-break: break-all; }
.plan-card__asof { margin: 4px 0 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 18px; }
.conditions-card, .plan-section { padding: 14px 16px; border: 1px solid var(--ai-border); border-radius: 12px; background: var(--el-bg-color); }
.section-heading { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; margin-bottom: 10px; color: var(--el-text-color-primary); font-size: 14px; font-weight: 600; }
.section-heading span { color: var(--el-text-color-secondary); font-size: 11px; font-weight: 400; }
.conditions-grid { display: grid; grid-template-columns: 52px 1fr; gap: 8px 10px; margin: 0; align-items: start; }
.conditions-grid dt { color: var(--el-text-color-secondary); font-size: 12px; line-height: 24px; }
.conditions-grid dd { display: flex; flex-wrap: wrap; gap: 6px; margin: 0; min-width: 0; }
.condition-chip { display: inline-flex; align-items: center; max-width: 100%; padding: 3px 9px; border-radius: 999px; color: var(--ai-accent); background: var(--ai-accent-soft); font-size: 12px; line-height: 18px; word-break: break-word; }
.condition-empty { color: var(--el-text-color-placeholder); font-size: 12px; line-height: 24px; }
.column-list { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; list-style: none; }
.column-item { display: flex; align-items: center; gap: 8px; min-height: 28px; padding: 4px 8px; border-radius: 8px; background: var(--el-fill-color-lighter); font-size: 12px; line-height: 18px; }
.column-index { display: inline-flex; flex: 0 0 auto; align-items: center; justify-content: center; width: 18px; height: 18px; border-radius: 50%; color: var(--ai-accent); background: var(--ai-accent-soft); font-size: 11px; }
.column-label { flex: 0 1 auto; min-width: 0; color: var(--el-text-color-primary); font-weight: 600; word-break: break-word; }
.column-meta { flex: 0 0 auto; color: var(--el-text-color-secondary); }
.column-unit { flex: 0 0 auto; padding: 0 5px; border-radius: 4px; color: var(--el-color-success-dark-2); background: var(--el-color-success-light-9); }
.column-code { margin-left: auto; flex: 0 1 auto; min-width: 0; color: var(--el-text-color-placeholder); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; word-break: break-all; text-align: right; }
.measure-list, .structure-list, .notes-list { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; list-style: none; color: var(--el-text-color-regular); font-size: 12px; line-height: 20px; }
.measure-list li { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.measure-list code { padding: 1px 6px; border-radius: 4px; background: var(--el-fill-color-light); color: var(--el-text-color-primary); font-size: 11px; }
.structure-list li { display: flex; gap: 10px; }
.structure-list li span { flex: 0 0 72px; color: var(--el-text-color-secondary); }
.structure-list li b { font-weight: 500; word-break: break-word; }
.notes-list li { position: relative; padding-left: 12px; }
.notes-list li::before { position: absolute; top: 8px; left: 2px; width: 4px; height: 4px; border-radius: 50%; background: var(--ai-accent); content: ''; }
.plan-boundary-note { display: flex; align-items: flex-start; gap: 6px; margin: 0; padding: 8px 10px; border-radius: 8px; color: var(--el-text-color-secondary); background: var(--el-fill-color-lighter); font-size: 11px; line-height: 18px; }
.plan-boundary-note .el-icon, .plan-boundary-note svg { flex: 0 0 auto; margin-top: 2px; color: var(--ai-accent); }
.chart-preview { display: flex; flex-direction: column; gap: 12px; padding: 14px 16px; border: 1px solid var(--ai-border); border-radius: 12px; background: var(--el-fill-color-lighter); }
.chart-preview__bars { display: flex; align-items: flex-end; gap: 10px; height: 96px; }
.chart-preview__bars i { display: block; flex: 1 1 0; min-width: 10px; border-radius: 6px 6px 2px 2px; background: linear-gradient(180deg, var(--ai-accent) 0%, rgba(37, 99, 235, 0.35) 100%); opacity: 0.75; }
.chart-preview__legend { display: flex; gap: 8px; }
.chart-preview__legend span { display: block; width: 48px; height: 7px; border-radius: 999px; background: var(--el-fill-color-dark); }
@media (max-width: 900px) {
  .ai-workbench { flex-direction: column; height: auto; min-height: 0; overflow: visible; }
  .ai-pane--left, .ai-pane--right { flex: 1 1 auto; width: 100%; height: auto; min-height: 360px; }
  .ai-pane__body { max-height: 60vh; }
}
</style>
