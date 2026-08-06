<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import ToolCallDetailDialog, { type ToolCallItem } from './ToolCallDetailDialog.vue'

const props = withDefaults(defineProps<{
  items: ToolCallItem[]
  /** 流式中：限制最大行数并默认展示最新记录 */
  streaming?: boolean
  statusText?: string
  maxRows?: number
  title?: string
}>(), {
  streaming: false,
  statusText: '',
  maxRows: 4,
  title: '工具调用',
})

const expanded = ref(false)
const selected = ref<ToolCallItem | null>(null)
const detailVisible = ref(false)

const visibleItems = computed(() => {
  if (!props.streaming || expanded.value || props.items.length <= props.maxRows) {
    return props.items
  }
  return props.items.slice(-props.maxRows)
})

const hiddenCount = computed(() => props.items.length - visibleItems.value.length)

const hasRunning = computed(() => props.items.some(item => item.status === 'running'))

// 流式结束后切到历史记录展示，恢复默认收起状态
watch(
  () => props.streaming,
  (streaming) => {
    if (!streaming) expanded.value = false
  }
)

function argsSummary(item: ToolCallItem): string {
  const raw = item.arguments
  if (raw === null || raw === undefined || raw === '') return ''
  let parsed: unknown = raw
  if (typeof raw === 'string') {
    try {
      parsed = JSON.parse(raw)
    } catch {
      parsed = raw
    }
  }
  if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
    const entries = Object.entries(parsed as Record<string, unknown>).slice(0, 3)
    return entries.map(([key, value]) => `${key}=${String(value).slice(0, 60)}`).join(', ')
  }
  return String(parsed).slice(0, 80)
}

function statusIcon(item: ToolCallItem): string {
  if (item.status === 'running') return '⏳'
  return item.status === 'success' ? '✅' : '❌'
}

function statusText(item: ToolCallItem): string {
  if (item.status === 'running') return '执行中...'
  if (item.status === 'success') {
    const details = [
      item.resultCount !== undefined ? `${item.resultCount} 条结果` : undefined,
      item.durationMs !== undefined ? `${item.durationMs}ms` : undefined,
    ].filter((detail): detail is string => detail !== undefined)
    return details.length ? `调用完成（${details.join('，')}）` : '调用完成'
  }
  return `失败（${item.durationMs ?? 0}ms）`
}

function openDetail(item: ToolCallItem) {
  selected.value = item
  detailVisible.value = true
}

</script>

<template>
  <div class="tool-calls-section">
    <div class="tool-calls-header">
      <span class="tool-calls-title">🔧 {{ title }}</span>
      <span v-if="items.length" class="tool-calls-count">{{ items.length }} 次</span>
    </div>

    <div class="tool-calls-list">
      <div
        v-for="item in visibleItems"
        :key="item.id ?? `${item.round}-${item.name}`"
        class="tool-call-item"
        :class="`is-${item.status}`"
        role="button"
        tabindex="0"
        @click="openDetail(item)"
        @keydown.enter="openDetail(item)"
      >
        <span class="tool-call-icon">{{ statusIcon(item) }}</span>
        <span class="tool-call-name">{{ item.name }}</span>
        <span v-if="argsSummary(item)" class="tool-call-args">{{ argsSummary(item) }}</span>
        <span class="tool-call-status">{{ statusText(item) }}</span>
        <span class="tool-call-detail">详情 ›</span>
      </div>
    </div>

    <button
      v-if="hiddenCount > 0"
      type="button"
      class="tool-calls-toggle"
      @click="expanded = true"
    >
      显示全部（另有 {{ hiddenCount }} 条）
    </button>
    <button
      v-if="streaming && expanded"
      type="button"
      class="tool-calls-toggle"
      @click="expanded = false"
    >
      只显示最新 {{ maxRows }} 条
    </button>

    <div v-if="statusText && hasRunning" class="tool-status-line">
      <span class="tool-status-dot" />{{ statusText }}
    </div>
  </div>

  <ToolCallDetailDialog v-model="detailVisible" :item="selected" />
</template>

<style scoped>
.tool-calls-section {
  margin-bottom: 12px;
  border: 1px solid #e3e6ee;
  border-radius: 8px;
  background: #f8f9fc;
  overflow: hidden;
}

.tool-calls-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 14px;
  border-bottom: 1px solid #eceef3;
  background: #f3f5fa;
}

.tool-calls-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-secondary);
}

.tool-calls-count {
  font-size: 11px;
  color: var(--text-muted);
}

.tool-call-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 14px;
  font-size: 13px;
  border-bottom: 1px solid #eceef3;
  cursor: pointer;
  transition: background 0.15s ease;
}

.tool-call-item:last-child {
  border-bottom: none;
}

.tool-call-item:hover {
  background: #eef2fa;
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

.tool-call-detail {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--primary-color);
  opacity: 0;
  transition: opacity 0.15s ease;
}

.tool-call-item:hover .tool-call-detail {
  opacity: 1;
}

.tool-call-item.is-running .tool-call-icon,
.tool-call-item.is-running .tool-call-status {
  color: #7c3aed;
}

.tool-call-item.is-running .tool-call-icon {
  animation: pulse 1s infinite;
}

.tool-call-item.is-success .tool-call-status {
  color: #67c23a;
}

.tool-call-item.is-error .tool-call-status {
  color: #f56c6c;
}

.tool-calls-toggle {
  display: block;
  width: 100%;
  border: none;
  border-top: 1px solid #eceef3;
  background: transparent;
  padding: 6px 14px;
  font-size: 12px;
  color: var(--primary-color);
  cursor: pointer;
}

.tool-calls-toggle:hover {
  background: #eef2fa;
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

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
}

</style>
