<template>
  <div class="conversation-toolbar" role="toolbar" aria-label="对话操作">
    <el-button
      class="toolbar-btn"
      type="primary"
      plain
      size="small"
      :disabled="disabled"
      :data-testid="`${kind}-new-conversation`"
      title="新建对话：清空当前输入与成果，开启一段新对话（原对话仍保留在历史会话中）"
      @click="emit('new-conversation')"
    >
      <span class="toolbar-btn__inner">
        <Icon icon="ep:plus" />
        <span>新建对话</span>
      </span>
    </el-button>

    <el-dropdown
      trigger="click"
      placement="bottom-start"
      popper-class="adaptive-toolbar-popper adaptive-history-popper"
      :disabled="disabled"
      :max-height="320"
      @command="onHistoryCommand"
    >
      <el-button
        class="toolbar-btn"
        size="small"
        :disabled="disabled"
        :data-testid="`${kind}-history-select`"
        title="选择历史会话：载入该会话的对话内容与已生成成果"
        aria-label="选择历史会话"
      >
        <span class="toolbar-btn__inner">
          <Icon icon="ep:clock" />
          <span>历史会话</span>
          <span v-if="history.length" class="toolbar-btn__count">{{ history.length }}</span>
          <Icon icon="ep:arrow-down" class="toolbar-btn__caret" />
        </span>
      </el-button>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item v-if="historyLoading && history.length === 0" disabled>
            正在加载历史会话…
          </el-dropdown-item>
          <el-dropdown-item v-else-if="history.length === 0" disabled>
            暂无历史会话
          </el-dropdown-item>
          <el-dropdown-item
            v-for="item in history"
            :key="item.conversationId"
            :command="item.conversationId"
            :data-conversation-id="item.conversationId"
            :class="['adaptive-option', { 'is-current': item.conversationId === conversationId }]"
            :data-testid="`${kind}-history-option`"
          >
            <span class="adaptive-option__main">
              <span class="adaptive-option__title">{{ item.title || '未命名会话' }}</span>
              <span class="adaptive-option__meta">{{ historyMeta(item) }}</span>
            </span>
            <Icon
              v-if="item.conversationId === conversationId"
              icon="ep:check"
              class="adaptive-option__check"
            />
            <button
              type="button"
              class="adaptive-option__delete"
              :data-testid="`${kind}-history-delete`"
              :aria-label="`删除历史会话：${item.title || '未命名会话'}`"
              title="删除历史会话"
              @click.stop="emit('delete-history', item.conversationId)"
            >
              <Icon icon="ep:delete" />
            </button>
          </el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>

    <el-dropdown
      trigger="click"
      placement="bottom-start"
      popper-class="adaptive-toolbar-popper adaptive-model-popper"
      :disabled="disabled"
      :max-height="320"
      @command="onModelCommand"
    >
      <el-button
        class="toolbar-btn"
        size="small"
        :disabled="disabled"
        :data-testid="`${kind}-model-select`"
        :title="`当前模型：${selectedModelName}。点击切换模型，切换后对当前对话的后续提问生效`"
        aria-label="选择模型"
      >
        <span class="toolbar-btn__inner">
          <Icon icon="ep:cpu" />
          <span class="toolbar-btn__role">模型：{{ selectedModelName }}</span>
          <Icon icon="ep:arrow-down" class="toolbar-btn__caret" />
        </span>
      </el-button>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item v-if="models.length === 0" disabled>暂无可用的对话模型</el-dropdown-item>
          <el-dropdown-item
            v-for="model in models"
            :key="model.id"
            :command="model.id"
            :data-model-id="model.id"
            :class="['adaptive-option', { 'is-current': model.id === selectedModelId }]"
            :data-testid="`${kind}-model-option`"
          >
            <span class="adaptive-option__main">
              <span class="adaptive-option__title">{{ model.name }}</span>
              <span v-if="model.model" class="adaptive-option__meta" :title="model.model">
                {{ model.model }}
              </span>
            </span>
            <Icon v-if="model.id === selectedModelId" icon="ep:check" class="adaptive-option__check" />
          </el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>

    <el-dropdown
      trigger="click"
      placement="bottom-start"
      popper-class="adaptive-toolbar-popper adaptive-role-popper"
      :disabled="disabled"
      :max-height="320"
      @command="onRoleCommand"
    >
      <el-button
        class="toolbar-btn"
        size="small"
        :disabled="disabled"
        :data-testid="`${kind}-role-select`"
        :title="`当前分析角色：${selectedRoleName}。点击切换角色，切换后将开启新对话`"
        aria-label="选择分析角色"
      >
        <span class="toolbar-btn__inner">
          <Icon icon="ep:user" />
          <span class="toolbar-btn__role">角色：{{ selectedRoleName }}</span>
          <Icon icon="ep:arrow-down" class="toolbar-btn__caret" />
        </span>
      </el-button>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item v-if="roles.length === 0" disabled>暂无可用的分析角色</el-dropdown-item>
          <el-dropdown-item
            v-for="role in roles"
            :key="role.id"
            :command="role.id"
            :data-role-id="role.id"
            :class="['adaptive-option', { 'is-current': role.id === selectedRoleId }]"
            :data-testid="`${kind}-role-option`"
          >
            <span class="adaptive-option__main">
              <span class="adaptive-option__title">{{ role.name }}</span>
              <span v-if="role.description" class="adaptive-option__meta" :title="role.description">
                {{ role.description }}
              </span>
            </span>
            <Icon v-if="role.id === selectedRoleId" icon="ep:check" class="adaptive-option__check" />
          </el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<script setup lang="ts">
