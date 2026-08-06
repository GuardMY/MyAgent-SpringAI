<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Delete, Edit, Search, Upload, Refresh, Collection, Document, View } from '@element-plus/icons-vue'
import {
  getKnowledgeBases, createKnowledgeBase, updateKnowledgeBase, deleteKnowledgeBase,
  getDocuments, addDocument, uploadDocument, deleteDocument, getDocumentChunks,
  searchKnowledgeBase, previewChunks, getRagStatus,
  type KnowledgeBase, type KnowledgeDocument, type KnowledgeChunk, type SearchResult
} from '@/api/knowledge'

// ── State ──────────────────────────────────────────────────────────

const kbs = ref<KnowledgeBase[]>([])
const selectedKbId = ref<number | null>(null)
const activeTab = ref<'docs' | 'add' | 'search'>('docs')

// Knowledge base dialog
const showKbDialog = ref(false)
const kbForm = ref({ name: '', description: '', chunkSize: 500, chunkOverlap: 50 })
const editingKbId = ref<number | null>(null)

// Documents
const docs = ref<KnowledgeDocument[]>([])
const loadingDocs = ref(false)

// Document detail drawer
const showDocDrawer = ref(false)
const currentDoc = ref<KnowledgeDocument | null>(null)
const chunks = ref<KnowledgeChunk[]>([])
const loadingChunks = ref(false)

// Add document form
const docForm = ref({ title: '', content: '', fileType: 'text/markdown' })
const submittingDoc = ref(false)

// File upload
const uploading = ref(false)

// Search
const searchQuery = ref('')
const searchKeyword = ref('')
const searchTopK = ref(5)
const searchResults = ref<SearchResult[]>([])
const searching = ref(false)
const hasSearched = ref(false)
const useDefaultSimilarityThreshold = ref(true)
const customSimilarityThreshold = ref(0.7)
const defaultSimilarityThreshold = ref<number | null>(null)
const appliedSimilarityThreshold = ref<number | null>(null)
const thresholdSource = ref<string | null>(null)

// Preview
const previewContent = ref('')
const previewChunkSize = ref(500)
const previewOverlap = ref(50)
const previewResults = ref<any[]>([])
const previewing = ref(false)

// ── Computed ───────────────────────────────────────────────────────

const selectedKb = computed(() => kbs.value.find(k => k.id === selectedKbId.value))
const defaultSimilarityThresholdLabel = computed(() => {
  if (defaultSimilarityThreshold.value === null) {
    return '服务端默认阈值'
  }
  return `服务端默认值：${formatSimilarityThreshold(defaultSimilarityThreshold.value)}`
})

// ── Lifecycle ──────────────────────────────────────────────────────

onMounted(async () => {
  await Promise.all([loadKbs(), loadDefaultSimilarityThreshold()])
})

watch(selectedKbId, async (newId) => {
  if (newId) {
    await loadDocs()
  }
})

// ── Knowledge Base CRUD ────────────────────────────────────────────

async function loadKbs() {
  try {
    const res: any = await getKnowledgeBases()
    kbs.value = res.data || []
  } catch { /* error handled by interceptor */ }
}

async function loadDefaultSimilarityThreshold() {
  try {
    const res: any = await getRagStatus()
    const threshold = toSimilarityThreshold(res.data?.config?.similarity_threshold)
    if (threshold !== null) {
      defaultSimilarityThreshold.value = threshold
      if (useDefaultSimilarityThreshold.value) {
        customSimilarityThreshold.value = threshold
      }
    }
  } catch {
    // The search request still uses the service-side default when this hint is unavailable.
  }
}

function openCreateKb() {
  editingKbId.value = null
  kbForm.value = { name: '', description: '', chunkSize: 500, chunkOverlap: 50 }
  showKbDialog.value = true
}

function openEditKb(kb: KnowledgeBase) {
  editingKbId.value = kb.id
  kbForm.value = {
    name: kb.name,
    description: kb.description || '',
    chunkSize: kb.chunkSize,
    chunkOverlap: kb.chunkOverlap,
  }
  showKbDialog.value = true
}

async function saveKb() {
  if (!kbForm.value.name.trim()) {
    ElMessage.warning('请输入知识库名称')
    return
  }
  try {
    if (editingKbId.value) {
      await updateKnowledgeBase(editingKbId.value, kbForm.value)
      ElMessage.success('知识库已更新')
    } else {
      await createKnowledgeBase(kbForm.value)
      ElMessage.success('知识库已创建')
    }
    showKbDialog.value = false
    await loadKbs()
  } catch { /* handled */ }
}

