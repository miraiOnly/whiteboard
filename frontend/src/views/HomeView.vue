<template>
  <div class="home-page">
    <header class="topbar">
      <div class="brand">
        <span class="brand-logo">🧠</span>
        <span class="brand-name">AI 协作白板</span>
      </div>
      <div class="topbar-right">
        <span class="user-chip">{{ auth.user?.username || '…' }}</span>
        <button class="btn btn-sm btn-ghost" @click="doLogout">退出登录</button>
      </div>
    </header>

    <main class="main">
      <div class="page-head">
        <div>
          <h1>我的白板</h1>
          <p class="text-muted">创建、编辑、分享你的白板，支持多人实时协作与 AI 辅助</p>
        </div>
        <button class="btn btn-primary btn-lg" :disabled="creating" @click="createBoard">
          {{ creating ? '创建中…' : '+ 新建白板' }}
        </button>
      </div>

      <div v-if="loading" class="empty"><span class="spinner"></span> 加载中…</div>
      <div v-else-if="boards.length === 0" class="empty card empty-card">
        <div class="empty-emoji">🎨</div>
        <div>还没有白板，点击右上角“新建白板”开始创作吧</div>
      </div>
      <div v-else class="board-grid">
        <div v-for="b in boards" :key="b.boardId" class="board-card card">
          <div class="board-preview" @click="openBoard(b)">
            <span class="preview-icon">📋</span>
          </div>
          <div class="board-body">
            <div class="board-head">
              <div class="board-title" :title="b.title">{{ b.title }}</div>
              <span class="badge" :class="roleBadge(b.role)">{{ roleLabel(b.role) }}</span>
            </div>
            <div class="board-meta">最近更新：{{ b.updatedAt || '—' }}</div>
            <div class="board-actions">
              <button class="btn btn-sm btn-primary" @click="openBoard(b)">打开</button>
              <button v-if="b.role === 'owner'" class="btn btn-sm btn-ghost" @click="openRename(b)">重命名</button>
              <button v-if="b.role === 'owner'" class="btn btn-sm btn-ghost" @click="openShare(b)">分享</button>
              <button v-if="b.role === 'owner'" class="btn btn-sm btn-ghost" @click="openMembers(b)">成员</button>
              <button v-if="b.role === 'owner'" class="btn btn-sm btn-danger" @click="removeBoard(b)">删除</button>
            </div>
          </div>
        </div>
      </div>
    </main>

    <ShareDialog :open="shareBoard !== null" :board-id="shareBoard?.boardId" @close="shareBoard = null" />
    <MembersDialog :open="memberBoard !== null" :board-id="memberBoard?.boardId" @close="memberBoard = null" />

    <div v-if="renameBoard" class="modal-mask" @click.self="renameBoard = null">
      <div class="modal" style="max-width: 420px">
        <div class="modal-header">
          <span>重命名白板</span>
          <button class="modal-close" @click="renameBoard = null">×</button>
        </div>
        <div class="modal-body">
          <input v-model.trim="renameTitle" class="input" maxlength="100" @keyup.enter="doRename" />
        </div>
        <div class="modal-footer">
          <button class="btn btn-ghost" @click="renameBoard = null">取消</button>
          <button class="btn btn-primary" :disabled="!renameTitle" @click="doRename">保存</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api/http'
import { auth, loadMe, logout } from '../stores/auth'
import { toastSuccess, toastError } from '../composables/useToast'
import ShareDialog from '../components/ShareDialog.vue'
import MembersDialog from '../components/MembersDialog.vue'

const router = useRouter()
const boards = ref([])
const loading = ref(true)
const creating = ref(false)
const shareBoard = ref(null)
const memberBoard = ref(null)
const renameBoard = ref(null)
const renameTitle = ref('')

let unauthorizedHandler = null

