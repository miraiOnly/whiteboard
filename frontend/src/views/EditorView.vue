<template>
  <div class="editor-page">
    <header class="editor-topbar">
      <div class="top-left">
        <button class="btn btn-ghost btn-sm" @click="goHome">← 我的白板</button>
        <input
          v-model="boardTitle"
          class="title-input"
          :disabled="!isOwner"
          :title="isOwner ? '编辑标题，失焦保存' : '只有所有者可以重命名'"
          maxlength="100"
          @blur="onTitleBlur"
          @keyup.enter="$event.target.blur()"
        />
        <span class="badge" :class="roleBadge">{{ roleLabel(role) }}</span>
      </div>
      <div class="top-right">
        <span class="conn" :class="connStatus">
          <i class="conn-dot"></i>{{ connLabel }}
        </span>
        <div class="members" v-if="presence.length">
          <span
            v-for="(m, i) in presence.slice(0, 7)"
            :key="i"
            class="avatar"
            :title="`${m.username} · ${roleLabel(m.role)}`"
            :style="{ background: colorFor(m.username) }"
          >{{ (m.username || '?').slice(0, 1).toUpperCase() }}</span>
          <span v-if="presence.length > 7" class="avatar avatar-more">+{{ presence.length - 7 }}</span>
        </div>
        <span class="save-state" :class="saveState">{{ saveStateText }}</span>
        <button class="btn btn-sm btn-success" :disabled="!canEdit || saving" @click="saveNow().catch(() => {})">保存</button>
        <button class="btn btn-sm" :class="{ 'btn-primary': showAI }" @click="showAI = !showAI">✨ AI 助手</button>
      </div>
    </header>

    <div class="editor-body">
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
          <button class="tool-btn" :disabled="!canUndo()" title="Ctrl+Z" @click="undo">撤销</button>
          <button class="tool-btn" :disabled="!canRedo()" title="Ctrl+Y" @click="redo">重做</button>
          <button class="tool-btn danger" @click="deleteSelected">删除选中</button>
          <button class="tool-btn danger" @click="clearCanvas">清空</button>
          <span class="zoom-info" v-if="currentTool === 'select'">缩放 {{ Math.round(canvasZoom * 100) }}%</span>
        </div>
        <div v-else class="readonly-banner">只读模式：你可以实时查看白板，但不能编辑</div>

        <div class="canvas-wrap" ref="wrapEl">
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
          <div class="canvas-hint">选择模式：Ctrl+滚轮缩放 | Alt+拖动平移 | Alt+快捷键切换工具（V/P/E/T/R/C/L/N）| Delete 删除选中</div>
          <div v-if="loading" class="overlay"><span class="spinner"></span> 加载白板…</div>
          <div v-if="syncingOverlay" class="overlay"><span class="spinner"></span> 正在同步…</div>
          <div v-if="error" class="overlay">
            <div class="overlay-error">
              <div>{{ error }}</div>
              <button class="btn btn-ghost" @click="goHome">返回首页</button>
            </div>
          </div>
        </div>
      </div>

      <AIPanel
        v-if="showAI"
        :board-id="boardId"
        :can-edit="canEdit"
        :ensure-saved="ensureSaved"
        :get-object-text="getObjectText"
        @close="showAI = false"
        @apply-mindmap="onApplyMindmap"
        @apply-generated="onApplyGenerated"
        @refreshed="reloadFromServer"
      />
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api/http'
import { CollabClient } from '../api/ws'
import { useEditorCanvas } from '../composables/useEditorCanvas'
import { toastError, toastSuccess, toastInfo } from '../composables/useToast'
import AIPanel from '../components/AIPanel.vue'

const route = useRoute()
const router = useRouter()
const boardId = route.params.boardId

const boardTitle = ref('')
const savedTitle = ref('')
const role = ref('')
const ownerName = ref('')
const loading = ref(true)
const error = ref('')
const showAI = ref(false)
const saving = ref(false)
const saveState = ref('saved')
const syncingOverlay = ref(false)
const presence = ref([])
const connStatus = ref('connecting')
const remoteCursors = ref([])

const canvasHost = ref(null)
const wrapEl = ref(null)

const canEdit = computed(() => role.value === 'owner' || role.value === 'editor')
const isOwner = computed(() => role.value === 'owner')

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

const {
  currentTool,
  currentColor,
  currentStrokeWidth,
  isDashed,
  canvasZoom,
  canUndo,
  canRedo,
  setTool,
  undo,
  redo,
  deleteActiveElement,
} = canvasApi

