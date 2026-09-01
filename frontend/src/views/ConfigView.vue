<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { getAgentStatus, getConfig, getModels, refreshModelHealth, subscribeModelHealth, type HealthUpdateEvent, type LlmProvider } from '@/api/config'

const providers = ref<LlmProvider[]>([])
const agentStatus = ref<Record<string, any>>({})
const fullConfig = ref<Record<string, any>>({})
let healthEventSource: EventSource | null = null

async function loadData() {
  try {
    const [modelsRes, configRes, statusRes] = await Promise.all([
      getModels(),
      getConfig(),
      getAgentStatus(),
    ])
    providers.value = modelsRes.data || []
    fullConfig.value = (configRes as any).data || {}
    agentStatus.value = (statusRes as any).data || {}
  } catch {
    // Keep the last successfully loaded status visible.
  }
}

function handleHealthUpdate(event: HealthUpdateEvent) {
  const index = providers.value.findIndex(provider => provider.provider === event.provider)
  if (index >= 0) {
    providers.value[index] = { ...providers.value[index], model: event.model, healthy: event.healthy }
  }
}

onMounted(async () => {
  healthEventSource = subscribeModelHealth(handleHealthUpdate)
  await loadData()
  try {
    await refreshModelHealth()
  } catch {
    // 保留当前缓存状态。
  }
})

onUnmounted(() => healthEventSource?.close())
</script>

<template>
  <div class="config-view">
    <header class="config-header">
      <h2>配置管理</h2>
      <p>LLM 配置仅在应用启动时从环境变量读取。</p>
    </header>

    <section class="config-section">
      <div class="section-heading">
        <h3>LLM 状态</h3>
        <el-tag size="small" type="success">{{ agentStatus.status || 'unknown' }}</el-tag>
      </div>
      <el-table :data="providers" size="small">
        <el-table-column prop="provider" label="配置来源" width="140" />
        <el-table-column prop="model" label="模型" min-width="200" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.healthy ? 'success' : 'danger'" size="small">
              {{ row.healthy ? '在线' : '离线' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <section v-if="fullConfig.context" class="config-section">
      <h3>上下文窗口</h3>
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="最大 Token">{{ fullConfig.context.maxTokens }}</el-descriptions-item>
        <el-descriptions-item label="Buffer Token">{{ fullConfig.context.bufferTokens }}</el-descriptions-item>
        <el-descriptions-item label="压缩阈值">{{ fullConfig.context.compressionThreshold }}</el-descriptions-item>
        <el-descriptions-item label="优化策略">{{ (fullConfig.context.strategies || []).join(', ') }}</el-descriptions-item>
      </el-descriptions>
    </section>

    <section v-if="fullConfig.planner" class="config-section">
      <h3>任务规划</h3>
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="最大子任务">{{ fullConfig.planner.maxSubtasks }}</el-descriptions-item>
        <el-descriptions-item label="重试次数">{{ fullConfig.planner.maxRetriesPerTask }}</el-descriptions-item>
        <el-descriptions-item label="默认策略">{{ fullConfig.planner.defaultStrategy }}</el-descriptions-item>
      </el-descriptions>
    </section>
  </div>
</template>

<style scoped>
.config-view { height: 100%; overflow-y: auto; padding: 24px 32px; }
.config-header { margin-bottom: 24px; }
.config-header h2 { margin: 0 0 4px; font-size: 22px; }
.config-header p { margin: 0; color: var(--text-muted); font-size: 14px; }
.config-section { max-width: 1000px; margin-bottom: 20px; }
.section-heading { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; }
.config-section h3 { margin: 0 0 12px; font-size: 16px; }
@media (max-width: 768px) { .config-view { padding: 16px; } }
</style>
