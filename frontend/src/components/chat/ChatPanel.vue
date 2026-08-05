<script setup lang="ts">
import { ref, watch, nextTick, computed } from 'vue'
import { Cpu, ChatDotRound, Loading, Memo, Guide, Aim, VideoPause } from '@element-plus/icons-vue'
import { useChatStore } from '@/stores/chat'
import { useChat, type ToolLogItem } from '@/composables/useChat'
import MessageBubble from './MessageBubble.vue'
import TaskPlanCard from '@/components/agent/TaskPlanCard.vue'

const emit = defineEmits<{
  retry: [messageId: number]
}>()

const chatStore = useChatStore()
const { reasoningContent, hasContentStarted, toolLogs, toolStatus } = useChat()
const messagesContainer = ref<HTMLElement | null>(null)
/** 推理面板是否展开 */
const showReasoning = ref(true)
/** 思考文本框 DOM 引用（用于自动滚动到最新行） */
const thinkingContentRef = ref<HTMLElement | null>(null)

// 正文输出开始时自动折叠思考面板；下一轮新思考开始时恢复展开
watch(hasContentStarted, (newVal) => {
  if (newVal) showReasoning.value = false
  else showReasoning.value = true
})

// 思考文本变化时自动滚动到底部（展示最新两行）
watch(reasoningContent, () => {
  nextTick(() => {
    if (thinkingContentRef.value && !hasContentStarted.value) {
      thinkingContentRef.value.scrollTop = thinkingContentRef.value.scrollHeight
    }
  })
})

// 自动滚动到底部
function scrollToBottom() {
  nextTick(() => {
    if (messagesContainer.value) {
      messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight
    }
  })
}

watch(
  () => chatStore.messages.length,
  () => scrollToBottom()
)

watch(
  () => chatStore.streamingContent,
  (newVal) => {
    if (newVal) scrollToBottom()
  }
)

watch(
  () => reasoningContent.value,
  (newVal) => {
    if (newVal) scrollToBottom()
  }
)

// 是否有流式内容
const hasStreamingContent = computed(() => {
  return chatStore.isStreaming && !!chatStore.streamingContent
})

// 是否有推理内容
const hasReasoningContent = computed(() => {
  return chatStore.isStreaming && !!reasoningContent.value
})

// 是否处于等待首字节阶段
const isWaitingResponse = computed(() => {
  return chatStore.isStreaming
    && !chatStore.streamingContent
    && !reasoningContent.value
})

// 流式容器是否可见（整个流式生命周期）
const showStreamingContainer = computed(() => {
  return chatStore.isStreaming || (chatStore.loading && !chatStore.streamingContent && !reasoningContent.value)
})

