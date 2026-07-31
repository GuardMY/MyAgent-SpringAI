import { ref } from 'vue'
import { useChatStore } from '@/stores/chat'
import {
  sendMessage,
  streamMessage,
  getSessionMessages,
  type ChatResponse,
} from '@/api/chat'
import { marked } from 'marked'
import { ElMessage } from 'element-plus'

export function useChat() {
  const chatStore = useChatStore()
  const inputMessage = ref('')
  const streamingOutput = ref('')

  // 渲染 Markdown
  function renderMarkdown(text: string): string {
    if (!text) return ''
    return marked.parse(text, { async: false }) as string
  }

  // 发送消息 (同步)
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
        tokenUsage: data.tokenUsage || null,
        taskPlan: data.taskPlan || null,
        intentConfidence: data.intentConfidence,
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

  // 发送消息 (流式 SSE)
  async function sendStream() {
    const content = inputMessage.value.trim()
    if (!content || chatStore.loading) return

    // 添加用户消息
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
    chatStore.setStreamingContent('')

    // 临时AI消息ID
    const aiMsgId = Date.now() + 1

    try {
      let fullContent = ''
      let sessionId = chatStore.currentSessionId

      await streamMessage(
        {
          sessionId: chatStore.currentSessionId,
          message: content,
          model: chatStore.selectedModel || undefined,
          stream: true,
        },
        (chunk: string) => {
          fullContent += chunk
          chatStore.setStreamingContent(fullContent)
        },
        (response: ChatResponse) => {
          // 流式完成回调
          if (response.sessionId && !sessionId) {
            sessionId = response.sessionId
            chatStore.setCurrentSession(sessionId)
          }
        }
      )

      // 流式完成后，替换为完整消息
      chatStore.setStreamingContent('')
      chatStore.addMessage({
        id: aiMsgId,
        sessionId: sessionId || 0,
        role: 'assistant',
        content: fullContent,
        tokenCount: 0,
        intentType: '',
        createTime: new Date().toISOString(),
      } as any)
    } catch (error) {
      chatStore.setStreamingContent('')
      chatStore.addMessage({
        id: aiMsgId,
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

  // 切换流式/同步模式
  const streamMode = ref(true)

  async function doSend() {
    if (streamMode.value) {
      await sendStream()
    } else {
      await send()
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
    streamMode,
    send,
    sendStream,
    doSend,
    loadMessages,
    renderMarkdown,
  }
}
