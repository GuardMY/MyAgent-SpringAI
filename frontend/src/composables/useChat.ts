import { ref, watch } from 'vue'
import { useChatStore } from '@/stores/chat'
import {
  sendMessage,
  streamMessage,
  getSessions,
  getSessionMessages,
  type ChatResponse,
  type StreamCompleteEvent,
  type ToolEvent,
  type ToolCallInfo,
} from '@/api/chat'
import { marked } from 'marked'
import DOMPurify from 'dompurify'
import { ElMessage } from 'element-plus'
import { useStreamThrottle } from '@/composables/useStreamThrottle'

/** 重试最大次数 */
const MAX_RETRY = 2

/** 推理/思考内容前缀标记 */
const THINKING_PREFIX = '[思考] '

/** 从后端 metadataJson 中解析思考过程（刷新后恢复用） */
function parseReasoningFromMetadata(metadataJson?: string): string {
  if (!metadataJson) return ''
  try {
    const meta = JSON.parse(metadataJson)
    return typeof meta?.reasoning === 'string' ? meta.reasoning : ''
  } catch {
    return ''
  }
}

/** 从后端 metadataJson 中恢复工具调用摘要（刷新后展示检索证据状态） */
function parseToolCallsFromMetadata(metadataJson?: string): ToolCallInfo[] | undefined {
  if (!metadataJson) return undefined
  try {
    const calls = JSON.parse(metadataJson)?.toolCalls
    return Array.isArray(calls) ? calls as ToolCallInfo[] : undefined
  } catch {
    return undefined
  }
}

/** 工具调用日志项（流式过程中实时展示） */
export interface ToolLogItem {
  id: number
  round: number
  name: string
  arguments?: unknown
  status: 'running' | 'success' | 'error'
  durationMs?: number
  result?: string
  evidenceFound?: boolean
  resultCount?: number
  relevantCount?: number
  degraded?: boolean
}

/** 工具日志自增 ID */
let toolLogSeq = 0

// ChatPanel and ChatView each call useChat(). Keep transient state shared so both
// components render the same active stream.
const sharedReasoningContent = ref('')
/** 是否已进入正文输出阶段（共享状态，跨组件实例） */
const sharedHasContentStarted = ref(false)
/** 推理/正文节流器（共享实例，确保 feed 和 watch 操作同一对象） */
const sharedReasoningThrottle = useStreamThrottle()
const sharedContentThrottle = useStreamThrottle()
/** 当前流式请求的工具调用日志（共享状态，跨组件实例） */
const sharedToolLogs = ref<ToolLogItem[]>([])
/** 当前工具执行状态提示（如"正在调用工具 web_search ..."） */
const sharedToolStatus = ref('')

// Ignore stale history responses after a quick session switch.
let messageLoadRequest = 0

