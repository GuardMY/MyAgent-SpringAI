import api from './index'

export interface ChatRequest {
  sessionId?: number | null
  message: string
  model?: string
  stream?: boolean
  userId?: string
}

export interface TokenUsage {
  promptTokens: number
  completionTokens: number
  totalTokens: number
}

export interface ChatResponse {
  sessionId: number
  messageId?: number
  content: string
  intentType?: string
  intentConfidence?: number
  tokenUsage?: TokenUsage
  taskPlan?: any
  /** SSE 完成事件标记 */
  type?: 'complete' | 'error'
  /** SSE 错误信息 */
  error?: string
}

/** SSE 完成事件（后端流式结束后推送） */
export interface StreamCompleteEvent {
  type: 'complete' | 'error'
  sessionId: number
  intentType?: string
  intentConfidence?: number
  tokenUsage?: TokenUsage
  taskPlan?: any
  content?: string
  error?: string
}

export interface ChatSession {
  id: number
  sessionName: string
  userId: string
  model: string
  status: string
  createTime: string
  updateTime: string
}

export interface ChatMessage {
  id: number
  sessionId: number
  role: string
  content: string
  tokenCount: number
  intentType: string
  intentConfidence?: number
  tokenUsage?: TokenUsage
  taskPlan?: any
  createTime: string
}

/** 流式请求超时时间（毫秒） */
const STREAM_TIMEOUT = 120_000

// 发送同步对话
export function sendMessage(data: ChatRequest): Promise<{ code: number; data: ChatResponse }> {
  return api.post('/chat/send', data)
}

/**
 * 发送流式对话 (SSE)
 * @param data 请求参数
 * @param onChunk 接收每个文本片段
 * @param onComplete 流式完成回调（携带完整元数据）
 * @param signal 可选的 AbortSignal，用于取消请求；不传则内部自动创建
 * @returns 内部创建的 AbortController（如果外部未传 signal），用于中断生成
 */
export async function streamMessage(
  data: ChatRequest,
  onChunk: (chunk: string) => void,
  onComplete?: (response: StreamCompleteEvent) => void,
  signal?: AbortSignal
): Promise<AbortController> {
  const controller = new AbortController()
  const timeoutId = setTimeout(() => controller.abort(), STREAM_TIMEOUT)

  // 如果外部传入了 signal，联动取消
  if (signal) {
    signal.addEventListener('abort', () => controller.abort())
  }

  try {
    const response = await fetch('/api/chat/stream', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
      },
      body: JSON.stringify(data),
      signal: controller.signal,
    })

    if (!response.ok) {
      throw new Error(`HTTP error! status: ${response.status}`)
    }

    const reader = response.body?.getReader()
    if (!reader) {
      throw new Error('Response body is not readable')
    }

    const decoder = new TextDecoder()
    let buffer = ''

    try {
      while (true) {
        const { done, value } = await reader.read()
        if (done) break

        buffer += decoder.decode(value, { stream: true })
        const lines = buffer.split('\n')
        buffer = lines.pop() || ''

        for (const line of lines) {
          // Spring WebFlux SSE 格式为 "data:<value>"（冒号后无空格）
          // SSE 规范允许冒号后有可选空格，兼容两种格式
          if (line.startsWith('data:')) {
            const dataStr = line.substring(5).trim()
            if (!dataStr) continue

            // 尝试解析 JSON（完成事件或错误事件）
            try {
              const json = JSON.parse(dataStr)
              if (json.type === 'complete') {
                if (onComplete) {
                  onComplete(json as StreamCompleteEvent)
                }
              } else if (json.type === 'error') {
                if (onComplete) {
                  onComplete(json as StreamCompleteEvent)
                }
              } else if (json.content) {
                // 其他带 content 字段的 JSON 视为内容块
                onChunk(json.content)
              }
            } catch {
              // 纯文本 chunk（token 级增量）
              onChunk(dataStr)
            }
          }
        }
      }

      // 处理最后剩余的 buffer（兼容有无空格两种 SSE 格式）
      if (buffer.startsWith('data:')) {
        const dataStr = buffer.substring(5).trim()
        if (dataStr) {
          try {
            const json = JSON.parse(dataStr)
            if (json.type === 'complete' || json.type === 'error') {
              if (onComplete) {
                onComplete(json as StreamCompleteEvent)
              }
            } else if (json.content) {
              onChunk(json.content)
            }
          } catch {
            onChunk(dataStr)
          }
        }
      }
    } finally {
      reader.releaseLock()
    }
  } finally {
    clearTimeout(timeoutId)
  }

  return controller
}

// 获取会话列表
export function getSessions(userId = 'default'): Promise<{ code: number; data: ChatSession[] }> {
  return api.get('/chat/sessions', { params: { userId } })
}

// 创建新会话
export function createSession(userId = 'default', model?: string) {
  return api.post('/chat/sessions', { userId, model })
}

// 获取会话消息
export function getSessionMessages(sessionId: number, limit = 50) {
  return api.get(`/chat/sessions/${sessionId}/messages`, { params: { limit } })
}

// 删除会话
export function deleteSession(sessionId: number) {
  return api.delete(`/chat/sessions/${sessionId}`)
}

// 重命名会话
export function renameSession(sessionId: number, sessionName: string) {
  return api.put(`/chat/sessions/${sessionId}`, { sessionName })
}
