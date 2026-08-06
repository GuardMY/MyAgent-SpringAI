<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getMemory, clearMemory, getMemoryStats } from '@/api/memory'

const memoryData = ref<Record<string, any[]>>({})
const stats = ref<Record<string, any>>({})
const activeTab = ref('instant')

const tabs = [
  { name: 'instant', label: '瞬时记忆', icon: 'Lightning' },
  { name: 'short_term', label: '会话历史', icon: 'Timer' },
  { name: 'long_term', label: '长期记忆', icon: 'Collection' },
]

async function loadMemory() {
  try {
    const [memRes, statsRes] = await Promise.all([
      getMemory('default'),
      getMemoryStats(),
    ])
    memoryData.value = (memRes as any).data || {}
    stats.value = (statsRes as any).data || {}
  } catch {}
}

async function handleClear() {
  try {
    await ElMessageBox.confirm('确定要清除记忆吗？当前会话历史和瞬时记忆将被清空，长期记忆会被保留。', '确认', {
      type: 'warning',
    })
    await clearMemory('default')
    ElMessage.success('记忆已清除')
    await loadMemory()
  } catch {}
}

function formatContent(content: string): string {
  if (!content) return ''
  return content.length > 200 ? content.substring(0, 200) + '...' : content
}

onMounted(() => loadMemory())
</script>

<template>
  <div class="memory-view">
    <div class="memory-header">
      <div>
        <h2>记忆管理</h2>
        <p class="subtitle">查看和管理Agent的三级记忆数据</p>
      </div>
      <el-button type="danger" plain @click="handleClear">清除记忆</el-button>
    </div>

    <!-- 统计卡片 -->
    <div class="stats-row">
      <div class="stat-card">
        <div class="stat-value">{{ stats.instant_count || 0 }}</div>
        <div class="stat-label">瞬时记忆</div>
      </div>
      <div class="stat-card">
        <div class="stat-value">{{ stats.short_term_count || 0 }}</div>
        <div class="stat-label">会话历史</div>
      </div>
      <div class="stat-card">
        <div class="stat-value">{{ stats.long_term_count || 0 }}</div>
        <div class="stat-label">长期记忆</div>
      </div>
    </div>

    <!-- 记忆内容标签页 -->
    <el-tabs v-model="activeTab" class="memory-tabs">
      <el-tab-pane
        v-for="tab in tabs"
        :key="tab.name"
        :label="tab.label"
        :name="tab.name"
      >
        <div v-if="!memoryData[tab.name] || memoryData[tab.name].length === 0" class="empty-memory">
          <el-empty description="暂无记忆数据" :image-size="100" />
        </div>

        <div v-else class="memory-list">
          <div
            v-for="(entry, index) in memoryData[tab.name]"
            :key="index"
            class="memory-item"
          >
            <div class="memory-item-header">
              <el-tag size="small" :type="entry.role === 'user' ? 'primary' : 'success'">
                {{ entry.role || 'memory' }}
              </el-tag>
              <span class="memory-weight" v-if="entry.weight">
                权重: {{ (entry.weight as number).toFixed(2) }}
              </span>
              <span class="memory-tokens" v-if="entry.estimatedTokens">
                ~{{ entry.estimatedTokens }} tokens
              </span>
            </div>
            <div class="memory-content">{{ formatContent(entry.content) }}</div>
            <div class="memory-time" v-if="entry.createTime">
              {{ entry.createTime }}
            </div>
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.memory-view {
  height: 100%;
  overflow-y: auto;
  padding: 24px 32px;
}

.memory-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 24px;
}

.memory-header h2 {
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
  padding: 20px 24px;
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
  font-size: 32px;
  font-weight: 700;
  color: var(--primary-color);
  font-variant-numeric: tabular-nums;
}

.stat-label {
  font-size: 14px;
  color: var(--text-muted);
  margin-top: 4px;
  font-weight: 500;
}

/* ---- Tabs & memory list ---- */
.memory-tabs {
  background: #fff;
  border-radius: var(--radius-md);
  padding: 16px;
  box-shadow: var(--shadow-sm);
}

.memory-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.memory-item {
  padding: 12px 16px;
  background: var(--bg-color);
  border-radius: var(--radius-sm);
  border-left: 3px solid var(--primary-color);
  transition: background var(--transition-fast);
}

.memory-item:hover {
  background: #ebeef5;
}

.memory-item-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.memory-weight {
  font-size: 12px;
  color: #e6a23c;
}

.memory-tokens {
  font-size: 12px;
  color: var(--text-placeholder);
  margin-left: auto;
}

.memory-content {
  font-size: 14px;
  color: var(--text-primary);
  line-height: 1.6;
  word-break: break-word;
}

.memory-time {
  font-size: 11px;
  color: var(--text-placeholder);
  margin-top: 6px;
}

.empty-memory {
  padding: 40px;
}

/* ---- Responsive ---- */
@media (max-width: 768px) {
  .memory-view {
    padding: 16px;
  }

  .memory-header {
    flex-direction: column;
    gap: 12px;
  }

  .memory-header h2 {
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
}
</style>