const load = async () => {
  loading.value = true
  try {
    boards.value = await api('/boards')
  } catch (e) {
    if (e.code !== 401) toastError(e.message || '加载白板列表失败')
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadMe()
  load()
  unauthorizedHandler = () => router.replace({ name: 'Login' })
  window.addEventListener('wb:unauthorized', unauthorizedHandler)
})

onUnmounted(() => {
  if (unauthorizedHandler) window.removeEventListener('wb:unauthorized', unauthorizedHandler)
})

const createBoard = async () => {
  creating.value = true
  try {
    const board = await api('/boards', { method: 'POST', body: { title: '未命名白板' } })
    toastSuccess('白板已创建')
    router.push({ name: 'Editor', params: { boardId: board.boardId } })
  } catch (e) {
    toastError(e.message || '创建白板失败')
  } finally {
    creating.value = false
  }
}

const openBoard = (b) => router.push({ name: 'Editor', params: { boardId: b.boardId } })

const openShare = (b) => {
  shareBoard.value = b
}
const openMembers = (b) => {
  memberBoard.value = b
}

const openRename = (b) => {
  renameBoard.value = b
  renameTitle.value = b.title
}

const doRename = async () => {
  if (!renameBoard.value || !renameTitle.value) return
  try {
    await api(`/boards/${renameBoard.value.boardId}`, {
      method: 'PUT',
      body: { title: renameTitle.value },
    })
    renameBoard.value.title = renameTitle.value
    toastSuccess('重命名成功')
    renameBoard.value = null
  } catch (e) {
    toastError(e.message || '重命名失败')
  }
}

const removeBoard = async (b) => {
  if (!confirm(`确定删除白板“${b.title}”吗？删除后不可恢复！`)) return
  try {
    await api(`/boards/${b.boardId}`, { method: 'DELETE' })
    boards.value = boards.value.filter((x) => x.boardId !== b.boardId)
    toastSuccess('白板已删除')
  } catch (e) {
    toastError(e.message || '删除失败')
  }
}

const doLogout = async () => {
  await logout()
  router.replace({ name: 'Login' })
}

const roleLabel = (role) => ({ owner: '所有者', editor: '编辑者', viewer: '查看者' })[role] || role
const roleBadge = (role) => ({ owner: 'badge-owner', editor: 'badge-editor', viewer: 'badge-viewer' })[role] || ''
</script>

<style scoped>
.home-page {
  min-height: 100vh;
}

.topbar {
  height: 58px;
  background: #fff;
  border-bottom: 1px solid var(--wb-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 28px;
  position: sticky;
  top: 0;
  z-index: 10;
}

.brand {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  font-size: 17px;
}

.brand-logo {
  font-size: 22px;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.user-chip {
  font-size: 13px;
  color: var(--wb-text);
  background: #f0f5fa;
  border-radius: 14px;
  padding: 5px 12px;
}

.main {
  max-width: 1180px;
  margin: 0 auto;
  padding: 30px 24px 60px;
}

.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 22px;
}

.page-head h1 {
  margin: 0 0 6px;
  font-size: 24px;
}

.page-head p {
  margin: 0;
}

.btn-lg {
  padding: 12px 22px;
  font-size: 15px;
}

.empty-card {
  padding: 60px;
}

.empty-emoji {
  font-size: 42px;
  margin-bottom: 10px;
}

.board-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(270px, 1fr));
  gap: 18px;
}

.board-card {
  overflow: hidden;
  display: flex;
  flex-direction: column;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.board-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 8px 22px rgba(0, 0, 0, 0.09);
}

.board-preview {
  height: 108px;
  background: linear-gradient(135deg, #eff6fc, #f6fbf8);
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  border-bottom: 1px solid #eef1f5;
}

.preview-icon {
  font-size: 36px;
  opacity: 0.85;
}

.board-body {
  padding: 14px 16px 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.board-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.board-title {
  font-size: 15px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.board-meta {
  font-size: 12px;
  color: var(--wb-text-light);
}

.board-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 2px;
}
</style>
