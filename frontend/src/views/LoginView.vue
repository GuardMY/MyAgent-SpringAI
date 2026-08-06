<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Lock, Promotion, User, UserFilled } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const route = useRoute()
const authStore = useAuthStore()

const mode = ref<'login' | 'register'>('login')
const submitting = ref(false)
const form = reactive({
  username: '',
  password: '',
  nickname: '',
  confirmPassword: '',
})

function redirectPath(): string {
  const requested = route.query.redirect
  if (typeof requested === 'string' && requested.startsWith('/') && !requested.startsWith('//')) {
    return requested
  }
  return '/chat'
}

function switchMode(nextMode: 'login' | 'register') {
  mode.value = nextMode
  form.password = ''
  form.confirmPassword = ''
}

async function submit() {
  const username = form.username.trim()
  if (!username || !form.password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }

  if (mode.value === 'register') {
    if (username.length < 3 || username.length > 100 || !/^[A-Za-z0-9_.-]+$/.test(username)) {
      ElMessage.warning('用户名须为3-100位字母、数字、下划线、点或短横线')
      return
    }
    if (form.password.length < 8 || form.password.length > 128) {
      ElMessage.warning('密码长度须为8-128位')
      return
    }
    if (form.password !== form.confirmPassword) {
      ElMessage.warning('两次输入的密码不一致')
      return
    }
  }

  submitting.value = true
  try {
    if (mode.value === 'register') {
      await authStore.register(username, form.password, form.nickname.trim() || undefined)
      ElMessage.success('注册成功，请登录')
      switchMode('login')
    } else {
      await authStore.login(username, form.password)
      ElMessage.success('登录成功')
      await router.replace(redirectPath())
    }
  } catch (error: any) {
    // Axios already surfaces server messages; this fallback covers malformed/network errors.
    if (!error?.message) ElMessage.error(mode.value === 'login' ? '登录失败，请稍后重试' : '注册失败，请稍后重试')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <div class="auth-shell">
      <section class="auth-intro">
        <div class="auth-brand">
          <el-icon :size="28"><UserFilled /></el-icon>
          <span>MyAgent</span>
        </div>
        <div class="auth-intro-content">
          <span class="auth-kicker">SPRING AI WORKSPACE</span>
          <h1>智能工作台</h1>
          <p>登录后继续使用智能工作台。</p>
        </div>
        <span class="auth-version">v1.0.0</span>
      </section>

      <main class="auth-form-panel">
        <div class="auth-heading">
          <h2>{{ mode === 'login' ? '欢迎回来' : '创建账号' }}</h2>
          <p>{{ mode === 'login' ? '使用你的账号继续工作' : '注册后即可开始使用工作台' }}</p>
        </div>

        <el-form class="auth-form" label-width="auto" @submit.prevent="submit">
          <el-form-item label="用户名">
            <el-input
              v-model="form.username"
              size="large"
              autocomplete="username"
              placeholder="请输入用户名"
              :prefix-icon="User"
              maxlength="100"
              @keyup.enter="submit"
            />
          </el-form-item>

          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              size="large"
              type="password"
              show-password
              autocomplete="current-password"
              placeholder="请输入密码"
              :prefix-icon="Lock"
              maxlength="128"
              @keyup.enter="submit"
            />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="昵称">
            <el-input
              v-model="form.nickname"
              size="large"
              autocomplete="nickname"
              placeholder="可选"
              :prefix-icon="UserFilled"
              maxlength="100"
            />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="确认密码">
            <el-input
              v-model="form.confirmPassword"
              size="large"
              type="password"
              show-password
              autocomplete="new-password"
              placeholder="再次输入密码"
              :prefix-icon="Lock"
              maxlength="128"
              @keyup.enter="submit"
            />
          </el-form-item>

          <el-button
            class="auth-submit"
            type="primary"
            size="large"
            native-type="submit"
            :loading="submitting || authStore.loading"
            :icon="Promotion"
          >
            {{ mode === 'login' ? '登录' : '注册' }}
          </el-button>
        </el-form>

        <div class="auth-switch">
          <span>{{ mode === 'login' ? '还没有账号？' : '已有账号？' }}</span>
          <el-button text type="primary" @click="switchMode(mode === 'login' ? 'register' : 'login')">
            {{ mode === 'login' ? '注册账号' : '返回登录' }}
          </el-button>
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
.auth-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px;
  background: var(--bg-color);
}

.auth-shell {
  width: min(920px, 100%);
  min-height: 560px;
  display: grid;
  grid-template-columns: minmax(280px, 0.9fr) minmax(360px, 1.1fr);
  overflow: hidden;
  background: #fff;
  border: 1px solid var(--border-color);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-md);
}

.auth-intro {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 40px;
  color: #fff;
  background: #1f6fb2;
}

.auth-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 20px;
  font-weight: 700;
}

.auth-intro-content {
  max-width: 280px;
}

.auth-kicker {
  display: block;
  margin-bottom: 16px;
  color: rgba(255, 255, 255, 0.72);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 1.4px;
}

.auth-intro h1 {
  margin-bottom: 14px;
  font-size: 34px;
  line-height: 1.2;
  font-weight: 700;
}

.auth-intro p {
  color: rgba(255, 255, 255, 0.82);
  font-size: 14px;
  line-height: 1.7;
}

.auth-version {
  color: rgba(255, 255, 255, 0.62);
  font-size: 12px;
}

.auth-form-panel {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 56px clamp(32px, 7vw, 76px);
}

.auth-heading {
  margin-bottom: 28px;
}

.auth-heading h2 {
  margin-bottom: 8px;
  color: var(--text-primary);
  font-size: 26px;
  line-height: 1.25;
}

.auth-heading p {
  color: var(--text-muted);
  font-size: 14px;
}

.auth-form :deep(.el-form-item__label) {
  color: var(--text-secondary);
  font-size: 13px;
}

.auth-submit {
  width: 100%;
  margin-top: 8px;
}

.auth-switch {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 2px;
  margin-top: 24px;
  color: var(--text-muted);
  font-size: 13px;
}

.auth-switch :deep(.el-button) {
  padding: 4px;
}

@media (max-width: 680px) {
  .auth-page {
    align-items: flex-start;
    padding: 16px;
  }

  .auth-shell {
    display: block;
    min-height: 0;
  }

  .auth-intro {
    min-height: 190px;
    padding: 24px;
  }

  .auth-intro-content {
    margin-top: 32px;
  }

  .auth-intro h1 {
    font-size: 26px;
  }

  .auth-version {
    display: none;
  }

  .auth-form-panel {
    padding: 32px 24px 36px;
  }
}
</style>
