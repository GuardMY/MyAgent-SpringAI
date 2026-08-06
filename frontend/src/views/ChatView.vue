<script setup lang="ts">
import { watch, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { useChatStore } from '@/stores/chat'
import { useChat } from '@/composables/useChat'
import ChatPanel from '@/components/chat/ChatPanel.vue'
import ChatInput from '@/components/chat/ChatInput.vue'
import ChatSidebar from '@/components/chat/ChatSidebar.vue'

const route = useRoute()
const chatStore = useChatStore()
const { inputMessage, streamMode, doSend, loadMessages, retryMessage } = useChat()

function handleSend(message: string) {
  inputMessage.value = message
  doSend()
}

function handleRetry(messageId: number) {
  retryMessage(messageId)
}

// 监听session切换，加载对应消息
watch(
  () => chatStore.currentSessionId,
  async (newId) => {
    // A newly-created session is assigned while its first request is still
    // streaming. The local turn is authoritative until that request finishes.
    if (newId && !chatStore.loading) {
      await loadMessages(newId)
    }
  }
)

onMounted(async () => {
  if (chatStore.currentSessionId) {
    await loadMessages(chatStore.currentSessionId)
  }
})
</script>

<template>
  <div class="chat-view">
    <div class="chat-main">
      <ChatPanel @retry="handleRetry" />
      <ChatInput
        :stream-mode="streamMode"
        @send="handleSend"
        @update:stream-mode="(val: boolean) => streamMode = val"
      />
    </div>
    <ChatSidebar />
  </div>
</template>

<style scoped>
.chat-view {
  display: flex;
  flex-direction: row;
  height: 100%;
  overflow: hidden;
}

.chat-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>
