<template>
  <section
    class="ai-workbench"
    :class="`ai-workbench--${kind}`"
    :data-kind="kind"
    data-testid="ai-workbench"
    :aria-label="`${copy.title}：左侧对话，右侧自适应成果`"
  >
    <!-- 左栏：AI 对话（独立滚动区 + 固定输入区） -->
    <section
      class="ai-pane ai-pane--left"
      data-testid="workbench-left"
      :aria-label="`${copy.title}对话`"
    >
      <header class="ai-pane__header">
        <div class="ai-pane__heading">
          <span class="ai-pane__badge">
            <Icon :icon="copy.leftIcon" />
          </span>
          <div class="ai-pane__titles">
            <div class="ai-pane__title">{{ copy.leftTitle }}</div>
            <div class="ai-pane__subtitle">{{ copy.leftSubtitle }}</div>
          </div>
        </div>
        <el-tag class="ai-pane__tag" size="small" effect="plain" round>对话</el-tag>
      </header>

      <div
        ref="chatScrollRef"
        class="ai-pane__body ai-pane__body--chat"
        data-testid="left-scroll"
      >
        <div v-if="messages.length === 0" class="ai-chat-empty" data-testid="chat-empty">
          <div class="ai-chat-empty__icon">
            <Icon :icon="kind === 'report' ? 'ep:tickets' : 'ep:trend-charts'" />
          </div>
          <h3 class="ai-chat-empty__title">{{ copy.welcomeTitle }}</h3>
          <p class="ai-chat-empty__text">{{ copy.welcomeText }}</p>
          <div class="ai-examples">
            <div class="ai-examples__title">
              <Icon icon="ep:magic-stick" />
              <span>{{ copy.examplesTitle }}</span>
            </div>
            <button
              v-for="example in copy.examples"
              :key="example"
              type="button"
              class="ai-example"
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
            :class="`ai-message--${item.role}`"
            :data-role="item.role"
          >
            <div class="ai-message__avatar">
              <Icon :icon="item.role === 'user' ? 'ep:user' : copy.leftIcon" />
            </div>
            <div class="ai-message__main">
              <div class="ai-message__role">
                {{ item.role === 'user' ? '我' : '骨架提示' }}
              </div>
              <div class="ai-message__bubble">{{ item.text }}</div>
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
            :aria-label="`${copy.title}输入问题`"
            data-testid="composer-input"
            @keydown="handleComposerKeydown"
            @compositionstart="composing = true"
            @compositionend="composing = false"
          ></textarea>
          <div class="ai-composer__bar">
            <span class="ai-composer__hint">Enter 发送 · Shift + Enter 换行</span>
            <el-button
              type="primary"
              size="small"
              :disabled="!canSend"
              data-testid="composer-send"
              @click="handleSend"
            >
              发送
            </el-button>
          </div>
        </div>
      </footer>
    </section>

    <!-- 右栏：自适应成果（独立滚动区，不挤占左栏） -->
    <section
      class="ai-pane ai-pane--right"
      data-testid="workbench-right"
      :aria-label="`${copy.title}成果区`"
    >
      <header class="ai-pane__header">
        <div class="ai-pane__heading">
          <span class="ai-pane__badge">
            <Icon :icon="copy.resultIcon" />
          </span>
          <div class="ai-pane__titles">
            <div class="ai-pane__title">{{ copy.resultTitle }}</div>
            <div class="ai-pane__subtitle">{{ copy.resultSubtitle }}</div>
          </div>
        </div>
        <span class="ai-pane__status">
          <i class="ai-pane__status-dot"></i>
          尚未生成
        </span>
      </header>

      <div ref="resultScrollRef" class="ai-pane__body ai-pane__body--result" data-testid="right-scroll">
        <div class="ai-result-empty" :data-testid="`${kind}-result`">
          <div class="ai-result-preview" :class="`ai-result-preview--${kind}`" aria-hidden="true">
            <div v-if="kind === 'report'" class="report-preview">
              <div class="report-preview__head">
                <span class="report-preview__title"></span>
                <span class="report-preview__meta"></span>
              </div>
              <div class="report-preview__table">
                <div class="report-preview__row report-preview__row--head">
                  <i></i><i></i><i></i><i></i>
                </div>
                <div v-for="row in 4" :key="row" class="report-preview__row">
                  <i></i><i></i><i></i><i></i>
                </div>
              </div>
            </div>
            <div v-else class="dashboard-preview">
              <div class="dashboard-preview__card dashboard-preview__card--bar">
                <span class="dashboard-preview__caption"></span>
                <div class="dashboard-preview__bars">
                  <i v-for="(height, index) in [48, 72, 56, 88, 64, 80]" :key="index" :style="{ height: height + '%' }"></i>
                </div>
              </div>
              <div class="dashboard-preview__card dashboard-preview__card--pie">
                <span class="dashboard-preview__caption"></span>
                <div class="dashboard-preview__ring"></div>
              </div>
              <div class="dashboard-preview__card dashboard-preview__card--line">
                <span class="dashboard-preview__caption"></span>
                <div class="dashboard-preview__line">
                  <svg viewBox="0 0 100 40" preserveAspectRatio="none">
                    <polyline
                      points="0,32 18,24 36,28 54,12 72,18 100,6"
                      fill="none"
                      stroke="currentColor"
                      stroke-width="3"
                      stroke-linecap="round"
                      stroke-linejoin="round"
                    />
                  </svg>
                </div>
              </div>
              <div class="dashboard-preview__card dashboard-preview__card--kpi">
                <span class="dashboard-preview__caption"></span>
                <span class="dashboard-preview__kpi"></span>
                <span class="dashboard-preview__kpi-sub"></span>
              </div>
            </div>
          </div>

          <h3 class="ai-result-empty__title">{{ copy.emptyTitle }}</h3>
          <p class="ai-result-empty__text">{{ copy.emptyText }}</p>

          <div class="ai-capabilities">
            <span class="ai-capabilities__label">{{ copy.capabilitiesLabel }}</span>
            <div class="ai-capabilities__tags">
              <span v-for="capability in copy.capabilities" :key="capability" class="ai-capability">
                {{ capability }}
              </span>
            </div>
          </div>

          <div class="ai-result-empty__note">
            <Icon icon="ep:lock" />
            <span>{{ copy.safetyNote }}</span>
          </div>
        </div>
      </div>
    </section>
  </section>
