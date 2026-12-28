// WebSocket 协作测试（Node 22+ 内置 WebSocket，无需额外依赖）
// 用法：node scripts/ws-collab-test.mjs [baseUrl]
const BASE = process.argv[2] || process.env.API_BASE || 'http://localhost:8080'
const WS_BASE = BASE.replace(/^http/, 'ws')

let passed = 0
let failed = 0
function check(name, cond, extra = '') {
  if (cond) {
    passed++
    console.log(`  PASS  ${name}${extra ? ' — ' + extra : ''}`)
  } else {
    failed++
    console.log(`  FAIL  ${name}${extra ? ' — ' + extra : ''}`)
  }
}

async function api(path, { method = 'GET', body, token } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (token) headers.Authorization = `Bearer ${token}`
  const res = await fetch(`${BASE}/api${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  let payload = null
  try {
    payload = await res.json()
  } catch {
    /* ignore */
  }
  return { status: res.status, payload }
}

class WsClient {
  constructor(token) {
    this.token = token
    this.messages = []
    this.waiters = []
    this.ws = null
  }

  connect() {
    return new Promise((resolve, reject) => {
      const url = `${WS_BASE}/ws${this.token ? `?token=${encodeURIComponent(this.token)}` : ''}`
      const ws = new WebSocket(url)
      this.ws = ws
      const timer = setTimeout(() => reject(new Error('WS 连接超时')), 5000)
      ws.addEventListener('open', () => {
        clearTimeout(timer)
        resolve()
      })
      ws.addEventListener('error', (e) => {
        clearTimeout(timer)
        reject(new Error('WS 连接失败'))
      })
      ws.addEventListener('message', (ev) => {
        let data
        try {
          data = JSON.parse(ev.data)
        } catch {
          return
        }
        this.messages.push(data)
        this.waiters = this.waiters.filter((w) => {
          const found = this.messages.find(w.predicate)
          if (found) {
            clearTimeout(w.timer)
            w.resolve(found)
            return false
          }
          return true
        })
      })
    })
  }

  send(obj) {
    this.ws.send(JSON.stringify(obj))
  }

  /** 从当前位置之后等待满足条件的消息 */
  waitFor(predicate, timeout = 4000) {
    const existing = this.messages.find(predicate)
    if (existing) return Promise.resolve(existing)
    return new Promise((resolve, reject) => {
      const waiter = { predicate, resolve, timer: null }
      waiter.timer = setTimeout(() => {
        this.waiters = this.waiters.filter((w) => w !== waiter)
        reject(new Error('等待 WS 消息超时'))
      }, timeout)
      this.waiters.push(waiter)
    })
  }

  clear() {
    this.messages = []
  }

  close() {
    try {
      this.ws.close()
    } catch {
      /* ignore */
    }
  }
}

async function newUser(prefix) {
  // 用户名限制 2-20 位：ws_owner_ + 4 位随机后缀
  const username = `${prefix}_${Math.floor(Math.random() * 1679616).toString(36)}`
  const res = await api('/auth/register', { method: 'POST', body: { username, password: 'Passw0rd!' } })
  if (!res.payload || !res.payload.data) {
    throw new Error(`注册失败: ${JSON.stringify(res.payload)}`)
  }
  return { username, token: res.payload.data.token, userId: res.payload.data.user.userId }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function expectNoMessage(client, predicate, waitMs = 600) {
  await sleep(waitMs)
  return !client.messages.some(predicate)
}

async function main() {
  console.log(`=== WebSocket 协作测试 @ ${WS_BASE}/ws ===`)
  const owner = await newUser('ws_owner')
  const editorUser = await newUser('ws_editor')
  const viewerUser = await newUser('ws_viewer')
  const outsider = await newUser('ws_outsider')

  const created = await api('/boards', { method: 'POST', body: { title: '协作测试白板' }, token: owner.token })
  const boardId = created.payload.data.boardId
  const board2 = await api('/boards', { method: 'POST', body: { title: '另一个白板' }, token: owner.token })
  const board2Id = board2.payload.data.boardId
  await api(`/boards/${boardId}/members`, { method: 'PUT', body: { username: editorUser.username, role: 'editor' }, token: owner.token })
  await api(`/boards/${boardId}/members`, { method: 'PUT', body: { username: viewerUser.username, role: 'viewer' }, token: owner.token })
  const shareEditor = await api(`/boards/${boardId}/shares`, { method: 'POST', body: { role: 'editor' }, token: owner.token })
  const shareEditorId = shareEditor.payload.data.shareId
  const shareViewer = await api(`/boards/${boardId}/shares`, { method: 'POST', body: { role: 'viewer' }, token: owner.token })
  const shareViewerId = shareViewer.payload.data.shareId

  console.log('\n[连接与房间加入]')
  const cOwner = new WsClient(owner.token)
  const cEditor = new WsClient(editorUser.token)
  const cViewer = new WsClient(viewerUser.token)
  const cOutsider = new WsClient(outsider.token)
  await Promise.all([cOwner.connect(), cEditor.connect(), cViewer.connect(), cOutsider.connect()])
  check('四个客户端连接成功', true)

  cOwner.send({ type: 'join', boardId })
  const ownerJoined = await cOwner.waitFor((m) => m.type === 'joined')
  check('owner 加入房间成功', ownerJoined.boardId === boardId && ownerJoined.members.length === 1)

  cEditor.clear()
  cEditor.send({ type: 'join', boardId })
  const editorJoined = await cEditor.waitFor((m) => m.type === 'joined')
  check('editor 加入房间成功', editorJoined.members.length === 2)
  const presenceJoin = await cOwner.waitFor((m) => m.type === 'presence' && m.action === 'join')
  check('owner 收到 editor 加入通知', presenceJoin.member.username === editorUser.username && presenceJoin.member.role === 'editor')

  cViewer.send({ type: 'join', boardId })
  await cViewer.waitFor((m) => m.type === 'joined')
  cOwner.clear()

  // 非成员（未分享）：join 应报错
  cOutsider.send({ type: 'join', boardId })
  const outsiderErr = await cOutsider.waitFor((m) => m.type === 'error')
  check('非成员加入房间被拒绝', outsiderErr.code === 404, `code=${outsiderErr.code}`)

  console.log('\n[操作广播]')
  cOwner.clear()
  cEditor.clear()
  cViewer.clear()
  const eventId = 'evt-' + Date.now()
  const payload = {
    object: { type: 'i-text', text: '来自 owner 的实时对象', left: 50, top: 60, id: 'obj-live-1', fill: '#333' },
  }
  cOwner.send({ type: 'op', boardId, eventId, eventType: 'object:added', payload })
  const editorGot = await cEditor.waitFor((m) => m.type === 'op' && m.eventId === eventId)
  check('editor 实时收到 owner 的操作', editorGot.payload.object.id === 'obj-live-1')
  check('事件携带 userId/username 元信息', editorGot.username === owner.username && String(editorGot.userId) === String(owner.userId))
  const viewerGot = await cViewer.waitFor((m) => m.type === 'op' && m.eventId === eventId)
  check('viewer 也能实时看到操作', viewerGot.eventId === eventId)
  const ack = await cOwner.waitFor((m) => m.type === 'op-ack' && m.eventId === eventId)
  check('发送者收到 ack', !!ack)
  const noEcho = await expectNoMessage(cOwner, (m) => m.type === 'op' && m.eventId === eventId)
  check('发送者不会收到自己的广播', noEcho)

  console.log('\n[去重]')
  cEditor.clear()
  cOwner.send({ type: 'op', boardId, eventId, eventType: 'object:added', payload })
  const noDup = await expectNoMessage(cEditor, (m) => m.type === 'op' && m.eventId === eventId)
  check('相同 eventId 不会重复广播', noDup)

  console.log('\n[权限：viewer 不能编辑]')
  cViewer.clear()
  cViewer.send({
    type: 'op',
    boardId,
    eventId: 'evt-' + Date.now() + '-viewer',
    eventType: 'object:added',
    payload: { object: { id: 'hack', type: 'rect' } },
  })
  const viewerErr = await cViewer.waitFor((m) => m.type === 'error')
  check('viewer 发送操作被服务端拒绝', viewerErr.code === 403, `code=${viewerErr.code}`)
  cOwner.clear()
  cEditor.clear()
  await sleep(300)
  check('viewer 的非法操作没有被广播', !cOwner.messages.some((m) => m.type === 'op') && !cEditor.messages.some((m) => m.type === 'op'))

  console.log('\n[匿名分享查看]')
  const anon = new WsClient('')
  await anon.connect()
  anon.send({ type: 'join', boardId, shareId: shareViewerId })
  const anonJoined = await anon.waitFor((m) => m.type === 'joined')
  check('匿名用户通过 viewer 分享链接可加入', anonJoined.members.some((m) => m.role === 'viewer' && String(m.username).startsWith('游客')))
  anon.send({ type: 'op', boardId, eventId: 'evt-anon-' + Date.now(), eventType: 'object:added', payload: {} })
  const anonErr = await anon.waitFor((m) => m.type === 'error')
  check('匿名用户不能发送操作', anonErr.code === 403, `code=${anonErr.code}`)
  anon.close()

  console.log('\n[分享链接授予 editor 权限]')
  const guest = await newUser('ws_guest')
  const cGuest = new WsClient(guest.token)
  await cGuest.connect()
  cGuest.send({ type: 'join', boardId, shareId: shareEditorId })
  const guestJoined = await cGuest.waitFor((m) => m.type === 'joined')
  check('非成员通过 editor 分享链接加入为 editor', guestJoined.members.some((m) => m.username === guest.username && m.role === 'editor'))
  cEditor.clear()
  const guestEvt = 'evt-guest-' + Date.now()
  cGuest.send({ type: 'op', boardId, eventId: guestEvt, eventType: 'object:modified', payload: { object: { id: 'obj-live-1', type: 'i-text', left: 100 } } })
  const guestBroadcast = await cEditor.waitFor((m) => m.type === 'op' && m.eventId === guestEvt)
  check('通过分享链接的 editor 可以广播操作', guestBroadcast.payload.object.id === 'obj-live-1')
  cGuest.close()

  console.log('\n[重连补发（pendingOps）]')
  await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content: { version: '6.9.0', objects: [] } }, token: owner.token })
  await sleep(200)
  const reloadMarker = 'evt-after-save-' + Date.now()
  cOwner.send({ type: 'op', boardId, eventId: reloadMarker, eventType: 'object:added', payload: { object: { id: 'obj-after-save', type: 'rect', left: 1, top: 1 } } })
  await cEditor.waitFor((m) => m.type === 'op' && m.eventId === reloadMarker)
  const cLate = new WsClient(editorUser.token)
  await cLate.connect()
  cLate.send({ type: 'join', boardId })
  const lateJoined = await cLate.waitFor((m) => m.type === 'joined')
  const lateOps = await cLate.waitFor((m) => m.type === 'ops')
  check('新加入者收到 pendingOps 补发', Array.isArray(lateOps.ops) && lateOps.ops.some((o) => o.eventId === reloadMarker))
  check('pendingOps 只包含保存后的事件', !lateOps.ops.some((o) => o.eventId === eventId))
  cLate.close()

  console.log('\n[房间隔离]')
  const cBoard2 = new WsClient(owner.token)
  await cBoard2.connect()
  cBoard2.send({ type: 'join', boardId: board2Id })
  await cBoard2.waitFor((m) => m.type === 'joined')
  const isoEvt = 'evt-iso-' + Date.now()
  cOwner.send({ type: 'op', boardId, eventId: isoEvt, eventType: 'object:added', payload: { object: { id: 'iso', type: 'rect' } } })
  await cEditor.waitFor((m) => m.type === 'op' && m.eventId === isoEvt)
  const noCross = await expectNoMessage(cBoard2, (m) => m.type === 'op' && m.eventId === isoEvt)
  check('不同白板房间消息不串', noCross)
  cBoard2.close()

  console.log('\n[离开通知]')
  cOwner.clear()
  cViewer.clear()
  cViewer.send({ type: 'leave', boardId })
  const leaveMsg = await cOwner.waitFor((m) => m.type === 'presence' && m.action === 'leave')
  check('成员离开时其他人收到通知', leaveMsg.member.username === viewerUser.username)

  console.log('\n[客户端校验]')
  cOutsider.clear()
  cOutsider.send({ type: 'unknown-type' })
  const unknownErr = await cOutsider.waitFor((m) => m.type === 'error')
  check('未知消息类型返回错误', unknownErr.code === 400)
  cOutsider.send({ type: 'ping' })
  const pong = await cOutsider.waitFor((m) => m.type === 'pong')
  check('ping/pong 心跳', !!pong)

  cOwner.close()
  cEditor.close()
  cViewer.close()
  cOutsider.close()
  await sleep(200)

  // 清理
  await api(`/boards/${boardId}`, { method: 'DELETE', token: owner.token })
  await api(`/boards/${board2Id}`, { method: 'DELETE', token: owner.token })

  console.log(`\n===== 结果：${passed} 通过，${failed} 失败 =====`)
  process.exit(failed > 0 ? 1 : 0)
}

main().catch((e) => {
  console.error('测试脚本异常:', e)
  process.exit(1)
})
