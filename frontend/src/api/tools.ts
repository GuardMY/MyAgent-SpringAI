import api from './index'

export interface ToolDefinition {
  name: string
  description: string
  parametersSchema?: Record<string, any>
  category: string
  requireAuth: boolean
  requiresApproval: boolean
  enabled: boolean
  timeout: number
}

export interface ToolStats {
  total: number
  function: number
  api: number
  mcp: number
}

// 获取所有工具
export function getTools(): Promise<{ code: number; data: ToolDefinition[] }> {
  return api.get('/tools')
}

// 获取工具详情
export function getTool(name: string) {
  return api.get(`/tools/${name}`)
}

// 注册工具
export function registerTool(tool: Partial<ToolDefinition>) {
  return api.post('/tools', tool)
}

// 卸载工具
export function unregisterTool(name: string) {
  return api.delete(`/tools/${name}`)
}

// 获取工具统计
export function getToolStats(): Promise<{ code: number; data: ToolStats }> {
  return api.get('/tools/stats')
}
