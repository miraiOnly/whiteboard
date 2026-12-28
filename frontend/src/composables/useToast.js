// 全局轻量提示（toast），替代 alert
import { reactive } from 'vue'

export const toasts = reactive([])
let seq = 0

export function toast(message, type = 'info', duration = 2800) {
  const id = ++seq
  toasts.push({ id, message, type })
  setTimeout(() => {
    const idx = toasts.findIndex((t) => t.id === id)
    if (idx >= 0) toasts.splice(idx, 1)
  }, duration)
  return id
}

export const toastSuccess = (m) => toast(m, 'success')
export const toastError = (m) => toast(m, 'error', 4000)
export const toastInfo = (m) => toast(m, 'info')
