<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Delete } from '@element-plus/icons-vue'
import {
  getTools, getToolStats, registerTool, unregisterTool,
  type ToolDefinition, type ToolStats,
} from '@/api/tools'

const tools = ref<ToolDefinition[]>([])
const stats = ref<ToolStats>({ total: 0, function: 0, api: 0, mcp: 0 })
const loading = ref(false)

// 注册对话框
const registerVisible = ref(false)
const newTool = ref<Partial<ToolDefinition>>({
  name: '',
  description: '',
  category: 'function',
  requireAuth: false,
  enabled: true,
  timeout: 30000,
})

// 详情对话框
const detailVisible = ref(false)
const detailTool = ref<ToolDefinition | null>(null)

const categoryLabels: Record<string, string> = {
  function: '函数',
  api: 'API',
  mcp: 'MCP',
}

const categoryColors: Record<string, string> = {
  function: 'primary',
  api: 'success',
  mcp: 'warning',
}

const categoryIcons: Record<string, string> = {
  function: 'Operation',
  api: 'Connection',
  mcp: 'Link',
}

async function loadData() {
  loading.value = true
  try {
    const [toolsRes, statsRes] = await Promise.all([
      getTools(),
      getToolStats(),
    ])
    tools.value = toolsRes.data || []
    stats.value = statsRes.data || { total: 0, function: 0, api: 0, mcp: 0 }
  } catch {
  } finally {
    loading.value = false
  }
}

async function handleRegister() {
  if (!newTool.value.name?.trim() || !newTool.value.description?.trim()) {
    ElMessage.warning('请填写工具名称和描述')
    return
  }
  try {
    await registerTool(newTool.value)
    ElMessage.success('工具注册成功')
    registerVisible.value = false
    newTool.value = {
      name: '',
      description: '',
      category: 'function',
      requireAuth: false,
      enabled: true,
      timeout: 30000,
    }
    await loadData()
  } catch {}
}

async function handleUnregister(name: string) {
  try {
    await ElMessageBox.confirm(`确定卸载工具「${name}」?`, '确认', { type: 'warning' })
    await unregisterTool(name)
    ElMessage.success('工具已卸载')
    await loadData()
  } catch {}
}

function showDetail(tool: ToolDefinition) {
  detailTool.value = tool
  detailVisible.value = true
}

function formatSchema(schema: Record<string, any> | undefined): string {
  if (!schema) return '无参数定义'
  return JSON.stringify(schema, null, 2)
}

onMounted(() => loadData())
</script>

