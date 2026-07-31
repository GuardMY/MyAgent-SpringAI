<script setup lang="ts">
import { ref, watch, nextTick } from 'vue'
import { useChatStore } from '@/stores/chat'
import MessageBubble from './MessageBubble.vue'

const chatStore = useChatStore()
const messagesContainer = ref<HTMLElement | null>(null)

// 自动滚动到底部
watch(
  () => chatStore.messages.length,
  async () => {
    await nextTick()
    if (messagesContainer.value) {
      messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight
    }
  }
)

watch(
  () => chatStore.streamingContent,
  async () => {
    await nextTick()
    if (messagesContainer.value) {
      messagesContainer.value.scrollTop = messagesContainer.value.scrollHeight
    }
  }
)
</script>

<template>
  <div class="chat-panel" ref="messagesContainer">
    <!-- 空状态 -->
    <div v-if="chatStore.messages.length === 0" class="empty-state">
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
    <MessageBubble
      v-for="msg in chatStore.messages"
      :key="msg.id"
      :role="msg.role"
      :content="msg.content"
      :intent-type="msg.intentType"
      :token-count="msg.tokenCount"
    />

    <!-- 流式输出 -->
    <div v-if="chatStore.streamingContent" class="streaming-content">
      <div class="message-content" v-html="chatStore.streamingContent" />
    </div>

    <!-- 加载指示器 -->
    <div v-if="chatStore.loading && !chatStore.streamingContent" class="loading-indicator">
      <el-icon class="is-loading" :size="20"><Loading /></el-icon>
      <span>思考中...</span>
    </div>
  </div>
</template>

<style scoped>
.chat-panel {
  flex: 1;
  overflow-y: auto;
  padding: 20px 0;
}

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
  margin-bottom: 20px;
}

.empty-state h2 {
  font-size: 24px;
  color: #303133;
  margin-bottom: 8px;
}

.empty-state p {
  color: #909399;
  font-size: 15px;
  margin-bottom: 32px;
}

.feature-cards {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  justify-content: center;
}

.feature-card {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 20px;
  background: #fff;
  border-radius: 10px;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.06);
  color: #606266;
  font-size: 14px;
}

.streaming-content {
  max-width: 900px;
  margin: 16px auto;
  padding: 0 20px;
}

.loading-indicator {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 30px;
  color: #909399;
  font-size: 14px;
}
</style>
