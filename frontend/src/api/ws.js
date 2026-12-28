// 白板协作 WebSocket 客户端：加入房间、发送操作事件、断线重连、离线事件队列
import { getToken } from './http'

function uuid() {
  if (globalThis.crypto && crypto.randomUUID) return crypto.randomUUID()
  return 'ev-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10)
}

export class CollabClient {
  /**
   * @param {object} opts
   * @param {string} opts.boardId
   * @param {string} [opts.shareId]
   * @param {(event: object) => void} opts.onEvent
   * @param {(status: string) => void} [opts.onStatus]
   */
  constructor({ boardId, shareId, onEvent, onStatus }) {
    this.boardId = boardId
    this.shareId = shareId
    this.onEvent = onEvent
    this.onStatus = onStatus
    this.ws = null
    this.connected = false
    this.manualClose = false
    this.reconnectAttempts = 0
    this.reconnectTimer = null
    this.pendingQueue = [] // 断线期间待发送的操作
    this.lastCursorTime = 0
    this.hasConnectedBefore = false
    this.pendingReconnect = false
  }

  flushQueue() {
    const queue = this.pendingQueue
    this.pendingQueue = []
    for (const msg of queue) this.sendRaw(msg)
  }

  connect() {
    this.manualClose = false
    clearTimeout(this.reconnectTimer)
    const token = getToken()
    const proto = window.location.protocol === 'https:' ? 'wss' : 'ws'
    let base = import.meta.env.VITE_WS_BASE || ''
    if (!base) base = `${proto}://${window.location.host}`
    const url = `${base}/ws?token=${encodeURIComponent(token || '')}`
    this.setStatus('connecting')
    let ws
    try {
      ws = new WebSocket(url)
    } catch (e) {
      this.scheduleReconnect()
      return
    }
    this.ws = ws

    ws.onopen = () => {
      this.connected = true
      this.reconnectAttempts = 0
      this.sendRaw({
        type: 'join',
        boardId: this.boardId,
        shareId: this.shareId || undefined,
        requestId: uuid(),
      })
      // 连接已建立但房间尚未加入：状态保持“连接中/重连中”，等收到 joined 才算真正在线
      this.setStatus(this.hasConnectedBefore ? 'reconnecting' : 'connecting')
      const reconnect = this.hasConnectedBefore
      this.hasConnectedBefore = true
      this.pendingReconnect = reconnect
      this.onEvent({ type: 'ws-connected', reconnect })
    }

    ws.onmessage = (event) => {
      let data
      try {
        data = JSON.parse(event.data)
      } catch (e) {
        return
      }
      if (!data || typeof data !== 'object') return
      if (data.type === 'joined') {
        // 服务端已确认加入房间：此时才置为已连接，并把“重连”标记透传给上层
        this.setStatus('connected')
        const reconnect = this.pendingReconnect
        this.pendingReconnect = false
        this.onEvent(reconnect ? { ...data, reconnect: true } : data)
        // 房间加入后再补发断线期间积压的操作（否则服务端会以“未加入房间”拒绝）
        this.flushQueue()
        return
      }
      this.onEvent(data)
    }

    ws.onclose = () => {
      this.connected = false
      if (this.manualClose) return
      this.setStatus('reconnecting')
      this.scheduleReconnect()
    }

    ws.onerror = () => {
      // 由 onclose 统一处理重连
    }
  }

  scheduleReconnect() {
    clearTimeout(this.reconnectTimer)
    this.reconnectAttempts += 1
    const delay = Math.min(10000, 800 * Math.pow(2, Math.min(this.reconnectAttempts - 1, 4)))
    this.reconnectTimer = setTimeout(() => this.connect(), delay)
  }

  setStatus(status) {
    if (this.onStatus) this.onStatus(status)
  }

  sendRaw(msg) {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(msg))
      return true
    }
    return false
  }

  /** 发送画布操作事件；未连接时进入队列，重连后自动补发 */
  sendOp(eventType, payload) {
    const msg = {
      type: 'op',
      boardId: this.boardId,
      eventId: uuid(),
      eventType,
      payload: payload || {},
    }
    if (!this.sendRaw(msg)) {
      if (this.pendingQueue.length < 300) this.pendingQueue.push(msg)
    }
    return msg.eventId
  }

  sendCursor(x, y) {
    const now = Date.now()
    if (now - this.lastCursorTime < 80) return
    this.lastCursorTime = now
    this.sendRaw({ type: 'cursor', boardId: this.boardId, x, y })
  }

  /** 主动断开（页面卸载时调用） */
  disconnect() {
    this.manualClose = true
    clearTimeout(this.reconnectTimer)
    if (this.ws) {
      try {
        if (this.ws.readyState === WebSocket.OPEN) {
          this.ws.send(JSON.stringify({ type: 'leave', boardId: this.boardId }))
        }
        this.ws.close()
      } catch (e) {
        /* ignore */
      }
    }
    this.ws = null
    this.connected = false
  }
}