</template>

<script setup lang="ts">
import { ADAPTIVE_WORKBENCH_COPY, type AdaptiveWorkbenchKind } from './workbenchConfig'

interface AdaptiveChatMessage {
  id: number
  role: 'user' | 'assistant'
  text: string
}

const props = defineProps<{
  kind: AdaptiveWorkbenchKind
}>()

const copy = computed(() => ADAPTIVE_WORKBENCH_COPY[props.kind])

const chatScrollRef = ref<HTMLElement>()
const composerRef = ref<HTMLTextAreaElement>()
const draft = ref('')
const messages = ref<AdaptiveChatMessage[]>([])
const composing = ref(false)
let messageSeq = 0

const canSend = computed(() => draft.value.trim().length > 0)

const focusComposer = () => {
  nextTick(() => composerRef.value?.focus())
}

const useExample = (example: string) => {
  draft.value = example
  focusComposer()
}

const scrollChatToBottom = () => {
  nextTick(() => {
    const el = chatScrollRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

const handleSend = () => {
  const text = draft.value.trim()
  if (!text) return
  messageSeq += 1
  messages.value.push({ id: messageSeq, role: 'user', text })
  messageSeq += 1
  messages.value.push({ id: messageSeq, role: 'assistant', text: copy.value.skeletonReply })
  draft.value = ''
  scrollChatToBottom()
  focusComposer()
}

const handleComposerKeydown = (event: KeyboardEvent) => {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing || composing.value) return
  event.preventDefault()
  handleSend()
}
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
  height: calc(
    100vh - var(--top-tool-height) - var(--tags-view-height) - var(--app-content-padding) -
      var(--app-content-padding)
  );
  min-height: 440px;
  overflow: hidden;
  box-sizing: border-box;
}

.ai-workbench--chart {
  --ai-accent: #7c3aed;
  --ai-accent-soft: rgba(124, 58, 237, 0.1);
}

.ai-pane {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  height: 100%;
  overflow: hidden;
  box-sizing: border-box;
  border: 1px solid var(--ai-border);
  border-radius: 14px;
  background: var(--el-bg-color);
  box-shadow: 0 6px 22px rgba(15, 23, 42, 0.05);
}

.ai-pane--left {
  flex: 0 0 clamp(340px, 36%, 520px);
  width: clamp(340px, 36%, 520px);
}

.ai-pane--right {
  flex: 1 1 0;
  min-width: 0;
}

.ai-pane__header {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 62px;
  padding: 10px 16px;
  box-sizing: border-box;
  border-bottom: 1px solid var(--ai-border);
  background: linear-gradient(180deg, var(--el-fill-color-light) 0%, var(--el-bg-color) 100%);
}

.ai-pane__heading {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.ai-pane__badge {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  color: var(--ai-accent);
  background: var(--ai-accent-soft);
  font-size: 18px;
}

.ai-pane__titles {
  min-width: 0;
}

.ai-pane__title {
  overflow: hidden;
  color: var(--el-text-color-primary);
  font-size: 15px;
  font-weight: 600;
  line-height: 22px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ai-pane__subtitle {
  overflow: hidden;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 18px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ai-pane__tag {
  flex: 0 0 auto;
  border-color: var(--ai-accent);
  color: var(--ai-accent);
  background: var(--ai-accent-soft);
}

.ai-pane__status {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.ai-pane__status-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--el-color-info-light-5);
}

.ai-pane__body {
  flex: 1 1 auto;
  min-height: 0;
  overflow-x: hidden;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-gutter: stable;
  box-sizing: border-box;
  padding: 16px;
}

.ai-pane__body--chat {
  display: flex;
  flex-direction: column;
  background: var(--el-bg-color-page);
}

.ai-pane__body--result {
  display: flex;
  flex-direction: column;
  background:
    radial-gradient(circle at 100% 0%, var(--ai-accent-soft) 0, transparent 34%),
    var(--el-bg-color);
}

.ai-pane__footer {
  flex: 0 0 auto;
  padding: 12px 16px;
  border-top: 1px solid var(--ai-border);
  background: var(--el-bg-color);
}

.ai-chat-empty {
  display: flex;
  flex-direction: column;
  flex: 0 0 auto;
  gap: 10px;
  margin: auto 0;
  padding: 8px 2px;
}

.ai-chat-empty__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  color: var(--ai-accent);
  background: var(--ai-accent-soft);
  font-size: 22px;
}

.ai-chat-empty__title {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 18px;
  font-weight: 600;
  line-height: 26px;
}

.ai-chat-empty__text {
  margin: 0;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 22px;
}

.ai-examples {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 6px;
}

.ai-examples__title {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 18px;
}

.ai-example {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--ai-border);
  border-radius: 10px;
  color: var(--el-text-color-regular);
  background: var(--el-bg-color);
  font: inherit;
  font-size: 13px;
  line-height: 20px;
  text-align: left;
  cursor: pointer;
  transition:
    border-color 0.2s ease,
    color 0.2s ease,
    background-color 0.2s ease;
}

.ai-example:hover {
  border-color: var(--ai-accent);
  color: var(--ai-accent);
  background: var(--ai-accent-soft);
}

.ai-example span {
  min-width: 0;
}

.ai-example .el-icon,
.ai-example svg {
  flex: 0 0 auto;
}

.ai-messages {
  display: flex;
  flex-direction: column;
  flex: 0 0 auto;
  gap: 16px;
}

.ai-message {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.ai-message--user {
  flex-direction: row-reverse;
}

.ai-message__avatar {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 50%;
  color: var(--ai-accent);
  background: var(--ai-accent-soft);
  font-size: 15px;
}

.ai-message--user .ai-message__avatar {
  color: var(--el-color-white);
  background: var(--ai-accent);
}

.ai-message__main {
  max-width: calc(100% - 44px);
  min-width: 0;
}

.ai-message--user .ai-message__main {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
}

.ai-message__role {
  margin-bottom: 4px;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 16px;
}

.ai-message__bubble {
  padding: 9px 12px;
  border-radius: 4px 12px 12px 12px;
  color: var(--el-text-color-primary);
  background: var(--el-bg-color);
  border: 1px solid var(--ai-border);
  font-size: 13px;
  line-height: 21px;
  word-break: break-word;
  white-space: pre-wrap;
}

.ai-message--user .ai-message__bubble {
  border-color: transparent;
  border-radius: 12px 4px 12px 12px;
  color: var(--el-color-white);
  background: var(--ai-accent);
}

.ai-composer {
  border: 1px solid var(--el-border-color);
  border-radius: 12px;
  background: var(--el-bg-color);
  transition: border-color 0.2s ease;
}

.ai-composer:focus-within {
  border-color: var(--ai-accent);
}

.ai-composer__input {
  display: block;
  width: 100%;
  min-height: 66px;
  max-height: 132px;
  padding: 10px 12px 4px;
  border: none;
  outline: none;
  resize: none;
  box-sizing: border-box;
  color: var(--el-text-color-primary);
  background: transparent;
  font: inherit;
  font-size: 13px;
  line-height: 20px;
}

.ai-composer__input::placeholder {
  color: var(--el-text-color-placeholder);
}

.ai-composer__bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 8px 8px 12px;
}

.ai-composer__hint {
  overflow: hidden;
  color: var(--el-text-color-placeholder);
  font-size: 11px;
  line-height: 16px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ai-result-empty {
  display: flex;
  flex-direction: column;
  flex: 0 0 auto;
  align-items: center;
  width: 100%;
  max-width: 620px;
  margin: auto;
  padding: 8px;
  box-sizing: border-box;
  text-align: center;
}

.ai-result-preview {
  width: 100%;
  max-width: 460px;
  margin-bottom: 22px;
  padding: 16px;
  box-sizing: border-box;
  border: 1px solid var(--ai-border);
  border-radius: 14px;
  background: var(--el-bg-color);
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.06);
}

.report-preview {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.report-preview__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.report-preview__title,
.report-preview__meta,
.report-preview__row i,
.dashboard-preview__caption,
.dashboard-preview__kpi,
.dashboard-preview__kpi-sub {
  display: block;
  border-radius: 999px;
  background: linear-gradient(90deg, var(--el-fill-color) 0%, var(--ai-accent-soft) 100%);
}

.report-preview__title {
  width: 38%;
  height: 10px;
}

.report-preview__meta {
  width: 26%;
  height: 8px;
  opacity: 0.8;
}

.report-preview__table {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  border-radius: 10px;
  background: var(--el-fill-color-lighter);
}

.report-preview__row {
  display: grid;
  grid-template-columns: 1.5fr 1fr 1fr 0.8fr;
  gap: 10px;
}

.report-preview__row i {
  height: 8px;
  background: var(--el-fill-color-dark);
}

.report-preview__row--head i {
  height: 9px;
  background: var(--ai-accent);
  opacity: 0.45;
}

.report-preview__row:not(.report-preview__row--head) i:nth-child(2) {
  opacity: 0.7;
}

.report-preview__row:not(.report-preview__row--head) i:nth-child(3) {
  opacity: 0.55;
}

.report-preview__row:not(.report-preview__row--head) i:nth-child(4) {
  opacity: 0.8;
}

.dashboard-preview {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.dashboard-preview__card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 88px;
  padding: 12px;
  box-sizing: border-box;
  border: 1px solid var(--ai-border);
  border-radius: 10px;
  background: var(--el-bg-color);
  text-align: left;
}

.dashboard-preview__caption {
  width: 42%;
  height: 8px;
}

.dashboard-preview__bars {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 52px;
  padding: 0 2px;
}

.dashboard-preview__bars i {
  flex: 1;
  border-radius: 4px 4px 2px 2px;
  background: var(--ai-accent);
  opacity: 0.75;
}

.dashboard-preview__bars i:nth-child(even) {
  opacity: 0.38;
}

.dashboard-preview__pie {
  align-items: center;
}

.dashboard-preview__ring {
  width: 56px;
  height: 56px;
  margin: 2px auto 0;
  border-radius: 50%;
  background: conic-gradient(var(--ai-accent) 0 46%, var(--ai-accent-soft) 46% 78%, var(--el-fill-color-dark) 78% 100%);
  -webkit-mask: radial-gradient(circle, transparent 0 18px, #000 19px);
  mask: radial-gradient(circle, transparent 0 18px, #000 19px);
}

.dashboard-preview__line {
  height: 52px;
  color: var(--ai-accent);
}

.dashboard-preview__line svg {
  display: block;
  width: 100%;
  height: 100%;
}

.dashboard-preview__kpi {
  width: 54%;
  height: 18px;
  border-radius: 6px;
  background: var(--ai-accent);
  opacity: 0.6;
}

.dashboard-preview__kpi-sub {
  width: 34%;
  height: 8px;
}

.ai-result-empty__title {
  margin: 0 0 8px;
  color: var(--el-text-color-primary);
  font-size: 20px;
  font-weight: 600;
  line-height: 28px;
}

.ai-result-empty__text {
  margin: 0;
  max-width: 460px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 22px;
}

.ai-capabilities {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  margin-top: 20px;
}

.ai-capabilities__label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 18px;
}

.ai-capabilities__tags {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
}

.ai-capability {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  border: 1px solid var(--ai-border);
  border-radius: 999px;
  color: var(--el-text-color-regular);
  background: var(--el-bg-color);
  font-size: 12px;
  line-height: 18px;
}

.ai-result-empty__note {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  margin-top: 18px;
  padding: 8px 12px;
  border-radius: 8px;
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-lighter);
  font-size: 12px;
  line-height: 18px;
  text-align: left;
}

.ai-result-empty__note .el-icon,
.ai-result-empty__note svg {
  flex: 0 0 auto;
  color: var(--ai-accent);
}

@media (max-width: 900px) {
  .ai-workbench {
    flex-direction: column;
    height: auto;
    min-height: 0;
    overflow: visible;
  }

  .ai-pane--left,
  .ai-pane--right {
    flex: 1 1 auto;
    width: 100%;
    height: auto;
    min-height: 360px;
  }

  .ai-pane__body {
    max-height: 60vh;
  }
}
</style>
