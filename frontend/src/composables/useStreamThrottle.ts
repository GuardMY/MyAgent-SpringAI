/**
 * 流式输出节流组合式函数
 *
 * 将高速到达的文本块以可配置的速率逐步展示，避免前端渲染过于频繁，
 * 同时模拟打字机效果，提升可读性。
 *
 * 默认不限速：feed 的内容立即完整展示（不限制流式输出速度）。
 * 如需恢复限速，可通过环境变量配置：
 *   VITE_STREAM_SPEED=50 → 每秒最多 50 字符（打字机效果）
 *
 * 使用方式：
 *   const throttle = useStreamThrottle()         // 不限速（默认）
 *   const throttle = useStreamThrottle({ maxCharsPerSecond: 50 })  // 限速
 *   throttle.feed('Hello')
 *   // 不限速时 displayText 立即等于全部已 feed 内容
 */

import { ref, onUnmounted } from 'vue'

/**
 * 从环境变量读取速率配置（支持运行时覆盖）：
 * VITE_STREAM_SPEED=80 → 每秒 80 字符；缺省或 ≤0 → 不限速
 */
export function getMaxCharsPerSecond(): number {
  const envVal = import.meta.env.VITE_STREAM_SPEED
  if (envVal) {
    const parsed = parseInt(envVal, 10)
    if (!isNaN(parsed) && parsed > 0) return parsed
  }
  return 0 // 0 = 不限速（默认）
}

export interface StreamThrottleOptions {
  /** 每秒最大字符数，默认从 VITE_STREAM_SPEED 读取；缺省/≤0 表示不限速 */
  maxCharsPerSecond?: number
}

export function useStreamThrottle(options: StreamThrottleOptions = {}) {
  // 防御校验：非法配置（≤0/NaN）回退到环境变量/默认值（默认不限速）
  let maxCharsPerSecond = options.maxCharsPerSecond ?? getMaxCharsPerSecond()
  if (!(maxCharsPerSecond > 0) || isNaN(maxCharsPerSecond)) {
    maxCharsPerSecond = getMaxCharsPerSecond()
  }
  /** 是否启用限速（>0 时启用；≤0 不限速，feed 立即完整展示） */
  const throttled = maxCharsPerSecond > 0

  /** 对外展示的文本（不限速时与 buffer 同步） */
  const displayText = ref('')

  /** 是否正在节流展示中（还有未展示的缓冲内容；不限速时恒为 false） */
  const isActive = ref(false)

  /** 累积的原始文本缓冲区 */
  let buffer = ''

  /** 缓冲区的 Unicode code point 缓存（feed 时增量追加，避免每 tick 全量 Array.from 的 O(n²)） */
  let codepoints: string[] = []

  /** 定时器句柄 */
  let timer: ReturnType<typeof setInterval> | null = null

  /** 每次 tick 释放的字符数 */
  const tickMs = 50 // 每秒 20 次更新，视觉平滑
  const charsPerTick = maxCharsPerSecond / (1000 / tickMs)

  /** 浮点余数累积：保证实际速率严格 ≤ maxCharsPerSecond（避免 ceil 超速） */
  let carry = 0

  /** 已展示的 Unicode code point 数（避免按 UTF-16 计数切断 emoji 代理对） */
  let displayedCount = 0

  function startTimer(): void {
    if (timer) return
    isActive.value = true

    timer = setInterval(() => {
      // 已全部展示完毕
      if (displayedCount >= codepoints.length) {
        stopTimer()
        return
      }

      // 精确速率控制：每 tick 累积浮点余数，整数部分作为本次释放的字符数。
      // 例：50 字符/秒 → 每 tick 2.5 字符 → 交替释放 2/3 字符，平均恰好 50
      carry += charsPerTick
      const charsToRelease = Math.floor(carry)
      carry -= charsToRelease

      // 计算本次 tick 应展示到的位置（code point 计数，emoji 代理对视为 1 字符）
      const targetCount = Math.min(
        codepoints.length,
        displayedCount + charsToRelease
      )

      if (targetCount === codepoints.length) {
        carry = 0
      }
      displayedCount = targetCount
      displayText.value = codepoints.slice(0, targetCount).join('')
    }, tickMs)
  }

  function stopTimer(): void {
    if (timer) {
      clearInterval(timer)
      timer = null
    }
    isActive.value = false
  }

  /**
   * 喂入新的文本块。
   * 不限速模式（默认）：立即同步展示全部缓冲内容；
   * 限速模式：全速累积，按 maxCharsPerSecond 节流展示。
   */
  function feed(text: string): void {
    buffer += text
    if (!throttled) {
      // 不限制流式输出速度：feed 即完整展示
      displayText.value = buffer
      return
    }
    // 分批 push：超大文本块一次性展开为参数列表会触发参数数量上限（RangeError），
    // 分批追加保证 buffer 与 codepoints 缓存始终同步
    const chunk = Array.from(text)
    const BATCH = 4096
    for (let i = 0; i < chunk.length; i += BATCH) {
      codepoints.push(...chunk.slice(i, i + BATCH))
    }
    // 空文本不重启 timer（避免无意义空转）
    if (chunk.length && !timer) {
      // displayText 已经从 0 追上 buffer 后 timer 会停止，
      // 新文本到达时需要重启
      startTimer()
    }
  }

  /** 重置所有状态 */
  function reset(): void {
    stopTimer()
    buffer = ''
    codepoints = []
    displayText.value = ''
    displayedCount = 0
    carry = 0
  }

  /** 立即展示全部缓冲内容 */
  function flush(): void {
    displayText.value = buffer
    displayedCount = codepoints.length
    carry = 0
    stopTimer()
  }

  /** 获取当前缓冲区的完整文本（未经节流） */
  function getBuffer(): string {
    return buffer
  }

  onUnmounted(() => stopTimer())

  return { displayText, isActive, feed, reset, flush, getBuffer }
}