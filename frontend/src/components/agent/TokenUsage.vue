<script setup lang="ts">
const props = defineProps<{
  promptTokens: number
  completionTokens: number
  totalTokens: number
}>()
</script>

<template>
  <div class="token-usage">
    <div class="token-item">
      <span class="token-label">输入</span>
      <span class="token-value">{{ props.promptTokens.toLocaleString() }}</span>
    </div>
    <div class="token-item">
      <span class="token-label">输出</span>
      <span class="token-value">{{ props.completionTokens.toLocaleString() }}</span>
    </div>
    <div class="token-item total">
      <span class="token-label">总计</span>
      <span class="token-value">{{ props.totalTokens.toLocaleString() }}</span>
    </div>
  </div>
</template>

<style scoped>
.token-usage {
  display: flex;
  gap: 16px;
  padding: 8px 12px;
  background: var(--bg-color);
  border-radius: var(--radius-sm);
  font-size: 12px;
}

.token-item {
  display: flex;
  gap: 4px;
}

.token-label {
  color: var(--text-muted);
}

.token-value {
  font-weight: 600;
  color: var(--text-secondary);
  font-variant-numeric: tabular-nums;
}

.token-item.total {
  border-left: 1px solid #dcdfe6;
  padding-left: 16px;
}
</style>
