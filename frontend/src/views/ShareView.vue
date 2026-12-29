<template>
  <div class="share-page">
    <header class="share-topbar">
      <div class="top-left">
        <span class="brand-logo">🧠</span>
        <span class="share-title">{{ boardTitle || '共享白板' }}</span>
        <span class="badge" :class="roleBadge">{{ roleLabel(role) }}</span>
        <span v-if="ownerName" class="text-muted">所有者：{{ ownerName }}</span>
      </div>
      <div class="top-right">
        <span class="conn" :class="connStatus">
          <i class="conn-dot"></i>{{ connLabel }}
        </span>
        <div class="members" v-if="presence.length">
          <span
            v-for="(m, i) in presence.slice(0, 6)"
            :key="i"
            class="avatar"
            :title="`${m.username} · ${roleLabel(m.role)}`"
            :style="{ background: colorFor(m.username) }"
          >{{ (m.username || '?').slice(0, 1).toUpperCase() }}</span>
        </div>
        <button v-if="loggedIn" class="btn btn-sm btn-ghost" @click="goHome">回到我的白板</button>
        <router-link v-else class="btn btn-sm btn-primary" :to="{ name: 'Login', query: { redirect: $route.fullPath } }">登录以获得编辑权限</router-link>
      </div>
    </header>

    <div class="share-body" v-if="!error">
      <div class="canvas-area">
        <div class="toolbar" v-if="canEdit">
          <button v-for="t in tools" :key="t.key" class="tool-btn" :class="{ active: currentTool === t.key }" @click="setTool(t.key)">
            {{ t.label }}
          </button>
          <div class="style-controls">
            <label>颜色</label>
            <input type="color" :value="currentColor" class="color-picker" @input="onColorInput" />
            <label>粗细</label>
            <input type="number" class="stroke-width" :value="currentStrokeWidth" min="1" max="50" @input="onWidthInput" />
            <label class="dash-label"><input type="checkbox" :checked="isDashed" @change="onDashedChange" /> 虚线</label>
          </div>
          <div class="toolbar-spacer"></div>
          <button class="tool-btn" :disabled="!canUndo()" @click="undo">撤销</button>
          <button class="tool-btn" :disabled="!canRedo()" @click="redo">重做</button>
          <button class="tool-btn danger" @click="deleteActiveElement">删除选中</button>
          <span class="save-state" :class="saveState">{{ saveStateText }}</span>
          <button class="btn btn-sm btn-success" :disabled="saving" @click="saveNow().catch(() => {})">保存</button>
          <button class="btn btn-sm" :class="{ 'btn-primary': showAI }" @click="showAI = !showAI">✨ AI 助手</button>
        </div>
        <div v-else class="readonly-banner">
          只读模式：你可以实时查看白板的更新。{{ loggedIn ? '' : '登录后若分享链接允许编辑，即可一起编辑。' }}
        </div>

        <div class="canvas-wrap">
          <div class="canvas-host" ref="canvasHost"></div>
          <div
            v-for="c in remoteCursors"
            :key="c.userId"
            class="remote-cursor"
            :style="{ left: c.leftPct + '%', top: c.topPct + '%' }"
          >
            <span class="cursor-dot" :style="{ background: c.color }"></span>
            <span class="cursor-name" :style="{ background: c.color }">{{ c.username }}</span>
          </div>
          <div v-if="loading" class="overlay"><span class="spinner"></span> 加载共享白板…</div>
          <div v-if="syncingOverlay" class="overlay"><span class="spinner"></span> 正在同步…</div>
        </div>
      </div>

      <AIPanel
        v-if="showAI && loggedIn"
        :board-id="boardId"
        :share-id="shareId"
        :can-edit="canEdit"
        :ensure-saved="ensureSaved"
        :get-object-text="getObjectText"
        @close="showAI = false"
        @apply-mindmap="onApplyMindmap"
        @apply-generated="onApplyGenerated"
        @refreshed="reloadFromServer"
      />
    </div>

    <div v-if="error" class="share-error">
      <div class="error-card card">
        <div class="error-emoji">🔗</div>
        <h3>{{ error }}</h3>
        <p class="text-muted">分享链接可能已被撤销、过期或不存在。</p>
        <router-link to="/" class="btn btn-primary">返回首页</router-link>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, getToken } from '../api/http'