async function removeKb(kb: KnowledgeBase) {
  try {
    await ElMessageBox.confirm(`确定删除知识库「${kb.name}」？所有文档和向量数据将被清除。`, '确认删除', {
      type: 'warning',
      confirmButtonText: '确定删除',
    })
    await deleteKnowledgeBase(kb.id)
    if (selectedKbId.value === kb.id) {
      selectedKbId.value = null
    }
    ElMessage.success('知识库已删除')
    await loadKbs()
  } catch { /* cancelled or error */ }
}

function selectKb(kb: KnowledgeBase) {
  selectedKbId.value = kb.id
  activeTab.value = 'docs'
}

// ── Document Management ────────────────────────────────────────────

async function loadDocs() {
  if (!selectedKbId.value) return
  loadingDocs.value = true
  try {
    const res: any = await getDocuments(selectedKbId.value)
    docs.value = res.data || []
  } catch { /* handled */ }
  finally { loadingDocs.value = false }
}

async function submitDocument() {
  if (!docForm.value.title.trim() || !docForm.value.content.trim()) {
    ElMessage.warning('请填写文档标题和内容')
    return
  }
  if (!selectedKbId.value) return
  submittingDoc.value = true
  try {
    const res: any = await addDocument(selectedKbId.value, {
      title: docForm.value.title,
      content: docForm.value.content,
      fileType: docForm.value.fileType,
    })
    const doc = res.data
    if (doc.status === 'failed') {
      ElMessage.error(`文档处理失败: ${doc.errorMsg || '未知错误'}`)
    } else {
      ElMessage.success(`文档已录入，共 ${doc.chunkCount} 个分块`)
    }
    docForm.value = { title: '', content: '', fileType: 'text/markdown' }
    await loadKbs()
    await loadDocs()
  } catch { /* handled */ }
  finally { submittingDoc.value = false }
}

async function handleFileUpload(file: any) {
  if (!selectedKbId.value) return
  uploading.value = true
  try {
    const res: any = await uploadDocument(selectedKbId.value, file.raw || file)
    const doc = res.data
    if (doc.status === 'failed') {
      ElMessage.error(`文件处理失败: ${doc.errorMsg || '未知错误'}`)
    } else {
      ElMessage.success(`文件已上传并处理，共 ${doc.chunkCount} 个分块`)
    }
    await loadKbs()
    await loadDocs()
  } catch { /* handled */ }
  finally { uploading.value = false }
}

async function removeDocument(docId: number) {
  if (!selectedKbId.value) return
  try {
    await ElMessageBox.confirm('确定删除此文档？关联的分块和向量数据将被清除。', '确认删除', {
      type: 'warning',
    })
    await deleteDocument(selectedKbId.value, docId)
    ElMessage.success('文档已删除')
    await loadKbs()
    await loadDocs()
  } catch { /* cancelled */ }
}

async function viewChunks(doc: KnowledgeDocument) {
  currentDoc.value = doc
  showDocDrawer.value = true
  loadingChunks.value = true
  try {
    const res: any = await getDocumentChunks(doc.kbId, doc.id)
    chunks.value = res.data || []
  } catch { /* handled */ }
  finally { loadingChunks.value = false }
}

// ── Search ─────────────────────────────────────────────────────────

async function doSearch() {
  if (!searchQuery.value.trim()) {
    ElMessage.warning('请输入检索内容')
    return
  }
  if (!selectedKbId.value) {
    ElMessage.warning('请先选择一个知识库')
    return
  }
  searching.value = true
  try {
    const similarityThreshold = useDefaultSimilarityThreshold.value
      ? undefined
      : customSimilarityThreshold.value
    const res: any = await searchKnowledgeBase(
      selectedKbId.value,
      searchQuery.value,
      searchTopK.value,
      searchKeyword.value || undefined,
      similarityThreshold,
    )
    searchResults.value = res.data.results || []
    appliedSimilarityThreshold.value = toSimilarityThreshold(res.data.appliedSimilarityThreshold)
    thresholdSource.value = typeof res.data.thresholdSource === 'string'
      ? res.data.thresholdSource
      : null
    hasSearched.value = true
  } catch { /* handled */ }
  finally { searching.value = false }
}