export function useChat() {
  const chatStore = useChatStore()
  const inputMessage = ref('')
  const streamingOutput = ref('')
  /** 流式推理内容（DeepSeek-R1 等模型的思考过程） */
  const reasoningContent = sharedReasoningContent
  /** 是否已进入正文输出阶段 */
  const hasContentStarted = sharedHasContentStarted
  /** 当前流式请求的工具调用日志 */
  const toolLogs = sharedToolLogs
  /** 当前工具执行状态提示 */
  const toolStatus = sharedToolStatus
  /** 当前重试计数 */
  const retryCount = ref(0)

  // ========== 节流展示实例（共享单例） ==========
  const reasoningThrottle = sharedReasoningThrottle
  const contentThrottle = sharedContentThrottle

  // 将节流后的推理文本同步到共享 ref
  watch(
    () => reasoningThrottle.displayText.value,
    (text) => { reasoningContent.value = text }
  )

  // 渲染 Markdown（经 DOMPurify 清洗，防止 LLM 输出中的恶意 HTML 注入）
  function renderMarkdown(text: string): string {
    if (!text) return ''
    try {
      const result = marked.parse(text, { async: false }) as string
      return DOMPurify.sanitize(result) || ''
    } catch {
      return text.replace(/</g, '&lt;').replace(/>/g, '&gt;')
    }
  }

  async function refreshSessions() {
    try {
      const res = await getSessions()
      chatStore.setSessions(res.data || [])
    } catch {
      // A session refresh should not interrupt the active chat response.
    }
  }

  /** 构建 assistant 消息对象 */
  function buildAssistantMessage(
    id: number,
    sessionId: number,
    content: string,
    intentType: string,
    tokenUsage: ChatResponse['tokenUsage'],
    intentConfidence?: number,
    taskPlan?: any,
    toolCalls?: ToolCallInfo[],
    reasoning?: string
  ) {
    return {
      id,
      sessionId,
      role: 'assistant' as const,
      content,
      tokenCount: tokenUsage?.totalTokens || 0,
      intentType: intentType || '',
      createTime: new Date().toISOString(),
      tokenUsage: tokenUsage || null,
      intentConfidence,
      taskPlan: taskPlan || null,
      toolCalls: toolCalls && toolCalls.length ? toolCalls : null,
      reasoning: reasoning || '',
    } as any
  }

  /** 构建错误消息 */
  function buildErrorMessage(id: number, sessionId: number, errorText: string) {
    return buildAssistantMessage(id, sessionId, errorText, '', undefined)
  }

  /** 将当前工具日志汇总为消息级工具调用记录 */
  function collectToolCalls(): ToolCallInfo[] | undefined {
    const list = sharedToolLogs.value
      .filter(log => log.status !== 'running')
      .map(log => ({
        toolName: log.name,
        arguments: log.arguments !== undefined ? JSON.stringify(log.arguments) : undefined,
        success: log.status === 'success',
        durationMs: log.durationMs || 0,
        round: log.round,
        evidenceFound: log.evidenceFound,
        resultCount: log.resultCount,
        relevantCount: log.relevantCount,
      }))
    return list.length ? list : undefined
  }

  /** 处理流式工具事件 */
  function handleToolEvent(event: ToolEvent) {
    if (event.type === 'tool_call') {
      sharedToolLogs.value.push({
        id: ++toolLogSeq,
        round: event.round,
        name: event.name,
        arguments: event.arguments,
        status: 'running',
      })
      sharedToolStatus.value = `正在调用工具 ${event.name} ...`
    } else {
      // tool_result：更新对应（最后一个 running 且同名同轮次）的日志项
      const target = [...sharedToolLogs.value].reverse().find(log => (
        log.status === 'running' && log.name === event.name && log.round === event.round
      ))
      if (target) {
        // Evidence relevance is an assessment of the returned pages, not the
        // outcome of the tool invocation. Preserve it as metadata below.
        target.status = event.success ? 'success' : 'error'
        target.durationMs = event.durationMs
        target.result = event.result
        target.evidenceFound = event.evidenceFound
        target.resultCount = event.resultCount
        target.relevantCount = event.relevantCount
        target.degraded = event.degraded
      }
      sharedToolStatus.value = ''
    }
  }

  // 发送消息 (同步)
  async function send() {
    const content = inputMessage.value.trim()
    if (!content || chatStore.loading) return

    // 添加用户消息到列表
    const userMsgId = Date.now()
    chatStore.addMessage({
      id: userMsgId,
      sessionId: chatStore.currentSessionId || 0,
      role: 'user',
      content,
      tokenCount: 0,
      intentType: '',
      createTime: new Date().toISOString(),
    } as any)

    inputMessage.value = ''
    chatStore.setLoading(true)
    chatStore.setIsStreaming(false)
    streamingOutput.value = ''

    try {
      const res = await sendMessage({
        sessionId: chatStore.currentSessionId,
        message: content,
        model: chatStore.selectedModel || undefined,
        stream: false,
      })

      const data = res.data as ChatResponse

      // 添加AI回复
      chatStore.addMessage(buildAssistantMessage(
        Date.now() + 1,
        data.sessionId,
        data.content || '',
        data.intentType || '',
        data.tokenUsage,
        data.intentConfidence,
        data.taskPlan,
        data.toolCalls
      ))

      // Append first, then switch the session. ChatView deliberately ignores
      // history reloads while loading, so this cannot overwrite the local turn.
      if (data.sessionId && !chatStore.currentSessionId) {
        const userMessage = chatStore.messages.find(message => message.id === userMsgId)
        if (userMessage) userMessage.sessionId = data.sessionId
        chatStore.setCurrentSession(data.sessionId)
        void refreshSessions()
      }

    } catch (error: any) {
      const errMsgId = Date.now() + 1
      const sessionId = chatStore.currentSessionId || 0
      const errorText = error?.name === 'AbortError'
        ? '请求超时，请重试'
        : '响应加载失败，请重新发送'

      chatStore.addMessage(buildErrorMessage(errMsgId, sessionId, errorText))
      chatStore.setMessageError(errMsgId, errorText, true)
    } finally {
      chatStore.setLoading(false)
      chatStore.setIsStreaming(false)
    }
  }

  // 发送消息 (流式 SSE)
  async function sendStream() {
    const content = inputMessage.value.trim()
    if (!content || chatStore.loading) return

    retryCount.value = 0
    await doSendStream(content)
  }

  /** 执行流式发送（支持重试） */
  async function doSendStream(
    content: string,
    sessionIdOverride?: number | null,
    retryRequest = false
  ) {
    // 如果是首次发送（非重试），添加用户消息
    const isRetry = retryRequest || retryCount.value > 0
    const requestSessionId = sessionIdOverride !== undefined
      ? sessionIdOverride
      : chatStore.currentSessionId
    const userMsgId = Date.now()

    if (!isRetry) {
      chatStore.addMessage({
        id: userMsgId,
        sessionId: chatStore.currentSessionId || 0,
        role: 'user',
        content,
        tokenCount: 0,
        intentType: '',
        createTime: new Date().toISOString(),
      } as any)

      inputMessage.value = ''
    }

    chatStore.setLoading(true)
    chatStore.setIsStreaming(true)
    chatStore.setStreamingContent('')
    reasoningContent.value = ''
    hasContentStarted.value = false
    // 清空上一轮工具日志
    sharedToolLogs.value = []
    sharedToolStatus.value = ''

    // 重置节流器
    reasoningThrottle.reset()
    contentThrottle.reset()

    // AI 消息ID（重试时复用之前的ID）
    const retryTarget = isRetry
      ? chatStore.messages.find(message => (
          message.role === 'assistant' && chatStore.getMessageError(message.id)
        ))
      : undefined
    const aiMsgId = retryTarget?.id || Date.now() + 1

    // 流式占位消息：思考→正文→结束全程在同一消息气泡内渲染，结束后原地固化
    if (retryTarget) {
      ;(retryTarget as any).isStreaming = true
    } else {
      chatStore.addMessage({
        id: aiMsgId,
        sessionId: chatStore.currentSessionId || 0,
        role: 'assistant',
        content: '',
        tokenCount: 0,
        intentType: '',
        reasoning: '',
        isStreaming: true,
        createTime: new Date().toISOString(),
      } as any)
    }

    // 清除之前的错误
    chatStore.clearMessageError(aiMsgId)

    // 创建外部 AbortSignal 用于中断生成，存入 store 共享
    const userAbortController = new AbortController()
    chatStore.setStreamAbortController(userAbortController)

    try {
      let fullContent = ''
      let sessionId = requestSessionId
      /** 将节流缓冲实时同步到流式占位消息（同一气泡持续更新） */
      function syncStreamingMessage(): void {
        const msg = chatStore.messages.find(m => m.id === aiMsgId)
        if (!msg) return
        ;(msg as any).reasoning = reasoningThrottle.getBuffer()
        ;(msg as any).content = contentThrottle.getBuffer()
      }
      const completeMeta = ref<{
        intentType: string
        intentConfidence?: number
        tokenUsage?: ChatResponse['tokenUsage']
        taskPlan?: any
        completeContent?: string
        isError?: boolean
        error?: string
      }>({ intentType: '' })

      await streamMessage(
        {
          sessionId: requestSessionId,
          message: content,
          model: chatStore.selectedModel || undefined,
          stream: true,
        },
        (chunk) => {
          // Support the old prefix protocol while the backend rolls forward.
          if (chunk.type === 'reasoning' || chunk.content.startsWith(THINKING_PREFIX)) {
            const reasoning = chunk.type === 'reasoning'
              ? chunk.content
              : chunk.content.substring(THINKING_PREFIX.length)
            reasoningThrottle.feed(reasoning)
            syncStreamingMessage()
            return // 推理内容不展示在主内容区
          }
          // 正文内容：首次到达时标记阶段切换
          if (!hasContentStarted.value) {
            hasContentStarted.value = true
          }
          fullContent += chunk.content
          // 正文通过节流器展示（全速累积到 fullContent，节流渲染）
          contentThrottle.feed(chunk.content)
          syncStreamingMessage()
        },
        (response: StreamCompleteEvent) => {
          if (response.sessionId && !sessionId) {
            sessionId = response.sessionId
          }
          completeMeta.value = {
            intentType: response.intentType || '',
            intentConfidence: response.intentConfidence,
            tokenUsage: response.tokenUsage,
            taskPlan: response.taskPlan,
            // 使用完成事件中的完整内容（由后端拼接）作为兜底
            completeContent: response.content,
            // 标记是否为错误事件
            isError: response.type === 'error',
            error: response.error,
          }
        },
        (createdSession) => {
          sessionId = createdSession.sessionId
          const userMessage = chatStore.messages.find(message => message.id === userMsgId)
          if (userMessage) userMessage.sessionId = sessionId

          if (createdSession.sessionName) {
            const timestamp = new Date().toISOString()
            chatStore.upsertSession({
              id: sessionId,
              sessionName: createdSession.sessionName,
              userId: createdSession.userId || 'default',
              model: createdSession.model || '',
              status: createdSession.status || 'active',
              createTime: timestamp,
              updateTime: timestamp,
            })
          }

          if (!chatStore.currentSessionId) {
            chatStore.setCurrentSession(sessionId)
          }
        },
        userAbortController.signal,
        // 工具调用事件（tool_call / tool_result）
        (event) => handleToolEvent(event),
        // 工具执行状态提示
        (message) => { sharedToolStatus.value = message }
      )

      // 保存流式渲染内容作为第三级兜底（在清除前）
      if (completeMeta.value.isError) {
        const streamError = new Error(
          completeMeta.value.error || 'Stream request failed'
        ) as Error & {
          partialContent?: string
          sessionId?: number | null
        }
        streamError.partialContent = completeMeta.value.completeContent || fullContent
        streamError.sessionId = sessionId
        throw streamError
      }

      const streamedContent = chatStore.streamingContent

      // 流式完成后，替换为完整消息
      reasoningThrottle.flush()
      contentThrottle.flush()
      chatStore.setStreamingContent('')
      chatStore.setIsStreaming(false)
      reasoningContent.value = ''
      hasContentStarted.value = false
      // 汇总工具调用记录（随消息持久化），清空流式日志
      const toolCalls = collectToolCalls()
      sharedToolLogs.value = []
      sharedToolStatus.value = ''

      // 优先使用累积的 chunks，兜底使用完成事件中的 content，最后使用流式渲染内容
      const finalContent = fullContent
        || completeMeta.value.completeContent
        || (streamedContent ? streamedContent.replace(/<[^>]*>/g, '') : '')
        || '（AI 未返回有效内容）'

      // 原地固化流式占位消息（思考→正文全程同一气泡，无 DOM 切换）
      chatStore.replaceMessage(aiMsgId, buildAssistantMessage(
        aiMsgId,
        sessionId || 0,
        finalContent,
        completeMeta.value.intentType,
        completeMeta.value.tokenUsage,
        completeMeta.value.intentConfidence,
        completeMeta.value.taskPlan,
        toolCalls,
        reasoningThrottle.getBuffer()
      ))

      // Older servers provide the session id only in the completion event.
      // The ChatView watcher skips reloads while this request is still active.
      if (sessionId && !chatStore.currentSessionId) {
        const userMessage = chatStore.messages.find(message => message.id === userMsgId)
          || chatStore.messages.slice().reverse().find(message => (
            message.role === 'user'
            && message.sessionId === 0
            && message.content === content
          ))
        if (userMessage) userMessage.sessionId = sessionId
        chatStore.setCurrentSession(sessionId)
        void refreshSessions()
      }
      retryCount.value = 0
    } catch (error: any) {
      // 在清除之前先保存当前已接收的流式内容（用于用户中断场景）
      reasoningThrottle.flush()
      contentThrottle.flush()
      const partialStreamContent = error?.partialContent || chatStore.streamingContent
      chatStore.setStreamingContent('')
      chatStore.setIsStreaming(false)
      reasoningContent.value = ''
      hasContentStarted.value = false
      // 中断/失败时丢弃未完成的工具日志
      sharedToolLogs.value = []
      sharedToolStatus.value = ''

      const sessionId = error?.sessionId || chatStore.currentSessionId || requestSessionId || 0
      const isAbort = error?.name === 'AbortError'

      // 区分用户主动中断 vs 超时/网络错误
      const isUserAbort = userAbortController.signal.aborted && isAbort

      if (isUserAbort) {
        // 用户主动中断：保留已接收的内容
        const partialContent = partialStreamContent || ''
        if (partialContent) {
          // 从 Markdown 中提取纯文本（简单处理：去掉 HTML 标签）
          const plainText = partialContent.replace(/<[^>]*>/g, '')
          if (plainText.trim()) {
            chatStore.replaceMessage(aiMsgId, buildAssistantMessage(
              aiMsgId,
              sessionId,
              plainText + '\n\n*（已中断）*',
              '',
              undefined
            ))
          } else {
            chatStore.setMessages(chatStore.messages.filter(m => m.id !== aiMsgId))
          }
        } else {
          chatStore.setMessages(chatStore.messages.filter(m => m.id !== aiMsgId))
        }
        streamingOutput.value = ''
        retryCount.value = 0
        return
      }

      const errorText = isAbort
        ? '请求超时，请重试'
        : (error?.message && error.message !== 'Stream request failed'
          ? error.message
          : '响应加载失败，请重新发送')

      if (retryCount.value < MAX_RETRY) {
        // 自动重试：先移除上一轮残留的流式占位消息，避免重试时出现重复气泡
        retryCount.value++
        ElMessage.warning(`请求失败，正在自动重试 (${retryCount.value}/${MAX_RETRY})...`)
        chatStore.setMessages(chatStore.messages.filter(m => !(m as any).isStreaming))
        return doSendStream(content, sessionId || requestSessionId, true)
      }

      // 重试次数耗尽，原地替换为错误消息
      chatStore.replaceMessage(aiMsgId, buildErrorMessage(aiMsgId, sessionId, errorText))

      chatStore.setMessageError(aiMsgId, errorText, true)
      retryCount.value = 0
    } finally {
      chatStore.setLoading(false)
      chatStore.setIsStreaming(false)
      chatStore.setStreamAbortController(null)
    }
  }

  /** 重试发送（用户点击重试按钮） */
  async function retryMessage(messageId: number) {
    // 找到该消息之前的用户消息
    const msgIndex = chatStore.messages.findIndex(m => m.id === messageId)
    if (msgIndex < 0) return

    // 找到之前对应的用户消息内容
    const userMsg = chatStore.messages
      .slice(0, msgIndex)
      .reverse()
      .find(m => m.role === 'user')

    if (!userMsg) {
      ElMessage.warning('无法找到原始消息进行重试')
      return
    }

    // 移除失败的 AI 消息
    chatStore.messages.splice(msgIndex, 1)
    chatStore.clearMessageError(messageId)

    // 重新发送
    retryCount.value = 0
    await doSendStream(userMsg.content, chatStore.currentSessionId || userMsg.sessionId, true)
  }

  /** 中断当前流式生成 */
  function stopGeneration() {
    chatStore.abortStream()
    ElMessage.info('已中断生成')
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
    const requestId = ++messageLoadRequest

    // A stream already owns the local message list. Reloading it here can
    // race with completion and duplicate/lose the assistant message.
    if (chatStore.loading && chatStore.currentSessionId === sessionId) return

    try {
      const res = await getSessionMessages(sessionId)
      if (
        requestId !== messageLoadRequest
        || chatStore.currentSessionId !== sessionId
        || chatStore.loading
      ) return

      chatStore.setMessages((res.data || []).map((m: any) => ({
        ...m,
        // 刷新后从后端 metadataJson 恢复思考过程
        reasoning: m.reasoning || parseReasoningFromMetadata(m.metadataJson) || '',
        toolCalls: m.toolCalls || parseToolCallsFromMetadata(m.metadataJson),
      })) as any)
      // 清除所有历史错误
      chatStore.messageErrors = []
    } catch {
      ElMessage.warning('加载历史消息失败')
    }
  }

  return {
    inputMessage,
    streamingOutput,
    reasoningContent,
    hasContentStarted,
    toolLogs,
    toolStatus,
    streamMode,
    send,
    sendStream,
    doSend,
    loadMessages,
    renderMarkdown,
    retryMessage,
    retryCount,
    stopGeneration,
  }
}
