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
  createTime: string
}

// 发送同步对话
export function sendMessage(data: ChatRequest): Promise<{ code: number; data: ChatResponse }> {
  return api.post('/chat/send', data)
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
