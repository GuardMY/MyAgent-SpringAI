<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { Promotion, VideoPlay, VideoPause, Close } from '@element-plus/icons-vue'
import { getModels, refreshModelHealth, subscribeModelHealth, type LlmProvider, type HealthUpdateEvent } from '@/api/config'
import { useChatStore } from '@/stores/chat'

const props = defineProps<{
  streamMode: boolean
}>()

const emit = defineEmits<{
  send: [message: string]
  'update:streamMode': [value: boolean]
}>()

const chatStore = useChatStore()
const input = ref('')
const providers = ref<LlmProvider[]>([])

/** SSE EventSource 实例 */
let healthEventSource: EventSource | null = null

const streamIcon = computed(() => props.streamMode ? VideoPlay : VideoPause)

function handleSend() {
  const content = input.value.trim()
  if (!content) return
  emit('send', content)
  input.value = ''
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    handleSend()
  }
}

function toggleStreamMode() {
  emit('update:streamMode', !props.streamMode)
}

/** SSE 推送：实时更新 provider 健康状态 */
function handleHealthUpdate(event: HealthUpdateEvent) {
  const idx = providers.value.findIndex(p => p.provider === event.provider)
  if (idx >= 0) {
    providers.value[idx] = { ...providers.value[idx], model: event.model, healthy: event.healthy }
  }
}

onMounted(async () => {
  try {
    const res = await getModels()
    providers.value = res.data || []
    if (providers.value.length > 0 && !chatStore.selectedModel) {
      chatStore.setSelectedModel(providers.value[0].provider)
    }
  } catch {
    console.warn('[ChatInput] 获取模型列表失败，将自动重试')
    // 3 秒后重试一次
    setTimeout(async () => {
      try {
        const res = await getModels()
        providers.value = res.data || []
        if (providers.value.length > 0 && !chatStore.selectedModel) {
          chatStore.setSelectedModel(providers.value[0].provider)
        }
      } catch {
        console.error('[ChatInput] 模型列表重试失败，请刷新页面')
      }
    }, 3000)
  }
  // 先订阅 SSE，再主动触发一次健康检查，避免错过异步结果。
  healthEventSource = subscribeModelHealth(handleHealthUpdate)
  try {
    await refreshModelHealth()
  } catch {
    console.warn('[ChatInput] 模型健康检查触发失败')
  }
})

onUnmounted(() => {
  if (healthEventSource) {
    healthEventSource.close()
    healthEventSource = null
  }
})
</script>

<template>
  <div class="chat-input-container">
    <div class="input-wrapper">
      <div class="input-toolbar">
        <el-select
          v-model="chatStore.selectedModel"
          placeholder="选择模型"
          size="small"
          class="model-select"
        >
          <el-option
            v-for="p in providers"
            :key="p.provider"
            :label="`${p.provider} (${p.model})`"
            :value="p.provider"
          >
            <span>{{ p.provider }}</span>
            <el-tag size="small" :type="p.healthy ? 'success' : 'danger'" style="margin-left: 8px">
              {{ p.model }}
            </el-tag>
          </el-option>
        </el-select>

        <el-tooltip :content="streamMode ? '流式输出 (点击切换同步)' : '同步输出 (点击切换流式)'" placement="top">
          <el-button
            size="small"
            :type="streamMode ? 'success' : 'info'"
            :icon="streamIcon"
            text
            @click="toggleStreamMode"
          >
            {{ streamMode ? '流式' : '同步' }}
          </el-button>
        </el-tooltip>
      </div>
      <textarea
        v-model="input"
        class="input-textarea"
        placeholder="输入消息，按 Enter 发送，Shift+Enter 换行..."
        rows="2"
        @keydown="handleKeydown"
      />
      <div class="input-actions">
        <span class="char-count">{{ input.length }}</span>
        <!-- 流式输出中：显示中断按钮 -->
        <el-button
          v-if="chatStore.isStreaming"
          type="danger"
          :icon="Close"
          @click="chatStore.abortStream()"
        >
          中断生成
        </el-button>
        <!-- 非流式：显示发送按钮 -->
        <el-button
          v-else
          type="primary"
          :icon="Promotion"
          :disabled="!input.trim() || chatStore.loading"
          @click="handleSend"
        >
          发送
        </el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.chat-input-container {
  padding: 12px 20px 16px;
  background: #fff;
  border-top: 1px solid var(--border-color);
  flex-shrink: 0;
}

.input-wrapper {
  max-width: 900px;
  margin: 0 auto;
  border: 1px solid #dcdfe6;
  border-radius: var(--radius-lg);
  padding: 10px 16px;
  transition: all var(--transition-fast);
  background: #fff;
}

.input-wrapper:focus-within {
  border-color: var(--primary-color);
  box-shadow: 0 0 0 3px rgba(64, 158, 255, 0.1);
}

.input-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
  gap: 12px;
}

.model-select {
  width: 220px;
}

.input-textarea {
  width: 100%;
  border: none;
  outline: none;
  resize: none;
  font-size: 14px;
  line-height: 1.6;
  font-family: inherit;
  color: var(--text-primary);
  background: transparent;
  min-height: 44px;
}

.input-textarea::placeholder {
  color: var(--text-placeholder);
}

.input-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding-top: 6px;
}

.char-count {
  font-size: 11px;
  color: var(--text-placeholder);
  font-variant-numeric: tabular-nums;
}
</style>