// ---------------- 工具样式 ----------------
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

// ---------------- 初始化 ----------------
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
  if (canEdit.value) {
    canvasApi.setTool('select')
  }
  // 加载/重载后自动适配视图：内容较小则放大铺满，避免“生成结果缩成一小块”
  canvasApi.fitToContent()
  canvasApi.recordInitialState()
}

const loadBoard = async () => {
  loading.value = true
  error.value = ''
  try {
    const detail = await api(`/boards/${boardId}`)
    role.value = detail.role
    boardTitle.value = detail.title
    savedTitle.value = detail.title
    ownerName.value = detail.ownerName
    await nextTick()
    await initFromContent(detail.content)
    loading.value = false
    connectWs()
  } catch (e) {
    console.error(e)
    error.value = e.code === 404 ? '白板不存在，或你没有访问权限' : e.message || '加载白板失败'
    loading.value = false
  }
}

const reloadFromServer = async () => {
  if (resyncing) return
  resyncing = true
  syncing = true
  syncingOverlay.value = true
  try {
    const detail = await api(`/boards/${boardId}`)
    boardTitle.value = detail.title
    savedTitle.value = detail.title
    role.value = detail.role
    await nextTick()
    await initFromContent(detail.content)
    const buffered = bufferedOps
    bufferedOps = []
    for (const op of buffered) canvasApi.enqueueRemoteOp(op)
    // 重载期间产生的本地编辑重放到刷新后的画布上，避免用户操作丢失
    const local = bufferedLocalOps
    bufferedLocalOps = []
    for (const op of local) canvasApi.enqueueRemoteOp(op)
    // 缓冲操作重放后重新适配（例如整理应用后布局变化）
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
  savingPromise = api(`/boards/${boardId}/content`, {
    method: 'PUT',
    body: { content: canvasApi.getContent() },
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

// ---------------- WebSocket 协作 ----------------
const connectWs = () => {
  if (collab) collab.disconnect()
  appliedEventIds.clear()
  collab = new CollabClient({
    boardId,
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
      if (ev.reconnect) {
        // 房间已重新加入：拉取全量内容（服务端会随后补发保存后的 pendingOps）
        reloadFromServer()
      }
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
      else if (ev.action === 'board-deleted') {
        toastError('白板已被所有者删除')
        goHome()
      }
      break
    case 'error':
      if (ev.message && (ev.code === 403 || ev.code === 404)) {
        toastError(ev.message)
      }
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
  const width = c.getWidth() || 1200
  const height = c.getHeight() || 800
  const item = {
    userId: ev.userId,
    username: ev.username,
    color: colorFor(ev.username),
    leftPct: (screenX / width) * 100,
    topPct: (screenY / height) * 100,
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

// ---------------- 标题 / 导航 ----------------
const onTitleBlur = async () => {
  if (!isOwner.value) {
    boardTitle.value = savedTitle.value
    return
  }
  const title = boardTitle.value.trim()
  if (!title || title === savedTitle.value) {
    boardTitle.value = savedTitle.value
    return
  }
  try {
    await api(`/boards/${boardId}`, { method: 'PUT', body: { title } })
    savedTitle.value = title
    boardTitle.value = title
    toastSuccess('标题已保存')
  } catch (e) {
    boardTitle.value = savedTitle.value
    toastError(e.message || '重命名失败')
  }
}

const flushBeforeLeave = async () => {
  try {
    if (canEdit.value && saveState.value !== 'saved') await saveNow()
  } catch (e) {
    /* ignore */
  }
}

const goHome = async () => {
  await flushBeforeLeave()
  if (collab) collab.disconnect()
  router.push({ name: 'Home' })
}

// ---------------- AI 应用 ----------------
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

// ---------------- 画布操作 ----------------
const deleteSelected = () => {
  deleteActiveElement()
}

const clearCanvas = () => {
  if (!confirm('确定清空整个画布吗？此操作可通过撤销恢复。')) return
  canvasApi.clearAll()
}

// ---------------- 快捷键 ----------------
const handleKeydown = (e) => {
  const tag = (e.target && e.target.tagName) || ''
  if (tag === 'INPUT' || tag === 'TEXTAREA' || e.target?.isContentEditable) return
  if (!canvasApi.canvasReady.value) return
  const isCtrl = e.ctrlKey || e.metaKey
  const key = e.key.toLowerCase()
  if (isCtrl) {
    if (key === 'z' && !e.shiftKey) {
      e.preventDefault()
      if (undo()) toastInfo('已撤销')
    } else if (key === 'y' || (key === 'z' && e.shiftKey)) {
      e.preventDefault()
      if (redo()) toastInfo('已重做')
    } else if (key === 's') {
      e.preventDefault()
      saveNow().catch(() => {})
    }
    return
  }
  if (e.altKey) {
    const map = { v: 'select', p: 'pen', e: 'eraser', t: 'text', r: 'rect', c: 'circle', l: 'line', n: 'sticky' }
    if (map[key]) {
      e.preventDefault()
      if (canEdit.value) setTool(map[key])
    }
    return
  }
  if (key === 'delete' || key === 'backspace') {
    e.preventDefault()
    deleteActiveElement()
  }
}

// ---------------- 展示辅助 ----------------
const roleLabel = (r) => ({ owner: '所有者', editor: '编辑者', viewer: '查看者' })[r] || r || ''
const roleBadge = computed(() => ({ owner: 'badge-owner', editor: 'badge-editor', viewer: 'badge-viewer' })[role.value] || '')
const connLabel = computed(() => ({ connected: '实时协作中', connecting: '连接中…', reconnecting: '重连中…' })[connStatus.value] || '连接中…')
const saveStateText = computed(() => ({ saved: '已保存', saving: '保存中…', dirty: '未保存' })[saveState.value] || '')

onMounted(() => {
  loadBoard()
  keydownHandler = handleKeydown
  window.addEventListener('keydown', keydownHandler)
  // 仅开发模式暴露调试句柄，便于自动化测试（生产构建不包含）
  if (import.meta.env.DEV) {
    window.__wbCanvas = canvasApi.canvas
    window.__getWbCollab = () => collab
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
.editor-page {
  height: 100vh;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--wb-bg);
}

.editor-topbar {
  height: 54px;
  flex-shrink: 0;
  background: #fff;
  border-bottom: 1px solid var(--wb-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 16px;
  gap: 12px;
}

.top-left,
.top-right {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.title-input {
  font-size: 15px;
  font-weight: 600;
  color: var(--wb-text);
  border: 1px solid transparent;
  border-radius: 6px;
  padding: 6px 8px;
  width: 240px;
  background: transparent;
  outline: none;
  font-family: inherit;
}

.title-input:hover:not(:disabled) {
  border-color: var(--wb-border);
}

.title-input:focus {
  border-color: var(--wb-primary);
  background: #fff;
}

.title-input:disabled {
  color: var(--wb-text);
  opacity: 1;
  cursor: default;
}

.conn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--wb-text-light);
  white-space: nowrap;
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
  align-items: center;
}

.avatar {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  color: #fff;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-left: -7px;
  border: 2px solid #fff;
  box-shadow: 0 0 0 1px rgba(0, 0, 0, 0.04);
}

.avatar:first-child {
  margin-left: 0;
}

.avatar-more {
  background: #95a5a6;
}

.save-state {
  font-size: 12px;
  color: var(--wb-text-light);
  white-space: nowrap;
}

.save-state.dirty {
  color: var(--wb-orange);
}

.save-state.saving {
  color: var(--wb-primary);
}

.editor-body {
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
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.03);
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
  white-space: nowrap;
}

.tool-btn:hover:not(:disabled) {
  background: #e6edf5;
}

.tool-btn.active {
  background: var(--wb-primary);
  color: #fff;
}

.tool-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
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
  padding: 0;
  border: none;
  cursor: pointer;
  background: transparent;
}

.stroke-width {
  width: 52px;
  padding: 4px 6px;
  border: 1px solid #d5dbe3;
  border-radius: 4px;
  font-size: 12px;
}

.dash-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.zoom-info {
  font-size: 12px;
  color: var(--wb-text-light);
  background: #f0f7ff;
  padding: 5px 9px;
  border-radius: 4px;
  white-space: nowrap;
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
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.04);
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
  touch-action: manipulation;
  user-select: none;
  pointer-events: auto;
}

.canvas-hint {
  font-size: 11px;
  color: #8a97a6;
  padding: 5px 10px;
  border-top: 1px solid #f0f2f5;
  background: #fbfcfd;
}

.remote-cursor {
  position: absolute;
  pointer-events: none;
  z-index: 5;
  transform: translate(-1px, -1px);
}

.cursor-dot {
  display: block;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  border: 2px solid #fff;
  box-shadow: 0 0 0 1px rgba(0, 0, 0, 0.15);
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
  opacity: 0.92;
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

.overlay-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 14px;
  color: #c0392b;
}
</style>