import { CollabClient } from '../api/ws'
import { useEditorCanvas } from '../composables/useEditorCanvas'
import { toastError, toastSuccess, toastInfo } from '../composables/useToast'
import AIPanel from '../components/AIPanel.vue'

const route = useRoute()
const router = useRouter()
const shareId = route.params.shareId

const boardId = ref('')
const boardTitle = ref('')
const role = ref('viewer')
const ownerName = ref('')
const loading = ref(true)
const error = ref('')
const loggedIn = computed(() => !!getToken())
const showAI = ref(false)
const presence = ref([])
const connStatus = ref('connecting')
const remoteCursors = ref([])
const saving = ref(false)
const saveState = ref('saved')
const syncingOverlay = ref(false)

const canvasHost = ref(null)

const canEdit = computed(() => role.value === 'owner' || role.value === 'editor')

const tools = [
  { key: 'select', label: '选择' },
  { key: 'pen', label: '画笔' },
  { key: 'eraser', label: '橡皮擦' },
  { key: 'text', label: '文本' },
  { key: 'sticky', label: '便签' },
  { key: 'rect', label: '矩形' },
  { key: 'circle', label: '圆形' },
  { key: 'line', label: '线段' },
]

let collab = null
let autosaveTimer = null
let pendingSaveAfterCurrent = false
let savingPromise = null
const appliedEventIds = new Set()
let cursorTimers = new Map()
let syncing = false
let bufferedOps = []
let bufferedLocalOps = []
let resyncing = false
let keydownHandler = null
let lastConnStatus = 'connecting'

const canvasApi = useEditorCanvas({
  readonly: true,
  onLocalOp: (eventType, payload) => {
    if (collab && canEdit.value) collab.sendOp(eventType, payload)
    // 重载期间的本地编辑：先缓冲，重载完成后重放，避免被全量状态覆盖丢失
    if (syncing) bufferedLocalOps.push({ eventType, payload })
  },
  onChange: () => {
    if (!canEdit.value) return
    saveState.value = 'dirty'
    scheduleAutosave()
  },
  onCursor: (x, y) => {
    if (collab && canEdit.value && lastConnStatus === 'connected') collab.sendCursor(x, y)
  },
})

const { currentTool, currentColor, currentStrokeWidth, isDashed, canvasZoom, canUndo, canRedo, setTool, undo, redo, deleteActiveElement } = canvasApi

const onColorInput = (e) => {
  currentColor.value = e.target.value
  canvasApi.applyBrushStyle()
}
const onWidthInput = (e) => {
  currentStrokeWidth.value = Number(e.target.value) || 5
  canvasApi.applyBrushStyle()
}
const onDashedChange = (e) => {
  isDashed.value = e.target.checked
}

const prepareCanvasElement = () => {
  const host = canvasHost.value
  host.innerHTML = ''
  const el = document.createElement('canvas')
  el.width = 1200
  el.height = 800
  el.className = 'canvas-element'
  host.appendChild(el)
  return el
}

const initFromContent = async (content) => {
  const el = prepareCanvasElement()
  await canvasApi.initCanvas(el, content)
  canvasApi.setReadonly(!canEdit.value)
  canvasApi.bindGlobalWheelListener()
  if (canEdit.value) canvasApi.setTool('select')
  canvasApi.fitToContent()
  canvasApi.recordInitialState()
}

const resolveRole = async () => {
  // 已登录且是成员：优先用成员角色；否则用分享链接角色（匿名一律 viewer）
  if (!getToken()) return
  try {
    const detail = await api(`/boards/${boardId.value}`)
    if (['owner', 'editor', 'viewer'].includes(detail.role)) {
      role.value = detail.role
    }
  } catch (e) {
    /* 不是成员：保持分享链接角色 */
  }
}

const loadShare = async () => {
  loading.value = true
  try {
    const info = await api(`/share/${shareId}`, { auth: false })
    boardId.value = info.boardId
    boardTitle.value = info.title
    role.value = info.role
    ownerName.value = info.ownerName
    await resolveRole()
    await nextTick()
    await initFromContent(info.content || {})
    loading.value = false
    connectWs()
  } catch (e) {
    error.value = e.message || '分享链接无效'
    loading.value = false
  }
}

