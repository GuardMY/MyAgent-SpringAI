<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Edit, Delete, CircleCheck, CircleClose } from '@element-plus/icons-vue'
import {
  getModels, getConfig, updateLlmConfig, getAgentStatus,
  getIntents, updateIntent, subscribeModelHealth,
  getProviders, addProvider, updateProvider, deleteProvider,
  type LlmProvider, type LlmProviderConfig, type IntentRecord, type HealthUpdateEvent,
} from '@/api/config'

const activeProvider = ref('deepseek')
const providers = ref<LlmProvider[]>([])
const providerConfigs = ref<LlmProviderConfig[]>([])
const agentStatus = ref<Record<string, any>>({})
const fullConfig = ref<Record<string, any>>({})
const intents = ref<IntentRecord[]>([])
const editingIntent = ref<IntentRecord | null>(null)
const editDialogVisible = ref(false)

// ── 提供商编辑对话框 ──
const providerDialogVisible = ref(false)
const providerDialogTitle = ref('添加 LLM 提供商')
const editingProvider = ref<Partial<LlmProviderConfig>>({})
const isEditingProvider = ref(false)

/** SSE EventSource 实例 */
let healthEventSource: EventSource | null = null

async function loadData() {
  try {
    const [modelsRes, configRes, statusRes, intentsRes, providerRes] = await Promise.all([
      getModels(),
      getConfig(),
      getAgentStatus(),
      getIntents(),
      getProviders(),
    ])
    providers.value = modelsRes.data || []
    fullConfig.value = (configRes as any).data || {}
    agentStatus.value = (statusRes as any).data || {}
    intents.value = intentsRes.data || []
    providerConfigs.value = (providerRes as any).data || []
  } catch { /* 静默处理 */ }
}

/** SSE 推送回调：实时更新 provider 健康状态 */
function handleHealthUpdate(event: HealthUpdateEvent) {
  const idx = providers.value.findIndex(p => p.provider === event.provider)
  if (idx >= 0) {
    providers.value[idx] = { ...providers.value[idx], model: event.model, healthy: event.healthy }
  }
}

async function handleSwitchProvider() {
  try {
    await updateLlmConfig({ defaultProvider: activeProvider.value })
    ElMessage.success('默认模型切换成功')
    await loadData()
  } catch {
    ElMessage.error('切换失败')
  }
}

// ── 提供商 CRUD ──

function handleAddProvider() {
  isEditingProvider.value = false
  providerDialogTitle.value = '添加 LLM 提供商'
  editingProvider.value = {
    provider: '',
    apiKey: '',
    baseUrl: '',
    model: '',
    enabled: true,
    sortOrder: 99,
    remark: '',
  }
  providerDialogVisible.value = true
}

function handleEditProvider(row: LlmProviderConfig) {
  isEditingProvider.value = true
  providerDialogTitle.value = `编辑 LLM 提供商: ${row.provider}`
  editingProvider.value = { ...row }
  providerDialogVisible.value = true
}

async function handleSaveProvider() {
  const config = editingProvider.value
  if (!config.provider || !config.provider.trim()) {
    ElMessage.warning('请输入提供商名称')
    return
  }
  if (!config.baseUrl || !config.baseUrl.trim()) {
    ElMessage.warning('请输入 Base URL')
    return
  }
  if (!config.model || !config.model.trim()) {
    ElMessage.warning('请输入模型名称')
    return
  }

  try {
    if (isEditingProvider.value && config.id) {
      await updateProvider(config.id, config)
      ElMessage.success('提供商配置已更新')
    } else {
      await addProvider(config)
      ElMessage.success('提供商已添加')
    }
    providerDialogVisible.value = false
    await loadData()
  } catch {
    ElMessage.error('保存失败')
  }
}

async function handleDeleteProvider(row: LlmProviderConfig) {
  if (row.preset) {
    ElMessage.warning('预置配置不可删除，请改为禁用')
    return
  }
  try {
    await ElMessageBox.confirm(`确定删除提供商「${row.provider}」吗？`, '确认删除', { type: 'warning' })
    await deleteProvider(row.id!)
    ElMessage.success('提供商已删除')
    await loadData()
  } catch { /* 取消删除 */ }
}

// ── 意图编辑 ──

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
  } catch { /* 静默处理 */ }
}

const intentLabels: Record<string, string> = {
  CHAT: '闲聊',
  TOOL_CALL: '工具调用',
  TASK_PLAN: '任务规划',
  KNOWLEDGE_QUERY: '知识查询',
  RAG_SEARCH: '文档检索',
}

/** 计算提供商健康状态 (合并运行时健康 + DB 配置) */
function providerHealthStatus(providerName: string): { healthy: boolean; model: string } {
  const runtime = providers.value.find(p => p.provider === providerName)
  return {
    healthy: runtime?.healthy ?? false,
    model: runtime?.model ?? '-',
  }
}