import type { AdaptiveHistoryItem } from '@/api/ai/adaptive'
import type { ChatRoleVO } from '@/api/ai/model/chatRole'
import type { ModelVO } from '@/api/ai/model/model'

defineOptions({ name: 'AdaptiveConversationToolbar' })

const props = defineProps<{
  kind: 'report' | 'chart'
  history: AdaptiveHistoryItem[]
  historyLoading?: boolean
  roles: ChatRoleVO[]
  selectedRoleId?: number
  models: ModelVO[]
  selectedModelId?: number
  conversationId?: number | null
  disabled?: boolean
}>()

const emit = defineEmits<{
  (e: 'new-conversation'): void
  (e: 'select-history', conversationId: number): void
  (e: 'delete-history', conversationId: number): void
  (e: 'select-role', roleId: number): void
  (e: 'select-model', modelId: number): void
}>()

const selectedRoleName = computed(
  () => props.roles.find((role) => role.id === props.selectedRoleId)?.name || '未选择'
)
const selectedModelName = computed(
  () => props.models.find((model) => model.id === props.selectedModelId)?.name || '未选择'
)

const formatTime = (v?: string | null) => {
  if (!v) return ''
  const s = String(v).replace('T', ' ')
  return s.length >= 16 ? s.slice(5, 16) : s
}

const historyMeta = (item: AdaptiveHistoryItem) => {
  const title = item.title || '未命名会话'
  const roleName =
    item.roleId == null ? '' : props.roles.find((role) => role.id === item.roleId)?.name || ''
  const time = formatTime(item.updatedAt)
  // 会话标题默认可能是角色名，此时不再重复展示角色名，只保留时间。
  return [roleName && roleName !== title ? roleName : '', time]
    .filter(Boolean)
    .join(' · ') || `会话 #${item.conversationId}`
}

const onHistoryCommand = (command: number | string) => {
  const id = Number(command)
  if (Number.isFinite(id)) emit('select-history', id)
}

const onRoleCommand = (command: number | string) => {
  const id = Number(command)
  if (Number.isFinite(id)) emit('select-role', id)
}

const onModelCommand = (command: number | string) => {
  const id = Number(command)
  if (Number.isFinite(id)) emit('select-model', id)
}
</script>

<style scoped lang="scss">
.conversation-toolbar {
  display: flex;
  flex: 1 1 auto;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.conversation-toolbar :deep(.el-dropdown) {
  flex: 0 1 auto;
  min-width: 0;
  max-width: 100%;
}
.toolbar-btn {
  max-width: 100%;
  min-width: 0;
  margin-left: 0;
  padding-right: 7px;
  padding-left: 7px;
}
.toolbar-btn__inner {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  max-width: 100%;
}
.toolbar-btn__inner .el-icon,
.toolbar-btn__inner svg {
  flex: 0 0 auto;
}
.toolbar-btn__role {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.toolbar-btn__count {
  flex: 0 0 auto;
  min-width: 16px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--el-fill-color);
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 16px;
  text-align: center;
}
.toolbar-btn__caret {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

:global(.adaptive-toolbar-popper .el-dropdown-menu) {
  min-width: 220px;
  max-width: min(360px, 90vw);
  padding: 6px;
}
:global(.adaptive-history-popper .el-dropdown-menu) {
  min-width: 260px;
}
:global(.adaptive-toolbar-popper .el-dropdown-menu__item) {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 34px;
  padding: 7px 10px;
  border-radius: 6px;
  line-height: 18px;
  white-space: normal;
}
:global(.adaptive-toolbar-popper .el-dropdown-menu__item.adaptive-option.is-current) {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  font-weight: 600;
}
:global(.adaptive-toolbar-popper .adaptive-option__main) {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
:global(.adaptive-toolbar-popper .adaptive-option__title) {
  overflow: hidden;
  color: inherit;
  font-size: 13px;
  line-height: 18px;
  text-overflow: ellipsis;
  white-space: nowrap;
}
:global(.adaptive-toolbar-popper .adaptive-option__meta) {
  overflow: hidden;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  font-weight: 400;
  line-height: 16px;
  text-overflow: ellipsis;
  white-space: nowrap;
}
:global(.adaptive-toolbar-popper .adaptive-option__check) {
  flex: 0 0 auto;
  color: var(--el-color-primary);
  font-size: 14px;
}
.adaptive-option__delete {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  color: var(--el-text-color-secondary);
  background: transparent;
  cursor: pointer;
}
.adaptive-option__delete:hover {
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
}
</style>
