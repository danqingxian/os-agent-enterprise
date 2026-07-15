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
                  placeholder="admin"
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
                <span>记住我</span>
              </label>
              <a href="javascript:void(0)">忘记密码?</a>
            </div>

            <button class="login-btn" type="submit" :disabled="submitting">
              <span>{{ submitting ? '登录中...' : '登　录' }}</span>
              <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
                <path d="M5 12h14M13 6l6 6-6 6" />
              </svg>
            </button>
          </form>

          <div class="more-login">
            <div class="divider"><span>更多登录方式</span></div>
            <div class="social-icons">
              <button class="social-btn" type="button" aria-label="代码平台登录">
                <svg viewBox="0 0 24 24" fill="none">
                  <path d="M9 19c-4.2 1.3-4.2-2.1-5.9-2.6M15 22v-3.5c0-1 .1-1.4-.5-2 2.8-.3 5.8-1.4 5.8-6A4.7 4.7 0 0 0 19 7.2c.1-.4.6-1.8-.2-3.2 0 0-1.1-.35-3.5 1.3a12 12 0 0 0-6.4 0C6.4 3.65 5.3 4 5.3 4c-.8 1.4-.3 2.8-.2 3.2a4.7 4.7 0 0 0-1.3 3.3c0 4.6 3 5.7 5.8 6-.6.6-.6 1.2-.5 2V22" />
                </svg>
              </button>
              <button class="social-btn" type="button" aria-label="云端登录">
                <svg viewBox="0 0 24 24" fill="none">
                  <path d="M17.5 18.5H8.2a5.2 5.2 0 0 1-.7-10.35 6.2 6.2 0 0 1 11.3 2.2 4.1 4.1 0 0 1-1.3 8.15Z" />
                  <path d="M9.8 14.3 12 12l2.2 2.3M12 12v5" />
                </svg>
              </button>
              <button class="social-btn" type="button" aria-label="安全认证登录">
                <svg viewBox="0 0 24 24" fill="none">
                  <path d="M12 3.5 19 6.45v5.1c0 4.2-2.75 7.75-7 8.95-4.25-1.2-7-4.75-7-8.95v-5.1l7-2.95Z" />
                  <path d="m9 12 2 2 4-4" />
                </svg>
              </button>
            </div>
          </div>

          <footer class="demo-info">
            <p>请使用管理员提供的账号和密码登录</p>
          </footer>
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
import { useAuth } from '../stores/auth'

const router = useRouter()
const auth = useAuth()
const showPassword = ref(false)
const submitting = ref(false)
const errorMsg = ref('')

const form = reactive({
  username: 'admin',
  password: '',
  remember: true
})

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
    router.push('/chat')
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

<style scoped>
* {
  box-sizing: border-box;
}