<template>
  <div class="tools-view">
    <div class="tools-header">
      <div>
        <h2>工具管理</h2>
        <p class="subtitle">管理 Agent 可调用的工具插件 (函数 / API / MCP 工具)</p>
      </div>
      <el-button type="primary" :icon="Plus" @click="registerVisible = true">
        注册工具
      </el-button>
    </div>

    <!-- 统计卡片 -->
    <div class="stats-row">
      <div class="stat-card">
        <div class="stat-value">{{ stats.total }}</div>
        <div class="stat-label">总计</div>
      </div>
      <div class="stat-card">
        <div class="stat-value">{{ stats.function }}</div>
        <div class="stat-label">函数工具</div>
      </div>
      <div class="stat-card">
        <div class="stat-value">{{ stats.api }}</div>
        <div class="stat-label">API 工具</div>
      </div>
      <div class="stat-card">
        <div class="stat-value">{{ stats.mcp }}</div>
        <div class="stat-label">MCP 工具</div>
      </div>
    </div>

    <!-- 工具列表 -->
    <div class="tools-content">
      <div v-if="tools.length === 0 && !loading" class="empty-state">
        <el-empty description="暂无注册工具，点击右上角注册第一个工具" :image-size="120" />
      </div>

      <div v-else class="tools-grid">
        <div
          v-for="tool in tools"
          :key="tool.name"
          class="tool-card"
          @click="showDetail(tool)"
        >
          <div class="tool-card-header">
            <div class="tool-icon">
              <el-icon :size="20">
                <component :is="categoryIcons[tool.category] || 'Operation'" />
              </el-icon>
            </div>
            <div class="tool-info">
              <span class="tool-name">{{ tool.name }}</span>
              <span class="tool-description">{{ tool.description }}</span>
            </div>
            <el-tag
              :type="categoryColors[tool.category] as any || 'info'"
              size="small"
            >
              {{ categoryLabels[tool.category] || tool.category }}
            </el-tag>
          </div>
          <div class="tool-card-footer">
            <el-tag :type="tool.enabled ? 'success' : 'info'" size="small" effect="plain">
              {{ tool.enabled ? '已启用' : '已禁用' }}
            </el-tag>
            <div class="tool-card-actions">
              <span v-if="tool.requireAuth" class="auth-badge">
                <el-icon :size="14"><Lock /></el-icon>
              </span>
              <span v-if="tool.requiresApproval" class="auth-badge">
                <el-tag type="warning" size="small" effect="plain">需审批</el-tag>
              </span>
              <span class="timeout-badge">{{ tool.timeout }}ms</span>
              <el-button
                text
                type="danger"
                size="small"
                :icon="Delete"
                @click.stop="handleUnregister(tool.name)"
              />
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 注册对话框 -->
    <el-dialog v-model="registerVisible" title="注册新工具" width="520px">
      <el-form :model="newTool" label-width="100px">
        <el-form-item label="工具名称" required>
          <el-input v-model="newTool.name" placeholder="例如: web_search" />
        </el-form-item>
        <el-form-item label="工具描述" required>
          <el-input
            v-model="newTool.description"
            type="textarea"
            :rows="2"
            placeholder="描述工具的用途，帮助LLM理解何时调用"
          />
        </el-form-item>
        <el-form-item label="工具类别">
          <el-select v-model="newTool.category" style="width: 100%">
            <el-option
              v-for="(label, value) in categoryLabels"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="超时时间(ms)">
          <el-input-number v-model="newTool.timeout" :min="1000" :max="300000" :step="1000" />
        </el-form-item>
        <el-form-item label="需要认证">
          <el-switch v-model="newTool.requireAuth" />
        </el-form-item>
        <el-form-item label="启用状态">
          <el-switch v-model="newTool.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="registerVisible = false">取消</el-button>
        <el-button type="primary" @click="handleRegister">注册</el-button>
      </template>
    </el-dialog>

    <!-- 详情对话框 -->
    <el-dialog v-model="detailVisible" title="工具详情" width="560px">
      <template v-if="detailTool">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="名称" :span="2">
            <strong>{{ detailTool.name }}</strong>
          </el-descriptions-item>
          <el-descriptions-item label="描述" :span="2">
            {{ detailTool.description }}
          </el-descriptions-item>
          <el-descriptions-item label="类别">
            <el-tag :type="categoryColors[detailTool.category] as any" size="small">
              {{ categoryLabels[detailTool.category] || detailTool.category }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="detailTool.enabled ? 'success' : 'info'" size="small">
              {{ detailTool.enabled ? '已启用' : '已禁用' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="超时时间">{{ detailTool.timeout }}ms</el-descriptions-item>
          <el-descriptions-item label="需要认证">{{ detailTool.requireAuth ? '是' : '否' }}</el-descriptions-item>
          <el-descriptions-item label="需要审批">{{ detailTool.requiresApproval ? '是' : '否' }}</el-descriptions-item>
        </el-descriptions>

        <div style="margin-top: 16px">
          <h4 style="margin-bottom: 8px; font-size: 14px; color: #606266">参数定义 Schema</h4>
          <pre class="schema-view">{{ formatSchema(detailTool.parametersSchema) }}</pre>
        </div>
      </template>

      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <el-button
          type="danger"
          plain
          @click="handleUnregister(detailTool!.name); detailVisible = false"
        >
          卸载
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.tools-view {
  height: 100%;
  overflow-y: auto;
  padding: 24px 32px;
}

.tools-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 24px;
}

.tools-header h2 {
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

/* ---- Stats cards ---- */
.stats-row {
  display: flex;
  gap: 16px;
  margin-bottom: 24px;
}

.stat-card {
  flex: 1;
  background: #fff;
  border-radius: var(--radius-md);
  padding: 18px 24px;
  text-align: center;
  box-shadow: var(--shadow-sm);
  transition: all var(--transition-fast);
  border: 1px solid transparent;
}

.stat-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--shadow-md);
  border-color: var(--primary-light);
}

.stat-value {
  font-size: 28px;
  font-weight: 700;
  color: var(--primary-color);
  font-variant-numeric: tabular-nums;
}

.stat-label {
  font-size: 13px;
  color: var(--text-muted);
  margin-top: 2px;
  font-weight: 500;
}

/* ---- Tools grid ---- */
.tools-content {
  min-height: 200px;
}

.empty-state {
  padding: 40px;
}

.tools-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(340px, 1fr));
  gap: 16px;
}

.tool-card {
  background: #fff;
  border-radius: var(--radius-md);
  padding: 16px 20px;
  box-shadow: var(--shadow-sm);
  cursor: pointer;
  transition: all var(--transition-fast);
  border: 1px solid transparent;
}

.tool-card:hover {
  border-color: var(--primary-color);
  box-shadow: 0 2px 12px rgba(64, 158, 255, 0.15);
  transform: translateY(-2px);
}

.tool-card-header {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 12px;
}

.tool-icon {
  width: 40px;
  height: 40px;
  border-radius: var(--radius-md);
  background: var(--primary-light);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: var(--primary-color);
}

.tool-info {
  flex: 1;
  min-width: 0;
}

.tool-name {
  display: block;
  font-weight: 600;
  font-size: 15px;
  color: var(--text-primary);
  margin-bottom: 2px;
}

.tool-description {
  display: block;
  font-size: 13px;
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tool-card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.tool-card-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.auth-badge {
  color: #e6a23c;
  display: flex;
  align-items: center;
}

.timeout-badge {
  font-size: 11px;
  color: var(--text-placeholder);
}

/* ---- Schema viewer ---- */
.schema-view {
  background: #1e1e1e;
  color: #d4d4d4;
  padding: 16px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  overflow-x: auto;
  white-space: pre-wrap;
  font-family: 'Fira Code', 'Consolas', monospace;
  line-height: 1.6;
}

/* ---- Responsive ---- */
@media (max-width: 768px) {
  .tools-view {
    padding: 16px;
  }

  .tools-header {
    flex-direction: column;
    gap: 12px;
  }

  .tools-header h2 {
    font-size: 18px;
  }

  .stats-row {
    flex-wrap: wrap;
    gap: 8px;
  }

  .stat-card {
    flex: 1 1 calc(50% - 4px);
    min-width: calc(50% - 4px);
  }

  .tools-grid {
    grid-template-columns: 1fr;
  }
}
</style>