const reloadFromServer = async () => {
  if (resyncing) return
  resyncing = true
  syncing = true
  syncingOverlay.value = true
  try {
    const info = await api(`/share/${shareId}`, { auth: false })
    boardTitle.value = info.title
    await nextTick()
    await initFromContent(info.content || {})
    const buffered = bufferedOps
    bufferedOps = []
    for (const op of buffered) canvasApi.enqueueRemoteOp(op)
    // 重载期间产生的本地编辑重放到刷新后的画布上，避免用户操作丢失
    const local = bufferedLocalOps
    bufferedLocalOps = []
    for (const op of local) canvasApi.enqueueRemoteOp(op)
    canvasApi.fitToContent()
    if (local.length > 0) {
      saveState.value = 'dirty'
      scheduleAutosave()
    } else {
      saveState.value = 'saved'
    }
  } catch (e) {
    toastError(e.message || '同步白板失败')
  } finally {
    syncing = false
    resyncing = false
    syncingOverlay.value = false
  }
}

// ---------------- 保存 ----------------
const scheduleAutosave = () => {
  clearTimeout(autosaveTimer)
  autosaveTimer = setTimeout(() => {
    saveNow().catch(() => {})
  }, 1500)
}

const saveNow = async () => {
  if (!canEdit.value) return
  clearTimeout(autosaveTimer)
  if (saving.value) {
    pendingSaveAfterCurrent = true
    if (savingPromise) await savingPromise.catch(() => {})
    return
  }
  saving.value = true
  saveState.value = 'saving'
  savingPromise = api(`/boards/${boardId.value}/content`, {
    method: 'PUT',
    body: { content: canvasApi.getContent(), shareId },
  })
  try {
    await savingPromise
    saveState.value = 'saved'
  } catch (e) {
    saveState.value = 'dirty'
    toastError(e.message || '保存失败')
    throw e
  } finally {
    saving.value = false
    savingPromise = null
    if (pendingSaveAfterCurrent) {
      pendingSaveAfterCurrent = false
      saveNow().catch(() => {})
    }
  }
}

const ensureSaved = async () => {
  if (!canEdit.value) return
  clearTimeout(autosaveTimer)
  // AI 调用前总是保存一次：确保 fabric 计算出的宽高等最新状态落库（例如导入的旧内容）
  await saveNow()
}

// ---------------- 协作 ----------------
const connectWs = () => {
  if (collab) collab.disconnect()
  appliedEventIds.clear()
  collab = new CollabClient({
    boardId: boardId.value,
    shareId,
    onEvent: handleWsEvent,
    onStatus: (s) => {
      connStatus.value = s
      lastConnStatus = s
    },
  })
  collab.connect()
}

const handleWsEvent = (ev) => {
  switch (ev.type) {
    case 'ws-connected':
      break
    case 'joined':
      presence.value = ev.members || []
      if (ev.reconnect) reloadFromServer()
      break
    case 'ops':
      for (const op of ev.ops || []) applyRemoteEvent(op)
      break
    case 'op':
      applyRemoteEvent(ev)
      break
    case 'presence':
      presence.value = ev.members || []
      if (ev.action === 'join') toastInfo(`${ev.member.username} 加入了白板`)
      else if (ev.action === 'leave') toastInfo(`${ev.member.username} 离开了白板`)
      break
    case 'cursor':
      updateRemoteCursor(ev)
      break
    case 'state':
      if (ev.action === 'reload') reloadFromServer()
      else if (ev.action === 'board-deleted') error.value = '白板已被删除'
      break
    case 'error':
      if (ev.message && (ev.code === 403 || ev.code === 404)) toastError(ev.message)
      break
    default:
      break
  }
}

const applyRemoteEvent = (op) => {
  const id = op.eventId
  if (!id || appliedEventIds.has(id)) return
  appliedEventIds.add(id)
  if (appliedEventIds.size > 2000) {
    const first = appliedEventIds.values().next().value
    appliedEventIds.delete(first)
  }
  if (syncing) {
    bufferedOps.push(op)
    return
  }
  canvasApi.enqueueRemoteOp(op)
}

