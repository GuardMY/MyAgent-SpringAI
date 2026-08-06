import api from './index'

export interface ApiResult<T> {
  code: number
  message?: string
  data: T
}

export interface AuthUser {
  userId: string
  username: string
  role: string
  nickname: string
  enabled: boolean
}

export interface AuthTokenResponse extends AuthUser {
  accessToken: string
  refreshToken: string
  tokenType: string
  expiresIn: number
}

export interface RefreshTokenResponse {
  accessToken: string
  tokenType: string
  expiresIn: number
}

export function login(username: string, password: string) {
  return api.post<ApiResult<AuthTokenResponse>>('/auth/login', { username, password })
}

export function register(username: string, password: string, nickname?: string) {
  return api.post<ApiResult<AuthUser>>('/auth/register', { username, password, nickname })
}

export function refreshToken(refreshTokenValue: string) {
  return api.post<ApiResult<RefreshTokenResponse>>('/auth/refresh', {
    refreshToken: refreshTokenValue,
  })
}

export function getCurrentUser() {
  return api.get<ApiResult<AuthUser>>('/auth/me')
}

export function logout(refreshTokenValue?: string) {
  return api.post<ApiResult<null>>(
    '/auth/logout',
    refreshTokenValue ? { refreshToken: refreshTokenValue } : undefined,
    // The logout request should never trigger a refresh or a toast on 401.
    { skipAuthRefresh: true, skipErrorToast: true } as any,
  )
}

