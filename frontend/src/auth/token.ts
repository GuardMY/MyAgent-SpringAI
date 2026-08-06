/**
 * Browser-side auth state shared by Axios, fetch/SSE and the Pinia store.
 *
 * Tokens live in sessionStorage so a page reload in the current tab can keep
 * the session, while closing the tab removes the credentials. The in-memory
 * copy also keeps request interceptors usable when storage access is blocked.
 */

export interface StoredAuthUser {
  userId: string
  username: string
  role: string
  nickname: string
  enabled: boolean
}

export interface StoredAuthState {
  accessToken: string
  refreshToken: string
  tokenType: string
  expiresIn: number
  user?: StoredAuthUser
}

const STORAGE_KEY = 'myagent.auth.session'

let hydrated = false
let currentState: StoredAuthState | null = null
const listeners = new Set<() => void>()

function getStorage(): Storage | null {
  if (typeof window === 'undefined') return null
  try {
    return window.sessionStorage
  } catch {
    return null
  }
}

function normalizeState(value: unknown): StoredAuthState | null {
  if (!value || typeof value !== 'object') return null
  const candidate = value as Record<string, unknown>
  if (typeof candidate.accessToken !== 'string' || !candidate.accessToken) return null
  if (typeof candidate.refreshToken !== 'string' || !candidate.refreshToken) return null

  const userValue = candidate.user
  const user = userValue && typeof userValue === 'object'
    ? userValue as Record<string, unknown>
    : undefined

  return {
    accessToken: candidate.accessToken,
    refreshToken: candidate.refreshToken,
    tokenType: typeof candidate.tokenType === 'string' && candidate.tokenType
      ? candidate.tokenType
      : 'Bearer',
    expiresIn: typeof candidate.expiresIn === 'number' && Number.isFinite(candidate.expiresIn)
      ? candidate.expiresIn
      : 0,
    user: user
      && typeof user.userId === 'string'
      && typeof user.username === 'string'
      ? {
          userId: user.userId,
          username: user.username,
          role: typeof user.role === 'string' ? user.role : 'USER',
          nickname: typeof user.nickname === 'string' ? user.nickname : user.username,
          enabled: user.enabled !== false,
        }
      : undefined,
  }
}

function cloneState(state: StoredAuthState | null): StoredAuthState | null {
  if (!state) return null
  return {
    ...state,
    user: state.user ? { ...state.user } : undefined,
  }
}

function notify() {
  listeners.forEach(listener => listener())
}

function hydrate() {
  if (hydrated) return
  hydrated = true
  const storage = getStorage()
  if (!storage) return
  try {
    currentState = normalizeState(JSON.parse(storage.getItem(STORAGE_KEY) || 'null'))
  } catch {
    currentState = null
    storage.removeItem(STORAGE_KEY)
  }
}

export function readStoredAuth(): StoredAuthState | null {
  hydrate()
  return cloneState(currentState)
}

export function saveStoredAuth(state: StoredAuthState) {
  hydrate()
  currentState = normalizeState(state)
  const storage = getStorage()
  if (storage && currentState) {
    try {
      storage.setItem(STORAGE_KEY, JSON.stringify(currentState))
    } catch {
      // Keep the in-memory state when browser storage is unavailable/full.
    }
  }
  notify()
}

export function updateStoredAccessToken(
  accessToken: string,
  expiresIn: number,
  tokenType?: string,
) {
  const state = readStoredAuth()
  if (!state || !accessToken) return
  saveStoredAuth({
    ...state,
    accessToken,
    expiresIn: Number.isFinite(expiresIn) ? expiresIn : state.expiresIn,
    tokenType: tokenType || state.tokenType || 'Bearer',
  })
}

export function clearStoredAuth() {
  hydrate()
  currentState = null
  const storage = getStorage()
  try {
    storage?.removeItem(STORAGE_KEY)
  } catch {
    // Ignore storage access errors; the in-memory copy is still cleared.
  }
  notify()
}

export function getAccessToken(): string | null {
  return readStoredAuth()?.accessToken || null
}

export function getRefreshToken(): string | null {
  return readStoredAuth()?.refreshToken || null
}

export function subscribeAuthState(listener: () => void): () => void {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

/** Return the JWT exp claim as an epoch timestamp in milliseconds. */
export function getTokenExpiresAt(token: string | null): number | null {
  if (!token) return null
  const parts = token.split('.')
  if (parts.length !== 3) return null
  try {
    const encoded = parts[1].replace(/-/g, '+').replace(/_/g, '/')
    const padded = encoded.padEnd(Math.ceil(encoded.length / 4) * 4, '=')
    const payload = JSON.parse(atob(padded)) as { exp?: unknown }
    return typeof payload.exp === 'number' && Number.isFinite(payload.exp)
      ? payload.exp * 1000
      : null
  } catch {
    return null
  }
}

export function isTokenExpired(token: string | null, skewMs = 0): boolean {
  const expiresAt = getTokenExpiresAt(token)
  return expiresAt !== null && expiresAt <= Date.now() + skewMs
}

