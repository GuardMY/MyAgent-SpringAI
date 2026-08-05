<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { marked } from 'marked'
import DOMPurify from 'dompurify'
import { UserFilled, Cpu, Refresh, VideoPause } from '@element-plus/icons-vue'
import TokenUsage from '@/components/agent/TokenUsage.vue'
import { useChatStore } from '@/stores/chat'
import type { ToolLogItem } from '@/composables/useChat'

const props = defineProps<{
  role: string
  content: string
  intentType?: string
  tokenCount?: number
  tokenUsage?: { promptTokens: number; completionTokens: number; totalTokens: number } | null
  timestamp?: string
  messageId?: number
  isError?: boolean
  errorText?: string
  /** 思考过程全文（流式结束后随消息保留） */
  reasoning?: string
  /** 是否处于流式输出中（占位消息） */
  isStreaming?: boolean
  /** 当前流式轮的工具调用日志 */
  toolLogs?: ToolLogItem[]
  /** 当前工具执行状态提示 */
  toolStatus?: string
}>()

const emit = defineEmits<{
  retry: [messageId: number]
  stop: []
}>()

/** 思考过程折叠框是否展开（默认折叠） */
const showReasoning = ref(false)

const chatStore = useChatStore()

const roleLabel = computed(() => {
  return props.role === 'user' ? '你' : 'AI'
})

const avatarIcon = computed(() => {
  return props.role === 'user' ? UserFilled : Cpu
})

const renderedContent = computed(() => {
  if (!effectiveContent.value) return ''
  try {
    const result = marked.parse(effectiveContent.value, { async: false }) as string
    // DOMPurify 清洗：LLM 输出经 v-html 渲染，必须过滤恶意 HTML/脚本
    return DOMPurify.sanitize(result) || ''
  } catch {
    // 渲染失败时返回转义后的原始文本
    return props.content.replace(/</g, '&lt;').replace(/>/g, '&gt;')
  }
})

/** 思考过程的 Markdown 渲染结果（流式实时更新） */
const reasoningRendered = computed(() => {
  if (!props.reasoning) return ''
  try {
    const result = marked.parse(cleanToolInvokeXml(props.reasoning), { async: false }) as string
    return DOMPurify.sanitize(result) || ''
  } catch {
    return props.reasoning.replace(/</g, '&lt;').replace(/>/g, '&gt;')
  }
})

/**
 * 清理 LLM 偶发输出的 XML 风格工具调用原文（<invoke name="...">...</invoke>），
 * 兼容全角竖线变体（<|｜tool_calls>/<|｜invoke>，DeepSeek 系模型偶发输出），
 * 避免原始调用格式直接展示给用户（工具执行过程已通过 tool_call/tool_result 事件展示）。
 */
function cleanToolInvokeXml(text: string): string {
  if (!text || !text.includes('invoke')) return text
  let cleaned = text
    // 优先移除 <|｜tool_calls> 包裹块（内部含多个 invoke）；兼容全角尖括号/斜杠/竖线变体
    .replace(/[<＜][|｜]*tool_calls[>＞][\s\S]*?[<＜][/／][|｜]*tool_calls[>＞]/g, '')
    // 再移除未包裹的 invoke 块
    .replace(/[<＜][|｜]*invoke[\s\S]*?[<＜][/／][|｜]*invoke[>＞]/g, '')
    // 行首未闭合/孤立标签行（行内无闭合标签 <；行首锚定避免误删正文提及）
    .replace(/^[<＜][|｜]*(?:invoke|parameter|tool_calls)[^>\n]*>[^<\n]*$/gm, '')
    // 块移除后的多余空行压缩
    .replace(/\n{3,}/g, '\n\n')
  return cleaned.trim()
}

const intentLabel = computed(() => {
  if (!props.intentType) return ''
  const labels: Record<string, string> = {
    CHAT: '闲聊',
    TOOL_CALL: '工具调用',
    TASK_PLAN: '任务规划',
    KNOWLEDGE_QUERY: '知识查询',
    RAG_SEARCH: '文档检索',
  }
  return labels[props.intentType] || props.intentType
})

