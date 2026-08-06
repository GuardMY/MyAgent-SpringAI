<script setup lang="ts">
import { computed, ref } from 'vue'
import { DataAnalysis } from '@element-plus/icons-vue'
import { useChatStore } from '@/stores/chat'
import type { ChatMessage, ToolCallInfo } from '@/api/chat'
import ToolCallDetailDialog, { type ToolCallItem } from './ToolCallDetailDialog.vue'

const chatStore = useChatStore()
const activeTab = ref<'user' | 'tools'>('user')
const selectedTool = ref<ToolCallItem | null>(null)
const toolDetailVisible = ref(false)

const userMessages = computed(() => chatStore.messages.filter(msg => msg.role === 'user'))

const aiMessages = computed(() => chatStore.messages.filter(msg => msg.role === 'assistant'))

const toolMessages = computed(() => chatStore.messages.filter(msg => (
  msg.role === 'assistant'
  && Array.isArray(msg.toolCalls)
  && msg.toolCalls.length > 0
)))

const totalToolCalls = computed(() => chatStore.messages.reduce(
  (sum, msg) => sum + (msg.toolCalls?.length || 0),
  0
))

const successToolCalls = computed(() => chatStore.messages.reduce(
  (sum, msg) => sum + (msg.toolCalls?.filter(call => call.success).length || 0),
  0
))

const totalTokens = computed(() => chatStore.messages.reduce(
  (sum, msg) => sum + (msg.tokenUsage?.totalTokens || msg.tokenCount || 0),
  0
))

const successRate = computed(() => (
  totalToolCalls.value > 0
    ? Math.round((successToolCalls.value / totalToolCalls.value) * 100)
    : 0
))

function toolCount(msg: ChatMessage): number {
  return msg.toolCalls?.length || 0
}

function preview(content: string, max = 40): string {
  const plain = content.replace(/<[^>]*>/g, '').replace(/\s+/g, ' ').trim()
  return plain.length > max ? `${plain.slice(0, max)}…` : plain
}

function formatTime(value?: string): string {
  if (!value) return ''
  const d = new Date(value)
  return d.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

function jumpToMessage(messageId: number) {
  document.getElementById(`message-${messageId}`)?.scrollIntoView({
    behavior: 'smooth',
    block: 'start',
  })
}

function openToolDetail(call: ToolCallInfo, messageId: number) {
  selectedTool.value = {
    id: `sidebar-${messageId}-${call.toolName}-${call.round ?? 0}`,
    round: call.round,
    name: call.toolName,
    arguments: call.arguments,
    status: call.success ? 'success' : 'error',
    durationMs: call.durationMs,
    result: call.result,
    evidenceFound: call.evidenceFound,
    resultCount: call.resultCount,
    relevantCount: call.relevantCount,
  }
  toolDetailVisible.value = true
  jumpToMessage(messageId)
}
</script>

<template>
  <aside class="chat-sidebar">
    <div class="sidebar-header">
      <span>对话概览</span>
      <el-icon :size="16" color="#909399"><DataAnalysis /></el-icon>
    </div>

    <div class="stat-grid">
      <div class="stat-card">
        <span class="stat-value">{{ userMessages.length }}</span>
        <span class="stat-label">用户消息</span>
      </div>
      <div class="stat-card">
        <span class="stat-value">{{ aiMessages.length }}</span>
        <span class="stat-label">AI 回复</span>
      </div>
      <div class="stat-card">
        <span class="stat-value">{{ totalToolCalls }}</span>
        <span class="stat-label">工具调用</span>
      </div>
      <div class="stat-card">
        <span class="stat-value">{{ totalTokens }}</span>
        <span class="stat-label">Token</span>
      </div>
    </div>

    <div v-if="totalToolCalls > 0" class="success-rate">
      <div class="success-rate-head">
        <span>工具成功率</span>
        <strong>{{ successRate }}%</strong>
      </div>
      <el-progress
        :percentage="successRate"
        :stroke-width="6"
        :show-text="false"
        :color="successRate >= 80 ? '#67c23a' : '#e6a23c'"
      />
    </div>

    <el-tabs v-model="activeTab" class="sidebar-tabs">
      <el-tab-pane label="用户消息" name="user">
        <div v-if="userMessages.length" class="sidebar-list">
          <div
            v-for="(msg, index) in userMessages"
            :key="msg.id"
            class="sidebar-item"
            @click="jumpToMessage(msg.id)"
          >
            <span class="item-order">{{ index + 1 }}</span>
            <span class="item-main">
              <span class="item-preview">{{ preview(msg.content) }}</span>
              <span class="item-time">{{ formatTime(msg.createTime) }}</span>
            </span>
          </div>
        </div>
        <el-empty v-else description="暂无用户消息" :image-size="56" />
      </el-tab-pane>

      <el-tab-pane label="工具调用" name="tools">
        <div v-if="toolMessages.length" class="sidebar-list">
          <template v-for="msg in toolMessages" :key="msg.id">
            <div class="sidebar-tool-msg" @click="jumpToMessage(msg.id)">
              <span class="tool-msg-label">AI 回复 · {{ toolCount(msg) }} 次调用</span>
              <span class="tool-msg-time">{{ formatTime(msg.createTime) }}</span>
            </div>
            <div
              v-for="call in msg.toolCalls || []"
              :key="`${msg.id}-${call.toolName}-${call.round ?? 0}`"
              class="sidebar-tool-item"
              @click="openToolDetail(call, msg.id)"
            >
              <span class="tool-item-status">{{ call.success ? '✅' : '❌' }}</span>
              <span class="tool-item-name">{{ call.toolName }}</span>
              <span class="tool-item-duration">{{ call.durationMs }}ms</span>
            </div>
          </template>
        </div>
        <el-empty v-else description="暂无工具调用" :image-size="56" />
      </el-tab-pane>
    </el-tabs>

    <ToolCallDetailDialog v-model="toolDetailVisible" :item="selectedTool" />
  </aside>
</template>

<style scoped>
.chat-sidebar {
  width: 300px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: #fff;
  border-left: 1px solid var(--border-color);
  overflow: hidden;
}

.sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 13px 16px;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
  border-bottom: 1px solid var(--border-color);
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 8px;
  padding: 12px 14px 8px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 2px;
  background: #f8f9fc;
  border: 1px solid #eceef3;
  border-radius: 8px;
  min-width: 0;
}

