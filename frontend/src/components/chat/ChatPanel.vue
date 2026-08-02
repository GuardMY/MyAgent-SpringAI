<script setup lang="ts">
import { ref, watch, nextTick, computed } from 'vue'
import { Cpu, ChatDotRound, Loading, Memo, Guide, Aim, VideoPause } from '@element-plus/icons-vue'
import { useChatStore } from '@/stores/chat'
import { useChat } from '@/composables/useChat'
import MessageBubble from './MessageBubble.vue'
import TaskPlanCard from '@/components/agent/TaskPlanCard.vue'
import IntentBadge from '@/components/agent/IntentBadge.vue'

const emit = defineEmits<{
  retry: [messageId: number]
}>()

const chatStore = useChatStore()
const { reasoningContent } = useChat()
const messagesContainer = ref<HTMLElement | null>(null)
/** 推理面板是否展开 */
const showReasoning = ref(true)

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
  return chatStore.isStreaming && chatStore.streamingContent
})

// 是否有推理内容
const hasReasoningContent = computed(() => {
  return chatStore.isStreaming && reasoningContent.value
})

// 是否处于等待响应阶段（loading 但还没开始流式输出）
const isWaitingResponse = computed(() => {
  return chatStore.loading
    && !chatStore.streamingContent
    && !reasoningContent.value
})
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
      <!-- 意图徽章 -->
      <div v-if="msg.role === 'assistant' && (msg as any).intentType" class="intent-bar">
        <IntentBadge
          :intent-type="(msg as any).intentType"
          :confidence="(msg as any).intentConfidence || 0"
        />
      </div>
      <MessageBubble
        :role="msg.role"
        :content="msg.content"
        :intent-type="(msg as any).intentType"
        :token-count="msg.tokenCount"
        :token-usage="(msg as any).tokenUsage"
        :timestamp="msg.createTime"
        :is-error="!!chatStore.getMessageError(msg.id)"
        :error-text="chatStore.getMessageError(msg.id)?.errorText"
        :message-id="msg.id"
        @retry="(messageId: number) => emit('retry', messageId)"
      />
    </template>

    <!-- 等待响应：请求已发出，等待首字节 -->
    <div v-if="isWaitingResponse" class="waiting-indicator">
      <div class="waiting-bubble">
        <div class="waiting-avatar">
          <el-avatar :size="36" :icon="Cpu" style="background: #7c3aed" />
        </div>
        <div class="waiting-body">
          <div class="thinking-dots">
            <span class="dot" />
            <span class="dot" />
            <span class="dot" />
          </div>
          <span class="waiting-text">AI 思考中...</span>
        </div>
      </div>
    </div>

    <!-- 流式输出：推理/思考过程（DeepSeek-R1 等模型） -->
    <div v-if="hasReasoningContent" class="reasoning-panel">
      <div class="reasoning-header" @click="showReasoning = !showReasoning">
        <span class="reasoning-icon">🧠</span>
        <span class="reasoning-label">思考过程</span>
        <span class="reasoning-toggle">{{ showReasoning ? '收起' : '展开' }}</span>
      </div>
      <div v-if="showReasoning" class="reasoning-content">
        {{ reasoningContent }}
      </div>
    </div>

    <!-- 流式输出：正在接收并展示内容 -->
    <div v-if="hasStreamingContent" class="streaming-bubble">
      <div class="streaming-avatar">
        <el-avatar :size="36" :icon="Cpu" style="background: #7c3aed" />
      </div>
      <div class="streaming-body">
        <div class="streaming-header">
          <span class="streaming-label">AI 正在输出</span>
          <span class="typing-dot" />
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
        <div class="streaming-content-wrapper">
          <div class="message-content" v-html="chatStore.streamingContent" />
          <span class="cursor-blink">|</span>
        </div>
      </div>
    </div>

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

/* ========== 等待响应状态 ========== */
.waiting-indicator {
  display: flex;
  padding: 8px 20px;
}

.waiting-bubble {
  display: flex;
  gap: 10px;
  max-width: 80%;
  animation: fadeInUp 0.3s ease;
}

.waiting-avatar {
  flex-shrink: 0;
  padding-top: 2px;
}

.waiting-body {
  display: flex;
  align-items: center;
  gap: 10px;
  background: #fff;
  padding: 12px 20px;
  border-radius: 4px 16px 16px 16px;
  border: 1px solid #e8e8ed;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.04);
}

.waiting-text {
  font-size: 14px;
  color: var(--text-muted);
}

/* 思考中的跳动圆点 */
.thinking-dots {
  display: flex;
  align-items: center;
  gap: 4px;
}

.thinking-dots .dot {
  width: 7px;
  height: 7px;
  background: var(--primary-color);
  border-radius: 50%;
  animation: dotBounce 1.4s ease-in-out infinite;
}

.thinking-dots .dot:nth-child(1) { animation-delay: 0s; }
.thinking-dots .dot:nth-child(2) { animation-delay: 0.2s; }
.thinking-dots .dot:nth-child(3) { animation-delay: 0.4s; }

@keyframes dotBounce {
  0%, 80%, 100% {
    opacity: 0.2;
    transform: scale(0.8);
  }
  40% {
    opacity: 1;
    transform: scale(1.2);
  }
}

/* ========== 流式输出气泡 ========== */
.streaming-bubble {
  display: flex;
  gap: 10px;
  padding: 8px 20px;
  max-width: 100%;
  animation: fadeInUp 0.3s ease;
}

.streaming-avatar {
  flex-shrink: 0;
  padding-top: 2px;
}

.streaming-body {
  flex: 1;
  min-width: 0;
}

.streaming-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.streaming-label {
  font-weight: 600;
  font-size: 13px;
  color: var(--primary-color);
}

.typing-dot {
  width: 6px;
  height: 6px;
  background: var(--primary-color);
  border-radius: 50%;
  animation: pulse 1s infinite;
}

.streaming-content-wrapper {
  background: #fff;
  padding: 10px 16px;
  border-radius: 4px 16px 16px 16px;
  border: 1px solid #e8e8ed;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.04);
  word-break: break-word;
  display: inline-block;
  max-width: 100%;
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

/* ========== 推理/思考面板 ========== */
.reasoning-panel {
  max-width: 80%;
  margin: 4px 20px 8px;
  border: 1px solid #e8d5f5;
  border-radius: var(--radius-md);
  background: #faf5ff;
  overflow: hidden;
  animation: fadeInUp 0.3s ease;
}

.reasoning-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  cursor: pointer;
  user-select: none;
  transition: background var(--transition-fast);
}

.reasoning-header:hover {
  background: #f3e8ff;
}

.reasoning-icon {
  font-size: 14px;
}

.reasoning-label {
  font-size: 13px;
  font-weight: 600;
  color: #7c3aed;
}

.reasoning-toggle {
  margin-left: auto;
  font-size: 12px;
  color: var(--text-muted);
}

.reasoning-content {
  padding: 0 14px 12px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 200px;
  overflow-y: auto;
  border-top: 1px solid #f0e0ff;
  padding-top: 8px;
  margin: 0 14px;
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
