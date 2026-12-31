import request from '@/config/axios'
import type { AdaptivePlanResult, AiAdaptiveTurnResult } from './types'

/** T56 后台导出任务状态（NFR-10）。 */
export interface AdaptiveExportJobVO {
  jobId: string
  status: 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED'
  progress: number
  fileName: string
  rowCount: number
  error?: string | null
  elapsedMs?: number
  /** T59：看板 PDF 后台任务的导出页数（XLSX 任务无此字段） */
  pageCount?: number | null
}

export interface AdaptiveExportSortParam {
  key: string
  direction: 'asc' | 'desc'
  nulls?: 'first' | 'last'
}

/** T64 / FR-54：历史会话条目（当前用户拥有、且生成过该类型成果）。 */
export interface AdaptiveHistoryItem {
  conversationId: number
  title: string
  roleId: number | null
  modelId?: number | null
  model?: string | null
  lastTurnId: number
  kind: 'report' | 'chart'
  status: string
  stage?: string | null
  updatedAt?: string | null
}

/** T53 同源绑定只读入口：按对话 + 用户消息编号（turnId）取本轮已校验数据集与已生成的呈现方案。 */
export const AdaptiveApi = {
  getTurnResult: async (conversationId: number, turnId: number, kind: 'report' | 'chart' = 'report'): Promise<AiAdaptiveTurnResult | null> => {
    return await request.get({ url: '/ai/adaptive/turn-result', params: { conversationId, turnId, kind }, timeout: 60000 })
  },
  /**
   * T64 历史会话：只返回当前用户拥有、且生成过该类型成果的最近会话（按最近更新倒序）。
   * 用于刷新后从历史会话恢复当前或其它最近会话的对话、成果与生成配置。
   */
  getHistory: async (kind: 'report' | 'chart'): Promise<AdaptiveHistoryItem[]> => {
    return await request.get({ url: '/ai/adaptive/history', params: { kind }, timeout: 30000 })
  },
  /**
   * T54 对话驱动报表规划：基于该轮已校验数据集生成/更新 ReportPresentation v1.1。
   * 只产生声明式方案；数值由渲染层从同一份 dataset.rows 重算。
   */
  planReport: async (conversationId: number, turnId: number): Promise<AdaptivePlanResult | null> => {
    return await request.post({
      url: '/ai/adaptive/plan',
      // 模型规划 + 校验 + 至多一次重规划（实测 9–40s，留足余量）
      timeout: 240000,
      data: { conversationId, turnId, kind: 'report' }
    })
  },
  /**
   * T57 对话驱动看板规划：基于该轮已校验数据集生成/更新 DashboardPresentation v1.0（kind=chart）。
   * 只产生声明式看板方案（卡片/类型/字段编码/栅格布局）；图形与数值渲染归 T58。
   */
  planChart: async (conversationId: number, turnId: number): Promise<AdaptivePlanResult | null> => {
    return await request.post({
      url: '/ai/adaptive/plan',
      // 模型规划 + 校验 + 至多一次重规划（实测 9–40s，留足余量）
      timeout: 240000,
      data: { conversationId, turnId, kind: 'chart' }
    })
  },
  /**
   * T56：同步导出当前自适应列表全量 XLSX（跨全部分页；由服务端重算全量命中行）。
   * 超过同步阈值（默认 5000 行）时服务端会拒绝，调用方应改走 createReportExportJob。
   */
  exportReportXlsx: async (params: {
    conversationId: number
    turnId: number
    sortKey?: string
    sortDirection?: 'asc' | 'desc'
    sortNulls?: 'first' | 'last'
  }): Promise<Blob> => {
    return await request.download({ url: '/ai/adaptive/export/xlsx', params, timeout: 120000 })
  },
  /** T56：创建后台导出任务（行数超过同步阈值时走此路径，轮询进度）。 */
  createReportExportJob: async (data: {
    conversationId: number
    turnId: number
    kind: 'report'
    sort?: AdaptiveExportSortParam[]
  }): Promise<AdaptiveExportJobVO> => {
    return await request.post({ url: '/ai/adaptive/export/job', data, timeout: 60000 })
  },
  /** T56：查询后台导出任务进度（仅任务所有者可查，过期返回错误）。 */
  getReportExportJob: async (jobId: string): Promise<AdaptiveExportJobVO> => {
    return await request.get({ url: `/ai/adaptive/export/job/${jobId}`, timeout: 30000 })
  },
  /** T56：下载已完成的后台导出文件（XLSX Blob）。 */
  downloadReportExportJob: async (jobId: string): Promise<Blob> => {
    return await request.download({ url: `/ai/adaptive/export/job/${jobId}/download`, timeout: 120000 })
  },

  // ==================================================================== T59 / FR-49：看板导出 PDF
  /** T59：右栏当前查看态的声明式调整（仅类型覆盖与重排布局，不含任何业务数据）。 */
  exportChartPdf: async (params: {
    conversationId: number
    turnId: number
    kind?: 'chart'
    adjustments?: AdaptiveDashboardAdjustmentsParam
  }): Promise<Blob> => {
    return await request.download({
      url: '/ai/adaptive/export/pdf',
      params: {
        conversationId: params.conversationId,
        turnId: params.turnId,
        kind: params.kind ?? 'chart',
        adjustments: params.adjustments ? JSON.stringify(params.adjustments) : undefined
      },
      timeout: 120000
    })
  },
  /** T59：创建后台看板 PDF 导出任务（提交即返回，前端轮询进度；NFR-10）。 */
  createChartPdfExportJob: async (data: {
    conversationId: number
    turnId: number
    kind: 'chart'
    adjustments?: AdaptiveDashboardAdjustmentsParam
  }): Promise<AdaptiveExportJobVO> => {
    return await request.post({ url: '/ai/adaptive/export/pdf/job', data, timeout: 60000 })
  },
  /** T59：查询后台看板 PDF 导出任务进度（仅任务所有者可查）。 */
  getChartPdfExportJob: async (jobId: string): Promise<AdaptiveExportJobVO> => {
    return await request.get({ url: `/ai/adaptive/export/pdf/job/${jobId}`, timeout: 30000 })
  },
  /** T59：下载已完成的后台看板 PDF 导出文件。 */
  downloadChartPdfExportJob: async (jobId: string): Promise<Blob> => {
    return await request.download({ url: `/ai/adaptive/export/pdf/job/${jobId}/download`, timeout: 120000 })
  }
}

export interface AdaptiveDashboardLayoutParam {
  x: number
  y: number
  w: number
  h: number
}

export interface AdaptiveDashboardAdjustmentsParam {
  types: Record<string, string>
  layouts: Record<string, AdaptiveDashboardLayoutParam>
}

export type * from './types'
