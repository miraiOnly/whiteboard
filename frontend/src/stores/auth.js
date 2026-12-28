// 轻量认证状态管理（不引入 Pinia）
import { reactive } from 'vue'
import { api, getToken, setToken, clearToken } from '../api/http'

export const auth = reactive({
  token: getToken(),
  user: null,
  loaded: false,
})

export async function loadMe() {
  if (!auth.token) {
    auth.loaded = true
    return null
  }
  try {
    const data = await api('/auth/me')
    auth.user = data
    return data
  } catch (e) {
    if (e.code === 401) {
      clearToken()
      auth.token = ''
      auth.user = null
    }
    return null
  } finally {
    auth.loaded = true
  }
}

export async function login(username, password) {
  const data = await api('/auth/login', {
    method: 'POST',
    body: { username, password },
    auth: false,
  })
  setToken(data.token)
  auth.token = data.token
  auth.user = data.user
  auth.loaded = true
  return data.user
}

export async function register(username, password, email) {
  const data = await api('/auth/register', {
    method: 'POST',
    body: { username, password, email: email || undefined },
    auth: false,
  })
  setToken(data.token)
  auth.token = data.token
  auth.user = data.user
  auth.loaded = true
  return data.user
}

export async function logout() {
  try {
    await api('/auth/logout', { method: 'POST' })
  } catch (e) {
    /* 忽略登出接口错误，本地状态始终清理 */
  }
  clearToken()
  auth.token = ''
  auth.user = null
}

export function isLoggedIn() {
  return !!getToken()
}