onMounted(() => {
  loadData()
  healthEventSource = subscribeModelHealth(handleHealthUpdate)
})

onUnmounted(() => {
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
      <!-- LLM 模型配置卡片 (合并 Agent 状态) -->
      <el-card class="config-card">
        <template #header>
          <div class="card-title">
            <el-icon><Cpu /></el-icon>
            <span>LLM 模型配置</span>
            <el-tag type="success" size="small" style="margin-left: 8px">
              {{ agentStatus.status || 'unknown' }}
            </el-tag>
          </div>
        </template>

        <!-- 默认提供商切换 -->
        <el-form label-width="100px" style="margin-bottom: 16px">
          <el-form-item label="默认提供商">
            <el-select v-model="activeProvider" style="width: 260px" placeholder="选择默认 LLM 提供商">
              <el-option
                v-for="pc in providerConfigs.filter(p => p.enabled)"
                :key="pc.provider"
                :label="`${pc.provider} — ${pc.model}`"
                :value="pc.provider"
              >
                <span>{{ pc.provider }}</span>
                <el-tag
                  size="small"
                  :type="providerHealthStatus(pc.provider).healthy ? 'success' : 'danger'"
                  style="margin-left: 8px"
                >
                  {{ providerHealthStatus(pc.provider).healthy ? '正常' : '异常' }}
                </el-tag>
              </el-option>
            </el-select>
            <el-button type="primary" style="margin-left: 12px" @click="handleSwitchProvider">应用</el-button>
          </el-form-item>
        </el-form>

        <!-- 提供商表格 + 操作按钮 -->
        <div style="margin-bottom: 12px; display: flex; justify-content: space-between; align-items: center;">
          <span style="font-size: 14px; font-weight: 500; color: var(--text-secondary);">已配置的提供商</span>
          <el-button type="primary" size="small" :icon="Plus" @click="handleAddProvider">添加提供商</el-button>
        </div>

        <el-table :data="providerConfigs" size="small">
          <el-table-column prop="provider" label="提供商" width="120" />
          <el-table-column prop="model" label="模型" min-width="140" />
          <el-table-column prop="baseUrl" label="Base URL" min-width="200" show-overflow-tooltip />
          <el-table-column label="运行状态" width="110" align="center">
            <template #default="{ row }">
              <div style="display: flex; align-items: center; gap: 6px; justify-content: center;">
                <el-icon v-if="providerHealthStatus(row.provider).healthy" color="#67c23a" :size="16">
                  <CircleCheck />
                </el-icon>
                <el-icon v-else color="#f56c6c" :size="16">
                  <CircleClose />
                </el-icon>
                <span style="font-size: 12px;">
                  {{ providerHealthStatus(row.provider).healthy ? '在线' : '离线' }}
                </span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="70" align="center">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
                {{ row.enabled ? '是' : '否' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="140" align="center">
            <template #default="{ row }">
              <el-button text type="primary" size="small" :icon="Edit" @click="handleEditProvider(row)">
                编辑
              </el-button>
              <el-button
                text type="danger" size="small" :icon="Delete"
                :disabled="row.preset"
                @click="handleDeleteProvider(row)"
              >
                删除
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <el-empty v-if="providerConfigs.length === 0" description="暂无提供商配置，点击「添加提供商」开始" :image-size="60" />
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
              <el-button text type="primary" size="small" @click="handleEditIntent(row)">编辑</el-button>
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

    <!-- ── 提供商编辑对话框 ── -->
    <el-dialog v-model="providerDialogVisible" :title="providerDialogTitle" width="520px">
      <el-form v-if="editingProvider" label-width="110px">
        <el-form-item label="提供商名称" required>
          <el-input
            v-model="editingProvider.provider"
            placeholder="如: openai, deepseek, ollama 等"
            :disabled="isEditingProvider"
          />
          <div v-if="isEditingProvider" style="font-size: 11px; color: var(--text-muted);">
            提供商名称不可修改
          </div>
        </el-form-item>
        <el-form-item label="API Key">
          <el-input
            v-model="editingProvider.apiKey"
            placeholder="sk-xxxx"
            type="password"
            show-password
          />
          <div v-if="isEditingProvider && editingProvider.apiKey" style="font-size: 11px; color: var(--text-muted);">
            留空则不修改已有的 API Key。已存储的 Key 返回时已脱敏。
          </div>
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="editingProvider.baseUrl" placeholder="https://api.deepseek.com" />
        </el-form-item>
        <el-form-item label="模型名称" required>
          <el-input v-model="editingProvider.model" placeholder="deepseek-chat" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="editingProvider.sortOrder" :min="0" :max="999" style="width: 160px" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editingProvider.enabled" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="editingProvider.remark" placeholder="可选备注" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="providerDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleSaveProvider">保存</el-button>
      </template>
    </el-dialog>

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
