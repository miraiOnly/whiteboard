<template>
  <div v-if="open" class="modal-mask" @click.self="close">
    <div class="modal">
      <div class="modal-header">
        <span>分享与权限</span>
        <button class="modal-close" @click="close">×</button>
      </div>
      <div class="modal-body">
        <div class="create-row">
          <select v-model="newRole" class="select">
            <option value="viewer">查看者（只读）</option>
            <option value="editor">编辑者（可编辑）</option>
          </select>
          <select v-model="expiresInDays" class="select">
            <option :value="null">永久有效</option>
            <option :value="1">1 天</option>
            <option :value="7">7 天</option>
            <option :value="30">30 天</option>
          </select>
          <button class="btn btn-primary" :disabled="creating" @click="create">
            {{ creating ? '生成中…' : '生成链接' }}
          </button>
        </div>
        <p class="hint">通过分享链接访问时，未登录用户只能查看；登录用户获得链接对应的查看/编辑权限。</p>

        <div v-if="loading" class="empty">加载中…</div>
        <div v-else-if="shares.length === 0" class="empty">还没有分享链接</div>
        <div v-else class="share-list">
          <div v-for="s in shares" :key="s.shareId" class="share-item" :class="{ revoked: s.revoked || s.expired }">
            <div class="share-info">
              <span class="badge" :class="s.role === 'editor' ? 'badge-editor' : 'badge-viewer'">
                {{ s.role === 'editor' ? '可编辑' : '只读' }}
              </span>
              <span v-if="s.revoked" class="badge" style="background: #fdecea; color: #c0392b">已撤销</span>
              <span v-else-if="s.expired" class="badge" style="background: #fdecea; color: #c0392b">已过期</span>
              <div class="share-url">{{ fullUrl(s) }}</div>
              <div class="text-muted">创建于 {{ s.createdAt }} · {{ s.expiresAt ? '有效期至 ' + s.expiresAt : '永久有效' }}</div>
            </div>
            <div class="share-actions">
              <button v-if="!s.revoked && !s.expired" class="btn btn-sm btn-ghost" @click="copy(s)">复制链接</button>
              <button v-if="!s.revoked" class="btn btn-sm btn-danger" @click="revoke(s)">撤销</button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'
import { api } from '../api/http'
import { toastSuccess, toastError } from '../composables/useToast'

const props = defineProps({
  open: Boolean,
  boardId: String,
})
const emit = defineEmits(['close'])

const shares = ref([])
const loading = ref(false)
const creating = ref(false)
const newRole = ref('viewer')
const expiresInDays = ref(null)

const load = async () => {
  if (!props.boardId) return
  loading.value = true
  try {
    shares.value = await api(`/boards/${props.boardId}/shares`)
  } catch (e) {
    toastError(e.message || '加载分享链接失败')
  } finally {
    loading.value = false
  }
}

watch(
  () => props.open,
  (v) => {
    if (v) load()
  },
)

const create = async () => {
  creating.value = true
  try {
    const info = await api(`/boards/${props.boardId}/shares`, {
      method: 'POST',
      body: { role: newRole.value, expiresInDays: expiresInDays.value || null },
    })
    shares.value.unshift(info)
    toastSuccess('分享链接已生成')
  } catch (e) {
    toastError(e.message || '生成分享链接失败')
  } finally {
    creating.value = false
  }
}

const revoke = async (s) => {
  if (!confirm('确定撤销这个分享链接吗？撤销后访问链接将失效。')) return
  try {
    await api(`/boards/${props.boardId}/shares/${s.shareId}`, { method: 'DELETE' })
    s.revoked = true
    toastSuccess('已撤销分享链接')
  } catch (e) {
    toastError(e.message || '撤销失败')
  }
}

const fullUrl = (s) => `${window.location.origin}${s.url}`

const copy = async (s) => {
  const url = fullUrl(s)
  try {
    await navigator.clipboard.writeText(url)
    toastSuccess('链接已复制到剪贴板')
  } catch (e) {
    // 兼容不支持 clipboard API 的环境
    const input = document.createElement('input')
    input.value = url
    document.body.appendChild(input)
    input.select()
    document.execCommand('copy')
    document.body.removeChild(input)
    toastSuccess('链接已复制')
  }
}

const close = () => emit('close')
</script>

<style scoped>
.create-row {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}

.create-row .select {
  flex: 1;
}

.hint {
  font-size: 12px;
  color: var(--wb-text-light);
  margin: 0 0 14px;
}

.share-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.share-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--wb-border);
  border-radius: 8px;
  background: #fafcfe;
}

.share-item.revoked {
  opacity: 0.65;
}

.share-info {
  flex: 1;
  min-width: 0;
}

.share-url {
  font-size: 12px;
  color: var(--wb-primary);
  word-break: break-all;
  margin: 6px 0 2px;
}

.share-actions {
  display: flex;
  gap: 6px;
  flex-shrink: 0;
}
</style>
