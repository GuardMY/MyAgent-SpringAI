<script setup lang="ts">
import { computed } from 'vue'
import { marked } from 'marked'

const props = defineProps<{
  role: string
  content: string
  intentType?: string
  tokenCount?: number
  timestamp?: string
}>()

const roleLabel = computed(() => {
  return props.role === 'user' ? '你' : 'AI'
})

const avatarIcon = computed(() => {
  return props.role === 'user' ? 'UserFilled' : 'Cpu'
})

const renderedContent = computed(() => {
  if (!props.content) return ''
  return marked.parse(props.content, { async: false }) as string
})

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
</script>

<template>
  <div class="message-bubble" :class="role">
    <div class="message-avatar">
      <el-avatar :size="36" :icon="avatarIcon" />
    </div>
    <div class="message-body">
      <div class="message-header">
        <span class="role-name">{{ roleLabel }}</span>
        <el-tag v-if="intentLabel && role === 'assistant'" size="small" type="info" effect="plain">
          {{ intentLabel }}
        </el-tag>
        <span v-if="tokenCount" class="token-count">{{ tokenCount }} tokens</span>
      </div>
      <div class="message-content" v-html="renderedContent" />
    </div>
  </div>
</template>

<style scoped>
.message-bubble {
  display: flex;
  gap: 12px;
  padding: 16px 20px;
  max-width: 900px;
  margin: 0 auto;
  width: 100%;
}

.message-bubble.user {
  flex-direction: row-reverse;
}

.message-bubble.assistant {
  background: #fff;
  border-bottom: 1px solid #f0f0f0;
}

.message-body {
  flex: 1;
  min-width: 0;
}

.message-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.role-name {
  font-weight: 600;
  font-size: 14px;
  color: #303133;
}

.token-count {
  font-size: 11px;
  color: #c0c4cc;
  margin-left: auto;
}

.message-content {
  font-size: 14px;
  color: #303133;
  line-height: 1.7;
}

.message-bubble.user .message-content {
  background: #ecf5ff;
  padding: 12px 16px;
  border-radius: 12px 4px 12px 12px;
  max-width: 80%;
}
</style>
