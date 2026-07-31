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

// 发送同步对话
export function sendMessage(data: ChatRequest): Promise<{ code: number; data: ChatResponse }> {
  return api.post('/chat/send', data)
}

/**
 * 发送流式对话 (SSE)
 * @param data 请求参数
 * @param onChunk 接收每个文本片段
 * @param onComplete 流式完成回调
 */
export async function streamMessage(
  data: ChatRequest,
  onChunk: (chunk: string) => void,
  onComplete?: (response: ChatResponse) => void
): Promise<void> {
  const response = await fetch('/api/chat/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(data),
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
        if (line.startsWith('data: ')) {
          const dataStr = line.substring(6).trim()
          if (dataStr) {
            // 尝试解析 JSON 完成事件
            try {
              const json = JSON.parse(dataStr)
              if (json.type === 'complete' && onComplete) {
                onComplete(json as ChatResponse)
              } else if (json.content) {
                onChunk(json.content)
              }
            } catch {
              // 纯文本chunk
              onChunk(dataStr)
            }
          }
        }
      }
    }

    // 处理最后剩余的 buffer
    if (buffer.startsWith('data: ')) {
      const dataStr = buffer.substring(6).trim()
      if (dataStr) {
        onChunk(dataStr)
      }
    }
  } finally {
    reader.releaseLock()
  }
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
