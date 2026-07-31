<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getModels, getConfig, updateLlmConfig, getAgentStatus,
  type LlmProvider,
} from '@/api/config'

const activeProvider = ref('openai')
const providers = ref<LlmProvider[]>([])
const agentStatus = ref<Record<string, any>>({})
const fullConfig = ref<Record<string, any>>({})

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
  } catch {}
}

async function handleSwitchProvider() {
  try {
    await updateLlmConfig({ defaultProvider: activeProvider.value })
    ElMessage.success('模型切换成功')
    await loadData()
  } catch {}
}

onMounted(() => loadData())
</script>

<template>
  <div class="config-view">
    <div class="config-header">
      <h2>配置管理</h2>
      <p class="subtitle">管理 LLM 模型、上下文窗口、意图识别等配置参数</p>
    </div>

    <div class="config-content">
      <!-- LLM 配置卡片 -->
      <el-card class="config-card">
        <template #header>
          <div class="card-title">
            <el-icon><Cpu /></el-icon>
            <span>LLM 模型配置</span>
          </div>
        </template>

        <el-form label-width="120px">
          <el-form-item label="默认提供商">
            <el-select v-model="activeProvider" style="width: 240px">
              <el-option
                v-for="p in providers"
                :key="p.provider"
                :label="`${p.provider} — ${p.model}`"
                :value="p.provider"
              >
                <span>{{ p.provider }}</span>
                <el-tag
                  size="small"
                  :type="p.healthy ? 'success' : 'danger'"
                  style="margin-left: 8px"
                >
                  {{ p.healthy ? '正常' : '异常' }}
                </el-tag>
              </el-option>
            </el-select>
            <el-button type="primary" style="margin-left: 12px" @click="handleSwitchProvider">
              应用
            </el-button>
          </el-form-item>
        </el-form>

        <!-- 模型列表 -->
        <el-table :data="providers" style="margin-top: 16px" size="small">
          <el-table-column prop="provider" label="提供商" />
          <el-table-column prop="model" label="模型" />
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.healthy ? 'success' : 'danger'" size="small">
                {{ row.healthy ? '在线' : '离线' }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <!-- Agent 状态卡片 -->
      <el-card class="config-card">
        <template #header>
          <div class="card-title">
            <el-icon><Monitor /></el-icon>
            <span>Agent 运行状态</span>
            <el-tag type="success" size="small" style="margin-left: 8px">
              {{ agentStatus.status || 'unknown' }}
            </el-tag>
          </div>
        </template>

        <div v-if="agentStatus.llm_providers" class="status-grid">
          <div
            v-for="(info, name) in agentStatus.llm_providers"
            :key="name"
            class="status-item"
          >
            <span class="status-label">{{ name }}</span>
            <el-tag
              :type="(info as any).healthy ? 'success' : 'danger'"
              size="small"
            >
              {{ (info as any).healthy ? '在线' : '离线' }}
            </el-tag>
            <span class="status-model">{{ (info as any).model }}</span>
          </div>
        </div>
      </el-card>

      <!-- 上下文配置卡片 -->
      <el-card class="config-card" v-if="fullConfig.context">
        <template #header>
          <div class="card-title">
            <el-icon><Operation /></el-icon>
            <span>上下文窗口配置</span>
          </div>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="最大Token">{{ fullConfig.context.maxTokens }}</el-descriptions-item>
          <el-descriptions-item label="Buffer Token">{{ fullConfig.context.bufferTokens }}</el-descriptions-item>
          <el-descriptions-item label="压缩阈值">{{ fullConfig.context.compressionThreshold }}</el-descriptions-item>
          <el-descriptions-item label="优化策略">{{ (fullConfig.context.strategies || []).join(', ') }}</el-descriptions-item>
        </el-descriptions>
      </el-card>

      <!-- 意图配置卡片 -->
      <el-card class="config-card" v-if="fullConfig.intent">
        <template #header>
          <div class="card-title">
            <el-icon><Aim /></el-icon>
            <span>意图识别配置</span>
          </div>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="缓存启用">{{ fullConfig.intent.cacheEnabled ? '是' : '否' }}</el-descriptions-item>
          <el-descriptions-item label="缓存TTL">{{ fullConfig.intent.cacheTtlSeconds }}秒</el-descriptions-item>
          <el-descriptions-item label="规则阈值">{{ fullConfig.intent.rulePriorityThreshold }}</el-descriptions-item>
          <el-descriptions-item label="LLM兜底">{{ fullConfig.intent.llmFallbackEnabled ? '是' : '否' }}</el-descriptions-item>
        </el-descriptions>
      </el-card>

      <!-- 规划器配置卡片 -->
      <el-card class="config-card" v-if="fullConfig.planner">
        <template #header>
          <div class="card-title">
            <el-icon><Guide /></el-icon>
            <span>任务规划配置</span>
          </div>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="最大子任务">{{ fullConfig.planner.maxSubtasks }}</el-descriptions-item>
          <el-descriptions-item label="重试次数">{{ fullConfig.planner.maxRetriesPerTask }}</el-descriptions-item>
          <el-descriptions-item label="默认策略">{{ fullConfig.planner.defaultStrategy }}</el-descriptions-item>
        </el-descriptions>
      </el-card>
    </div>
  </div>
</template>

<style scoped>
.config-view {
  height: 100%;
  overflow-y: auto;
  padding: 24px 32px;
}

.config-header {
  margin-bottom: 24px;
}

.config-header h2 {
  font-size: 22px;
  color: #303133;
  margin-bottom: 4px;
}

.subtitle {
  color: #909399;
  font-size: 14px;
}

.config-content {
  display: flex;
  flex-direction: column;
  gap: 20px;
  max-width: 900px;
}

.config-card {
  border-radius: 10px;
}

.card-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  font-size: 15px;
}

.status-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 12px;
}

.status-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px;
  background: #f5f7fa;
  border-radius: 8px;
}

.status-label {
  font-weight: 500;
  font-size: 14px;
}

.status-model {
  font-size: 12px;
  color: #909399;
  margin-left: auto;
}
</style>
