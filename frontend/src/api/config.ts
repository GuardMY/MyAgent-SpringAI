import api from './index'

export interface LlmProvider {
  provider: string
  model: string
  healthy: boolean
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

// 获取可用模型列表 (运行时健康状态)
export function getModels(): Promise<{ code: number; data: LlmProvider[] }> {
  return api.get('/config/models')
}

// 页面首次加载时主动请求一次模型健康检查；结果通过 SSE 返回。
export function refreshModelHealth() {
  return api.post('/agent/health')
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