const intentTagType = computed(() => {
  if (!props.intentType) return 'info'
  const types: Record<string, string> = {
    CHAT: '',
    TOOL_CALL: 'warning',
    TASK_PLAN: 'primary',
    KNOWLEDGE_QUERY: 'success',
    RAG_SEARCH: 'danger',
  }
  return types[props.intentType] || 'info'
})

const formattedTime = computed(() => {
  if (!props.timestamp) return ''
  const d = new Date(props.timestamp)
  return d.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
})

const showTokenUsage = computed(() => {
  return props.tokenUsage && (props.tokenUsage.promptTokens > 0 || props.tokenUsage.totalTokens > 0)
})

/** 清理 XML 工具调用原文后的有效内容（XML-only 时为空） */
const effectiveContent = computed(() => cleanToolInvokeXml(props.content || ''))

const isEmptyContent = computed(() => {
  return !props.isStreaming && (!effectiveContent.value || effectiveContent.value.trim() === '')
})

/** 流式状态文本 */
const streamingStatusText = computed(() => {
  if (!props.reasoning && !props.content) return 'AI 思考中...'
  if (props.reasoning && !props.content) return 'AI 深度思考中...'
  return 'AI 正在输出'
})

/** 是否处于等待首字节阶段 */
const showWaiting = computed(() => {
  return props.isStreaming && !props.reasoning && !props.content
})

// ========== 工具调用日志 ==========

/** 工具日志状态图标 */
function toolStatusIcon(log: ToolLogItem): string {
  if (log.status === 'running') return '⏳'
  return log.status === 'success' ? '✅' : '❌'
}

/** 工具日志状态文本 */
function toolStatusText(log: ToolLogItem): string {
  if (log.status === 'running') return '执行中...'
  if (log.status === 'success') {
    const details = [
      log.resultCount !== undefined ? `${log.resultCount} 条结果` : undefined,
      log.durationMs !== undefined ? `${log.durationMs}ms` : undefined,
    ].filter((detail): detail is string => detail !== undefined)
    return details.length ? `调用完成 (${details.join('，')})` : '调用完成'
  }
  return `失败 (${log.durationMs ?? 0}ms)`
}

/** 工具参数摘要 */
function toolArgsSummary(log: ToolLogItem): string {
  if (!log.arguments) return ''
  try {
    const args = typeof log.arguments === 'string'
      ? JSON.parse(log.arguments)
      : log.arguments
    const parts = Object.entries(args as Record<string, unknown>)
      .map(([k, v]) => `${k}=${String(v).slice(0, 60)}`)
    return parts.length ? parts.join(', ') : ''
  } catch {
    return String(log.arguments).slice(0, 80)
  }
}

/** 是否展示工具调用状态提示 */
const hasToolStatus = computed(() => props.toolStatus && (props.toolLogs || []).some(l => l.status === 'running'))

// 思考阶段自动展开思考框；正文开始后自动折叠
watch(
  () => [props.isStreaming, props.reasoning, props.content],
  () => {
    if (props.isStreaming && props.reasoning && !props.content) {
      showReasoning.value = true
    } else if (props.content) {
      showReasoning.value = false
    }
  },
  { immediate: true }
)

/** 思考框内容容器（自动滚动到最新行） */
const thinkingContentRef = ref<HTMLElement | null>(null)

// 流式输出思考过程时，始终保持定位到最新内容
watch(
  () => props.reasoning,
  () => {
    if (!props.isStreaming) return
    nextTick(() => {
      if (thinkingContentRef.value) {
        thinkingContentRef.value.scrollTop = thinkingContentRef.value.scrollHeight
      }
    })
  }
)
</script>

