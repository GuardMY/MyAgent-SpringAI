import api from './index'

export interface LlmProvider {
  provider: string
  model: string
  healthy: boolean
}

/** 数据库中的 LLM 提供商配置 (含 id、apiKey 等完整字段) */
export interface LlmProviderConfig {
  id?: number
  provider: string
  apiKey?: string
  baseUrl: string
  model: string
  enabled: boolean
  preset: boolean
  sortOrder: number
  remark?: string
  createTime?: string
  updateTime?: string
}

export interface IntentRecord {
  id: number
  intentName: string
  intentType: string
  pattern: string
  priority: number
  enabled: boolean
  description: string
}

export interface HealthUpdateEvent {
  type: 'health_update'
  provider: string
  model: string
  healthy: boolean
}

// 获取Agent状态 (保留兼容)
export function getAgentStatus() {
  return api.get('/agent/status')
}

// 更新Agent配置
export function updateAgentConfig(defaultProvider: string) {
  return api.put('/agent/config', { defaultProvider })
}

// 获取可用模型列表 (运行时健康状态)
export function getModels(): Promise<{ code: number; data: LlmProvider[] }> {
  return api.get('/config/models')
}

/**
 * 订阅 LLM 健康状态 SSE 实时推送
 * @param onUpdate 收到健康状态更新时的回调
 * @returns EventSource 实例，调用 .close() 取消订阅
 */
export function subscribeModelHealth(onUpdate: (event: HealthUpdateEvent) => void): EventSource {
  const baseUrl = import.meta.env.VITE_API_BASE_URL || ''
  const url = `${baseUrl}/api/config/models/stream`
  const es = new EventSource(url)

  es.addEventListener('health-status', (e: MessageEvent) => {
    try {
      const data: HealthUpdateEvent = JSON.parse(e.data)
      onUpdate(data)
    } catch {
      // ignore parse errors
    }
  })

  es.onerror = () => {
    // SSE 连接错误，浏览器会自动重连
    console.warn('[SSE] health status stream error, will auto-reconnect')
  }

  return es
}

// 获取完整配置
export function getConfig() {
  return api.get('/config')
}

// 更新LLM配置 (切换默认提供商)
export function updateLlmConfig(data: Record<string, any>) {
  return api.put('/config/llm', data)
}

// ──────────────── LLM 提供商 CRUD ────────────────

/** 获取所有 LLM 提供商配置 (从数据库) */
export function getProviders(): Promise<{ code: number; data: LlmProviderConfig[] }> {
  return api.get('/config/providers')
}

/** 新增 LLM 提供商配置 */
export function addProvider(config: Partial<LlmProviderConfig>): Promise<{ code: number; data: LlmProviderConfig; message: string }> {
  return api.post('/config/providers', config)
}

/** 更新 LLM 提供商配置 */
export function updateProvider(id: number, config: Partial<LlmProviderConfig>): Promise<{ code: number; data: LlmProviderConfig }> {
  return api.put(`/config/providers/${id}`, config)
}

/** 删除 LLM 提供商配置 */
export function deleteProvider(id: number): Promise<{ code: number }> {
  return api.delete(`/config/providers/${id}`)
}

// ──────────────── 意图配置 ────────────────

// 获取意图配置列表
export function getIntents(): Promise<{ code: number; data: IntentRecord[] }> {
  return api.get('/config/intents')
}

// 更新意图配置
export function updateIntent(id: number, data: Partial<IntentRecord>) {
  return api.put(`/config/intents/${id}`, data)
}