const cursorColors = ['#e74c3c', '#8e44ad', '#16a085', '#d35400', '#2980b9', '#c0392b', '#2c3e50']
const colorFor = (name) => {
  let h = 0
  for (const ch of String(name || '')) h = (h * 31 + ch.codePointAt(0)) >>> 0
  return cursorColors[h % cursorColors.length]
}

const updateRemoteCursor = (ev) => {
  const c = canvasApi.canvas.value
  if (!c || !ev.userId) return
  const vpt = c.viewportTransform
  const zoom = vpt[0]
  const screenX = ev.x * zoom + vpt[4]
  const screenY = ev.y * zoom + vpt[5]
  const item = {
    userId: ev.userId,
    username: ev.username,
    color: colorFor(ev.username),
    leftPct: (screenX / (c.getWidth() || 1200)) * 100,
    topPct: (screenY / (c.getHeight() || 800)) * 100,
  }
  const idx = remoteCursors.value.findIndex((x) => String(x.userId) === String(ev.userId))
  if (idx >= 0) remoteCursors.value[idx] = item
  else remoteCursors.value.push(item)
  const key = String(ev.userId)
  clearTimeout(cursorTimers.get(key))
  cursorTimers.set(
    key,
    setTimeout(() => {
      remoteCursors.value = remoteCursors.value.filter((x) => String(x.userId) !== key)
    }, 6000),
  )
}

// ---------------- AI ----------------
const onApplyMindmap = (nodes) => {
  canvasApi.renderMindmap(nodes)
  saveNow().catch(() => {})
}
const onApplyGenerated = (res) => {
  canvasApi.renderGenerated(res.objects || [])
  saveNow().catch(() => {})
}
const getObjectText = (id) => {
  const c = canvasApi.canvas.value
  if (!c) return ''
  const obj = c.getObjects().find((o) => o.id === id)
  if (!obj) return ''
  if (obj.text) return obj.text
  if (obj.type === 'group' && obj.getObjects) {
    const t = obj.getObjects().find((o) => o.text)
    if (t) return t.text
  }
  return obj.type
}

// ---------------- 快捷键 ----------------
const handleKeydown = (e) => {
  const tag = (e.target && e.target.tagName) || ''
  if (tag === 'INPUT' || tag === 'TEXTAREA' || e.target?.isContentEditable) return
  if (!canvasApi.canvasReady.value || !canEdit.value) return
  const isCtrl = e.ctrlKey || e.metaKey
  const key = e.key.toLowerCase()
  if (isCtrl) {
    if (key === 'z' && !e.shiftKey) {
      e.preventDefault()
      canvasApi.undo()
    } else if (key === 'y' || (key === 'z' && e.shiftKey)) {
      e.preventDefault()
      canvasApi.redo()
    }
    return
  }
  if (e.altKey) {
    const map = { v: 'select', p: 'pen', e: 'eraser', t: 'text', r: 'rect', c: 'circle', l: 'line', n: 'sticky' }
    if (map[key]) {
      e.preventDefault()
      canvasApi.setTool(map[key])
    }
    return
  }
  if (key === 'delete' || key === 'backspace') {
    e.preventDefault()
    canvasApi.deleteActiveElement()
  }
}

const goHome = async () => {
  try {
    if (canEdit.value && saveState.value !== 'saved') await saveNow()
  } catch (e) {
    /* ignore */
  }
  if (collab) collab.disconnect()
  router.push({ name: 'Home' })
}

const roleLabel = (r) => ({ owner: '所有者', editor: '可编辑', viewer: '只读' })[r] || r || ''
const roleBadge = computed(() => ({ owner: 'badge-owner', editor: 'badge-editor', viewer: 'badge-viewer' })[role.value] || '')
const connLabel = computed(() => ({ connected: '实时同步中', connecting: '连接中…', reconnecting: '重连中…' })[connStatus.value] || '连接中…')
const saveStateText = computed(() => ({ saved: '已保存', saving: '保存中…', dirty: '未保存' })[saveState.value] || '')