<template>
  <div class="message-row" :class="role">
    <div class="message-bubble" :class="[role, { 'is-error': isError }]">
      <!-- 头像 -->
      <div class="message-avatar">
        <el-avatar :size="36" :icon="avatarIcon" :style="role === 'user' ? 'background: var(--primary-color)' : 'background: #7c3aed'" />
      </div>

      <!-- 消息主体 -->
      <div class="message-body">
        <!-- 头部信息栏 -->
        <div class="message-header">
          <span class="role-name">{{ roleLabel }}</span>
          <el-tag
            v-if="intentLabel && role === 'assistant'"
            size="small"
            :type="intentTagType as any"
            effect="plain"
          >
            {{ intentLabel }}
          </el-tag>
          <span class="message-time">{{ formattedTime }}</span>
          <span v-if="isStreaming" class="streaming-status">{{ streamingStatusText }}</span>
          <el-button
            v-if="isStreaming"
            size="small"
            type="danger"
            :icon="VideoPause"
            text
            class="stop-btn"
            @click="emit('stop')"
          >
            中断
          </el-button>
        </div>

        <!-- 消息内容区域 -->
        <div class="message-content-wrapper">
          <!-- 等待首字节动画 -->
          <div v-if="showWaiting" class="thinking-dots">
            <span class="dot" />
            <span class="dot" />
            <span class="dot" />
          </div>

          <!-- 思考过程折叠框（正文上方保留，默认折叠） -->
          <div v-if="reasoning && !isError" class="reasoning-fold">
            <div class="reasoning-fold-header" @click="showReasoning = !showReasoning">
              <span class="reasoning-icon">🧠</span>
              <span class="reasoning-label">思考过程</span>
              <span v-if="!showReasoning" class="reasoning-preview">{{ reasoning.slice(-80) }}</span>
              <span class="reasoning-toggle">{{ showReasoning ? '收起 ▲' : '展开 ▼' }}</span>
            </div>
            <Transition name="fold">
              <div v-show="showReasoning" ref="thinkingContentRef" class="reasoning-fold-content" v-html="reasoningRendered" />
            </Transition>
          </div>

          <!-- 工具调用过程（实时日志） -->
          <div v-if="toolLogs && toolLogs.length > 0" class="tool-calls-section">
            <div
              v-for="log in toolLogs"
              :key="log.id"
              class="tool-call-item"
              :class="`is-${log.status}`"
            >
              <span class="tool-call-icon">{{ toolStatusIcon(log) }}</span>
              <span class="tool-call-name">{{ log.name }}</span>
              <span v-if="toolArgsSummary(log)" class="tool-call-args">{{ toolArgsSummary(log) }}</span>
              <span class="tool-call-status">{{ toolStatusText(log) }}</span>
            </div>
            <div v-if="hasToolStatus" class="tool-status-line">
              <span class="tool-status-dot" />{{ toolStatus }}
            </div>
          </div>

          <!-- 正常内容 -->
          <div
            v-if="!isError && !isEmptyContent"
            class="message-content"
            v-html="renderedContent"
          />
          <span v-if="isStreaming && !isEmptyContent" class="cursor-blink">|</span>

          <!-- 空内容兜底 -->
          <div v-else-if="!isError && isEmptyContent" class="message-empty">
            <span class="empty-text">（AI 未返回有效内容）</span>
          </div>

          <!-- 错误状态 -->
          <div v-if="isError" class="message-error">
            <div class="error-content">
              <span class="error-icon">⚠️</span>
              <span class="error-text">{{ errorText || '响应加载失败，请重新发送' }}</span>
            </div>
            <el-button
              size="small"
              type="primary"
              :icon="Refresh"
              plain
              @click="emit('retry', props.messageId!)"
            >
              重新发送
            </el-button>
          </div>
        </div>

        <!-- Token用量详情 -->
        <div v-if="showTokenUsage" class="token-usage-row">
          <TokenUsage
            :prompt-tokens="tokenUsage!.promptTokens"
            :completion-tokens="tokenUsage!.completionTokens"
            :total-tokens="tokenUsage!.totalTokens"
          />
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* ========== 消息行容器 ========== */
.message-row {
  display: flex;
  padding: 8px 20px;
  max-width: 100%;
}

.message-row.user {
  justify-content: flex-end;
}

.message-row.assistant {
  justify-content: flex-start;
}

