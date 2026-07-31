import { ref } from 'vue'
import { useChatStore } from '@/stores/chat'
import { sendMessage, getSessionMessages, type ChatResponse } from '@/api/chat'
import { marked } from 'marked'

export function useChat() {
  const chatStore = useChatStore()
  const inputMessage = ref('')
  const streamingOutput = ref('')

  // 渲染 Markdown
  function renderMarkdown(text: string): string {
    if (!text) return ''
    return marked.parse(text, { async: false }) as string
  }

  // 发送消息
  async function send() {
    const content = inputMessage.value.trim()
    if (!content || chatStore.loading) return

    // 添加用户消息到列表
    chatStore.addMessage({
      id: Date.now(),
      sessionId: chatStore.currentSessionId || 0,
      role: 'user',
      content,
      tokenCount: 0,
      intentType: '',
      createTime: new Date().toISOString(),
    } as any)

    inputMessage.value = ''
    chatStore.setLoading(true)
    streamingOutput.value = ''

    try {
      const res = await sendMessage({
        sessionId: chatStore.currentSessionId,
        message: content,
        model: chatStore.selectedModel || undefined,
        stream: false,
      })

      const data = res.data as ChatResponse

      // 更新sessionId
      if (data.sessionId && !chatStore.currentSessionId) {
        chatStore.setCurrentSession(data.sessionId)
      }

      // 添加AI回复
      chatStore.addMessage({
        id: Date.now() + 1,
        sessionId: data.sessionId,
        role: 'assistant',
        content: data.content,
        tokenCount: data.tokenUsage?.totalTokens || 0,
        intentType: data.intentType || '',
        createTime: new Date().toISOString(),
      } as any)
    } catch (error) {
      chatStore.addMessage({
        id: Date.now() + 1,
        sessionId: chatStore.currentSessionId || 0,
        role: 'assistant',
        content: '抱歉，请求处理失败。请检查后端服务是否正常运行。',
        tokenCount: 0,
        intentType: '',
        createTime: new Date().toISOString(),
      } as any)
    } finally {
      chatStore.setLoading(false)
    }
  }

  // 加载历史消息
  async function loadMessages(sessionId: number) {
    try {
      const res = await getSessionMessages(sessionId)
      chatStore.setMessages((res.data || []) as any)
    } catch {}
  }

  return {
    inputMessage,
    streamingOutput,
    send,
    loadMessages,
    renderMarkdown,
  }
}