onMounted(() => {
  loadShare()
  keydownHandler = handleKeydown
  window.addEventListener('keydown', keydownHandler)
  // 仅开发模式暴露调试句柄，便于自动化测试（生产构建不包含）
  if (import.meta.env.DEV) {
    window.__wbCanvas = canvasApi.canvas
    window.__getWbSyncing = () => syncingOverlay.value
  }
})

onUnmounted(() => {
  clearTimeout(autosaveTimer)
  window.removeEventListener('keydown', keydownHandler)
  for (const timer of cursorTimers.values()) clearTimeout(timer)
  cursorTimers = new Map()
  if (collab) collab.disconnect()
  canvasApi.dispose()
})
</script>

<style scoped>
.share-page {
  height: 100vh;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--wb-bg);
}

.share-topbar {
  height: 54px;
  flex-shrink: 0;
  background: #fff;
  border-bottom: 1px solid var(--wb-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 18px;
  gap: 12px;
}

.top-left,
.top-right {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.brand-logo {
  font-size: 20px;
}

.share-title {
  font-size: 15px;
  font-weight: 600;
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--wb-text-light);
}

.conn-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #95a5a6;
}

.conn.connected .conn-dot {
  background: #27ae60;
}

.conn.reconnecting .conn-dot,
.conn.connecting .conn-dot {
  background: #f39c12;
}

.members {
  display: flex;
}

.avatar {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-left: -6px;
  border: 2px solid #fff;
}

.avatar:first-child {
  margin-left: 0;
}

.share-body {
  flex: 1;
  display: flex;
  min-height: 0;
}

.canvas-area {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  padding: 12px 16px 16px;
  overflow: auto;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  background: #fff;
  border: 1px solid var(--wb-border);
  border-radius: 8px;
  padding: 8px 10px;
  margin-bottom: 10px;
}

.tool-btn {
  padding: 6px 11px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: #f2f5f9;
  color: var(--wb-text);
  font-size: 13px;
  cursor: pointer;
  font-family: inherit;
}

.tool-btn.active {
  background: var(--wb-primary);
  color: #fff;
}

.tool-btn.danger {
  color: #c0392b;
}

.toolbar-spacer {
  flex: 1;
}

.style-controls {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-left: 8px;
  padding-left: 8px;
  border-left: 1px solid var(--wb-border);
  font-size: 12px;
  color: var(--wb-text-light);
}

.color-picker {
  width: 28px;
  height: 26px;
  border: none;
  background: transparent;
  cursor: pointer;
}

.stroke-width {
  width: 52px;
  padding: 4px 6px;
  border: 1px solid #d5dbe3;
  border-radius: 4px;
}

.save-state {
  font-size: 12px;
  color: var(--wb-text-light);
}

.save-state.dirty {
  color: var(--wb-orange);
}

.readonly-banner {
  background: #fff8e7;
  border: 1px solid #f5dba6;
  color: #9a6614;
  border-radius: 8px;
  padding: 8px 12px;
  font-size: 13px;
  margin-bottom: 10px;
}

.canvas-wrap {
  position: relative;
  flex: 1;
  min-height: 0;
  background: #fff;
  border: 1px solid var(--wb-border);
  border-radius: 8px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.canvas-host {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.canvas-host :deep(.canvas-container) {
  margin: 0 auto;
}

.canvas-host :deep(.canvas-element) {
  display: block;
}

.remote-cursor {
  position: absolute;
  pointer-events: none;
  z-index: 5;
}

.cursor-dot {
  display: block;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  border: 2px solid #fff;
}

.cursor-name {
  position: absolute;
  left: 12px;
  top: 8px;
  color: #fff;
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  white-space: nowrap;
}

.overlay {
  position: absolute;
  inset: 0;
  background: rgba(255, 255, 255, 0.92);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 14px;
  color: var(--wb-text-light);
  z-index: 8;
}

.share-error {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
}

.error-card {
  text-align: center;
  padding: 46px 40px;
  max-width: 420px;
}

.error-emoji {
  font-size: 40px;
  margin-bottom: 8px;
}

.error-card h3 {
  margin: 0 0 8px;
  color: var(--wb-text);
}
</style>
