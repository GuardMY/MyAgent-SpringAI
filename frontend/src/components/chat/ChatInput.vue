<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { Promotion } from '@element-plus/icons-vue'
import { getModels, type LlmProvider } from '@/api/config'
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

onMounted(async () => {
  try {
    const res = await getModels()
    providers.value = res.data || []
    if (providers.value.length > 0 && !chatStore.selectedModel) {
      chatStore.setSelectedModel(providers.value[0].provider)
    }
  } catch {}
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
            :icon="streamMode ? 'VideoPlay' : 'VideoPause'"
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
        <el-button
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
  padding: 16px 20px;
  background: #fff;
  border-top: 1px solid var(--border-color);
}

.input-wrapper {
  max-width: 900px;
  margin: 0 auto;
  border: 1px solid #dcdfe6;
  border-radius: 12px;
  padding: 12px 16px;
  transition: border-color 0.2s;
}

.input-wrapper:focus-within {
  border-color: var(--primary-color);
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.1);
}

.input-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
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
  color: #303133;
  background: transparent;
}

.input-textarea::placeholder {
  color: #c0c4cc;
}

.input-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding-top: 8px;
}

.char-count {
  font-size: 12px;
  color: #c0c4cc;
}
</style>
