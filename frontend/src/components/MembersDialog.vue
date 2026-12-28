<template>
  <div v-if="open" class="modal-mask" @click.self="close">
    <div class="modal">
      <div class="modal-header">
        <span>成员管理</span>
        <button class="modal-close" @click="close">×</button>
      </div>
      <div class="modal-body">
        <div class="add-row">
          <input v-model.trim="username" class="input" placeholder="输入已注册用户名" @keyup.enter="add" />
          <select v-model="role" class="select role-select">
            <option value="editor">编辑者</option>
            <option value="viewer">查看者</option>
          </select>
          <button class="btn btn-primary" :disabled="adding" @click="add">
            {{ adding ? '添加中…' : '添加' }}
          </button>
        </div>
        <p class="hint">生成分享链接并设置“可编辑”，也可以让其他登录用户直接编辑。成员可被随时移除。</p>

        <div v-if="loading" class="empty">加载中…</div>
        <div v-else-if="members.length === 0" class="empty">暂无成员</div>
        <div v-else class="member-list">
          <div v-for="m in members" :key="m.userId" class="member-item">
            <div class="member-avatar">{{ (m.username || '?').slice(0, 1).toUpperCase() }}</div>
            <div class="member-info">
              <div class="member-name">{{ m.username }}</div>
              <div class="text-muted">{{ m.createdAt || '所有者' }}</div>
            </div>
            <select
              v-if="m.role !== 'owner'"
              class="select role-select"
              :value="m.role"
              @change="changeRole(m, $event.target.value)"
            >
              <option value="editor">编辑者</option>
              <option value="viewer">查看者</option>
            </select>
            <span v-else class="badge badge-owner">所有者</span>
            <button v-if="m.role !== 'owner'" class="btn btn-sm btn-danger" @click="remove(m)">移除</button>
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

const members = ref([])
const loading = ref(false)
const adding = ref(false)
const username = ref('')
const role = ref('editor')

const load = async () => {
  if (!props.boardId) return
  loading.value = true
  try {
    members.value = await api(`/boards/${props.boardId}/members`)
  } catch (e) {
    toastError(e.message || '加载成员失败')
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

const add = async () => {
  if (!username.value) return
  adding.value = true
  try {
    const info = await api(`/boards/${props.boardId}/members`, {
      method: 'PUT',
      body: { username: username.value, role: role.value },
    })
    const existing = members.value.find((m) => m.userId === info.userId)
    if (existing) existing.role = info.role
    else members.value.push(info)
    toastSuccess(`已添加 ${info.username}（${info.role === 'editor' ? '编辑者' : '查看者'}）`)
    username.value = ''
  } catch (e) {
    toastError(e.message || '添加成员失败')
  } finally {
    adding.value = false
  }
}

const changeRole = async (m, newRole) => {
  try {
    await api(`/boards/${props.boardId}/members`, {
      method: 'PUT',
      body: { username: m.username, role: newRole },
    })
    m.role = newRole
    toastSuccess(`${m.username} 的角色已更新`)
  } catch (e) {
    toastError(e.message || '修改角色失败')
    load()
  }
}

const remove = async (m) => {
  if (!confirm(`确定移除成员 ${m.username} 吗？`)) return
  try {
    await api(`/boards/${props.boardId}/members/${m.userId}`, { method: 'DELETE' })
    members.value = members.value.filter((x) => x.userId !== m.userId)
    toastSuccess('已移除成员')
  } catch (e) {
    toastError(e.message || '移除失败')
  }
}

const close = () => emit('close')
</script>

<style scoped>
.add-row {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}

.add-row .input {
  flex: 1;
}

.role-select {
  width: 110px;
  flex: none;
}

.hint {
  font-size: 12px;
  color: var(--wb-text-light);
  margin: 0 0 14px;
}

.member-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.member-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--wb-border);
  border-radius: 8px;
  background: #fafcfe;
}

.member-avatar {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: #d6eaf8;
  color: #2471a3;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
  flex-shrink: 0;
}

.member-info {
  flex: 1;
  min-width: 0;
}

.member-name {
  font-size: 14px;
  font-weight: 500;
}
</style>
