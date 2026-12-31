import request from '@/config/axios'

// MCP 客户端 VO
export interface McpClientVO {
  id?: number
  name: string // 连接名（唯一）
  displayName?: string // 显示名
  configJson: string // mcpServers JSON 原文
  transport?: string // stdio / sse / streamable-http（派生）
  target?: string // 目标地址（派生）
  enabled?: boolean
  status?: string // UNTESTED / OK / FAILED / DEGRADED / DRAINING
  lastTestTime?: Date
  lastTestCostMs?: number
  lastError?: string
  toolCount?: number
  toolSnapshotJson?: string
  toolSnapshotTime?: Date
  sort?: number
  remark?: string
  createTime?: Date
}

export interface McpToolVO {
  name: string
  title?: string
  description?: string
  inputSchema?: string
}

export interface McpTestRespVO {
  ok: boolean
  costMs: number
  toolCount: number
  errorType?: string
  error?: string
  tools: McpToolVO[]
}

export interface McpSimpleVO {
  id: number
  name: string
  displayName: string
  toolCount: number
  status: string
}

export const McpClientApi = {
  getPage: async (params: any) => {
    return await request.get({ url: `/ai/mcp-client/page`, params })
  },
  get: async (id: number) => {
    return await request.get({ url: `/ai/mcp-client/get?id=` + id })
  },
  create: async (data: McpClientVO) => {
    return await request.post({ url: `/ai/mcp-client/create`, data })
  },
  update: async (data: McpClientVO) => {
    return await request.put({ url: `/ai/mcp-client/update`, data })
  },
  remove: async (id: number) => {
    return await request.delete({ url: `/ai/mcp-client/delete?id=` + id })
  },
  // 角色下拉：只有已启用项
  getSimpleList: async () => {
    return await request.get({ url: `/ai/mcp-client/simple-list` })
  },
  test: async (id: number) => {
    return await request.post({ url: `/ai/mcp-client/test?id=` + id })
  },
  testConfig: async (configJson: string) => {
    return await request.post({ url: `/ai/mcp-client/test-config`, data: { configJson } })
  },
  enable: async (id: number) => {
    return await request.put({ url: `/ai/mcp-client/enable?id=` + id })
  },
  disable: async (id: number) => {
    return await request.put({ url: `/ai/mcp-client/disable?id=` + id })
  },
  getTools: async (id: number) => {
    return await request.get({ url: `/ai/mcp-client/tools?id=` + id })
  },
  refreshTools: async (id: number) => {
    return await request.put({ url: `/ai/mcp-client/refresh-tools?id=` + id })
  },
  importConfig: async (configJson: string, overwrite: boolean) => {
    return await request.post({ url: `/ai/mcp-client/import`, data: { configJson, overwrite } })
  },
  getRoles: async (id: number) => {
    return await request.get({ url: `/ai/mcp-client/roles?id=` + id })
  },
  assignRoles: async (id: number, roleIds: number[]) => {
    return await request.put({ url: `/ai/mcp-client/assign-roles`, data: { id, roleIds } })
  }
}
