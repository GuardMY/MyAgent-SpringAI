<script setup lang="ts">
import { ref, watch, nextTick } from 'vue'
import { Cpu, ChatDotRound, Memo, Guide, Aim } from '@element-plus/icons-vue'
import { useChatStore } from '@/stores/chat'
import { useChat } from '@/composables/useChat'
import MessageBubble from './MessageBubble.vue'
import TaskPlanCard from '@/components/agent/TaskPlanCard.vue'

const emit = defineEmits<{
  retry: [messageId: number]
}>()

const chatStore = useChatStore()
const { toolLogs, toolStatus } = useChat()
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

// 流式输出过程中（正文/思考内容逐 chunk 更新），始终保持定位到最新内容
watch(
  () => {
    const last = chatStore.messages[chatStore.messages.length - 1]
    return last ? (last as any).content : ''
  },
  (val) => {
    if (val) scrollToBottom()
  }
)

watch(
  () => {
    const last = chatStore.messages[chatStore.messages.length - 1]
    return last ? (last as any).reasoning : ''
  },
  (val) => {
    if (val) scrollToBottom()
  }
)

// 工具调用过程中新增日志时，保持定位到最新记录
watch(
  () => toolLogs.value.length,
  () => {
    if (chatStore.isStreaming) scrollToBottom()
  }
)

</script>

<template>
  <div class="chat-panel" ref="messagesContainer">
    <!-- 空状态 -->
    <div v-if="chatStore.messages.length === 0 && !chatStore.loading" class="empty-state">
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
      <MessageBubble
        :id="`message-${msg.id}`"
        :role="msg.role"
        :content="msg.content"
        :intent-type="(msg as any).intentType"
        :token-count="msg.tokenCount"
        :token-usage="(msg as any).tokenUsage"
        :timestamp="msg.createTime"
        :reasoning="(msg as any).reasoning"
        :is-streaming="!!(msg as any).isStreaming"
        :tool-logs="(msg as any).isStreaming ? toolLogs : []"
        :tool-calls="(msg as any).toolCalls"
        :tool-status="(msg as any).isStreaming ? toolStatus : ''"
        :is-error="!!chatStore.getMessageError(msg.id)"
        :error-text="chatStore.getMessageError(msg.id)?.errorText"
        :message-id="msg.id"
        @retry="(messageId: number) => emit('retry', messageId)"
        @stop="chatStore.abortStream()"
      />
    </template>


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

</style>