.login-page {
  --page-w: 2048;
  --page-h: 945;
  --blue: #1894ff;
  --cyan: #38d8ff;
  --text: #f3f8ff;
  --muted: rgba(178, 205, 244, 0.68);
  position: relative;
  width: 100vw;
  min-width: 1280px;
  height: 100vh;
  min-height: 720px;
  overflow: hidden;
  color: var(--text);
  font-family: Inter, -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif;
  background:
    radial-gradient(circle at 47% 51%, rgba(18, 105, 255, 0.16) 0, transparent 31%),
    radial-gradient(circle at 10% 58%, rgba(0, 118, 255, 0.20) 0, transparent 28%),
    radial-gradient(circle at 84% 46%, rgba(14, 86, 227, 0.15) 0, transparent 30%),
    linear-gradient(115deg, #030a19 0%, #071333 38%, #08163c 68%, #040b21 100%);
}

.noise-layer {
  position: absolute;
  inset: 0;
  opacity: 0.27;
  pointer-events: none;
  background-image:
    radial-gradient(circle, rgba(95, 177, 255, 0.8) 0 1px, transparent 1.4px),
    radial-gradient(circle, rgba(0, 191, 255, 0.45) 0 1px, transparent 1.5px);
  background-size: 118px 118px, 179px 179px;
  background-position: 22px 36px, 79px 12px;
  mask-image: radial-gradient(circle at center, #000 0 42%, transparent 78%);
}

.bg-glow {
  position: absolute;
  border-radius: 999px;
  filter: blur(110px);
  pointer-events: none;
}

.glow-left {
  width: 620px;
  height: 620px;
  left: -260px;
  top: 260px;
  background: rgba(17, 112, 255, 0.24);
}

.glow-center {
  width: 720px;
  height: 720px;
  left: 48%;
  top: 50%;
  transform: translate(-50%, -50%);
  background: rgba(0, 115, 255, 0.10);
}

.glow-right {
  width: 500px;
  height: 500px;
  right: -230px;
  bottom: 70px;
  background: rgba(39, 126, 255, 0.18);
}

.grid-line {
  position: absolute;
  left: 0;
  width: 100%;
  height: 1px;
  pointer-events: none;
  background: linear-gradient(90deg, transparent, rgba(33, 128, 255, 0.18), transparent);
}

.line-top {
  top: 0;
}

.line-bottom {
  bottom: 0;
}

.hero-wrap {
  position: relative;
  z-index: 2;
  display: grid;
  grid-template-columns: minmax(280px, 340px) minmax(480px, 1fr) minmax(380px, 480px);
  column-gap: clamp(20px, 2vw, 40px);
  align-items: center;
  width: 100%;
  height: 100%;
  padding: clamp(24px, 3vh, 40px) clamp(32px, 2.5vw, 50px) clamp(20px, 2.5vh, 32px);
}

.left-panel {
  align-self: stretch;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.brand-area {
  display: flex;
  align-items: center;
  gap: 22px;
}

.brand-logo {
  width: 84px;
  height: 84px;
  flex: 0 0 auto;
  filter: drop-shadow(0 12px 24px rgba(0, 144, 255, 0.35));
}

.brand-logo img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.brand-text h1 {
  margin: 0;
  font-size: clamp(42px, 2.85vw, 58px);
  line-height: 1;
  font-weight: 800;
  letter-spacing: 0.02em;
  color: #ffffff;
  text-shadow: 0 0 26px rgba(96, 169, 255, 0.2);
}

.brand-text p {
  margin: 12px 0 0;
  font-size: clamp(17px, 1.03vw, 21px);
  line-height: 1.35;
  color: rgba(170, 197, 235, 0.75);
  letter-spacing: 0.03em;
}

.slogan-area {
  margin-top: min(21vh, 202px);
}

.slogan-area h2 {
  margin: 0;
  font-size: clamp(31px, 2.05vw, 42px);
  line-height: 1.2;
  font-weight: 750;
  letter-spacing: 0.04em;
  color: #ffffff;
  text-shadow: 0 0 22px rgba(97, 165, 255, 0.22);
}

.feature-tags {
  display: flex;
  align-items: center;
  gap: 18px;
  margin-top: 26px;
  color: rgba(200, 219, 248, 0.72);
  font-size: clamp(17px, 1.05vw, 22px);
  letter-spacing: 0.04em;
}

.feature-tags i {
  width: 1px;
  height: 18px;
  background: rgba(125, 173, 242, 0.45);
}

.stats-row {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  column-gap: 28px;
  width: min(100%, 390px);
  margin-top: min(13vh, 118px);
}

.stat-card {
  position: relative;
  min-width: 0;
  text-align: center;
}

.stat-card::after {
  content: "";
  position: absolute;
  top: 10px;
  right: -14px;
  width: 1px;
  height: 86px;
  background: linear-gradient(180deg, transparent, rgba(52, 135, 245, 0.25), transparent);
}

.stat-card:last-child::after {
  display: none;
}

.stat-icon {
  position: relative;
  display: grid;
  place-items: center;
  width: 64px;
  height: 64px;
  margin: 0 auto 22px;
  border: 1px solid rgba(52, 130, 255, 0.28);
  border-radius: 18px;
  background:
    linear-gradient(145deg, rgba(16, 48, 106, 0.70), rgba(4, 20, 58, 0.40)),
    radial-gradient(circle at 50% 0%, rgba(53, 177, 255, 0.26), transparent 70%);
  box-shadow:
    inset 0 0 28px rgba(22, 128, 255, 0.10),
    0 18px 36px rgba(0, 24, 71, 0.28);
}

.stat-icon::before {
  content: "";
  position: absolute;
  inset: -18px;
  border-radius: 28px;
  background: radial-gradient(circle, rgba(0, 172, 255, 0.12), transparent 65%);
  z-index: -1;
}

.stat-icon svg {
  width: 31px;
  height: 31px;
  stroke: #c6e9ff;
  stroke-width: 1.85;
  stroke-linecap: round;
  stroke-linejoin: round;
  filter: drop-shadow(0 0 11px rgba(16, 183, 255, 0.55));
}

.stat-icon svg path:first-child {
  fill: rgba(14, 131, 255, 0.18);
}

.stat-card strong {
  display: block;
  margin: 0 0 8px;
  color: #ffffff;
  font-size: clamp(21px, 1.32vw, 28px);
  line-height: 1;
  font-weight: 760;
}

.stat-card span {
  display: block;
  color: rgba(169, 197, 237, 0.66);
  font-size: clamp(13px, 0.8vw, 16px);
  white-space: nowrap;
}

.brand-footer {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  margin: auto 0 16px 9px;
  color: rgba(150, 184, 228, 0.65);
  font-size: clamp(13px, 0.82vw, 16px);
  letter-spacing: 0.02em;
}

.brand-footer svg {
  width: 18px;
  height: 18px;
  stroke: #36aaff;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
  filter: drop-shadow(0 0 8px rgba(31, 158, 255, 0.55));
}

.visual-panel {
  position: relative;
  display: grid;
  place-items: center;
  width: 100%;
  min-width: 0;
  height: 100%;
  pointer-events: none;
}

.visual-halo {
  position: absolute;
  left: 50%;
  top: 50%;
  border-radius: 50%;
  transform: translate(-50%, -50%);
  pointer-events: none;
}

.halo-a {
  width: min(64vw, 850px);
  height: min(64vw, 850px);
  border: 1px solid rgba(38, 135, 255, 0.13);
  box-shadow: 0 0 80px rgba(13, 117, 255, 0.08);
}

.halo-b {
  width: min(56vw, 750px);
  height: min(56vw, 750px);
  border: 1px solid rgba(25, 171, 255, 0.10);
}

.concept-image {
  position: relative;
  z-index: 1;
  display: block;
  width: min(100%, 800px);
  max-height: calc(100vh - 150px);
  object-fit: contain;
  transform: translateX(-20px) translateY(8px);
  filter:
    drop-shadow(0 0 20px rgba(0, 179, 255, 0.14))
    drop-shadow(0 0 58px rgba(0, 96, 255, 0.18));
}

.login-card {
  position: relative;
  align-self: center;
  justify-self: end;
  width: min(100%, 580px);
  min-height: min(580px, calc(100vh - 80px));
  border: 1px solid rgba(58, 136, 255, 0.28);
  border-radius: 18px;
  overflow: hidden;
  background:
    linear-gradient(145deg, rgba(13, 37, 82, 0.76), rgba(5, 17, 48, 0.84) 46%, rgba(8, 26, 64, 0.78)),
    radial-gradient(circle at 12% 8%, rgba(67, 150, 255, 0.18), transparent 38%);
  box-shadow:
    0 0 0 1px rgba(151, 213, 255, 0.03) inset,
    0 0 42px rgba(12, 98, 255, 0.22),
    0 20px 60px rgba(0, 0, 0, 0.36);
  backdrop-filter: blur(28px);
  -webkit-backdrop-filter: blur(28px);
}

.login-card::before {
  content: "";
  position: absolute;
  inset: 0;
  border-radius: inherit;
  padding: 1px;
  background: linear-gradient(135deg, rgba(93, 173, 255, 0.62), transparent 28%, transparent 62%, rgba(34, 119, 255, 0.34));
  opacity: 0.42;
  pointer-events: none;
  mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
  mask-composite: exclude;
  -webkit-mask: linear-gradient(#000 0 0) content-box, linear-gradient(#000 0 0);
  -webkit-mask-composite: xor;
}

.card-inner-glow {
  position: absolute;
  inset: 0;
  pointer-events: none;
}

.card-inner-glow::before,
.card-inner-glow::after {
  content: "";
  position: absolute;
  border-radius: 50%;
  filter: blur(42px);
}

.card-inner-glow::before {
  width: 260px;
  height: 260px;
  left: -80px;
  top: -70px;
  background: rgba(61, 148, 255, 0.16);
}

.card-inner-glow::after {
  width: 330px;
  height: 330px;
  right: -160px;
  bottom: -160px;
  background: rgba(8, 73, 196, 0.16);
}

.login-content {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  min-height: inherit;
  padding: clamp(36px, 5vh, 48px) clamp(32px, 2.5vw, 40px) 28px;
}

.login-header h2 {
  margin: 0;
  color: rgba(246, 250, 255, 0.98);
  font-size: clamp(26px, 1.6vw, 32px);
  line-height: 1.15;
  font-weight: 800;
  letter-spacing: 0.02em;
  text-shadow: 0 0 18px rgba(100, 173, 255, 0.16);
}

.login-header p {
  margin: 8px 0 0;
  color: rgba(164, 193, 232, 0.70);
  font-size: clamp(14px, 0.85vw, 17px);
  line-height: 1.3;
}

.login-form {
  margin-top: clamp(28px, 4vh, 36px);
}

.login-error {
  margin-bottom: 12px;
  padding: 10px 14px;
  border: 1px solid rgba(255, 105, 105, 0.42);
  border-radius: 8px;
  color: #ff9b9b;
  font-size: 13px;
  text-align: center;
  background: rgba(255, 70, 70, 0.11);
  box-shadow: inset 0 0 20px rgba(255, 36, 36, 0.05);
}

.form-row {
  display: block;
  margin: 0 0 20px;
}

.form-row > span {
  display: block;
  margin: 0 0 8px;
  color: rgba(183, 211, 247, 0.82);
  font-size: clamp(14px, 0.85vw, 16px);
  font-weight: 520;
}

.input-box {
  position: relative;
  display: flex;
  align-items: center;
  height: 48px;
  border: 1px solid rgba(72, 121, 188, 0.34);
  border-radius: 8px;
  background: rgba(3, 15, 42, 0.63);
  box-shadow:
    inset 0 0 0 1px rgba(255, 255, 255, 0.014),
    0 12px 24px rgba(0, 0, 0, 0.12);
  transition: border-color 0.2s ease, box-shadow 0.2s ease, background 0.2s ease;
}

.input-box:focus-within {
  border-color: rgba(56, 160, 255, 0.72);
  background: rgba(5, 20, 54, 0.74);
  box-shadow:
    0 0 0 3px rgba(30, 125, 255, 0.12),
    0 0 30px rgba(22, 114, 255, 0.16),
    inset 0 0 26px rgba(23, 115, 255, 0.05);
}

.input-box > .el-icon {
  flex: 0 0 auto;
  width: 18px;
  height: 18px;
  margin-left: 16px;
  margin-right: 12px;
  color: rgba(111, 145, 192, 0.62);
}

.input-box input {
  width: 100%;
  min-width: 0;
  height: 100%;
  border: 0;
  outline: 0;
  color: rgba(244, 249, 255, 0.97);
  font-size: clamp(14px, 0.85vw, 16px);
  font-weight: 560;
  letter-spacing: 0.01em;
  background: transparent;
}

.input-box input::placeholder {
  color: rgba(132, 160, 203, 0.55);
  font-weight: 500;
}

.input-box input:disabled {
  cursor: not-allowed;
}

.ghost-icon {
  display: grid;
  place-items: center;
  flex: 0 0 42px;
  align-self: stretch;
  border: 0;
  outline: 0;
  color: rgba(118, 151, 199, 0.58);
  background: transparent;
  cursor: pointer;
  transition: color 0.2s ease;
}

.ghost-icon:hover {
  color: rgba(87, 183, 255, 0.92);
}

.ghost-icon .el-icon {
  width: 16px;
  height: 16px;
}

.form-options {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: -2px;
  margin-bottom: 28px;
}

.remember {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: rgba(176, 205, 241, 0.78);
  font-size: clamp(14px, 0.85vw, 16px);
  cursor: pointer;
  user-select: none;
}

.remember input {
  width: 18px;
  height: 18px;
  margin: 0;
  accent-color: #1d98ff;
  cursor: pointer;
}

.form-options a {
  color: #1fa6ff;
  font-size: clamp(14px, 0.85vw, 16px);
  text-decoration: none;
  text-shadow: 0 0 12px rgba(0, 170, 255, 0.18);
  transition: color 0.2s ease, text-shadow 0.2s ease;
}

.form-options a:hover {
  color: #67ccff;
  text-shadow: 0 0 18px rgba(36, 177, 255, 0.45);
}

.login-btn {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 50px;
  border: 0;
  border-radius: 8px;
  color: #ffffff;
  font-size: clamp(16px, 0.95vw, 18px);
  font-weight: 760;
  letter-spacing: 0.18em;
  background: linear-gradient(100deg, #20b7ff 0%, #1687f4 45%, #0a5fea 100%);
  box-shadow:
    0 14px 28px rgba(8, 102, 255, 0.28),
    inset 0 1px 0 rgba(255, 255, 255, 0.22),
    inset 0 -10px 24px rgba(5, 53, 177, 0.18);
  cursor: pointer;
  overflow: hidden;
  transition: transform 0.2s ease, filter 0.2s ease, box-shadow 0.2s ease;
}

.login-btn::before {
  content: "";
  position: absolute;
  inset: 0;
  background: linear-gradient(90deg, transparent, rgba(255, 255, 255, 0.18), transparent);
  transform: translateX(-120%);
  transition: transform 0.42s ease;
}

.login-btn:hover::before {
  transform: translateX(120%);
}

.login-btn:hover {
  transform: translateY(-1px);
  filter: brightness(1.06);
  box-shadow:
    0 16px 32px rgba(8, 102, 255, 0.36),
    inset 0 1px 0 rgba(255, 255, 255, 0.26),
    inset 0 -10px 24px rgba(5, 53, 177, 0.16);
}

.login-btn:disabled {
  cursor: not-allowed;
  opacity: 0.66;
  transform: none;
  filter: none;
}

.login-btn span {
  position: relative;
  z-index: 1;
}

.login-btn svg {
  position: absolute;
  right: 20px;
  z-index: 1;
  width: 20px;
  height: 20px;
  stroke: #fff;
  stroke-width: 1.9;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.more-login {
  margin-top: 24px;
}

.divider {
  display: flex;
  align-items: center;
  gap: 14px;
  color: rgba(136, 168, 213, 0.52);
  font-size: clamp(12px, 0.75vw, 14px);
}

.divider::before,
.divider::after {
  content: "";
  height: 1px;
  flex: 1;
  background: linear-gradient(90deg, transparent, rgba(69, 125, 198, 0.24));
}

.divider::after {
  background: linear-gradient(90deg, rgba(69, 125, 198, 0.24), transparent);
}

.social-icons {
  display: flex;
  justify-content: center;
  gap: 26px;
  margin-top: 18px;
}

.social-btn {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: 1px solid rgba(62, 124, 207, 0.25);
  border-radius: 50%;
  color: rgba(142, 176, 225, 0.72);
  background:
    radial-gradient(circle at 50% 0%, rgba(60, 141, 255, 0.18), transparent 62%),
    rgba(9, 31, 76, 0.55);
  box-shadow: inset 0 0 14px rgba(64, 145, 255, 0.08);
  cursor: pointer;
  transition: color 0.2s ease, border-color 0.2s ease, transform 0.2s ease, background 0.2s ease;
}

.social-btn svg {
  width: 18px;
  height: 18px;
  stroke: currentColor;
  stroke-width: 1.65;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.social-btn:hover {
  color: #48c8ff;
  border-color: rgba(66, 169, 255, 0.58);
  background: rgba(24, 92, 186, 0.34);
  transform: translateY(-1px);
}

.demo-info {
  margin-top: auto;
  padding-top: 24px;
  text-align: center;
  color: rgba(145, 174, 217, 0.62);
  font-size: clamp(12px, 0.75vw, 14px);
  line-height: 1.8;
}

.demo-info p {
  margin: 0;
}

.demo-info span {
  color: rgba(172, 199, 237, 0.76);
  font-weight: 560;
}

.ai-float {
  position: fixed;
  z-index: 8;
  right: 28px;
  top: 50%;
  display: grid;
  place-items: center;
  width: 58px;
  height: 58px;
  border: 2px solid rgba(255, 255, 255, 0.88);
  border-radius: 50%;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.98), rgba(230, 244, 255, 0.92));
  box-shadow:
    0 12px 36px rgba(0, 72, 186, 0.32),
    0 0 0 5px rgba(36, 147, 255, 0.09);
  transform: translateY(-50%);
  cursor: pointer;
}

.face {
  position: relative;
  display: block;
  width: 38px;
  height: 34px;
  border-radius: 14px;
  background: linear-gradient(180deg, #3ad6ff, #0a77ed);
  box-shadow: inset 0 3px 6px rgba(255, 255, 255, 0.36);
}

.face::before,
.face::after {
  content: "";
  position: absolute;
  top: 13px;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #061742;
}

.face::before {
  left: 10px;
}

.face::after {
  right: 10px;
}

.face i {
  position: absolute;
  left: 50%;
  bottom: 8px;
  width: 16px;
  height: 7px;
  border: 2px solid #071947;
  border-top: 0;
  border-radius: 0 0 12px 12px;
  transform: translateX(-50%);
}

@media (max-width: 1500px) {
  .login-page {
    min-width: 0;
  }

  .hero-wrap {
    grid-template-columns: minmax(280px, 320px) minmax(400px, 1fr) minmax(360px, 400px);
    padding-inline: 32px;
  }

  .brand-logo {
    width: 50px;
    height: 50px;
  }

  .stats-row {
    column-gap: 14px;
  }

  .stat-card::after {
    right: -7px;
  }

  .login-content {
    padding-inline: 28px;
  }
}

@media (max-width: 1180px) {
  .login-page {
    min-height: 100vh;
    height: auto;
    overflow-y: auto;
  }

  .hero-wrap {
    display: flex;
    justify-content: center;
    min-height: 100vh;
    padding: 50px 20px;
  }

  .left-panel,
  .visual-panel {
    display: none;
  }

  .login-card {
    width: min(100%, 440px);
    min-height: auto;
    justify-self: center;
  }

  .login-content {
    min-height: 0;
    padding: 36px 28px 24px;
  }

  .demo-info {
    margin-top: 20px;
    padding-top: 0;
  }

  .ai-float {
    right: 16px;
  }
}

@media (max-width: 560px) {
  .hero-wrap {
    padding: 32px 14px;
  }

  .login-card {
    border-radius: 14px;
  }

  .login-content {
    padding: 28px 18px 20px;
  }

  .login-form {
    margin-top: 24px;
  }

  .input-box {
    height: 42px;
  }

  .login-btn {
    height: 44px;
  }

  .social-icons {
    gap: 18px;
  }

  .ai-float {
    width: 44px;
    height: 44px;
    right: 10px;
  }
}
</style>
