// 统一 HTTP 请求封装：自动附带 JWT、解包 {code,message,data}、统一错误处理
const TOKEN_KEY = 'wb_token'

export class ApiError extends Error {
  constructor(code, message) {
    super(message)
    this.code = code
  }
}

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setToken(token) {
  if (token) localStorage.setItem(TOKEN_KEY, token)
  else localStorage.removeItem(TOKEN_KEY)
}

export function clearToken() {
  localStorage.removeItem(TOKEN_KEY)
}

/**
 * @param {string} path 以 / 开头，去掉 /api 前缀（例如 /boards）
 */
export async function api(path, { method = 'GET', body, auth = true, signal } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const token = getToken()
  if (auth && token) headers.Authorization = `Bearer ${token}`

  let res
  try {
    res = await fetch(`/api${path}`, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal,
    })
  } catch (e) {
    if (e && e.name === 'AbortError') throw e
    throw new ApiError(0, '网络连接失败，请检查后端服务是否启动')
  }

  let payload = null
  try {
    payload = await res.json()
  } catch (e) {
    // 非 JSON 响应
  }

  if (res.status === 401) {
    clearToken()
    window.dispatchEvent(new CustomEvent('wb:unauthorized'))
  }

  if (!res.ok || (payload && typeof payload.code === 'number' && payload.code !== 0)) {
    const code = payload?.code ?? res.status
    const message = payload?.message || `请求失败（${res.status}）`
    throw new ApiError(code, message)
  }

  if (payload && typeof payload === 'object' && 'code' in payload && 'data' in payload) {
    return payload.data
  }
  return payload
}
