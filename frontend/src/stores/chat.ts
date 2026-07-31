import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { ChatSession, ChatMessage } from '@/api/chat'

export const useChatStore = defineStore('chat', () => {
  const sessions = ref<ChatSession[]>([])
  const currentSessionId = ref<number | null>(null)
  const messages = ref<ChatMessage[]>([])
  const loading = ref(false)
  const streamingContent = ref('')
  const selectedModel = ref('')

  function setSessions(list: ChatSession[]) {
    sessions.value = list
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

  function setLoading(val: boolean) {
    loading.value = val
  }

  function setStreamingContent(content: string) {
    streamingContent.value = content
  }

  function setSelectedModel(model: string) {
    selectedModel.value = model
  }

  return {
    sessions,
    currentSessionId,
    messages,
    loading,
    streamingContent,
    selectedModel,
    setSessions,
    setCurrentSession,
    setMessages,
    addMessage,
    setLoading,
    setStreamingContent,
    setSelectedModel,
  }
})