async function doPreviewChunks() {
  if (!previewContent.value.trim()) {
    ElMessage.warning('请输入文本内容')
    return
  }
  previewing.value = true
  try {
    const res: any = await previewChunks(previewContent.value, previewChunkSize.value, previewOverlap.value)
    previewResults.value = res.data.chunks || []
    ElMessage.success(`分块完成，共 ${res.data.totalChunks} 个块`)
  } catch { /* handled */ }
  finally { previewing.value = false }
}

// ── Helpers ────────────────────────────────────────────────────────

function statusTagType(status: string) {
  switch (status) {
    case 'completed': return 'success'
    case 'processing': return 'warning'
    case 'failed': return 'danger'
    default: return 'info'
  }
}

function statusLabel(status: string) {
  switch (status) {
    case 'completed': return '已完成'
    case 'processing': return '处理中'
    case 'failed': return '失败'
    case 'pending': return '待处理'
    default: return status
  }
}

function scorePercent(score: number) {
  return Math.round(score * 100)
}

function toSimilarityThreshold(value: unknown): number | null {
  if (value === null || value === undefined || value === '') return null
  const threshold = Number(value)
  return Number.isFinite(threshold) && threshold >= 0 && threshold <= 1
    ? threshold
    : null
}

function formatSimilarityThreshold(threshold: number) {
  return threshold.toFixed(2)
}

function thresholdSourceLabel(source: string) {
  return source === 'custom' ? '自定义' : '服务端默认'
}

function formatTime(t: string | null) {
  if (!t) return '-'
  return t.replace('T', ' ').substring(0, 19)
}
</script>

