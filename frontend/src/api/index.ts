import axios from 'axios'
import { ElMessage } from 'element-plus'
import {
  clearStoredAuth,
  getAccessToken,
  getRefreshToken,
  updateStoredAccessToken,
} from '@/auth/token'

interface ApiEnvelope<T> {
  code: number
  message?: string
  data: T
}

type RetriableRequest = {
  _authRetry?: boolean
  skipAuthRefresh?: boolean
  skipErrorToast?: boolean
}

const api = axios.create({
  baseURL: '/api',
  timeout: 120000,
  headers: {
    'Content-Type': 'application/json',
  },
})

let refreshPromise: Promise<string | null> | null = null

function isPublicAuthRequest(url?: string): boolean {
  return /\/auth\/(?:login|register|refresh)\/?$/.test(url || '')
}

function authErrorMessage(error: any): string {
  if (error?.response?.status === 401) return '登录状态已失效，请重新登录'
  return error?.response?.data?.message || error?.message || '网络错误'
}

function notifyAuthExpired() {
  clearStoredAuth()
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent('myagent-auth-expired'))
  }
}

async function refreshAccessToken(): Promise<string | null> {
  const refreshToken = getRefreshToken()
  if (!refreshToken) return null

  if (!refreshPromise) {
    const baseURL = (api.defaults.baseURL || '/api').replace(/\/$/, '')
    refreshPromise = axios.post<ApiEnvelope<{ accessToken: string; expiresIn?: number; tokenType?: string }>>(
      `${baseURL}/auth/refresh`,
      { refreshToken },
      {
        timeout: api.defaults.timeout,
        headers: { 'Content-Type': 'application/json' },
      },
    ).then(response => {
      const payload = response.data
      if (payload?.code !== 200 || !payload.data?.accessToken) return null
      updateStoredAccessToken(
        payload.data.accessToken,
        typeof payload.data.expiresIn === 'number' ? payload.data.expiresIn : 3600,
        payload.data.tokenType,
      )
      return payload.data.accessToken
    }).catch(() => null).finally(() => {
      refreshPromise = null
    })
  }

  return refreshPromise
}

api.interceptors.request.use(config => {
  if (!isPublicAuthRequest(config.url)) {
    const accessToken = getAccessToken()
    if (accessToken) {
      config.headers = config.headers || {}
      config.headers.Authorization = `Bearer ${accessToken}`
    }
  }
  return config
})

// 响应拦截器
api.interceptors.response.use(
  (response) => {
    const { data } = response
    if (data.code !== 200) {
      ElMessage.error(data.message || '请求失败')
      return Promise.reject(new Error(data.message))
    }
    return data
  },
  async (error) => {
    const request = error.config as (typeof error.config & RetriableRequest) | undefined
    const canRefresh = error.response?.status === 401
      && request
      && !request._authRetry
      && !request.skipAuthRefresh
      && !isPublicAuthRequest(request.url)

    if (canRefresh) {
      request._authRetry = true
      const accessToken = await refreshAccessToken()
      if (accessToken) {
        request.headers = request.headers || {}
        request.headers.Authorization = `Bearer ${accessToken}`
        return api(request)
      }
      notifyAuthExpired()
    }

    if (!request?.skipErrorToast) {
      ElMessage.error(authErrorMessage(error))
    }
    return Promise.reject(error)
  }
)

export default api
