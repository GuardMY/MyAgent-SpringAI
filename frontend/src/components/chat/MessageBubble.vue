<script setup lang="ts">
import { computed } from 'vue'
import { marked } from 'marked'
import { UserFilled, Cpu } from '@element-plus/icons-vue'
import TokenUsage from '@/components/agent/TokenUsage.vue'

const props = defineProps<{
  role: string
  content: string
  intentType?: string
  tokenCount?: number
  tokenUsage?: { promptTokens: number; completionTokens: number; totalTokens: number } | null
  timestamp?: string
}>()

const roleLabel = computed(() => {
  return props.role === 'user' ? '你' : 'AI'
})

const avatarIcon = computed(() => {
  return props.role === 'user' ? UserFilled : Cpu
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
</script>

<template>
  <div class="message-bubble" :class="role">
    <div class="message-avatar">
      <el-avatar :size="36" :icon="avatarIcon" />
    </div>
    <div class="message-body">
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
        <span v-if="tokenCount && !showTokenUsage" class="token-count">{{ tokenCount }} tokens</span>
      </div>
      <div class="message-content" v-html="renderedContent" />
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
</template>

<style scoped>
.message-bubble {
  display: flex;
  gap: 12px;
  padding: 16px 20px;
  max-width: 900px;
  margin: 0 auto;
  width: 100%;
  animation: fadeIn 0.25s ease;
}

.message-bubble.user {
  flex-direction: row-reverse;
}

.message-bubble.assistant {
  background: #fff;
  border-bottom: 1px solid #f0f0f0;
}

.message-avatar {
  flex-shrink: 0;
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
  flex-wrap: wrap;
}

.role-name {
  font-weight: 600;
  font-size: 14px;
  color: var(--text-primary);
}

.message-time {
  font-size: 11px;
  color: var(--text-placeholder);
}

.token-count {
  font-size: 11px;
  color: var(--text-placeholder);
  margin-left: auto;
}

.message-content {
  font-size: 14px;
  color: var(--text-primary);
  line-height: 1.7;
}

.message-bubble.user .message-content {
  background: var(--primary-light);
  padding: 12px 16px;
  border-radius: var(--radius-lg) 4px var(--radius-lg) var(--radius-lg);
  max-width: 80%;
  word-break: break-word;
}

.message-bubble.user .message-body {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
}

.message-bubble.user .message-header {
  flex-direction: row-reverse;
}

.token-usage-row {
  margin-top: 10px;
  display: inline-block;
}

@keyframes fadeIn {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: translateY(0); }
}
</style>
