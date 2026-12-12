<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'

const router = useRouter()
const auth = useAuthStore()

const activeTab = ref<'login' | 'register'>('login')
const submitting = ref<'login' | 'register' | ''>('')

const loginEmail = ref('')
const loginPassword = ref('')
const registerEmail = ref('')
const registerNickname = ref('')
const registerPassword = ref('')

function switchTab(tab: 'login' | 'register') {
  activeTab.value = tab
  auth.clearMessage()
}

async function handleLogin() {
  submitting.value = 'login'
  try {
    const ok = await auth.login(loginEmail.value.trim(), loginPassword.value)
    if (ok) {
      router.push('/projects')
    }
  } finally {
    submitting.value = ''
  }
}

async function handleRegister() {
  submitting.value = 'register'
  try {
    const ok = await auth.register(
      registerEmail.value.trim(),
      registerNickname.value.trim(),
      registerPassword.value,
    )
    if (ok) {
      router.push('/projects')
    }
  } finally {
    submitting.value = ''
  }
}
</script>

<template>
  <div class="page">
    <div class="shell">
      <header class="brand">
        <h1>FloorPlan Studio</h1>
        <p>电脑端 · 登录 / 注册</p>
      </header>

      <main class="card">
        <nav class="tabs" aria-label="登录或注册">
            <button
              class="tab"
              :class="{ active: activeTab === 'login' }"
              type="button"
              @click="switchTab('login')"
            >
              登录
            </button>
            <button
              class="tab"
              :class="{ active: activeTab === 'register' }"
              type="button"
              @click="switchTab('register')"
            >
              注册
            </button>
          </nav>

          <form v-if="activeTab === 'login'" class="panel" @submit.prevent="handleLogin">
            <label for="loginEmail">邮箱</label>
            <input
              id="loginEmail"
              v-model="loginEmail"
              type="email"
              autocomplete="username"
              placeholder="you@example.com"
              required
            />

            <label for="loginPassword">密码</label>
            <input
              id="loginPassword"
              v-model="loginPassword"
              type="password"
              autocomplete="current-password"
              placeholder="至少 8 位"
              required
            />

            <button class="primary" type="submit" :disabled="submitting === 'login'">
              {{ submitting === 'login' ? '登录中...' : '登录' }}
            </button>
          </form>

          <form v-else class="panel" @submit.prevent="handleRegister">
            <label for="registerEmail">邮箱</label>
            <input
              id="registerEmail"
              v-model="registerEmail"
              type="email"
              autocomplete="username"
              placeholder="you@example.com"
              required
            />

            <label for="registerNickname">昵称</label>
            <input
              id="registerNickname"
              v-model="registerNickname"
              type="text"
              autocomplete="nickname"
              placeholder="怎么称呼你"
              maxlength="32"
              required
            />

            <label for="registerPassword">密码</label>
            <input
              id="registerPassword"
              v-model="registerPassword"
              type="password"
              autocomplete="new-password"
              placeholder="8-64 位"
              minlength="8"
              maxlength="64"
              required
            />

            <button class="primary" type="submit" :disabled="submitting === 'register'">
              {{ submitting === 'register' ? '注册中...' : '注册并登录' }}
            </button>
          </form>

        <p v-if="auth.message" class="message" :class="auth.messageType">
          {{ auth.message }}
        </p>
      </main>
    </div>
  </div>
</template>

<style scoped>
.page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.shell {
  width: 100%;
  max-width: 460px;
}

.brand {
  color: #e2e8f0;
  text-align: center;
  margin-bottom: 18px;
}

.brand h1 {
  margin: 0;
  font-size: 24px;
  letter-spacing: 0.5px;
}

.brand p {
  margin: 8px 0 0;
  color: #94a3b8;
  font-size: 13px;
}

.card {
  background: var(--card);
  border-radius: 18px;
  box-shadow: 0 24px 60px rgba(2, 6, 23, 0.35);
  padding: 26px;
}

.tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  background: var(--soft);
  border: 1px solid var(--line);
  border-radius: 12px;
  padding: 4px;
  margin-bottom: 22px;
}

.tab {
  border: 0;
  background: transparent;
  padding: 10px;
  border-radius: 9px;
  font-size: 14px;
  font-weight: 600;
  color: var(--muted);
  cursor: pointer;
}

.tab.active {
  background: #fff;
  color: var(--primary);
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.08);
}

label {
  display: block;
  font-size: 13px;
  font-weight: 600;
  margin: 14px 0 6px;
}

input {
  width: 100%;
  border: 1px solid var(--line);
  border-radius: 10px;
  padding: 11px 12px;
  font-size: 14px;
  outline: none;
  transition: border-color 0.15s, box-shadow 0.15s;
}

input:focus {
  border-color: var(--primary);
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.15);
}

button.primary {
  width: 100%;
  margin-top: 20px;
  border: 0;
  border-radius: 10px;
  padding: 12px;
  font-size: 15px;
  font-weight: 700;
  color: #fff;
  background: var(--primary);
  cursor: pointer;
  transition: background 0.15s;
}

button.primary:hover {
  background: var(--primary-hover);
}

button.primary:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.message {
  margin: 14px 0 0;
  min-height: 20px;
  font-size: 13px;
  line-height: 1.5;
}

.message.success {
  color: var(--success);
}

.message.error {
  color: var(--error);
}
</style>
