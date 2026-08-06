import api from './index'
import { refreshToken as refreshAuthToken } from './auth'
import {
  clearStoredAuth,
  getAccessToken,
  getRefreshToken,
  updateStoredAccessToken,
} from '@/auth/token'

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
  toolCalls?: ToolCallInfo[]
  type?: 'complete' | 'error'
  error?: string
}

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

export interface StreamChunkEvent {
  type: 'content' | 'reasoning'
  content: string
}

export interface StreamSessionEvent {
  type: 'session'
  sessionId: number
  sessionName?: string
  userId?: string
  model?: string | null
  status?: string
}

/** 工具调用开始事件（后端在 LLM 决定调用工具时推送） */
export interface ToolCallEvent {
  type: 'tool_call'
  round: number
  name: string
  arguments?: unknown
}

/** 工具执行结果事件 */
export interface ToolResultEvent {
  type: 'tool_result'
  round: number
  name: string
  arguments?: unknown
  success: boolean
  durationMs?: number
  result?: string
  /** Search request completed, but the returned pages did not directly support an answer. */
  evidenceFound?: boolean
  resultCount?: number
  relevantCount?: number
  degraded?: boolean
}

export type ToolEvent = ToolCallEvent | ToolResultEvent

/** 工具调用记录（随消息持久化展示） */
export interface ToolCallInfo {
  toolName: string
  arguments?: string
  success: boolean
  durationMs: number
  result?: string
  round?: number
  evidenceFound?: boolean
  resultCount?: number
  relevantCount?: number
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
  toolCalls?: ToolCallInfo[]
  /** 思考过程全文（前端流式阶段持久化到消息） */
  reasoning?: string
  /** 后端消息元数据 JSON（含 reasoning，刷新后恢复用） */
  metadataJson?: string
  createTime: string
}

const STREAM_TIMEOUT = 120_000

async function refreshStreamAccessToken(): Promise<string | null> {
  const refreshToken = getRefreshToken()
  if (!refreshToken) return null
  try {
    const response: any = await refreshAuthToken(refreshToken)
    const payload = response?.data ?? response
    if (!payload || typeof payload.accessToken !== 'string') return null
    updateStoredAccessToken(
      payload.accessToken,
      typeof payload.expiresIn === 'number' ? payload.expiresIn : 3600,
      typeof payload.tokenType === 'string' ? payload.tokenType : undefined,
    )
    return payload.accessToken
  } catch {
    return null
  }
}

function expireAuthSession() {
  clearStoredAuth()
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent('myagent-auth-expired'))
  }
}

export function sendMessage(data: ChatRequest): Promise<{ code: number; data: ChatResponse }> {
  return api.post('/chat/send', data)
}

/**
 * Send a chat message over Server-Sent Events.
 *
 * The backend emits one SSE event for each text chunk and a final JSON event.
 * Parsing event boundaries (rather than individual newline characters) keeps
 * embedded newlines in model output and allows the UI to update per chunk.
 */