<template>
  <div class="knowledge-view">
    <!-- Left Panel: KB List -->
    <aside class="kb-sidebar">
      <div class="kb-sidebar-header">
        <h3>知识库</h3>
        <el-button :icon="Plus" size="small" type="primary" circle @click="openCreateKb" />
      </div>
      <div class="kb-list">
        <div
          v-for="kb in kbs"
          :key="kb.id"
          class="kb-item"
          :class="{ active: selectedKbId === kb.id }"
          @click="selectKb(kb)"
        >
          <div class="kb-item-info">
            <span class="kb-name">{{ kb.name }}</span>
            <span class="kb-meta">{{ kb.docCount }} 文档 · {{ kb.chunkCount }} 分块</span>
          </div>
          <div class="kb-item-actions">
            <el-button size="small" text @click.stop="openEditKb(kb)" title="编辑">
              <el-icon><Edit /></el-icon>
            </el-button>
            <el-button size="small" text @click.stop="removeKb(kb)" title="删除">
              <el-icon><Delete /></el-icon>
            </el-button>
          </div>
        </div>
        <div v-if="kbs.length === 0" class="kb-empty">
          <el-icon :size="40"><Collection /></el-icon>
          <p>暂无知识库</p>
          <el-button type="primary" size="small" @click="openCreateKb">创建知识库</el-button>
        </div>
      </div>
    </aside>

    <!-- Right Panel -->
    <main class="kb-main">
      <!-- No KB selected -->
      <div v-if="!selectedKb" class="kb-placeholder">
        <el-icon :size="64"><Collection /></el-icon>
        <h2>选择一个知识库</h2>
        <p>从左侧选择或创建一个知识库以开始管理文档和检索</p>
      </div>

      <!-- KB Detail -->
      <template v-else>
        <div class="kb-detail-header">
          <div>
            <h2>{{ selectedKb?.name }}</h2>
            <p class="kb-desc">{{ selectedKb?.description || '暂无描述' }}</p>
          </div>
          <el-tabs v-model="activeTab" class="kb-tabs">
            <el-tab-pane label="文档列表" name="docs" />
            <el-tab-pane label="手动录入" name="add" />
            <el-tab-pane label="检索测试" name="search" />
          </el-tabs>
        </div>

        <!-- Tab: Documents -->
        <div v-if="activeTab === 'docs'" class="tab-content">
          <div class="tab-toolbar">
            <span>共 {{ docs.length }} 个文档</span>
            <el-upload
              :show-file-list="false"
              :before-upload="(f: any) => { handleFileUpload(f); return false }"
              accept=".txt,.md,.pdf,.docx,.html,.csv,.json"
            >
              <el-button :icon="Upload" size="small" :loading="uploading">
                {{ uploading ? '处理中...' : '上传文件' }}
              </el-button>
            </el-upload>
          </div>
          <el-table :data="docs" stripe size="small" v-loading="loadingDocs" empty-text="暂无文档">
            <el-table-column prop="title" label="标题" min-width="200" show-overflow-tooltip />
            <el-table-column prop="fileType" label="类型" width="100" />
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="statusTagType(row.status)" size="small">
                  {{ statusLabel(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="chunkCount" label="分块数" width="80" align="center" />
            <el-table-column label="时间" width="160">
              <template #default="{ row }">{{ formatTime(row.createTime) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="160" fixed="right">
              <template #default="{ row }">
                <el-button size="small" text type="primary" @click="viewChunks(row)">分块</el-button>
                <el-button size="small" text type="danger" @click="removeDocument(row.id)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>

        <!-- Tab: Add Document -->
        <div v-if="activeTab === 'add'" class="tab-content">
          <el-form label-position="top" size="default">
            <el-form-item label="文档标题" required>
              <el-input v-model="docForm.title" placeholder="输入文档标题" maxlength="500" show-word-limit />
            </el-form-item>
            <el-form-item label="文档类型">
              <el-select v-model="docForm.fileType" style="width: 200px">
                <el-option label="Markdown" value="text/markdown" />
                <el-option label="纯文本" value="text/plain" />
                <el-option label="HTML" value="text/html" />
              </el-select>
            </el-form-item>
            <el-form-item label="文档内容" required>
              <el-input
                v-model="docForm.content"
                type="textarea"
                :rows="15"
                placeholder="输入或粘贴文档内容（支持 Markdown 格式）"
              />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="submittingDoc" @click="submitDocument">
                {{ submittingDoc ? '处理中...' : '提交文档' }}
              </el-button>
              <span class="form-hint">提交后将自动进行分块、向量化和入库</span>
            </el-form-item>
          </el-form>

          <!-- Chunk Preview -->
          <el-divider />
          <h4>分块预览</h4>
          <el-row :gutter="12">
            <el-col :span="6">
              <el-input v-model="previewChunkSize" type="number" size="small" placeholder="分块大小">
                <template #prepend>分块</template>
              </el-input>
            </el-col>
            <el-col :span="6">
              <el-input v-model="previewOverlap" type="number" size="small" placeholder="重叠">
                <template #prepend>重叠</template>
              </el-input>
            </el-col>
          </el-row>
          <div style="margin-top: 8px;">
            <el-input
              v-model="previewContent"
              type="textarea"
              :rows="4"
              placeholder="粘贴文本以预览分块效果"
            />
          </div>
          <div style="margin-top: 8px;">
            <el-button size="small" :loading="previewing" @click="doPreviewChunks">
              预览分块
            </el-button>
          </div>
          <div v-if="previewResults.length > 0" style="margin-top: 12px;">
            <el-alert title="分块结果" type="success" :closable="false" style="margin-bottom: 8px;" />
            <div
              v-for="(chunk, i) in previewResults"
              :key="i"
              class="chunk-card"
            >
              <div class="chunk-header">块 #{{ i }} · {{ chunk.estimatedTokens }} tokens</div>
              <div class="chunk-content">{{ chunk.content }}</div>
            </div>
          </div>
        </div>

        <!-- Tab: Search -->
        <div v-if="activeTab === 'search'" class="tab-content">
          <el-row :gutter="12" class="search-main-controls">
            <el-col :xs="24" :sm="24" :md="14" :lg="16">
              <el-input
                v-model="searchQuery"
                placeholder="输入查询内容，测试语义检索效果"
                clearable
                @keydown.enter="doSearch"
              >
                <template #prefix><el-icon><Search /></el-icon></template>
              </el-input>
            </el-col>
            <el-col :xs="24" :sm="12" :md="5" :lg="4">
              <el-input v-model="searchKeyword" placeholder="关键词(可选)" clearable />
            </el-col>
            <el-col :xs="12" :sm="6" :md="2" :lg="2">
              <el-input-number v-model="searchTopK" :min="1" :max="20" size="default" class="search-number-input" />
            </el-col>
            <el-col :xs="12" :sm="6" :md="3" :lg="2">
              <el-button class="search-submit-button" type="primary" :loading="searching" @click="doSearch" :icon="Search">
                检索
              </el-button>
            </el-col>
          </el-row>

          <div class="search-threshold-controls">
            <el-switch
              v-model="useDefaultSimilarityThreshold"
              active-text="使用服务端默认阈值"
              inactive-text="自定义阈值"
            />
            <span v-if="useDefaultSimilarityThreshold" class="threshold-hint">
              {{ defaultSimilarityThresholdLabel }}
            </span>
            <el-input-number
              v-else
              v-model="customSimilarityThreshold"
              :min="0"
              :max="1"
              :step="0.01"
              :precision="2"
              controls-position="right"
              class="similarity-threshold-input"
              aria-label="相似度阈值"
            />
          </div>

          <!-- Results -->
          <div v-if="hasSearched" class="search-results">
            <div
              v-if="appliedSimilarityThreshold !== null || thresholdSource"
              class="search-threshold-summary"
            >
              <el-tag v-if="appliedSimilarityThreshold !== null" size="small" type="info">
                生效阈值：{{ formatSimilarityThreshold(appliedSimilarityThreshold) }}
              </el-tag>
              <el-tag v-if="thresholdSource" size="small" type="info">
                阈值来源：{{ thresholdSourceLabel(thresholdSource) }}
              </el-tag>
            </div>

            <template v-if="searchResults.length > 0">
              <el-alert
                :title="`找到 ${searchResults.length} 个相关片段`"
                type="success"
                :closable="false"
                style="margin-bottom: 12px;"
              />
              <div
                v-for="(result, i) in searchResults"
                :key="i"
                class="search-result-card"
              >
                <div class="result-header">
                  <span class="result-index">#{{ i + 1 }}</span>
                  <el-progress
                    :percentage="scorePercent(result.score)"
                    :stroke-width="6"
                    :show-text="true"
                    style="flex: 1; margin: 0 12px;"
                  >
                    <template #default="{ percentage }">
                      <span class="progress-label">{{ percentage }}%</span>
                    </template>
                  </el-progress>
                </div>
                <div class="result-content">{{ result.metadata?.content || '(无内容)' }}</div>
                <div class="result-meta">
                  <el-tag size="small" type="info">Doc: {{ result.metadata?.doc_id }}</el-tag>
                  <el-tag size="small" type="info">Chunk: {{ result.metadata?.chunk_index }}</el-tag>
                </div>
              </div>
            </template>
            <el-empty v-else description="未找到相关文档片段" />
          </div>
        </div>
      </template>
    </main>

    <!-- KB Dialog -->
    <el-dialog
      v-model="showKbDialog"
      :title="editingKbId ? '编辑知识库' : '创建知识库'"
      width="480px"
      destroy-on-close
    >
      <el-form label-position="top">
        <el-form-item label="名称" required>
          <el-input v-model="kbForm.name" placeholder="知识库名称" maxlength="255" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="kbForm.description" type="textarea" :rows="3" placeholder="知识库描述（可选）" />
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="分块大小 (字符)">
              <el-input-number v-model="kbForm.chunkSize" :min="100" :max="4096" :step="50" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="分块重叠 (字符)">
              <el-input-number v-model="kbForm.chunkOverlap" :min="0" :max="500" :step="10" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="showKbDialog = false">取消</el-button>
        <el-button type="primary" @click="saveKb">{{ editingKbId ? '保存' : '创建' }}</el-button>
      </template>
    </el-dialog>

    <!-- Document Chunks Drawer -->
    <el-drawer
      v-model="showDocDrawer"
      title="文档分块详情"
      size="500px"
    >
      <template v-if="currentDoc">
        <el-descriptions :column="2" border size="small" style="margin-bottom: 16px;">
          <el-descriptions-item label="标题">{{ currentDoc.title }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusTagType(currentDoc.status)" size="small">
              {{ statusLabel(currentDoc.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="类型">{{ currentDoc.fileType }}</el-descriptions-item>
          <el-descriptions-item label="分块数">{{ currentDoc.chunkCount }}</el-descriptions-item>
        </el-descriptions>
      </template>

      <div v-loading="loadingChunks">
        <div v-if="chunks.length === 0 && !loadingChunks" style="text-align: center; padding: 24px; color: #999;">
          暂无分块数据
        </div>
        <div
          v-for="(chunk, i) in chunks"
          :key="chunk.id"
          class="chunk-card"
        >
          <div class="chunk-header">块 #{{ chunk.chunkIndex }} · {{ chunk.tokenCount }} tokens · {{ chunk.vectorId }}</div>
          <div class="chunk-content">{{ chunk.content }}</div>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.knowledge-view {
  display: flex;
  height: 100%;
  background: #f5f7fa;
}

/* ── Left Sidebar ─────────────────────────────────────────────────── */
.kb-sidebar {
  width: 280px;
  background: #fff;
  border-right: 1px solid #e4e7ed;
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
}

.kb-sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px;
  border-bottom: 1px solid #e4e7ed;
}

.kb-sidebar-header h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #303133;
}

.kb-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.kb-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  margin-bottom: 4px;
  transition: all 0.15s;
}

.kb-item:hover {
  background: #f0f2f5;
}

.kb-item.active {
  background: #ecf5ff;
  border: 1px solid #d9ecff;
}

.kb-item-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  overflow: hidden;
}

.kb-name {
  font-size: 14px;
  font-weight: 500;
  color: #303133;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kb-meta {
  font-size: 12px;
  color: #909399;
}

.kb-item-actions {
  display: flex;
  gap: 2px;
  opacity: 0;
  transition: opacity 0.15s;
}

.kb-item:hover .kb-item-actions {
  opacity: 1;
}

.kb-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px 16px;
  color: #c0c4cc;
  gap: 8px;
}

.kb-empty p {
  margin: 0;
  font-size: 14px;
  color: #909399;
}

/* ── Main Area ────────────────────────────────────────────────────── */
.kb-main {
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.kb-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: #c0c4cc;
  gap: 8px;
}

.kb-placeholder h2 {
  font-size: 20px;
  color: #909399;
  margin: 0;
}

.kb-placeholder p {
  font-size: 14px;
  color: #c0c4cc;
  margin: 0;
}

/* ── Detail ───────────────────────────────────────────────────────── */
.kb-detail-header {
  padding: 16px 24px 0;
  background: #fff;
  border-bottom: 1px solid #e4e7ed;
}

.kb-detail-header h2 {
  margin: 0 0 4px;
  font-size: 18px;
  color: #303133;
}

.kb-desc {
  margin: 0;
  font-size: 13px;
  color: #909399;
}

.kb-tabs {
  margin-top: 8px;
}

.tab-content {
  flex: 1;
  overflow-y: auto;
  padding: 16px 24px;
}

.tab-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  font-size: 13px;
  color: #909399;
}

.form-hint {
  margin-left: 12px;
  font-size: 12px;
  color: #909399;
}

/* ── Cards ────────────────────────────────────────────────────────── */
.chunk-card {
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 10px 14px;
  margin-bottom: 8px;
}

.chunk-header {
  font-size: 12px;
  color: #909399;
  margin-bottom: 6px;
  font-weight: 500;
}

.chunk-content {
  font-size: 13px;
  color: #303133;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

/* ── Search Results ───────────────────────────────────────────────── */
.search-main-controls {
  margin-bottom: 4px;
}

.search-main-controls :deep(.el-col) {
  margin-bottom: 12px;
}

.search-number-input,
.search-submit-button {
  width: 100%;
}

.search-threshold-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  margin-bottom: 16px;
}

.threshold-hint {
  font-size: 12px;
  color: #909399;
}

.similarity-threshold-input {
  width: min(100%, 200px);
}

.search-results {
  margin-top: 16px;
}

.search-threshold-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.search-result-card {
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 12px 16px;
  margin-bottom: 10px;
}

.result-header {
  display: flex;
  align-items: center;
  margin-bottom: 8px;
}

.result-index {
  font-weight: 600;
  font-size: 14px;
  color: #409eff;
  min-width: 28px;
}

.progress-label {
  font-size: 11px;
}

.result-content {
  font-size: 13px;
  color: #303133;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
  margin-bottom: 8px;
  padding: 8px;
  background: #fafafa;
  border-radius: 4px;
  border-left: 3px solid #409eff;
}

.result-meta {
  display: flex;
  gap: 6px;
}

@media (max-width: 767px) {
  .search-threshold-controls {
    align-items: flex-start;
    flex-direction: column;
  }

  .similarity-threshold-input {
    width: 100%;
  }
}
</style>