.stat-value {
  font-size: 16px;
  font-weight: 700;
  color: var(--primary-color);
  line-height: 1.2;
}

.stat-label {
  font-size: 10px;
  color: var(--text-muted);
  white-space: nowrap;
}

.success-rate {
  margin: 6px 14px 8px;
  padding: 8px 10px;
  background: #f8f9fc;
  border: 1px solid #eceef3;
  border-radius: 8px;
}

.success-rate-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text-secondary);
  margin-bottom: 6px;
}

.success-rate-head strong {
  color: var(--text-primary);
}

.sidebar-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 0 12px;
}

.sidebar-tabs :deep(.el-tabs__header) {
  margin-bottom: 0;
}

.sidebar-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.sidebar-tabs :deep(.el-tab-pane) {
  height: 100%;
}

.sidebar-list {
  height: 100%;
  overflow-y: auto;
  padding: 4px 2px 12px;
}

.sidebar-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  cursor: pointer;
  transition: background 0.15s ease;
}

.sidebar-item:hover {
  background: #f2f6fc;
}

.item-order {
  flex-shrink: 0;
  width: 20px;
  height: 20px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--primary-light);
  color: var(--primary-color);
  font-size: 11px;
  font-weight: 600;
  margin-top: 1px;
}

.item-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.item-preview {
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.45;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-all;
}

.item-time,
.tool-msg-time {
  font-size: 10px;
  color: var(--text-placeholder);
}

.sidebar-tool-msg {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px 4px;
  cursor: pointer;
}

.sidebar-tool-msg:hover {
  color: var(--primary-color);
}

.tool-msg-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--text-muted);
}

.sidebar-tool-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px 5px 22px;
  border-radius: 6px;
  cursor: pointer;
  transition: background 0.15s ease;
}

.sidebar-tool-item:hover {
  background: #f2f6fc;
}

.tool-item-status {
  flex-shrink: 0;
  font-size: 11px;
}

.tool-item-name {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--text-primary);
  font-family: 'JetBrains Mono', Consolas, monospace;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tool-item-duration {
  flex-shrink: 0;
  font-size: 10px;
  color: var(--text-muted);
}

@media (max-width: 1180px) {
  .chat-sidebar {
    width: 250px;
  }
}

@media (max-width: 960px) {
  .chat-sidebar {
    display: none;
  }
}
</style>
