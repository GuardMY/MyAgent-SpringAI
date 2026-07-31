import api from './index'

export interface LlmProvider {
  provider: string
  model: string
  healthy: boolean
}

// 获取Agent状态
export function getAgentStatus() {
  return api.get('/agent/status')
}

// 更新Agent配置
export function updateAgentConfig(defaultProvider: string) {
  return api.put('/agent/config', { defaultProvider })
}

// 获取可用模型列表
export function getModels(): Promise<{ code: number; data: LlmProvider[] }> {
  return api.get('/config/models')
}

// 获取完整配置
export function getConfig() {
  return api.get('/config')
}

// 更新LLM配置
export function updateLlmConfig(data: Record<string, any>) {
  return api.put('/config/llm', data)
}
