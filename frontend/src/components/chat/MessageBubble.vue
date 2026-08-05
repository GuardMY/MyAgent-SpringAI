<script setup lang="ts">
import { computed, ref } from 'vue'
import { marked } from 'marked'
import DOMPurify from 'dompurify'
import { UserFilled, Cpu, Refresh } from '@element-plus/icons-vue'
import TokenUsage from '@/components/agent/TokenUsage.vue'
import { useChatStore } from '@/stores/chat'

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
}>()

const emit = defineEmits<{
  retry: [messageId: number]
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
  if (!props.content) return ''
  try {
    const result = marked.parse(props.content, { async: false }) as string
    // DOMPurify 清洗：LLM 输出经 v-html 渲染，必须过滤恶意 HTML/脚本
    return DOMPurify.sanitize(result) || ''
  } catch {
    // 渲染失败时返回转义后的原始文本
    return props.content.replace(/</g, '&lt;').replace(/>/g, '&gt;')
  }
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

const isEmptyContent = computed(() => {
  return !props.content || props.content.trim() === ''
})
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
        </div>

        <!-- 消息内容区域 -->
        <div class="message-content-wrapper">
          <!-- 思考过程折叠框（正文上方保留，默认折叠） -->
          <div v-if="reasoning && !isError" class="reasoning-fold">
            <div class="reasoning-fold-header" @click="showReasoning = !showReasoning">
              <span class="reasoning-icon">🧠</span>
              <span class="reasoning-label">思考过程</span>
              <span v-if="!showReasoning" class="reasoning-preview">{{ reasoning.slice(-80) }}</span>
              <span class="reasoning-toggle">{{ showReasoning ? '收起 ▲' : '展开 ▼' }}</span>
            </div>
            <div v-show="showReasoning" class="reasoning-fold-content">{{ reasoning }}</div>
          </div>

          <!-- 正常内容 -->
          <div
            v-if="!isError && !isEmptyContent"
            class="message-content"
            v-html="renderedContent"
          />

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
  padding: 8px 14px;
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
  padding: 10px 14px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--text-muted);
  border-top: 1px dashed #e8e8ed;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 240px;
  overflow-y: auto;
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
