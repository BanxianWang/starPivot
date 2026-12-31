import { useUserStore } from '@/store/modules/user'
import type { AdaptivePlanResult } from '@/api/ai/adaptive/types'
import type { DashboardAdjustments } from './chartModel'

/**
 * T64 / FR-54：AI 报表 / AI 图表 两页各自独立的页面状态快照。
 *
 * <p>只存浏览器 sessionStorage，按「用户编号 + 页面 kind」隔离；刷新或切换菜单后由工作台
 * 从历史会话/轮次接口重新取回服务端已校验数据（不信任本地缓存的业务行），本地快照负责
 * 记住“当前看哪条会话、哪一轮、角色、最近一次成果与手动调整”。不写服务端，不跨用户。
 */
export type AdaptiveWorkbenchKind = 'report' | 'chart'

export interface AdaptiveWorkbenchMessage {
  id: number
  role: 'user' | 'assistant'
  content: string
  error?: boolean
}

export interface AdaptiveReportViewState {
  page: number
  sort: Array<{ key: string; direction: 'asc' | 'desc'; nulls?: 'first' | 'last' }> | null
}

export interface AdaptiveWorkbenchSnapshot {
  version: 1
  kind: AdaptiveWorkbenchKind
  userId: number
  savedAt: number
  conversationId: number | null
  lastTurnId: number | null
  roleId: number | null
  modelId?: number | null
  messages: AdaptiveWorkbenchMessage[]
  planResult: AdaptivePlanResult | null
  planError: string
  draft: string
  reportView?: AdaptiveReportViewState | null
  chartAdjustments?: DashboardAdjustments | null
}

export function currentUserId(): number {
  try {
    const store = useUserStore()
    return Number(store.getUser?.id || 0)
  } catch {
    return 0
  }
}

function storageKey(kind: AdaptiveWorkbenchKind, userId: number): string {
  return 'starpivot:adaptive:v1:' + userId + ':' + kind
}

export function loadWorkbenchSnapshot(kind: AdaptiveWorkbenchKind, userId: number): AdaptiveWorkbenchSnapshot | null {
  if (typeof window === 'undefined' || !window.sessionStorage) return null
  try {
    const raw = window.sessionStorage.getItem(storageKey(kind, userId))
    if (!raw) return null
    const parsed: any = JSON.parse(raw)
    if (!parsed || parsed.version !== 1 || parsed.kind !== kind || Number(parsed.userId) !== Number(userId)) return null
    return parsed as AdaptiveWorkbenchSnapshot
  } catch {
    return null
  }
}

export function saveWorkbenchSnapshot(
  kind: AdaptiveWorkbenchKind,
  userId: number,
  snapshot: Omit<AdaptiveWorkbenchSnapshot, 'version' | 'kind' | 'userId' | 'savedAt'>
): void {
  if (typeof window === 'undefined' || !window.sessionStorage) return
  try {
    const data: AdaptiveWorkbenchSnapshot = {
      version: 1,
      kind,
      userId,
      savedAt: Date.now(),
      ...snapshot
    }
    window.sessionStorage.setItem(storageKey(kind, userId), JSON.stringify(data))
  } catch {
    // 两栏成果可能较大；超出 sessionStorage 配额时不影响页面继续使用，只失去刷新恢复。
  }
}

export function clearWorkbenchSnapshot(kind: AdaptiveWorkbenchKind, userId: number): void {
  if (typeof window === 'undefined' || !window.sessionStorage) return
  try {
    window.sessionStorage.removeItem(storageKey(kind, userId))
  } catch {
    // ignore
  }
}
