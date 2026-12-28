// 分享权限浏览器 E2E：
//   - 已登录的“非成员”通过 editor 分享链接进入 → 可编辑（工具栏显示）并保存成功
//   - 被加为 viewer 成员的登录用户打开白板 → 只读（无工具栏、显示只读提示）
// 用法：先启动后端(8080) 与前端 dev server(5173)，再 node e2e/share-permissions-test.mjs
import { chromium } from 'playwright-core'

const BASE = process.env.E2E_BASE || 'http://localhost:5173'
const API = process.env.E2E_API || 'http://localhost:8080'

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

async function api(p, { method = 'GET', body, token } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (token) headers.Authorization = `Bearer ${token}`
  const res = await fetch(`${API}/api${p}`, {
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

async function waitCanvas(page) {
  await page.waitForFunction(
    () => window.__wbCanvas && window.__wbCanvas.value && typeof window.__wbCanvas.value.getObjects === 'function',
    null,
    { timeout: 20000 },
  )
  await page.waitForTimeout(400)
}
async function objectCount(page) {
  return page.evaluate(() => {
    const c = window.__wbCanvas && window.__wbCanvas.value
    return c ? c.getObjects().length : -1
  })
}
async function waitWsConnected(page, timeout = 20000) {
  await page.waitForFunction(
    () => /实时协作中|实时同步中/.test(document.querySelector('.conn')?.textContent || ''),
    null,
    { timeout },
  )
}
async function drawRect(page) {
  await page.getByRole('button', { name: '矩形', exact: true }).click()
  const upper = page.locator('canvas.upper-canvas').first()
  await upper.waitFor({ state: 'visible', timeout: 10000 })
  const box = await upper.boundingBox()
  const sx = box.x + 150
  const sy = box.y + 150
  await page.mouse.move(sx, sy)
  await page.mouse.down()
  await page.mouse.move(sx + 120, sy + 80, { steps: 6 })
  await page.mouse.up()
  await page.waitForTimeout(250)
}
async function loginWithToken(page, token) {
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.evaluate((t) => localStorage.setItem('wb_token', t), token)
}

const suffix = Date.now().toString(36).slice(-5)
const password = 'Passw0rd!'

async function main() {
  console.log(`=== 分享权限浏览器 E2E @ ${BASE} ===`)
  for (let i = 0; i < 60; i++) {
    try {
      const res = await fetch(`${API}/api/test/database`)
      if (res.ok) break
    } catch {
      /* retry */
    }
    await new Promise((r) => setTimeout(r, 500))
  }

  const ownerName = `sp_owner_${suffix}`
  const guestName = `sp_guest_${suffix}`
  const viewerName = `sp_viewer_${suffix}`
  const reg = async (name) =>
    (await api('/auth/register', { method: 'POST', body: { username: name, password } })).payload?.data
  const owner = await reg(ownerName)
  const guest = await reg(guestName)
  const viewer = await reg(viewerName)

  const created = await api('/boards', { method: 'POST', body: { title: '分享权限测试白板' }, token: owner.token })
  const boardId = created.payload?.data?.boardId
  await api(`/boards/${boardId}/content`, {
    method: 'PUT',
    token: owner.token,
    body: {
      content: {
        version: '6.9.0',
        objects: [{ type: 'i-text', text: '初始内容', left: 80, top: 80, id: 's1', fill: '#2c3e50' }],
      },
    },
  })
  const editorShare = await api(`/boards/${boardId}/shares`, {
    method: 'POST',
    token: owner.token,
    body: { role: 'editor' },
  })
  const editorShareId = editorShare.payload?.data?.shareId
  check('创建 editor 分享链接', !!editorShareId)
  const addViewer = await api(`/boards/${boardId}/members`, {
    method: 'PUT',
    token: owner.token,
    body: { username: viewerName, role: 'viewer' },
  })
  check('添加 viewer 成员', addViewer.payload?.data?.role === 'viewer')

  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  try {
    // ---------- 1) 非成员 + editor 分享链接 → 可编辑 ----------
    console.log('\n[editor 分享链接（已登录非成员）]')
    const ctx1 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page1 = await ctx1.newPage()
    page1.on('dialog', (d) => d.accept())
    await loginWithToken(page1, guest.token)
    await page1.goto(`${BASE}/share/${editorShareId}`, { waitUntil: 'networkidle' })
    await waitCanvas(page1)
    await waitWsConnected(page1)
    check('editor 分享页加载初始内容', (await objectCount(page1)) === 1, `count=${await objectCount(page1)}`)
    check('editor 分享页显示编辑工具栏', (await page1.locator('.toolbar').count()) === 1)
    check('editor 分享页不显示只读提示', (await page1.locator('.readonly-banner').count()) === 0)
    await drawRect(page1)
    check('editor 分享页可绘制对象', (await objectCount(page1)) === 2, `count=${await objectCount(page1)}`)
    // 等待自动保存（通过 shareId 保存）
    await page1.waitForFunction(
      () => document.querySelector('.save-state')?.textContent?.includes('已保存'),
      null,
      { timeout: 10000 },
    )
    const saved = await api(`/boards/${boardId}`, { token: owner.token })
    check('通过 editor 分享链接的编辑已保存到数据库', saved.payload?.data?.content?.objects?.length === 2,
      `objects=${saved.payload?.data?.content?.objects?.length}`)
    const savedObj = saved.payload?.data?.content?.objects?.find((o) => o.id !== 's1')
    check('保存对象带稳定 id', !!savedObj && typeof savedObj.id === 'string' && savedObj.id.length > 0)

    // ---------- 2) viewer 成员 → 只读 ----------
    console.log('\n[viewer 成员打开个人白板]')
    const ctx2 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page2 = await ctx2.newPage()
    await loginWithToken(page2, viewer.token)
    await page2.goto(`${BASE}/board/${boardId}`, { waitUntil: 'networkidle' })
    await waitCanvas(page2)
    check('viewer 成员可见白板内容', (await objectCount(page2)) === 2, `count=${await objectCount(page2)}`)
    check('viewer 成员显示只读提示', await page2.locator('.readonly-banner').isVisible())
    check('viewer 成员无编辑工具栏', (await page2.locator('.toolbar').count()) === 0)
    check('viewer 成员标题不可编辑', await page2.locator('.title-input').isDisabled())

    // ---------- 3) 非成员直接访问白板仍被拒绝（回归） ----------
    console.log('\n[非成员直接访问]')
    const ctx3 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page3 = await ctx3.newPage()
    await loginWithToken(page3, guest.token)
    await page3.goto(`${BASE}/board/${boardId}`, { waitUntil: 'networkidle' })
    await page3.waitForTimeout(1500)
    check('非成员直接访问 /board 被拒绝', await page3.locator('.overlay-error').isVisible())

    await ctx1.close()
    await ctx2.close()
    await ctx3.close()
  } finally {
    await browser.close()
  }

  await api(`/boards/${boardId}`, { method: 'DELETE', token: owner.token })
  console.log(`\n===== 分享权限 E2E 结果：${passed} 通过，${failed} 失败 =====`)
  process.exit(failed > 0 ? 1 : 0)
}

main().catch((e) => {
  console.error('分享权限 E2E 异常:', e)
  process.exit(1)
})
