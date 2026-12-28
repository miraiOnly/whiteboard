// API 冒烟测试（Node 18+，无需额外依赖）
// 用法：node scripts/api-smoke-test.mjs [baseUrl]
const BASE = process.argv[2] || process.env.API_BASE || 'http://localhost:8080'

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

const suffix = Date.now().toString(36)
const alice = `alice_${suffix}`
const bob = `bob_${suffix}`
const password = 'Passw0rd!'

async function main() {
  console.log(`=== API 冒烟测试 @ ${BASE} ===`)

  console.log('\n[认证]')
  const reg = await api('/auth/register', { method: 'POST', body: { username: alice, password, email: `${alice}@example.com` } })
  check('注册成功', reg.payload?.code === 0 && !!reg.payload?.data?.token)
  const tokenA = reg.payload?.data?.token
  const regDup = await api('/auth/register', { method: 'POST', body: { username: alice, password } })
  check('重复用户名注册返回冲突', regDup.status === 409, `HTTP ${regDup.status}`)
  const regShort = await api('/auth/register', { method: 'POST', body: { username: 'x', password } })
  check('非法用户名被参数校验拒绝', regShort.status === 400, `HTTP ${regShort.status}`)
  const login = await api('/auth/login', { method: 'POST', body: { username: alice, password } })
  check('登录成功', login.payload?.code === 0 && !!login.payload?.data?.token)
  const badLogin = await api('/auth/login', { method: 'POST', body: { username: alice, password: 'wrong-password' } })
  check('错误密码登录失败', badLogin.status === 401, `HTTP ${badLogin.status}`)
  const me = await api('/auth/me', { token: tokenA })
  check('获取当前用户', me.payload?.data?.username === alice)
  check('不返回密码哈希', !JSON.stringify(me.payload).includes('passwordHash'))
  const noAuth = await api('/boards')
  check('未登录访问 /boards 返回 401', noAuth.status === 401, `HTTP ${noAuth.status}`)

  const regB = await api('/auth/register', { method: 'POST', body: { username: bob, password } })
  const tokenB = regB.payload?.data?.token
  check('第二个用户注册成功', !!tokenB)

  console.log('\n[白板 CRUD]')
  const created = await api('/boards', { method: 'POST', body: { title: '冒烟测试白板' }, token: tokenA })
  const boardId = created.payload?.data?.boardId
  check('创建白板', created.payload?.code === 0 && !!boardId && created.payload?.data?.role === 'owner')
  check('中文标题正确保存', created.payload?.data?.title === '冒烟测试白板')

  const content = {
    version: '6.9.0',
    objects: [
      { type: 'i-text', text: '中文文本对象', left: 120, top: 80, id: 'obj-1', fill: '#2c3e50' },
      { type: 'rect', left: 300, top: 200, width: 180, height: 90, id: 'obj-2', stroke: '#3498db' },
    ],
  }
  const save = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content }, token: tokenA })
  check('保存画布 JSON', save.payload?.code === 0)

  const got = await api(`/boards/${boardId}`, { token: tokenA })
  check('读取白板内容', got.payload?.data?.content?.objects?.length === 2)
  check('Fabric 对象属性完整', got.payload?.data?.content?.objects?.[0]?.text === '中文文本对象' && got.payload?.data?.content?.objects?.[1]?.width === 180)
  check('对象 id 持久化', got.payload?.data?.content?.objects?.[0]?.id === 'obj-1')

  const list = await api('/boards', { token: tokenA })
  check('我的白板列表包含新白板', list.payload?.data?.some((b) => b.boardId === boardId && b.role === 'owner'))

  const rename = await api(`/boards/${boardId}`, { method: 'PUT', body: { title: '重命名后的白板' }, token: tokenA })
  check('重命名白板', rename.payload?.code === 0)
  const gotRenamed = await api(`/boards/${boardId}`, { token: tokenA })
  check('重命名生效', gotRenamed.payload?.data?.title === '重命名后的白板')

  console.log('\n[权限与隔离]')
  const bobGet = await api(`/boards/${boardId}`, { token: tokenB })
  check('其他用户访问返回 403/404', [403, 404].includes(bobGet.status), `HTTP ${bobGet.status}`)
  const bobSave = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content: {} }, token: tokenB })
  check('其他用户保存被拒绝', [403, 404].includes(bobSave.status), `HTTP ${bobSave.status}`)
  const bobDelete = await api(`/boards/${boardId}`, { method: 'DELETE', token: tokenB })
  check('其他用户删除被拒绝', [403, 404].includes(bobDelete.status), `HTTP ${bobDelete.status}`)
  const bobList = await api('/boards', { token: tokenB })
  check('其他用户列表看不到该白板', !bobList.payload?.data?.some((b) => b.boardId === boardId))

  const addViewer = await api(`/boards/${boardId}/members`, { method: 'PUT', body: { username: bob, role: 'viewer' }, token: tokenA })
  check('添加 viewer 成员', addViewer.payload?.code === 0 && addViewer.payload?.data?.role === 'viewer')
  const bobView = await api(`/boards/${boardId}`, { token: tokenB })
  check('viewer 可查看', bobView.payload?.code === 0 && bobView.payload?.data?.role === 'viewer')
  const bobViewSave = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content: {} }, token: tokenB })
  check('viewer 不能保存', bobViewSave.status === 403, `HTTP ${bobViewSave.status}`)
  const bobViewRename = await api(`/boards/${boardId}`, { method: 'PUT', body: { title: '改名' }, token: tokenB })
  check('viewer 不能重命名', bobViewRename.status === 403, `HTTP ${bobViewRename.status}`)
  const bobViewDelete = await api(`/boards/${boardId}`, { method: 'DELETE', token: tokenB })
  check('viewer 不能删除', bobViewDelete.status === 403, `HTTP ${bobViewDelete.status}`)

  const updEditor = await api(`/boards/${boardId}/members`, { method: 'PUT', body: { username: bob, role: 'editor' }, token: tokenA })
  check('升级为 editor', updEditor.payload?.data?.role === 'editor')
  const bobEditSave = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content }, token: tokenB })
  check('editor 可以保存', bobEditSave.payload?.code === 0)
  const bobEditRename = await api(`/boards/${boardId}`, { method: 'PUT', body: { title: 'editor 改名' }, token: tokenB })
  check('editor 不能重命名（仅 owner）', bobEditRename.status === 403, `HTTP ${bobEditRename.status}`)
  const bobEditDelete = await api(`/boards/${boardId}`, { method: 'DELETE', token: tokenB })
  check('editor 不能删除（仅 owner）', bobEditDelete.status === 403, `HTTP ${bobEditDelete.status}`)

  console.log('\n[分享链接]')
  const shareEditor = await api(`/boards/${boardId}/shares`, { method: 'POST', body: { role: 'editor', expiresInDays: 7 }, token: tokenA })
  const shareId = shareEditor.payload?.data?.shareId
  check('生成 editor 分享链接', shareEditor.payload?.code === 0 && !!shareId && shareEditor.payload?.data?.role === 'editor')
  check('分享链接带有效期', !!shareEditor.payload?.data?.expiresAt)
  const shareView = await api(`/share/${shareId}`)
  check('匿名访问分享链接可读', shareView.payload?.code === 0 && shareView.payload?.data?.title === '重命名后的白板' && shareView.payload?.data?.role === 'editor')
  check('分享返回画布内容', shareView.payload?.data?.content?.objects?.length === 2)
  const shareViewer = await api(`/boards/${boardId}/shares`, { method: 'POST', body: { role: 'viewer' }, token: tokenA })
  check('生成 viewer 分享链接（永久）', shareViewer.payload?.code === 0 && shareViewer.payload?.data?.expiresAt === null)

  // 第三个用户 carol：通过 editor 分享链接获得编辑权限（非成员）
  const carol = `carol_${suffix}`
  const regC = await api('/auth/register', { method: 'POST', body: { username: carol, password } })
  const tokenC = regC.payload?.data?.token
  const carolSaveNoShare = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content: {} }, token: tokenC })
  check('非成员不能直接保存', [403, 404].includes(carolSaveNoShare.status), `HTTP ${carolSaveNoShare.status}`)
  const carolSaveWithShare = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content, shareId }, token: tokenC })
  check('通过 editor 分享链接可保存', carolSaveWithShare.payload?.code === 0, `code ${carolSaveWithShare.payload?.code}`)

  const shareList = await api(`/boards/${boardId}/shares`, { token: tokenA })
  check('owner 可列出分享链接', shareList.payload?.data?.length === 2)
  const bobShareList = await api(`/boards/${boardId}/shares`, { token: tokenB })
  check('editor 不能管理分享', bobShareList.status === 403, `HTTP ${bobShareList.status}`)
  const revoke = await api(`/boards/${boardId}/shares/${shareId}`, { method: 'DELETE', token: tokenA })
  check('撤销分享链接', revoke.payload?.code === 0)
  const revokedView = await api(`/share/${shareId}`)
  check('撤销后分享链接失效', revokedView.status === 404, `HTTP ${revokedView.status}`)
  const carolSaveRevoked = await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content, shareId }, token: tokenC })
  check('撤销后旧链接无法再编辑', [403, 404].includes(carolSaveRevoked.status), `HTTP ${carolSaveRevoked.status}`)

  console.log('\n[兼容旧接口]')
  const legacyList = await api('/whiteboards', { token: tokenA })
  check('GET /api/whiteboards 兼容并鉴权', legacyList.payload?.code === 0 && legacyList.status === 200)
  const legacyNoAuth = await api('/whiteboards')
  check('旧接口未登录返回 401', legacyNoAuth.status === 401, `HTTP ${legacyNoAuth.status}`)
  const legacyNew = await api('/whiteboard/new', { method: 'POST', body: { title: '旧接口白板' }, token: tokenA })
  const legacyId = legacyNew.payload?.data?.boardId
  check('POST /api/whiteboard/new 兼容', legacyNew.payload?.data?.success === true && !!legacyId)
  const legacyShare = await api(`/whiteboard/generate-share?boardId=${legacyId}`, { token: tokenA })
  const legacyShareId = legacyShare.payload?.data?.shareId
  check('旧分享生成兼容', !!legacyShareId)
  const legacyByShare = await api(`/whiteboard/get-by-share?shareId=${legacyShareId}`)
  check('旧按分享查询兼容', legacyByShare.payload?.data?.role === 'viewer')
  const legacyDel = await api(`/whiteboard/${legacyId}`, { method: 'DELETE', token: tokenA })
  check('旧删除接口兼容', legacyDel.payload?.code === 0)

  console.log('\n[清理]')
  const del = await api(`/boards/${boardId}`, { method: 'DELETE', token: tokenA })
  check('删除白板', del.payload?.code === 0)
  const gone = await api(`/boards/${boardId}`, { token: tokenA })
  check('删除后不可访问', gone.status === 404, `HTTP ${gone.status}`)

  console.log('\n[AI 状态]')
  const aiStatus = await api('/ai/status', { token: tokenA })
  check('AI 状态接口可访问', aiStatus.payload?.code === 0)
  console.log(`  AI configured=${aiStatus.payload?.data?.configured} model=${aiStatus.payload?.data?.model}`)

  console.log(`\n===== 结果：${passed} 通过，${failed} 失败 =====`)
  process.exit(failed > 0 ? 1 : 0)
}

main().catch((e) => {
  console.error('测试脚本异常:', e)
  process.exit(1)
})
