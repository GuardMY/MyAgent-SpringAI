import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { ChatSession, ChatMessage } from '@/api/chat'

export interface MessageError {
  messageId: number
  errorText: string
  canRetry: boolean
}

export const useChatStore = defineStore('chat', () => {
  const sessions = ref<ChatSession[]>([])
  const currentSessionId = ref<number | null>(null)
  const messages = ref<ChatMessage[]>([])
  const loading = ref(false)
  const streamingContent = ref('')
  const selectedModel = ref('')
  /** 消息级别的错误记录 */
  const messageErrors = ref<MessageError[]>([])
  /** 当前是否处于流式输出中 */
  const isStreaming = ref(false)
  /** 当前流式请求的 AbortController（用于中断生成） */
  const streamAbortController = ref<AbortController | null>(null)

  function setSessions(list: ChatSession[]) {
    sessions.value = list
  }

  function upsertSession(session: ChatSession) {
    const index = sessions.value.findIndex(item => item.id === session.id)
    if (index >= 0) {
      sessions.value.splice(index, 1, session)
      return
    }
    sessions.value.unshift(session)
  }

  function removeSession(sessionId: number) {
    sessions.value = sessions.value.filter(session => session.id !== sessionId)
  }

  function setCurrentSession(id: number | null) {
    currentSessionId.value = id
  }

  function setMessages(list: ChatMessage[]) {
    messages.value = list
  }

  function addMessage(msg: ChatMessage) {
    messages.value.push(msg)
  }

  /** 替换指定 ID 的消息（用于重试成功后更新） */
  function replaceMessage(id: number, msg: ChatMessage) {
    const idx = messages.value.findIndex(m => m.id === id)
    if (idx >= 0) {
      messages.value[idx] = msg
    }
  }

  function setLoading(val: boolean) {
    loading.value = val
  }

  function setStreamingContent(content: string) {
    streamingContent.value = content
  }

  function setSelectedModel(model: string) {
    selectedModel.value = model
  }

  function setIsStreaming(val: boolean) {
    isStreaming.value = val
  }

  /** 设置流式请求的 AbortController */
  function setStreamAbortController(controller: AbortController | null) {
    streamAbortController.value = controller
  }

  /** 中断当前流式生成 */
  function abortStream() {
    if (streamAbortController.value) {
      streamAbortController.value.abort()
      streamAbortController.value = null
    }
  }

  /** 记录消息错误 */
  function setMessageError(messageId: number, errorText: string, canRetry = true) {
    // 移除同一消息的旧错误
    messageErrors.value = messageErrors.value.filter(e => e.messageId !== messageId)
    messageErrors.value.push({ messageId, errorText, canRetry })
  }

  /** 清除指定消息的错误 */
  function clearMessageError(messageId: number) {
    messageErrors.value = messageErrors.value.filter(e => e.messageId !== messageId)
  }

  /** 获取指定消息的错误信息 */
  function getMessageError(messageId: number): MessageError | undefined {
    return messageErrors.value.find(e => e.messageId === messageId)
  }

  return {
    sessions,
    currentSessionId,
    messages,
    loading,
    streamingContent,
    selectedModel,
    isStreaming,
    messageErrors,
    streamAbortController,
    setSessions,
    upsertSession,
    removeSession,
    setCurrentSession,
    setMessages,
    addMessage,
    replaceMessage,
    setLoading,
    setStreamingContent,
    setSelectedModel,
    setIsStreaming,
    setMessageError,
    clearMessageError,
    getMessageError,
    setStreamAbortController,
    abortStream,
  }
})
