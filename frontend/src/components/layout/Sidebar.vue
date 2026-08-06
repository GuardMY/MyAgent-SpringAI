<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useChatStore } from '@/stores/chat'
import { useAuthStore } from '@/stores/auth'
import { getSessions, createSession, deleteSession, renameSession, type ChatSession } from '@/api/chat'
import { ChatDotRound, Setting, Coin, Plus, Delete, Sunny, Switch, Collection, SwitchButton, UserFilled } from '@element-plus/icons-vue'
import { ElMessageBox, ElMessage } from 'element-plus'

const router = useRouter()
const route = useRoute()
const chatStore = useChatStore()
const authStore = useAuthStore()

const sessions = computed(() => chatStore.sessions)
const displayName = computed(() => authStore.user?.nickname || authStore.user?.username || '当前用户')
const renamingSession = ref<number | null>(null)
const renameInput = ref('')

const menuItems = computed(() => [
  { path: '/chat', title: '对话', icon: ChatDotRound },
  { path: '/memory', title: '记忆管理', icon: Coin },
  ...(authStore.hasRole('ADMIN')
    ? [
        { path: '/config', title: '配置管理', icon: Setting },
        { path: '/tools', title: '工具管理', icon: Switch },
        { path: '/knowledge', title: '知识库', icon: Collection },
      ]
    : []),
])

function isActive(path: string) {
  return route.path.startsWith(path)
}

function navigateTo(path: string) {
  router.push(path)
}

async function loadSessions() {
  try {
    const res = await getSessions()
    const sessionList = res.data || []
    chatStore.setSessions(sessionList)

    // Restore the most recent conversation on startup so the chat view shows
    // its history before the user sends the next message. Do not change the
    // active session while a request is creating one in the background.
    if (!chatStore.currentSessionId && !chatStore.loading && sessionList.length > 0) {
      chatStore.setCurrentSession(sessionList[0].id)
    }
  } catch {}
}

async function handleNewSession() {
  try {
    const res = await createSession()
    const session = (res as any).data
    if (session) {
      chatStore.upsertSession(session)
      chatStore.setCurrentSession(session.id)
      chatStore.setMessages([])
      router.push('/chat')
    }
  } catch {}
}

async function handleDeleteSession(session: ChatSession) {
  try {
    await ElMessageBox.confirm(`确定删除会话「${session.sessionName}」?`, '确认', {
      type: 'warning',
    })
    await deleteSession(session.id)
    chatStore.removeSession(session.id)
    if (chatStore.currentSessionId === session.id) {
      chatStore.setCurrentSession(null)
      chatStore.setMessages([])
    }
    await loadSessions()
  } catch {}
}

function selectSession(session: ChatSession) {
  chatStore.setCurrentSession(session.id)
  router.push('/chat')
}

// 重命名会话
function startRename(session: ChatSession) {
  renamingSession.value = session.id
  renameInput.value = session.sessionName
}

async function confirmRename(session: ChatSession) {
  const newName = renameInput.value.trim()
  if (!newName || newName === session.sessionName) {
    renamingSession.value = null
    return
  }
  try {
    await renameSession(session.id, newName)
    session.sessionName = newName
    ElMessage.success('会话已重命名')
    await loadSessions()
  } catch {}
  renamingSession.value = null
}

function cancelRename() {
  renamingSession.value = null
  renameInput.value = ''
}

async function handleLogout() {
  try {
    await ElMessageBox.confirm('确定要退出当前账号吗？', '退出登录', {
      type: 'warning',
      confirmButtonText: '退出登录',
      cancelButtonText: '取消',
    })
    chatStore.abortStream()
    await authStore.logout()
    chatStore.setSessions([])
    chatStore.setCurrentSession(null)
    chatStore.setMessages([])
    await router.replace({ name: 'Login' })
  } catch {
    // The confirmation dialog was cancelled.
  }
}

onMounted(() => {
  loadSessions()
})
</script>