// 流式状态文本
const streamingStatusText = computed(() => {
  if (isWaitingResponse.value) return 'AI 思考中...'
  if (hasReasoningContent.value && !hasStreamingContent.value) return 'AI 深度思考中...'
  return 'AI 正在输出'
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
  if (log.status === 'success') return `成功 (${log.durationMs ?? 0}ms)`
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

/** 历史消息中的工具调用摘要（持久化展示） */
function messageToolSummary(msg: any): string {
  const calls = msg?.toolCalls as Array<{ toolName: string; success: boolean; durationMs: number }> | undefined
  if (!calls?.length) return ''
  return calls.map(c => `${c.success ? '✅' : '❌'} ${c.toolName}${c.durationMs ? ` (${c.durationMs}ms)` : ''}`).join('  ')
}

/** 是否展示工具调用状态提示 */
const hasToolStatus = computed(() => toolStatus.value && toolLogs.value.some(l => l.status === 'running'))
</script>

<template>
  <div class="chat-panel" ref="messagesContainer">
    <!-- 空状态 -->
    <div v-if="chatStore.messages.length === 0 && !chatStore.streamingContent && !chatStore.loading" class="empty-state">
      <div class="empty-icon">
        <el-icon :size="64" color="#dcdfe6"><ChatDotRound /></el-icon>
      </div>
      <h2>MyAgent 智能助手</h2>
      <p>基于 Spring AI 构建的企业级智能Agent系统</p>
      <div class="feature-cards">
        <div class="feature-card">
          <el-icon :size="24"><Cpu /></el-icon>
          <span>多模型支持</span>
        </div>
        <div class="feature-card">
          <el-icon :size="24"><Memo /></el-icon>
          <span>多层记忆</span>
        </div>
        <div class="feature-card">
          <el-icon :size="24"><Guide /></el-icon>
          <span>智能规划</span>
        </div>
        <div class="feature-card">
          <el-icon :size="24"><Aim /></el-icon>
          <span>意图识别</span>
        </div>
      </div>
    </div>

    <!-- 消息列表 -->
    <template v-for="msg in chatStore.messages" :key="msg.id">
      <!-- 任务规划卡片 (assistant消息前显示) -->
      <TaskPlanCard
        v-if="msg.role === 'assistant' && (msg as any).taskPlan"
        :task-plan="(msg as any).taskPlan"
      />
      <!-- 历史消息的工具调用摘要 -->
      <div
        v-if="msg.role === 'assistant' && messageToolSummary(msg)"
        class="intent-bar tool-summary"
      >
        <span class="tool-summary-icon">🔧</span>
        <span class="tool-summary-text">{{ messageToolSummary(msg) }}</span>
      </div>
      <MessageBubble
        :role="msg.role"
        :content="msg.content"
        :intent-type="(msg as any).intentType"
        :token-count="msg.tokenCount"
        :token-usage="(msg as any).tokenUsage"
        :timestamp="msg.createTime"
        :reasoning="(msg as any).reasoning"
        :is-error="!!chatStore.getMessageError(msg.id)"
        :error-text="chatStore.getMessageError(msg.id)?.errorText"
        :message-id="msg.id"
        @retry="(messageId: number) => emit('retry', messageId)"
      />
    </template>

    <!-- 统一流式输出容器：涵盖 等待→推理→回答 全过程，无 DOM 切换闪烁 -->
    <Transition name="stream-fade">
      <div v-if="showStreamingContainer" class="streaming-container">
      <div class="streaming-avatar">
        <el-avatar :size="36" :icon="Cpu" style="background: #7c3aed" />
      </div>
      <div class="streaming-body">
        <!-- 状态头部 -->
        <div class="streaming-header">
          <span class="streaming-label">{{ streamingStatusText }}</span>
          <span v-if="!isWaitingResponse" class="typing-dot" />
          <el-button
            size="small"
            type="danger"
            :icon="VideoPause"
            text
            class="stop-btn"
            @click="chatStore.abortStream()"
          >
            中断
          </el-button>
        </div>

        <!-- 等待首字节动画 -->
        <div v-if="isWaitingResponse" class="thinking-dots">
          <span class="dot" />
          <span class="dot" />
          <span class="dot" />
        </div>

        <!-- 推理/思考过程 — 固定宽度文本框，思考阶段展示最新2行，正文阶段自动折叠 -->
        <div
          v-if="hasReasoningContent"
          class="reasoning-section"
          :class="{
            'is-thinking': !hasContentStarted,
            'is-done': hasContentStarted
          }"
        >
          <div class="reasoning-section-header" @click="showReasoning = !showReasoning">
            <span class="reasoning-icon">🧠</span>
            <span class="reasoning-label">思考过程</span>
            <span v-if="!showReasoning" class="reasoning-preview">{{ reasoningContent.slice(-80) }}</span>
            <span class="reasoning-toggle">{{ showReasoning ? '收起 ▲' : '展开 ▼' }}</span>
          </div>
          <Transition name="fold">
            <div v-show="showReasoning" class="reasoning-section-content" ref="thinkingContentRef">
              {{ reasoningContent }}
            </div>
          </Transition>
        </div>

        <!-- 工具调用过程（实时日志） -->
        <div v-if="toolLogs.length > 0" class="tool-calls-section">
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

        <!-- 回答内容（打字机效果） -->
        <div v-if="hasStreamingContent" class="streaming-content-wrapper">
          <div class="message-content" v-html="chatStore.streamingContent" />
          <span class="cursor-blink">|</span>
        </div>
        </div>
      </div>
    </Transition>

    <!-- 底部锚点 -->
    <div ref="bottomAnchor" />
  </div>
</template>

<style scoped>
.chat-panel {
  flex: 1;
  overflow-y: auto;
  padding: 20px 0;
  scroll-behavior: smooth;
}

/* ---- Empty state ---- */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  padding: 60px 20px;
  text-align: center;
}

.empty-icon {
  margin-bottom: 24px;
  opacity: 0.6;
}

.empty-state h2 {
  font-size: 26px;
  color: var(--text-primary);
  margin-bottom: 8px;
  font-weight: 700;
  letter-spacing: -0.3px;
}

.empty-state p {
  color: var(--text-muted);
  font-size: 15px;
  margin-bottom: 40px;
}

.feature-cards {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  justify-content: center;
}

.feature-card {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 22px;
  background: #fff;
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-sm);
  color: var(--text-secondary);
  font-size: 14px;
  transition: all var(--transition-fast);
  border: 1px solid transparent;
}

.feature-card:hover {
  border-color: var(--primary-color);
  box-shadow: var(--shadow-md);
  transform: translateY(-1px);
}