/* ========== 消息气泡 ========== */
.message-bubble {
  display: flex;
  gap: 10px;
  max-width: 80%;
  animation: fadeInUp 0.3s ease;
}

.message-bubble.user {
  flex-direction: row-reverse;
}

/* ========== 头像 ========== */
.message-avatar {
  flex-shrink: 0;
  padding-top: 2px;
}

/* ========== 消息主体 ========== */
.message-body {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.message-bubble.user .message-body {
  align-items: flex-end;
}

/* ========== 头部信息栏 ========== */
.message-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
  flex-wrap: wrap;
}

.message-bubble.user .message-header {
  flex-direction: row-reverse;
}

.role-name {
  font-weight: 600;
  font-size: 13px;
  color: var(--text-primary);
}

.message-time {
  font-size: 11px;
  color: var(--text-placeholder);
  white-space: nowrap;
}

/* ========== 思考过程折叠框（消息内，正文上方） ========== */
.reasoning-fold {
  width: 100%;
  margin-bottom: 10px;
  border: 1px solid #e8e8ed;
  border-radius: 8px;
  background: #fafafa;
  overflow: hidden;
}

.reasoning-fold-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 18px;
  cursor: pointer;
  user-select: none;
  transition: background 0.15s ease;
}

.reasoning-fold-header:hover {
  background: #f0f0f0;
}

.reasoning-fold .reasoning-icon {
  font-size: 14px;
  flex-shrink: 0;
}

.reasoning-fold .reasoning-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-muted);
  flex-shrink: 0;
}

/* 折叠时显示尾部预览 */
.reasoning-fold .reasoning-preview {
  flex: 1;
  font-size: 12px;
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.reasoning-fold .reasoning-toggle {
  margin-left: auto;
  font-size: 12px;
  color: var(--text-muted);
  flex-shrink: 0;
}

.reasoning-fold-content {
  padding: 10px 18px 12px 18px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--text-muted);
  border-top: 1px dashed #e8e8ed;
  word-break: break-word;
  /* 最多显示 10 行，超出滚动查看 */
  max-height: calc(10 * 1.65em);
  overflow-y: auto;
  scroll-behavior: smooth;
}

/* 思考框内 Markdown 渲染样式 */
.reasoning-fold-content p {
  margin: 0.5em 0;
}

.reasoning-fold-content p:first-child {
  margin-top: 0;
}

.reasoning-fold-content p:last-child {
  margin-bottom: 0;
}

.reasoning-fold-content code {
  background: rgba(0, 0, 0, 0.06);
  padding: 2px 6px;
  border-radius: 3px;
  font-size: 0.9em;
  font-family: 'Fira Code', 'Consolas', monospace;
}

.reasoning-fold-content pre {
  background: #1e1e1e;
  color: #d4d4d4;
  padding: 12px;
  border-radius: 6px;
  overflow-x: auto;
  margin: 10px 0;
}

.reasoning-fold-content pre code {
  background: none;
  padding: 0;
  color: inherit;
}

.reasoning-fold-content ul,
.reasoning-fold-content ol {
  padding-left: 1.5em;
  margin: 0.5em 0;
}

.reasoning-fold-content blockquote {
  border-left: 3px solid #c4b5fd;
  padding-left: 12px;
  margin: 8px 0;
  color: #888;
}

.reasoning-fold-content table {
  border-collapse: collapse;
  width: 100%;
  margin: 10px 0;
}

.reasoning-fold-content th,
.reasoning-fold-content td {
  border: 1px solid var(--border-color);
  padding: 6px 10px;
  text-align: left;
}

/* ========== 消息内容气泡 ========== */
.message-content-wrapper {
  max-width: 100%;
}

/* 用户消息气泡 */
.message-bubble.user .message-content-wrapper {
  background: var(--primary-color);
  color: #fff;
  padding: 10px 16px;
  border-radius: 16px 4px 16px 16px;
  word-break: break-word;
}

.message-bubble.user .message-content {
  font-size: 14px;
  line-height: 1.65;
  color: #fff;
}

