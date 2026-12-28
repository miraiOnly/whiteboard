<template>
  <div class="auth-page">
    <div class="auth-card card">
      <div class="auth-brand">
        <div class="brand-logo">🧠</div>
        <h1>注册账号</h1>
        <p>创建账号后即可拥有个人白板空间</p>
      </div>
      <form @submit.prevent="submit">
        <div class="field">
          <label>用户名</label>
          <input v-model.trim="username" class="input" placeholder="2-20 位字母/数字/下划线/中文" autocomplete="username" />
        </div>
        <div class="field">
          <label>邮箱（可选）</label>
          <input v-model.trim="email" type="email" class="input" placeholder="name@example.com" autocomplete="email" />
        </div>
        <div class="field">
          <label>密码</label>
          <input v-model="password" type="password" class="input" placeholder="至少 6 位" autocomplete="new-password" />
        </div>
        <div class="field">
          <label>确认密码</label>
          <input v-model="confirm" type="password" class="input" placeholder="再次输入密码" autocomplete="new-password" />
        </div>
        <div v-if="error" class="auth-error">{{ error }}</div>
        <button class="btn btn-primary btn-block" :disabled="loading">
          <span v-if="loading" class="spinner"></span>
          {{ loading ? '注册中…' : '注册并登录' }}
        </button>
      </form>
      <div class="auth-footer">
        已有账号？<router-link to="/login">去登录</router-link>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { register } from '../stores/auth'
import { toastSuccess } from '../composables/useToast'

const router = useRouter()
const username = ref('')
const email = ref('')
const password = ref('')
const confirm = ref('')
const loading = ref(false)
const error = ref('')

const submit = async () => {
  error.value = ''
  if (!username.value || !password.value) {
    error.value = '请填写用户名和密码'
    return
  }
  if (password.value.length < 6) {
    error.value = '密码长度至少 6 位'
    return
  }
  if (password.value !== confirm.value) {
    error.value = '两次输入的密码不一致'
    return
  }
  loading.value = true
  try {
    const user = await register(username.value, password.value, email.value)
    toastSuccess(`注册成功，欢迎 ${user.username}`)
    router.replace('/')
  } catch (e) {
    error.value = e.message || '注册失败'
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