export async function streamMessage(
  data: ChatRequest,
  onChunk: (chunk: StreamChunkEvent) => void,
  onComplete?: (response: StreamCompleteEvent) => void,
  onSession?: (session: StreamSessionEvent) => void,
  signal?: AbortSignal,
  onToolEvent?: (event: ToolEvent) => void,
  onStatus?: (message: string) => void
): Promise<AbortController> {
  const controller = new AbortController()
  const timeoutId = setTimeout(() => controller.abort(), STREAM_TIMEOUT)
  const abortHandler = () => controller.abort()

  if (signal) {
    if (signal.aborted) controller.abort()
    signal.addEventListener('abort', abortHandler, { once: true })
  }

  const handleEvent = (rawEvent: string) => {
    const dataLines = rawEvent
      .split(/\r?\n/)
      .filter(line => line.startsWith('data:'))
      .map(line => line.startsWith('data: ') ? line.substring(6) : line.substring(5))

    if (dataLines.length === 0) return
    const dataText = dataLines.join('\n')
    if (!dataText || dataText === '[DONE]') return

    try {
      const json = JSON.parse(dataText) as {
        type?: string
        content?: unknown
        sessionId?: unknown
        sessionName?: unknown
        userId?: unknown
        model?: unknown
        status?: unknown
        round?: unknown
        name?: unknown
        arguments?: unknown
        success?: unknown
        durationMs?: unknown
        result?: unknown
        evidenceFound?: unknown
        resultCount?: unknown
        relevantCount?: unknown
        degraded?: unknown
      }
      if (json.type === 'complete' || json.type === 'error') {
        onComplete?.(json as StreamCompleteEvent)
      } else if (json.type === 'session' && typeof json.sessionId === 'number') {
        onSession?.({
          type: 'session',
          sessionId: json.sessionId,
          sessionName: typeof json.sessionName === 'string' ? json.sessionName : undefined,
          userId: typeof json.userId === 'string' ? json.userId : undefined,
          model: typeof json.model === 'string' || json.model === null ? json.model : undefined,
          status: typeof json.status === 'string' ? json.status : undefined,
        })
      } else if (json.type === 'tool_call') {
        onToolEvent?.({
          type: 'tool_call',
          round: typeof json.round === 'number' ? json.round : 0,
          name: typeof json.name === 'string' ? json.name : 'unknown',
          arguments: json.arguments,
        })
      } else if (json.type === 'tool_result') {
        onToolEvent?.({
          type: 'tool_result',
          round: typeof json.round === 'number' ? json.round : 0,
          name: typeof json.name === 'string' ? json.name : 'unknown',
          arguments: json.arguments,
          success: json.success !== false,
          durationMs: typeof json.durationMs === 'number' ? json.durationMs : undefined,
          result: typeof json.result === 'string' ? json.result : undefined,
          evidenceFound: typeof json.evidenceFound === 'boolean' ? json.evidenceFound : undefined,
          resultCount: typeof json.resultCount === 'number' ? json.resultCount : undefined,
          relevantCount: typeof json.relevantCount === 'number' ? json.relevantCount : undefined,
          degraded: typeof json.degraded === 'boolean' ? json.degraded : undefined,
        })
      } else if (json.type === 'status' && typeof json.content === 'string') {
        onStatus?.(json.content)
      } else if (
        (json.type === 'content' || json.type === 'reasoning')
        && typeof json.content === 'string'
      ) {
        onChunk({ type: json.type, content: json.content })
      } else if (typeof json.content === 'string') {
        onChunk({ type: 'content', content: json.content })
      }
    } catch {
      // Text chunks are not JSON; forward them immediately.
      onChunk({ type: 'content', content: dataText })
    }
  }

  try {
    const requestStream = async (allowRefresh: boolean): Promise<Response> => {
      const accessToken = getAccessToken()
      const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
      }
      if (accessToken) headers.Authorization = `Bearer ${accessToken}`

      const response = await fetch('/api/chat/stream', {
        method: 'POST',
        headers,
        body: JSON.stringify(data),
        signal: controller.signal,
      })

      if (response.status !== 401 || !allowRefresh || controller.signal.aborted) {
        return response
      }

      const refreshedToken = await refreshStreamAccessToken()
      if (refreshedToken) return requestStream(false)
      expireAuthSession()
      return response
    }

    const response = await requestStream(true)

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
        while (true) {
          const separator = buffer.match(/\r?\n\r?\n/)
          if (!separator || separator.index === undefined) break

          const end = separator.index
          handleEvent(buffer.slice(0, end))
          buffer = buffer.slice(end + separator[0].length)
        }
      }

      // Flush the decoder and support servers that close without a final
      // blank line.
      buffer += decoder.decode()
      if (buffer) handleEvent(buffer)
    } finally {
      reader.releaseLock()
    }
  } finally {
    clearTimeout(timeoutId)
    signal?.removeEventListener('abort', abortHandler)
  }

  return controller
}

export function getSessions(userId = 'default'): Promise<{ code: number; data: ChatSession[] }> {
  return api.get('/chat/sessions', { params: { userId } })
}

export function createSession(userId = 'default', model?: string) {
  return api.post('/chat/sessions', { userId, model })
}

export function getSessionMessages(sessionId: number, limit = 50) {
  return api.get(`/chat/sessions/${sessionId}/messages`, { params: { limit } })
}

export function deleteSession(sessionId: number) {
  return api.delete(`/chat/sessions/${sessionId}`)
}

export function renameSession(sessionId: number, sessionName: string) {
  return api.put(`/chat/sessions/${sessionId}`, { sessionName })
}
