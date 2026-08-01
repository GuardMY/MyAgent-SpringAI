<script setup lang="ts">
import { ref } from 'vue'
import { Expand, Fold } from '@element-plus/icons-vue'
import Sidebar from './Sidebar.vue'

const sidebarCollapsed = ref(false)
</script>

<template>
  <div class="app-layout" :class="{ 'sidebar-collapsed': sidebarCollapsed }">
    <aside class="sidebar-wrapper" :class="{ collapsed: sidebarCollapsed }">
      <Sidebar />
    </aside>
    <main class="main-content">
      <div class="top-bar">
        <el-button
          :icon="sidebarCollapsed ? Expand : Fold"
          text
          size="small"
          class="toggle-btn"
          @click="sidebarCollapsed = !sidebarCollapsed"
          :title="sidebarCollapsed ? '展开侧栏' : '收起侧栏'"
        />
      </div>
      <div class="content-area">
        <RouterView />
      </div>
    </main>
  </div>
</template>

<style scoped>
.app-layout {
  display: flex;
  height: 100vh;
  overflow: hidden;
}

.sidebar-wrapper {
  flex-shrink: 0;
  overflow: hidden;
  transition: width var(--transition-normal), opacity var(--transition-normal);
}

.sidebar-wrapper.collapsed {
  width: 0 !important;
  opacity: 0;
}

.sidebar-wrapper:not(.collapsed) {
  width: var(--sidebar-width);
}

.main-content {
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--bg-color);
  min-width: 0;
}

.top-bar {
  height: 40px;
  display: flex;
  align-items: center;
  padding: 0 12px;
  flex-shrink: 0;
  background: #fff;
  border-bottom: 1px solid var(--border-color);
}

.toggle-btn {
  color: var(--text-muted);
}

.toggle-btn:hover {
  color: var(--text-primary);
}

.content-area {
  flex: 1;
  overflow: hidden;
}

/* ---- Responsive ---- */
@media (max-width: 768px) {
  .sidebar-wrapper:not(.collapsed) {
    position: fixed;
    top: 0;
    left: 0;
    z-index: 100;
    height: 100vh;
    box-shadow: var(--shadow-md);
  }

  .top-bar {
    padding: 0 8px;
  }
}
</style>
