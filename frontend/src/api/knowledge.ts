import api from './index'

// ── Types ──────────────────────────────────────────────────────────

export interface KnowledgeBase {
  id: number
  name: string
  description: string
  embeddingModel: string
  chunkSize: number
  chunkOverlap: number
  docCount: number
  chunkCount: number
  createTime: string
  updateTime: string
}

export interface KnowledgeDocument {
  id: number
  kbId: number
  title: string
  fileName: string
  fileType: string
  sourceType: string
  status: string
  chunkCount: number
  errorMsg: string
  createTime: string
  updateTime: string
}

export interface KnowledgeChunk {
  id: number
  chunkIndex: number
  content: string
  vectorId: string
  tokenCount: number
  createTime: string
}

export interface SearchResult {
  id: string
  score: number
  metadata: Record<string, string>
}

export interface SearchResponse {
  query: string
  kbId: number
  topK: number
  results: SearchResult[]
  resultCount: number
  formattedContext: string
  appliedSimilarityThreshold?: number
  thresholdSource?: string
}

// ── Knowledge Base API ─────────────────────────────────────────────

/** 列出所有知识库 */
export function getKnowledgeBases() {
  return api.get('/knowledge-base')
}

/** 创建知识库 */
export function createKnowledgeBase(data: {
  name: string
  description?: string
  chunkSize?: number
  chunkOverlap?: number
}) {
  return api.post('/knowledge-base', data)
}

/** 获取知识库详情 */
export function getKnowledgeBase(id: number) {
  return api.get(`/knowledge-base/${id}`)
}

/** 更新知识库 */
export function updateKnowledgeBase(id: number, data: {
  name?: string
  description?: string
  chunkSize?: number
  chunkOverlap?: number
}) {
  return api.put(`/knowledge-base/${id}`, data)
}

/** 删除知识库 */
export function deleteKnowledgeBase(id: number) {
  return api.delete(`/knowledge-base/${id}`)
}

// ── Document API ───────────────────────────────────────────────────

/** 获取知识库的文档列表 */
export function getDocuments(kbId: number) {
  return api.get(`/knowledge-base/${kbId}/documents`)
}

/** 手动录入文档 */
export function addDocument(kbId: number, data: {
  title: string
  content: string
  fileType?: string
}) {
  return api.post(`/knowledge-base/${kbId}/documents`, data)
}

/** 上传文件 */
export function uploadDocument(kbId: number, file: File) {
  const formData = new FormData()
  formData.append('file', file)
  return api.post(`/knowledge-base/${kbId}/upload`, formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
}

/** 删除文档 */
export function deleteDocument(kbId: number, docId: number) {
  return api.delete(`/knowledge-base/${kbId}/documents/${docId}`)
}

/** 获取文档分块 */
export function getDocumentChunks(kbId: number, docId: number) {
  return api.get(`/knowledge-base/${kbId}/documents/${docId}/chunks`)
}

/** 重新处理文档 */
export function reprocessDocument(kbId: number, docId: number) {
  return api.post(`/knowledge-base/${kbId}/documents/${docId}/reprocess`)
}

// ── Search API ─────────────────────────────────────────────────────

/** 知识库内检索 */
export function searchKnowledgeBase(
  kbId: number,
  query: string,
  topK = 5,
  keyword?: string,
  similarityThreshold?: number,
) {
  const data: {
    query: string
    topK: number
    keyword?: string
    similarityThreshold?: number
  } = { query, topK, keyword }

  // Omitting this field tells the server to use its configured default threshold.
  if (similarityThreshold !== undefined) {
    data.similarityThreshold = similarityThreshold
  }

  return api.post(`/knowledge-base/${kbId}/search`, data)
}

/** 全局检索 */
export function searchAll(query: string, topK = 5, similarityThreshold?: number) {
  const data: { query: string; topK: number; similarityThreshold?: number } = { query, topK }
  if (similarityThreshold !== undefined) {
    data.similarityThreshold = similarityThreshold
  }
  return api.post('/rag/search', data)
}

/** 预览分块效果 */
export function previewChunks(content: string, chunkSize = 500, overlap = 50) {
  return api.post('/rag/preview-chunks', { content, chunkSize, overlap })
}

/** 获取 RAG 状态 */
export function getRagStatus() {
  return api.get('/rag/status')
}
