<script setup lang="ts">
import { ref, watch, nextTick } from 'vue'
import { Cpu } from '@element-plus/icons-vue'
import { useChatStore } from '@/stores/chat'
import MessageBubble from './MessageBubble.vue'
import TaskPlanCard from '@/components/agent/TaskPlanCard.vue'
import IntentBadge from '@/components/agent/IntentBadge.vue'

const chatStore = useChatStore()
const messagesContainer = ref<HTMLElement | null>(null)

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
</script>

<template>
  <div class="chat-panel" ref="messagesContainer">
    <!-- 空状态 -->
    <div v-if="chatStore.messages.length === 0 && !chatStore.streamingContent" class="empty-state">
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
      />
    </template>

    <!-- 流式输出 -->
    <div v-if="chatStore.streamingContent" class="streaming-bubble">
      <div class="streaming-avatar">
        <el-avatar :size="36" :icon="Cpu" />
      </div>
      <div class="streaming-body">
        <div class="streaming-header">
          <span class="streaming-label">AI 正在输出...</span>
          <span class="typing-dot" />
        </div>
        <div class="message-content" v-html="chatStore.streamingContent" />
      </div>
    </div>

    <!-- 加载指示器 -->
    <div v-if="chatStore.loading && !chatStore.streamingContent" class="loading-indicator">
      <el-icon class="is-loading" :size="20"><Loading /></el-icon>
      <span>思考中...</span>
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
  max-width: 900px;
  margin: 0 auto 4px;
  padding: 0 20px;
}

/* ---- Streaming bubble ---- */
.streaming-bubble {
  display: flex;
  gap: 12px;
  padding: 16px 20px;
  max-width: 900px;
  margin: 0 auto;
  width: 100%;
  background: #fff;
  border-bottom: 1px solid #f0f0f0;
}

.streaming-avatar {
  flex-shrink: 0;
}

.streaming-body {
  flex: 1;
  min-width: 0;
}

.streaming-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.streaming-label {
  font-weight: 600;
  font-size: 14px;
  color: var(--primary-color);
}

.typing-dot {
  width: 6px;
  height: 6px;
  background: var(--primary-color);
  border-radius: 50%;
  animation: pulse 1s infinite;
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
}

/* ---- Loading ---- */
.loading-indicator {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 30px;
  color: var(--text-muted);
  font-size: 14px;
}
</style>