/* AI 消息气泡 */
.message-bubble.assistant .message-content-wrapper {
  background: #fff;
  padding: 10px 16px;
  border-radius: 4px 16px 16px 16px;
  word-break: break-word;
  border: 1px solid #e8e8ed;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.04);
}

.message-bubble.assistant .message-content {
  font-size: 14px;
  line-height: 1.65;
  color: var(--text-primary);
}

/* ========== 空内容兜底 ========== */
.message-empty {
  padding: 4px 0;
}

.empty-text {
  color: var(--text-muted);
  font-size: 13px;
  font-style: italic;
}

/* ========== 错误状态 ========== */
.message-bubble.is-error .message-content-wrapper {
  background: #fef2f2;
  border-color: #fecaca;
}

.message-error {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 4px 0;
}

.error-content {
  display: flex;
  align-items: center;
  gap: 8px;
}

.error-icon {
  font-size: 16px;
  flex-shrink: 0;
}

.error-text {
  font-size: 13px;
  color: #dc2626;
  line-height: 1.5;
}

/* ========== 流式状态与中断按钮 ========== */
.streaming-status {
  font-size: 12px;
  color: var(--primary-color);
  font-weight: 600;
}

.stop-btn {
  margin-left: auto;
  font-size: 12px;
}

/* 等待首字节时的跳动圆点 */
.thinking-dots {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 6px 0;
}

.thinking-dots .dot {
  width: 8px;
  height: 8px;
  background: var(--primary-color);
  border-radius: 50%;
  animation: dotBounce 1.4s ease-in-out infinite;
  opacity: 0.4;
}

.thinking-dots .dot:nth-child(1) { animation-delay: 0s; }
.thinking-dots .dot:nth-child(2) { animation-delay: 0.2s; }
.thinking-dots .dot:nth-child(3) { animation-delay: 0.4s; }

@keyframes dotBounce {
  0%, 80%, 100% { opacity: 0.3; transform: scale(0.8); }
  40% { opacity: 1; transform: scale(1.15); }
}

/* 思考折叠框展开/收起平滑过渡 */
.fold-enter-active,
.fold-leave-active {
  transition: opacity 0.22s ease, transform 0.22s ease;
}

.fold-enter-from,
.fold-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

/* ========== 工具调用过程区域 ========== */
.tool-calls-section {
  margin-bottom: 12px;
  border: 1px solid #e3e6ee;
  border-radius: 8px;
  background: #f8f9fc;
  overflow: hidden;
  animation: fadeInUp 0.2s ease;
}

.tool-call-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 14px;
  font-size: 13px;
  border-bottom: 1px solid #eceef3;
}

.tool-call-item:last-child {
  border-bottom: none;
}

.tool-call-icon {
  flex-shrink: 0;
  font-size: 13px;
}

.tool-call-name {
  font-weight: 600;
  color: var(--text-primary);
  flex-shrink: 0;
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 12px;
}

.tool-call-args {
  flex: 1;
  min-width: 0;
  color: var(--text-muted);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tool-call-status {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--text-muted);
}

.tool-call-item.is-running .tool-call-icon {
  animation: pulse 1s infinite;
}

.tool-call-item.is-running .tool-call-status {
  color: #7c3aed;
}

.tool-call-item.is-success .tool-call-status {
  color: #67c23a;
}

.tool-call-item.is-error .tool-call-status {
  color: #f56c6c;
}

.tool-status-line {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 14px;
  font-size: 12px;
  color: var(--text-muted);
  background: #f3f4f8;
}

.tool-status-dot {
  width: 6px;
  height: 6px;
  background: #7c3aed;
  border-radius: 50%;
  animation: pulse 1s infinite;
  flex-shrink: 0;
}

/* 打字光标 */
.cursor-blink {
  color: var(--primary-color);
  font-weight: bold;
  animation: blink 0.8s infinite;
  font-size: 16px;
  line-height: 1;
}

@keyframes blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0; }
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
}

/* ========== Token用量 ========== */
.token-usage-row {
  margin-top: 8px;
  display: inline-block;
}

/* ========== 动画 ========== */
@keyframes fadeInUp {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
</style>
