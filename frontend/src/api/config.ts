import api from './index'

export interface LlmProvider {
  provider: string
  model: string
  healthy: boolean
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

// 更新LLM配置
export function updateLlmConfig(data: Record<string, any>) {
  return api.put('/config/llm', data)
}

// 获取意图配置列表
export function getIntents(): Promise<{ code: number; data: IntentRecord[] }> {
  return api.get('/config/intents')
}

// 更新意图配置
export function updateIntent(id: number, data: Partial<IntentRecord>) {
  return api.put(`/config/intents/${id}`, data)
}
