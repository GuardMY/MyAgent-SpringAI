import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { LlmProvider } from '@/api/config'

export const useConfigStore = defineStore('config', () => {
  const providers = ref<LlmProvider[]>([])
  const currentProvider = ref('openai')
  const agentStatus = ref<Record<string, any>>({})

  function setProviders(list: LlmProvider[]) {
    providers.value = list
  }

  function setCurrentProvider(provider: string) {
    currentProvider.value = provider
  }

  function setAgentStatus(status: Record<string, any>) {
    agentStatus.value = status
  }

  return {
    providers,
    currentProvider,
    agentStatus,
    setProviders,
    setCurrentProvider,
    setAgentStatus,
  }
})
