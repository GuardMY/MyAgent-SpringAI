import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { LlmProvider, HealthUpdateEvent } from '@/api/config'

export const useConfigStore = defineStore('config', () => {
  const providers = ref<LlmProvider[]>([])
  const currentProvider = ref('deepseek')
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

  /**
   * 根据 SSE 推送更新单个 provider 的健康状态
   */
  function updateProviderHealth(event: HealthUpdateEvent) {
    const idx = providers.value.findIndex(p => p.provider === event.provider)
    if (idx >= 0) {
      providers.value[idx] = {
        ...providers.value[idx],
        model: event.model,
        healthy: event.healthy,
      }
    }

    // 同步更新 agentStatus 中的 llm_providers
    if (agentStatus.value.llm_providers && agentStatus.value.llm_providers[event.provider]) {
      agentStatus.value.llm_providers[event.provider] = {
        model: event.model,
        healthy: event.healthy,
      }
    }
  }

  return {
    providers,
    currentProvider,
    agentStatus,
    setProviders,
    setCurrentProvider,
    setAgentStatus,
    updateProviderHealth,
  }
})