.feature-card :deep(.el-icon) {
  color: var(--primary-color);
}

/* ---- Intent bar ---- */
.intent-bar {
  max-width: 80%;
  margin: 0 auto 4px;
  padding: 0 20px;
}

/* ========== 统一流式输出容器 ========== */
.streaming-container {
  display: flex;
  gap: 10px;
  padding: 12px 20px;
  max-width: 100%;
  animation: fadeInUp 0.25s ease;
}

.streaming-avatar {
  flex-shrink: 0;
  padding-top: 2px;
}

.streaming-body {
  flex: 1;
  min-width: 0;
  background: #fff;
  border-radius: 4px 16px 16px 16px;
  border: 1px solid #e8e8ed;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.04);
  padding: 14px 18px;
  transition: border-color 0.3s ease;
}

.streaming-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.streaming-label {
  font-weight: 600;
  font-size: 13px;
  color: var(--primary-color);
  transition: color 0.3s ease;
}

.typing-dot {
  width: 6px;
  height: 6px;
  background: var(--primary-color);
  border-radius: 50%;
  animation: pulse 1s infinite;
}

/* 等待首字节时的跳动圆点 */
.thinking-dots {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 4px 0;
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

/* 思考卡折叠/展开平滑过渡 */
.fold-enter-active,
.fold-leave-active {
  transition: opacity 0.22s ease, transform 0.22s ease;
}

.fold-enter-from,
.fold-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

/* 流式容器淡出：结束固化到消息时平滑过渡，避免瞬间消失 */
.stream-fade-leave-active {
  transition: opacity 0.18s ease;
}

.stream-fade-leave-to {
  opacity: 0;
}

/* ========== 推理/思考区域 — 固定宽度文本框 ========== */
.reasoning-section {
  width: 100%;
  max-width: 100%;
  margin-bottom: 8px;
  border: 1px solid #e8d5f5;
  border-radius: 8px;
  background: #faf5ff;
  overflow: hidden;
  animation: fadeInUp 0.2s ease;
  transition: border-color 0.3s ease, background 0.3s ease, opacity 0.3s ease;
}

/* 正文输出后色调淡化 */
.reasoning-section.is-done {
  border-color: #e8e8ed;
  background: #fafafa;
  opacity: 0.88;
}

.reasoning-section-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  cursor: pointer;
  user-select: none;
  transition: background 0.15s ease;
}

.reasoning-section-header:hover {
  background: #f3e8ff;
}

.reasoning-section.is-done .reasoning-section-header:hover {
  background: #f0f0f0;
}

.reasoning-icon {
  font-size: 14px;
  flex-shrink: 0;
}

.reasoning-label {
  font-size: 13px;
  font-weight: 600;
  color: #7c3aed;
  flex-shrink: 0;
}

.reasoning-section.is-done .reasoning-label {
  color: var(--text-muted);
}

/* 折叠时显示尾部预览 */
.reasoning-preview {
  flex: 1;
  font-size: 12px;
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.reasoning-toggle {
  margin-left: auto;
  font-size: 12px;
  color: var(--text-muted);
  flex-shrink: 0;
}

/* 思考阶段：固定高度，仅展示最新 2 行 */
.reasoning-section.is-thinking .reasoning-section-content {
  height: calc(2 * 1.6em);
  line-height: 1.6em;
  padding: 6px 14px;
  font-size: 13px;
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
  overflow: hidden;
  border-top: 1px solid #f0e0ff;
}

/* 正文阶段手动展开：显示完整内容，可滚动 */
.reasoning-section.is-done .reasoning-section-content {
  max-height: 200px;
  overflow-y: auto;
  padding: 8px 14px 12px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
  border-top: 1px solid #eee;
}

/* ========== 回答内容区域（正文文本框，内嵌于流式容器中） ========== */
.streaming-content-wrapper {
  width: 100%;
  max-width: 100%;
  padding: 2px 2px 6px;
  word-break: break-word;
  animation: fadeInUp 0.2s ease;
}

.message-content {
  line-height: 1.7;
  font-size: 14px;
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

/* 历史消息工具摘要 */
.tool-summary {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  background: #f8f9fc;
  border: 1px solid #e3e6ee;
  border-radius: 6px;
  font-size: 12px;
}

.tool-summary-icon {
  flex-shrink: 0;
}

.tool-summary-text {
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cursor-blink {
  color: var(--primary-color);
  font-weight: bold;
  animation: blink 0.8s infinite;
  font-size: 16px;
  line-height: 1;
}

/* ========== 中断按钮 ========== */
.stop-btn {
  margin-left: auto;
  font-size: 12px;
}

@keyframes blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0; }
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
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
