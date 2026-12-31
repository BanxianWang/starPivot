<template>
  <div v-if="failedTools.length || permissionNotices.length" class="dataset-issues" data-testid="dataset-issues">
    <section v-if="failedTools.length" class="dataset-issue dataset-issue--warn" data-testid="failed-tools-notice" role="status">
      <strong>部分工具未成功返回（{{ failedTools.length }} 个）</strong>
      <p>以下成果仅基于其余成功工具的结果；未取到的部分不得解读为“无数据”“无异常”或“已全部取到”。</p>
      <ul>
        <li v-for="item in failedTools" :key="item.callSeq + ':' + item.tool">
          <code>{{ item.tool || '工具#' + item.callSeq }}</code>
          <span>{{ item.error || '未返回有效数据' }}</span>
        </li>
      </ul>
    </section>
    <section v-if="permissionNotices.length" class="dataset-issue dataset-issue--perm" data-testid="permission-trim-notice" role="status">
      <strong>当前角色字段权限已生效（{{ permissionNotices.length }} 条）</strong>
      <p v-for="(item, idx) in permissionNotices" :key="'perm' + idx">{{ item }}</p>
      <p>被权限裁剪的字段未返回、不会以 0 或“未知”占位，也不参与右栏与导出；如需查看请联系管理员为角色授予对应字段组。</p>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { AdaptivePlanResult } from '@/api/ai/adaptive/types'

defineOptions({ name: 'DatasetIssueBanner' })

const props = defineProps<{ result: AdaptivePlanResult }>()

const failedTools = computed(() => {
  const list: any[] = (props.result?.dataset as any)?.failedTools
  if (!Array.isArray(list)) return []
  return list.filter((x) => x && typeof x === 'object').map((x, i) => ({
    callSeq: Number(x.callSeq ?? i + 1),
    tool: String(x.tool ?? ''),
    error: x.error == null ? '' : String(x.error)
  }))
})

const permissionNotices = computed(() => {
  const list: any[] = (props.result?.dataset as any)?.warnings
  if (!Array.isArray(list)) return []
  const out: string[] = []
  for (const env of list) {
    const value = env && typeof env === 'object' ? env.value : undefined
    const v: any = value && typeof value === 'object' ? value : {}
    const code = String(v.code ?? env?.code ?? '')
    const detail = String(v.detail ?? v.message ?? (typeof value === 'string' ? value : ''))
    const field = String(v.field ?? '')
    if (code === 'FIELD_TRIMMED' || /权限裁剪|无(金额)?字段查看权限|字段组.*未授权|字段.*权限/.test(detail + ' ' + field)) {
      out.push((field ? '[' + field + '] ' : '') + (detail || '字段被当前角色权限裁剪'))
    }
  }
  return out
})
</script>

<style scoped>
.dataset-issues { display: flex; flex-direction: column; gap: 8px; flex: 0 0 auto; }
.dataset-issue { padding: 10px 12px; border-radius: 10px; font-size: 12px; line-height: 20px; word-break: break-word; }
.dataset-issue--warn { color: var(--el-color-warning-dark-2); background: var(--el-color-warning-light-9); border: 1px solid var(--el-color-warning-light-5); }
.dataset-issue--perm { color: #6d28d9; background: rgba(124, 58, 237, 0.07); border: 1px solid rgba(124, 58, 237, 0.22); }
.dataset-issue strong { display: block; font-weight: 600; }
.dataset-issue p { margin: 2px 0 0; }
.dataset-issue ul { margin: 6px 0 0; padding-left: 18px; }
.dataset-issue li { margin: 2px 0; }
.dataset-issue code { padding: 1px 5px; border-radius: 4px; background: rgba(15, 23, 42, 0.06); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; }
.dataset-issue li span { margin-left: 6px; }
</style>
