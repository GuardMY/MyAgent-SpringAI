<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  taskPlan: any
}>()

const statusTag = computed(() => {
  const types: Record<string, string> = {
    created: 'info',
    running: 'warning',
    completed: 'success',
    failed: 'danger',
  }
  return types[props.taskPlan?.status] || 'info'
})
</script>

<template>
  <el-card v-if="taskPlan" class="task-plan-card" shadow="hover">
    <template #header>
      <div class="plan-header">
        <span>任务规划</span>
        <el-tag :type="statusTag" size="small">
          {{ taskPlan.status }}
        </el-tag>
      </div>
    </template>
    <div class="plan-info">
      <div class="plan-row">
        <span class="label">复杂度</span>
        <el-tag size="small">{{ taskPlan.complexity }}</el-tag>
      </div>
      <div class="plan-row">
        <span class="label">执行策略</span>
        <span>{{ taskPlan.executionStrategy }}</span>
      </div>
      <div class="plan-row">
        <span class="label">子任务数</span>
        <span>{{ taskPlan.subTasks?.length || 0 }}</span>
      </div>
    </div>
    <div v-if="taskPlan.subTasks?.length" class="subtasks">
      <div
        v-for="task in taskPlan.subTasks"
        :key="task.id"
        class="subtask-item"
      >
        <el-tag
          :type="task.status === 'success' ? 'success' : task.status === 'failed' ? 'danger' : 'info'"
          size="small"
        >
          {{ task.status }}
        </el-tag>
        <span>{{ task.description }}</span>
      </div>
    </div>
  </el-card>
</template>

<style scoped>
.task-plan-card {
  max-width: 900px;
  margin: 12px auto;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-color);
}

.plan-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-weight: 600;
  color: var(--text-primary);
}

.plan-info {
  display: flex;
  gap: 24px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.plan-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}

.plan-row .label {
  color: var(--text-muted);
  font-weight: 500;
}

.subtasks {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.subtask-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  padding: 6px 8px;
  border-radius: var(--radius-sm);
  background: var(--bg-color);
  transition: background var(--transition-fast);
}

.subtask-item:hover {
  background: #ebeef5;
}
</style>
