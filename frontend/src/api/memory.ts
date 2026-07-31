import api from './index'

// 获取会话记忆
export function getMemory(sessionId: string, userId = 'default') {
  return api.get(`/memory/${sessionId}`, { params: { userId } })
}

// 清除会话记忆
export function clearMemory(sessionId: string, userId = 'default') {
  return api.delete(`/memory/${sessionId}`, { params: { userId } })
}

// 获取记忆统计
export function getMemoryStats(sessionId = 'default', userId = 'default') {
  return api.get('/memory/stats', { params: { sessionId, userId } })
}
