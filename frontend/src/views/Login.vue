<template>
  <main class="login-page">
    <div class="noise-layer"></div>
    <div class="bg-glow glow-left"></div>
    <div class="bg-glow glow-center"></div>
    <div class="bg-glow glow-right"></div>
    <div class="grid-line line-top"></div>
    <div class="grid-line line-bottom"></div>

    <section class="hero-wrap">
      <aside class="left-panel">
        <div class="brand-area">
          <div class="brand-logo">
            <img src="../assets/logo.png" alt="AegisOS" />
          </div>
          <div class="brand-text">
            <h1>AegisOS</h1>
            <p>AI 驱动的智能运维守护者</p>
          </div>
        </div>

        <div class="slogan-area">
          <h2>智驭未来 · 运维无忧</h2>
          <div class="feature-tags">
            <span>AI 驱动</span>
            <i></i>
            <span>安全可靠</span>
            <i></i>
            <span>智能高效</span>
          </div>
        </div>

        <div class="stats-row">
          <div class="stat-card">
            <div class="stat-icon">
              <svg viewBox="0 0 24 24" fill="none">
                <path d="M12 3.2 19 6v5.15c0 4.18-2.76 7.94-7 9.65-4.24-1.71-7-5.47-7-9.65V6l7-2.8Z" />
                <path d="m9.1 12.05 2.05 2.05 3.95-4.2" />
              </svg>
            </div>
            <strong>99.99%</strong>
            <span>系统可用性</span>
          </div>

          <div class="stat-card">
            <div class="stat-icon">
              <svg viewBox="0 0 24 24" fill="none">
                <path d="M13.4 2.8 5.2 13.1h6.25L10.6 21.2l8.2-10.95h-6.05l.65-7.45Z" />
              </svg>
            </div>
            <strong>秒级</strong>
            <span>智能响应</span>
          </div>

          <div class="stat-card">
            <div class="stat-icon">
              <svg viewBox="0 0 24 24" fill="none">
                <path d="m12 3 7.5 4.35v8.55L12 20.25 4.5 15.9V7.35L12 3Z" />
                <path d="M4.75 7.5 12 11.75l7.25-4.25M12 20v-8.25" />
              </svg>
            </div>
            <strong>全栈</strong>
            <span>智能运维</span>
          </div>
        </div>

        <p class="brand-footer">
          <svg viewBox="0 0 24 24" fill="none">
            <path d="M12 3.8 18 6.2v5.1c0 3.55-2.26 6.72-6 8.2-3.74-1.48-6-4.65-6-8.2V6.2l6-2.4Z" />
            <path d="m9.5 12.1 1.65 1.65 3.55-3.7" />
          </svg>
          让智能运维更简单，让业务更稳定
        </p>
      </aside>

      <section class="visual-panel" aria-label="AegisOS 智能运维能力矩阵">
        <div class="visual-halo halo-a"></div>
        <div class="visual-halo halo-b"></div>
        <img class="concept-image" src="../assets/brand.png" alt="AegisOS 智能运维能力图谱" />
      </section>

      <section class="login-card" aria-label="登录控制台">
        <div class="card-inner-glow"></div>
        <div class="login-content">
          <header class="login-header">
            <h2>欢迎回来</h2>
            <p>登录 AegisOS 控制台</p>
          </header>

          <form class="login-form" @submit.prevent="handleLogin">
            <div v-if="errorMsg" class="login-error">{{ errorMsg }}</div>

            <label class="form-row">
              <span>用户名</span>
              <div class="input-box">
                <el-icon><User /></el-icon>
                <input
                  v-model="form.username"
                  autocomplete="username"
                  placeholder="请输入用户名"
                  :disabled="submitting"
                />
              </div>
            </label>

            <label class="form-row">
              <span>密码</span>
              <div class="input-box">
                <el-icon><Lock /></el-icon>
                <input
                  v-model="form.password"
                  :type="showPassword ? 'text' : 'password'"
                  autocomplete="current-password"
                  placeholder="请输入密码"
                  :disabled="submitting"
                />
                <button
                  class="ghost-icon"
                  type="button"
                  aria-label="显示或隐藏密码"
                  @click="showPassword = !showPassword"
                >
                  <el-icon v-if="!showPassword"><Hide /></el-icon>
                  <el-icon v-else><View /></el-icon>
                </button>
              </div>
            </label>

            <div class="form-options">
              <label class="remember">
                <input v-model="form.remember" type="checkbox" />
                <span>记住用户名</span>
              </label>
              <a href="#" @click.prevent="handleForgotPassword">忘记密码?</a>
            </div>

            <button class="login-btn" type="submit" :disabled="submitting">
              <span>{{ submitting ? '登录中...' : '登　录' }}</span>
              <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
                <path d="M5 12h14M13 6l6 6-6 6" />
              </svg>
            </button>
          </form>

          <footer class="login-hint">如需开通账号，请联系系统管理员。</footer>
        </div>
      </section>
    </section>

    <!-- <button class="ai-float" type="button" aria-label="AI 助手">
      <span class="face">
        <i></i>
      </span>
    </button> -->
  </main>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Hide, Lock, User, View } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { useAuth } from '../stores/auth'

const router = useRouter()
const auth = useAuth()
const showPassword = ref(false)
const submitting = ref(false)
const errorMsg = ref('')

const rememberedUser = localStorage.getItem('remembered_user') || ''
const form = reactive({
  username: rememberedUser,
  password: '',
  remember: Boolean(rememberedUser)
})

function handleForgotPassword() {
  ElMessage.info('请联系系统管理员重置密码')
}

async function handleLogin() {
  errorMsg.value = ''

  if (!form.username.trim()) {
    errorMsg.value = '请输入用户名'
    return
  }

  if (!form.password.trim()) {
    errorMsg.value = '请输入密码'
    return
  }

  if (form.password.length < 6) {
    errorMsg.value = '密码长度不能少于6位'
    return
  }

  submitting.value = true
  try {
    await auth.login(form.username, form.password)
    if (form.remember) localStorage.setItem('remembered_user', form.username)
    else localStorage.removeItem('remembered_user')
    router.push(router.currentRoute.value.query.from === 'runtime' ? '/runtime' : '/chat')
  } catch (e: any) {
    const msg = e?.response?.data?.message || e?.message || ''
    if (msg.includes('401') || msg.includes('凭证') || msg.includes('密码') || msg.includes('password')) {
      errorMsg.value = '用户名或密码错误'
    } else if (msg.includes('Network') || msg.includes('timeout') || msg.includes('connect')) {
      errorMsg.value = '网络连接失败，请检查后端服务是否启动'
    } else if (msg.includes('403') || msg.includes('禁用') || msg.includes('disabled')) {
      errorMsg.value = '账户已被禁用，请联系管理员'
    } else {
      errorMsg.value = '服务异常，请稍后重试或联系管理员'
    }
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped lang="scss" src="./Login.scss">
</style>