<template>
  <aside class="sidebar">
    <!-- Logo -->
    <div class="logo">
      <el-icon :size="22" class="logo-icon"><Sunny /></el-icon>
      <span class="logo-text">MyAgent</span>
    </div>

    <!-- 导航菜单 -->
    <nav class="nav-menu">
      <div
        v-for="item in menuItems"
        :key="item.path"
        class="nav-item"
        :class="{ active: isActive(item.path) }"
        @click="navigateTo(item.path)"
      >
        <el-icon><component :is="item.icon" /></el-icon>
        <span>{{ item.title }}</span>
      </div>
    </nav>

    <!-- 会话列表 -->
    <div class="session-section" v-if="isActive('/chat')">
      <div class="section-header">
        <span class="section-title">会话列表</span>
        <el-button
          :icon="Plus"
          size="small"
          text
          circle
          @click="handleNewSession"
        />
      </div>
      <div class="session-list">
        <div
          v-for="session in sessions"
          :key="session.id"
          class="session-item"
          :class="{ active: chatStore.currentSessionId === session.id }"
          @click="selectSession(session)"
        >
          <!-- 重命名状态 -->
          <template v-if="renamingSession === session.id">
            <input
              v-model="renameInput"
              class="rename-input"
              @keydown.enter="confirmRename(session)"
              @keydown.escape="cancelRename"
              @blur="confirmRename(session)"
              @click.stop
              ref="renameInputRef"
              autofocus
            />
          </template>
          <template v-else>
            <span class="session-name">{{ session.sessionName || '新对话' }}</span>
          </template>
          <div class="session-actions">
            <el-button
              size="small"
              text
              class="action-btn"
              @click.stop="startRename(session)"
              title="重命名"
            >
              <el-icon :size="12"><EditPen /></el-icon>
            </el-button>
            <el-button
              :icon="Delete"
              size="small"
              text
              class="delete-btn"
              @click.stop="handleDeleteSession(session)"
            />
          </div>
        </div>
        <div v-if="sessions.length === 0" class="empty-sessions">
          暂无会话，点击 + 创建
        </div>
      </div>
    </div>

    <!-- 底部信息 -->
    <div class="sidebar-footer">
      <div class="account-summary" :title="displayName">
        <el-icon><UserFilled /></el-icon>
        <span>{{ displayName }}</span>
      </div>
      <el-tooltip content="退出登录" placement="top">
        <el-button
          :icon="SwitchButton"
          size="small"
          text
          class="logout-button"
          @click="handleLogout"
        />
      </el-tooltip>
    </div>
  </aside>
</template>

<style scoped>
.sidebar {
  width: var(--sidebar-width);
  height: 100vh;
  background: #fff;
  border-right: 1px solid var(--border-color);
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  overflow: hidden;
  user-select: none;
}

/* ---- Logo ---- */
.logo {
  height: 56px;
  display: flex;
  align-items: center;
  padding: 0 20px;
  border-bottom: 1px solid var(--border-color);
  gap: 10px;
  flex-shrink: 0;
}

.logo-icon {
  color: var(--primary-color);
}

.logo-text {
  font-size: 18px;
  font-weight: 700;
  color: var(--text-primary);
  letter-spacing: -0.3px;
}

/* ---- Nav menu ---- */
.nav-menu {
  padding: 8px;
  flex-shrink: 0;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-radius: var(--radius-sm);
  cursor: pointer;
  color: var(--text-secondary);
  font-size: 14px;
  transition: all var(--transition-fast);
  margin-bottom: 2px;
  position: relative;
}

.nav-item:hover {
  background: #f0f2f5;
  color: var(--text-primary);
}

.nav-item.active {
  background: var(--primary-light);
  color: var(--primary-color);
  font-weight: 500;
}

.nav-item.active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  transform: translateY(-50%);
  width: 3px;
  height: 20px;
  background: var(--primary-color);
  border-radius: 0 2px 2px 0;
}

/* ---- Session section ---- */
.session-section {
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border-top: 1px solid var(--border-color);
  min-height: 0;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px 8px;
  flex-shrink: 0;
}

.section-title {
  font-size: 11px;
  color: var(--text-muted);
  text-transform: uppercase;
  letter-spacing: 1px;
  font-weight: 600;
}

.session-list {
  flex: 1;
  overflow-y: auto;
  padding: 0 8px 8px;
}

.session-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  border-radius: var(--radius-sm);
  cursor: pointer;
  font-size: 13px;
  color: var(--text-secondary);
  transition: all var(--transition-fast);
  margin-bottom: 2px;
  position: relative;
}

.session-item:hover {
  background: #f5f7fa;
  color: var(--text-primary);
}

.session-item.active {
  background: var(--primary-light);
  color: var(--primary-color);
  font-weight: 500;
}

.session-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rename-input {
  flex: 1;
  border: 1px solid var(--primary-color);
  border-radius: var(--radius-sm);
  padding: 3px 8px;
  font-size: 13px;
  outline: none;
  font-family: inherit;
  background: #fff;
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.15);
}

.session-actions {
  display: flex;
  align-items: center;
  gap: 2px;
}

.action-btn,
.delete-btn {
  opacity: 0;
  transition: opacity var(--transition-fast);
  padding: 2px;
  color: var(--text-muted);
}

.delete-btn:hover {
  color: #f56c6c;
}

.session-item:hover .delete-btn,
.session-item:hover .action-btn {
  opacity: 1;
}

.empty-sessions {
  text-align: center;
  color: var(--text-placeholder);
  font-size: 13px;
  padding: 24px 12px;
  line-height: 1.6;
}

/* ---- Footer ---- */
.sidebar-footer {
  margin-top: auto;
  padding: 12px 16px;
  border-top: 1px solid var(--border-color);
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.account-summary {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 7px;
  color: var(--text-muted);
  font-size: 12px;
}

.account-summary span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.logout-button {
  flex-shrink: 0;
  color: var(--text-muted);
}

.logout-button:hover {
  color: #f56c6c;
}
</style>
