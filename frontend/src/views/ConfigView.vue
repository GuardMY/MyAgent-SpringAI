<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getModels, getConfig, updateLlmConfig, getAgentStatus,
  getIntents, updateIntent, subscribeModelHealth,
  type LlmProvider, type IntentRecord, type HealthUpdateEvent,
} from '@/api/config'

const activeProvider = ref('openai')
const providers = ref<LlmProvider[]>([])
const agentStatus = ref<Record<string, any>>({})
const fullConfig = ref<Record<string, any>>({})
const intents = ref<IntentRecord[]>([])
const editingIntent = ref<IntentRecord | null>(null)
const editDialogVisible = ref(false)

/** SSE EventSource 实例，组件卸载时关闭 */
let healthEventSource: EventSource | null = null

async function loadData() {
  try {
    const [modelsRes, configRes, statusRes, intentsRes] = await Promise.all([
      getModels(),
      getConfig(),
      getAgentStatus(),
      getIntents(),
    ])
    providers.value = modelsRes.data || []
    fullConfig.value = (configRes as any).data || {}
    agentStatus.value = (statusRes as any).data || {}
    intents.value = intentsRes.data || []
  } catch {}
}

/** SSE 推送回调：实时更新 provider 健康状态 */
function handleHealthUpdate(event: HealthUpdateEvent) {
  // 更新 providers 列表
  const idx = providers.value.findIndex(p => p.provider === event.provider)
  if (idx >= 0) {
    providers.value[idx] = { ...providers.value[idx], model: event.model, healthy: event.healthy }
  }
  // 同步更新 agentStatus 中的 llm_providers
  if (agentStatus.value.llm_providers?.[event.provider]) {
    agentStatus.value.llm_providers[event.provider] = {
      model: event.model,
      healthy: event.healthy,
    }
  }
}

async function handleSwitchProvider() {
  try {
    await updateLlmConfig({ defaultProvider: activeProvider.value })
    ElMessage.success('模型切换成功')
    await loadData()
  } catch {}
}

function handleEditIntent(row: IntentRecord) {
  editingIntent.value = { ...row }
  editDialogVisible.value = true
}

async function handleSaveIntent() {
  if (!editingIntent.value) return
  try {
    await updateIntent(editingIntent.value.id, editingIntent.value)
    ElMessage.success('意图配置更新成功')
    editDialogVisible.value = false
    await loadData()
  } catch {}
}

const intentLabels: Record<string, string> = {
  CHAT: '闲聊',
  TOOL_CALL: '工具调用',
  TASK_PLAN: '任务规划',
  KNOWLEDGE_QUERY: '知识查询',
  RAG_SEARCH: '文档检索',
}

onMounted(() => {
  loadData()
  // 订阅 SSE 实时健康状态推送
  healthEventSource = subscribeModelHealth(handleHealthUpdate)
})

onUnmounted(() => {
  // 组件卸载时关闭 SSE 连接
  if (healthEventSource) {
    healthEventSource.close()
    healthEventSource = null
  }
})
</script>

<template>
  <div class="config-view">
    <div class="config-header">
      <h2>配置管理</h2>
      <p class="subtitle">管理 LLM 模型、上下文窗口、意图识别等配置参数</p>
    </div>

    <div class="config-content">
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
            <div class="status-indicator" :class="(info as any).healthy ? 'online' : 'offline'" />
            <span class="status-label">{{ name }}</span>
            <span class="status-model">{{ (info as any).model }}</span>
            <el-tag
              :type="(info as any).healthy ? 'success' : 'danger'"
              size="small"
            >
              {{ (info as any).healthy ? '在线' : '离线' }}
            </el-tag>
          </div>
        </div>
      </el-card>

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

      <!-- 意图配置卡片 -->
      <el-card class="config-card">
        <template #header>
          <div class="card-title">
            <el-icon><Aim /></el-icon>
            <span>意图识别规则配置</span>
          </div>
        </template>

        <el-table :data="intents" size="small">
          <el-table-column prop="intentName" label="意图名称" width="150" />
          <el-table-column label="意图类型" width="120">
            <template #default="{ row }">
              <el-tag size="small" type="info">
                {{ intentLabels[row.intentType] || row.intentType }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="pattern" label="匹配规则" min-width="200">
            <template #default="{ row }">
              <code class="pattern-code">{{ row.pattern }}</code>
            </template>
          </el-table-column>
          <el-table-column prop="priority" label="优先级" width="80" sortable />
          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
                {{ row.enabled ? '启用' : '禁用' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="100">
            <template #default="{ row }">
              <el-button text type="primary" size="small" @click="handleEditIntent(row)">
                编辑
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <el-empty v-if="intents.length === 0" description="暂无意图规则数据" :image-size="60" />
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

    <!-- 意图编辑对话框 -->
    <el-dialog v-model="editDialogVisible" title="编辑意图规则" width="500px">
      <el-form v-if="editingIntent" label-width="100px">
        <el-form-item label="意图名称">
          <el-input v-model="editingIntent.intentName" />
        </el-form-item>
        <el-form-item label="意图类型">
          <el-select v-model="editingIntent.intentType" style="width: 100%">
            <el-option
              v-for="(label, value) in intentLabels"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="匹配规则">
          <el-input v-model="editingIntent.pattern" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="优先级">
          <el-input-number v-model="editingIntent.priority" :min="0" :max="100" />
        </el-form-item>
        <el-form-item label="启用状态">
          <el-switch v-model="editingIntent.enabled" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="editingIntent.description" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleSaveIntent">保存</el-button>
      </template>
    </el-dialog>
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
  color: var(--text-primary);
  margin-bottom: 4px;
  font-weight: 700;
  letter-spacing: -0.3px;
}

.subtitle {
  color: var(--text-muted);
  font-size: 14px;
}

.config-content {
  display: flex;
  flex-direction: column;
  gap: 20px;
  max-width: 1000px;
}

/* ---- Responsive ---- */
@media (max-width: 768px) {
  .config-view {
    padding: 16px;
  }

  .config-header h2 {
    font-size: 18px;
  }
}

.config-card {
  border-radius: var(--radius-md);
}

.card-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  font-size: 15px;
  color: var(--text-primary);
}

.card-title :deep(.el-icon) {
  color: var(--primary-color);
}

/* ---- Agent status ---- */
.status-grid {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.status-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  background: var(--bg-color);
  border-radius: var(--radius-sm);
  transition: background var(--transition-fast);
}

.status-item:hover {
  background: #ebeef5;
}

.status-indicator {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
}

.status-indicator.online {
  background: #67c23a;
  box-shadow: 0 0 6px rgba(103, 194, 58, 0.4);
}

.status-indicator.offline {
  background: #f56c6c;
  box-shadow: 0 0 6px rgba(245, 108, 108, 0.4);
}

.status-label {
  font-weight: 500;
  font-size: 14px;
  min-width: 80px;
  color: var(--text-primary);
}

.status-model {
  font-size: 12px;
  color: var(--text-muted);
  flex: 1;
}

/* ---- Pattern code ---- */
.pattern-code {
  font-size: 12px;
  background: var(--bg-color);
  padding: 2px 8px;
  border-radius: var(--radius-sm);
  font-family: 'Fira Code', 'Consolas', monospace;
  color: var(--text-secondary);
}
</style>
