<script setup lang="ts">
import { computed } from 'vue'

/** 工具调用详情项的通用结构（流式日志与历史记录共用） */
export interface ToolCallItem {
  id?: number | string
  round?: number
  name: string
  arguments?: unknown
  status: 'running' | 'success' | 'error'
  durationMs?: number
  result?: string
  evidenceFound?: boolean
  resultCount?: number
  relevantCount?: number
}

const props = defineProps<{
  modelValue: boolean
  item: ToolCallItem | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()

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

function prettyJson(value: unknown): string {
  if (value === null || value === undefined || value === '') return ''
  if (typeof value === 'string') {
    try {
      return JSON.stringify(JSON.parse(value), null, 2)
    } catch {
      return value
    }
  }
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

/** 输出结果：若内容是 JSON 则格式化，否则原样展示 */
function prettyResult(value?: string): string {
  if (!value) return ''
  try {
    const parsed = JSON.parse(value)
    if (parsed !== null && typeof parsed === 'object') {
      return JSON.stringify(parsed, null, 2)
    }
    return value
  } catch {
    return value
  }
}

const dialogTitle = computed(() => {
  if (!props.item) return '工具调用详情'
  return `${statusIcon(props.item)} ${props.item.name} 调用详情`
})
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="dialogTitle"
    width="min(680px, 92vw)"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="item" class="tool-detail-body">
      <div class="tool-detail-meta">
        <div class="tool-detail-meta-item">
          <span>工具</span>
          <strong>{{ item.name }}</strong>
        </div>
        <div v-if="item.round !== undefined" class="tool-detail-meta-item">
          <span>轮次</span>
          <strong>{{ item.round }}</strong>
        </div>
        <div class="tool-detail-meta-item">
          <span>状态</span>
          <strong :class="`text-${item.status}`">{{ statusText(item) }}</strong>
        </div>
        <div v-if="item.durationMs !== undefined" class="tool-detail-meta-item">
          <span>耗时</span>
          <strong>{{ item.durationMs }}ms</strong>
        </div>
        <div v-if="item.resultCount !== undefined" class="tool-detail-meta-item">
          <span>结果数</span>
          <strong>{{ item.resultCount }}</strong>
        </div>
        <div v-if="item.relevantCount !== undefined" class="tool-detail-meta-item">
          <span>相关结果</span>
          <strong>{{ item.relevantCount }}</strong>
        </div>
        <div v-if="item.evidenceFound !== undefined" class="tool-detail-meta-item">
          <span>证据充分</span>
          <strong>{{ item.evidenceFound ? '是' : '否' }}</strong>
        </div>
      </div>

      <div v-if="prettyJson(item.arguments)" class="tool-detail-block">
        <div class="tool-detail-label">输入参数</div>
        <pre>{{ prettyJson(item.arguments) }}</pre>
      </div>

      <div v-if="item.result" class="tool-detail-block">
        <div class="tool-detail-label">输出结果</div>
        <pre>{{ prettyResult(item.result) }}</pre>
      </div>

      <div
        v-if="!prettyJson(item.arguments) && !item.result"
        class="tool-detail-empty"
      >
        该工具调用没有可展示的输入或输出内容。
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.tool-detail-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.tool-detail-meta {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 10px;
}

.tool-detail-meta-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  background: #f8f9fc;
  border: 1px solid #e8eaef;
  border-radius: 6px;
}

.tool-detail-meta-item span {
  font-size: 11px;
  color: var(--text-muted);
}

.tool-detail-meta-item strong {
  font-size: 13px;
  color: var(--text-primary);
  word-break: break-all;
}

.tool-detail-meta-item strong.text-running {
  color: #7c3aed;
}

.tool-detail-meta-item strong.text-success {
  color: #67c23a;
}

.tool-detail-meta-item strong.text-error {
  color: #f56c6c;
}

.tool-detail-block {
  min-width: 0;
}

.tool-detail-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-secondary);
  margin-bottom: 6px;
}

.tool-detail-block pre {
  max-height: 320px;
  overflow: auto;
  margin: 0;
  padding: 12px;
  background: #1e1e1e;
  color: #d4d4d4;
  border-radius: 6px;
  font-family: 'Fira Code', 'Consolas', monospace;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.tool-detail-empty {
  color: var(--text-muted);
  font-size: 13px;
  padding: 12px;
  background: #f8f9fc;
  border-radius: 6px;
}
</style>
