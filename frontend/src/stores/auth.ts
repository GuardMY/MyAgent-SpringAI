import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import {
  getCurrentUser,
  login as loginRequest,
  logout as logoutRequest,
  refreshToken as refreshTokenRequest,
  register as registerRequest,
  type AuthTokenResponse,
  type AuthUser,
} from '@/api/auth'
import {
  clearStoredAuth,
  getAccessToken,
  getRefreshToken,
  isTokenExpired,
  readStoredAuth,
  saveStoredAuth,
  subscribeAuthState,
  updateStoredAccessToken,
  type StoredAuthState,
} from '@/auth/token'

function unwrap<T>(response: unknown): T {
  const candidate = response as { data?: unknown } | undefined
  const payload = candidate && candidate.data !== undefined ? candidate.data : response
  if (!payload || typeof payload !== 'object') {
    throw new Error('认证服务返回了无效响应')
  }
  return payload as T
}

function asUser(value: unknown): AuthUser | null {
  if (!value || typeof value !== 'object') return null
  const candidate = value as Record<string, unknown>
  if (typeof candidate.userId !== 'string' || typeof candidate.username !== 'string') return null
  return {
    userId: candidate.userId,
    username: candidate.username,
    role: typeof candidate.role === 'string' ? candidate.role : 'USER',
    nickname: typeof candidate.nickname === 'string' ? candidate.nickname : candidate.username,
    enabled: candidate.enabled !== false,
  }
}

function asTokenResponse(value: unknown): AuthTokenResponse {
  const candidate = value as Record<string, unknown>
  const user = asUser(candidate)
  if (!user || typeof candidate.accessToken !== 'string' || typeof candidate.refreshToken !== 'string') {
    throw new Error('登录响应缺少认证凭据')
  }
  return {
    ...user,
    accessToken: candidate.accessToken,
    refreshToken: candidate.refreshToken,
    tokenType: typeof candidate.tokenType === 'string' ? candidate.tokenType : 'Bearer',
    expiresIn: typeof candidate.expiresIn === 'number' ? candidate.expiresIn : 3600,
  }
}

function asRefreshResponse(value: unknown) {
  const candidate = value as Record<string, unknown>
  if (typeof candidate.accessToken !== 'string') {
    throw new Error('刷新响应缺少访问令牌')
  }
  return {
    accessToken: candidate.accessToken,
    tokenType: typeof candidate.tokenType === 'string' ? candidate.tokenType : 'Bearer',
    expiresIn: typeof candidate.expiresIn === 'number' ? candidate.expiresIn : 3600,
  }
}

export const useAuthStore = defineStore('auth', () => {
  const stored = readStoredAuth()
  const accessToken = ref<string | null>(stored?.accessToken || null)
  const refreshToken = ref<string | null>(stored?.refreshToken || null)
  const user = ref<AuthUser | null>(stored?.user ? { ...stored.user } : null)
  const initialized = ref(false)
  const loading = ref(false)
  const isAuthenticated = computed(() => Boolean(
    accessToken.value && !isTokenExpired(accessToken.value),
  ))
  let initializationPromise: Promise<boolean> | null = null

  function syncFromStorage() {
    const next = readStoredAuth()
    accessToken.value = next?.accessToken || null
    refreshToken.value = next?.refreshToken || null
    user.value = next?.user ? { ...next.user } : null
  }

  subscribeAuthState(syncFromStorage)

  function persist(state: StoredAuthState) {
    saveStoredAuth(state)
    syncFromStorage()
  }

  function setUser(nextUser: AuthUser | null) {
    const state = readStoredAuth()
    user.value = nextUser
    if (state) {
      persist({ ...state, user: nextUser ? { ...nextUser } : undefined })
    }
  }

  async function refreshSession(): Promise<boolean> {
    const currentRefreshToken = getRefreshToken()
    if (!currentRefreshToken) return false

    try {
      const response = await refreshTokenRequest(currentRefreshToken)
      const result = asRefreshResponse(unwrap(response))
      updateStoredAccessToken(result.accessToken, result.expiresIn, result.tokenType)
      syncFromStorage()
      return true
    } catch {
      clearAuth()
      return false
    }
  }

  async function initialize(): Promise<boolean> {
    if (initialized.value) return isAuthenticated.value
    if (initializationPromise) return initializationPromise

    initializationPromise = (async () => {
      syncFromStorage()
      if (!getAccessToken() && getRefreshToken()) {
        await refreshSession()
      } else if (isTokenExpired(getAccessToken(), 30_000)) {
        await refreshSession()
      }

      if (getAccessToken()) {
        try {
          const response = await getCurrentUser()
          const currentUser = asUser(unwrap(response))
          if (!currentUser) throw new Error('当前用户响应无效')
          setUser(currentUser)
        } catch {
          if (await refreshSession()) {
            try {
              const response = await getCurrentUser()
              const currentUser = asUser(unwrap(response))
              if (currentUser) setUser(currentUser)
              else clearAuth()
            } catch {
              clearAuth()
            }
          } else {
            clearAuth()
          }
        }
      }

      return isAuthenticated.value
    })().finally(() => {
      initialized.value = true
      initializationPromise = null
    })

    return initializationPromise
  }

  async function login(username: string, password: string) {
    loading.value = true
    try {
      const response = await loginRequest(username, password)
      const result = asTokenResponse(unwrap(response))
      persist({
        accessToken: result.accessToken,
        refreshToken: result.refreshToken,
        tokenType: result.tokenType,
        expiresIn: result.expiresIn,
        user: {
          userId: result.userId,
          username: result.username,
          role: result.role,
          nickname: result.nickname,
          enabled: result.enabled,
        },
      })
      initialized.value = true
      return result
    } finally {
      loading.value = false
    }
  }

  async function register(username: string, password: string, nickname?: string) {
    loading.value = true
    try {
      const response = await registerRequest(username, password, nickname)
      const result = asUser(unwrap(response))
      if (!result) throw new Error('注册响应无效')
      return result
    } finally {
      loading.value = false
    }
  }

  async function logout() {
    const currentRefreshToken = getRefreshToken()
    try {
      if (getAccessToken()) await logoutRequest(currentRefreshToken || undefined)
    } catch {
      // A local logout must still complete if the server is unavailable.
    } finally {
      clearAuth()
    }
  }

  function clearAuth() {
    clearStoredAuth()
    accessToken.value = null
    refreshToken.value = null
    user.value = null
    initialized.value = true
  }

  function hasRole(role: string): boolean {
    return user.value?.role?.toUpperCase() === role.toUpperCase()
  }

  return {
    accessToken,
    refreshToken,
    user,
    initialized,
    loading,
    isAuthenticated,
    initialize,
    login,
    register,
    refreshSession,
    logout,
    clearAuth,
    hasRole,
  }
})

