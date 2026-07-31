<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  intentType: string
  confidence: number
}>()

const tagType = computed(() => {
  const types: Record<string, string> = {
    CHAT: 'info',
    TOOL_CALL: 'warning',
    TASK_PLAN: 'primary',
    KNOWLEDGE_QUERY: 'success',
    RAG_SEARCH: 'danger',
  }
  return types[props.intentType] || 'info'
})

const label = computed(() => {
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
  <div class="intent-badge">
    <el-tag :type="tagType" size="small" effect="dark">
      {{ label }}
    </el-tag>
    <span class="confidence">{{ (confidence * 100).toFixed(1) }}%</span>
  </div>
</template>

<style scoped>
.intent-badge {
  display: flex;
  align-items: center;
  gap: 6px;
}

.confidence {
  font-size: 11px;
  color: #909399;
}
</style>
