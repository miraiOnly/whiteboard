<template>
  <div class="auth-page">
    <div class="auth-card card">
      <div class="auth-brand">
        <div class="brand-logo">🧠</div>
        <h1>AI 协作白板</h1>
        <p>登录后创建你的白板，与团队实时协作</p>
      </div>
      <form @submit.prevent="submit">
        <div class="field">
          <label>用户名</label>
          <input v-model.trim="username" class="input" placeholder="2-20 位字母/数字/中文" autocomplete="username" />
        </div>
        <div class="field">
          <label>密码</label>
          <input v-model="password" type="password" class="input" placeholder="请输入密码" autocomplete="current-password" />
        </div>
        <div v-if="error" class="auth-error">{{ error }}</div>
        <button class="btn btn-primary btn-block" :disabled="loading">
          <span v-if="loading" class="spinner"></span>
          {{ loading ? '登录中…' : '登录' }}
        </button>
      </form>
      <div class="auth-footer">
        还没有账号？<router-link to="/register">立即注册</router-link>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { login } from '../stores/auth'
import { toastSuccess } from '../composables/useToast'

const route = useRoute()
const router = useRouter()
const username = ref('')
const password = ref('')
const loading = ref(false)
const error = ref('')

const submit = async () => {
  error.value = ''
  if (!username.value || !password.value) {
    error.value = '请输入用户名和密码'
    return
  }
  loading.value = true
  try {
    const user = await login(username.value, password.value)
    toastSuccess(`欢迎回来，${user.username}`)
    const redirect = route.query.redirect
    router.replace(typeof redirect === 'string' && redirect.startsWith('/') ? redirect : '/')
  } catch (e) {
    error.value = e.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.auth-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: linear-gradient(135deg, #eaf3fb 0%, #f7f9fc 60%, #eef7f2 100%);
}

.auth-card {
  width: 100%;
  max-width: 400px;
  padding: 34px 32px 26px;
}

.auth-brand {
  text-align: center;
  margin-bottom: 24px;
}

.brand-logo {
  font-size: 40px;
  margin-bottom: 6px;
}

.auth-brand h1 {
  margin: 0 0 6px;
  font-size: 22px;
  color: var(--wb-text);
}

.auth-brand p {
  margin: 0;
  font-size: 13px;
  color: var(--wb-text-light);
}

.auth-error {
  color: var(--wb-red);
  background: #fdecea;
  border-radius: 6px;
  padding: 9px 12px;
  font-size: 13px;
  margin-bottom: 12px;
}

.auth-footer {
  text-align: center;
  margin-top: 18px;
  font-size: 13px;
  color: var(--wb-text-light);
}
</style>
