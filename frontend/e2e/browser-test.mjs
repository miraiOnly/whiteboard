// 真实浏览器端到端测试（使用系统 Edge + playwright-core）
// 先启动后端(8080) 与前端 dev server(5173)，再运行：
//   cd frontend && npm run test:e2e
import { chromium } from 'playwright-core'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const BASE = process.env.E2E_BASE || 'http://localhost:5173'
const API = process.env.E2E_API || 'http://localhost:8080'
const SHOT_DIR = path.resolve(__dirname, '../../docs/screenshots')
fs.mkdirSync(SHOT_DIR, { recursive: true })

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
  const res = await fetch(`${API}/api${path}`, {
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

const suffix = Date.now().toString(36).slice(-5)
const ownerName = `e2e_owner_${suffix}`
const editorName = `e2e_editor_${suffix}`
const password = 'Passw0rd!'
let boardId = ''
let shareViewerId = ''

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
async function shot(page, name) {
  try {
    await page.screenshot({ path: path.join(SHOT_DIR, name), fullPage: false })
  } catch {
    /* ignore */
  }
}
async function getToken(page) {
  return page.evaluate(() => localStorage.getItem('wb_token') || '')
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
async function waitObjectCount(page, expected, timeout = 12000) {
  const start = Date.now()
  while (Date.now() - start < timeout) {
    if ((await objectCount(page)) === expected) return true
    await page.waitForTimeout(250)
  }
  return false
}
async function waitBackendReady(timeoutMs = 30000) {
  const start = Date.now()
  while (Date.now() - start < timeoutMs) {
    try {
      const res = await fetch(`${API}/api/test/database`)
      if (res.ok) return true
    } catch {
      /* retry */
    }
    await sleep(500)
  }
  return false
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
  const sx = box.x + 120
  const sy = box.y + 120
  await page.mouse.move(sx, sy)
  await page.mouse.down()
  await page.mouse.move(sx + 140, sy + 90, { steps: 8 })
  await page.mouse.up()
  await page.waitForTimeout(250)
}
async function clickSticky(page) {
  await page.getByRole('button', { name: '便签', exact: true }).click()
  const upper = page.locator('canvas.upper-canvas').first()
  const box = await upper.boundingBox()
  await page.mouse.click(box.x + 480, box.y + 240)
  await page.waitForTimeout(250)
}
async function register(page, username) {
  await page.goto(`${BASE}/register`, { waitUntil: 'networkidle' })
  await page.locator('input[autocomplete="username"]').fill(username)
  await page.locator('input[autocomplete="new-password"]').first().fill(password)
  await page.locator('input[autocomplete="new-password"]').nth(1).fill(password)
  await page.getByRole('button', { name: /注册并登录/ }).click()
  await page.waitForURL((url) => url.pathname === '/', { timeout: 15000 })
  await page.waitForLoadState('networkidle')
}

async function main() {
  console.log(`=== 浏览器 E2E 测试 @ ${BASE} ===`)
  if (!(await waitBackendReady())) {
    console.error(`后端未就绪：${API}/api/test/database 无法访问，请先启动后端`)
    process.exit(1)
  }
  const browser = await chromium.launch({ channel: 'msedge', headless: true })

  try {
    // ---------- 一、未登录跳转 + 注册 + 首页 ----------
    console.log('\n[注册与登录]')
    const context1 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page1 = await context1.newPage()
    page1.on('dialog', (d) => d.accept())
    await page1.goto(BASE, { waitUntil: 'networkidle' })
    check('未登录访问首页跳转到登录页', page1.url().includes('/login'), page1.url())
    await shot(page1, '01-login.png')
    await page1.getByRole('link', { name: '立即注册' }).click()
    await page1.waitForURL('**/register')
    await page1.locator('input[autocomplete="username"]').fill(ownerName)
    await page1.locator('input[autocomplete="new-password"]').first().fill(password)
    await page1.locator('input[autocomplete="new-password"]').nth(1).fill(password)
    await page1.getByRole('button', { name: /注册并登录/ }).click()
    await page1.waitForURL((url) => url.pathname === '/', { timeout: 15000 })
    check('注册成功并进入首页', await page1.getByRole('heading', { name: '我的白板' }).isVisible())
    const tokenOwner = await getToken(page1)
    check('Token 已持久化到 localStorage', tokenOwner.length > 20)
    await shot(page1, '02-home-empty.png')

    // ---------- 二、创建白板 + 绘图 + 自动保存 ----------
    console.log('\n[白板编辑]')
    await page1.getByRole('button', { name: /新建白板/ }).click()
    await page1.waitForURL(/\/board\//, { timeout: 15000 })
    boardId = page1.url().split('/board/')[1]
    await waitCanvas(page1)
    await drawRect(page1)
    await clickSticky(page1)
    check('画布绘制出两个对象', (await objectCount(page1)) === 2, `count=${await objectCount(page1)}`)

    // 重命名
    const newTitle = 'E2E 测试白板 ' + suffix
    await page1.locator('.title-input').fill(newTitle)
    await page1.locator('.title-input').press('Enter')
    await page1.waitForTimeout(600)

    // 等待自动保存完成
    await page1.waitForFunction(
      () => document.querySelector('.save-state')?.textContent?.includes('已保存'),
      null,
      { timeout: 10000 },
    )
    const saved = await api(`/boards/${boardId}`, { token: tokenOwner })
    check('画布内容已自动保存到数据库', saved.payload?.data?.content?.objects?.length === 2,
      `objects=${saved.payload?.data?.content?.objects?.length}`)
    check('标题修改已保存', saved.payload?.data?.title === newTitle)
    const savedObjs = saved.payload?.data?.content?.objects || []
    check('保存的对象带稳定 id', savedObjs.every((o) => typeof o.id === 'string' && o.id.length > 0))

    // 刷新恢复
    await page1.reload({ waitUntil: 'networkidle' })
    await waitCanvas(page1)
    check('刷新后画布内容恢复', (await objectCount(page1)) === 2, `count=${await objectCount(page1)}`)
    await shot(page1, '03-editor.png')

    // ---------- 三、首页 + 分享 ----------
    console.log('\n[首页与分享]')
    await page1.getByRole('button', { name: /我的白板/ }).click()
    await page1.waitForURL((url) => url.pathname === '/', { timeout: 10000 })
    await page1.waitForLoadState('networkidle')
    await page1.locator('.board-card').first().waitFor({ state: 'visible', timeout: 10000 })
    await page1.getByText(newTitle).first().waitFor({ state: 'visible', timeout: 10000 })
    check('首页显示新建白板', await page1.getByText(newTitle).first().isVisible())
    await shot(page1, '04-home-boards.png')

    await page1.getByRole('button', { name: '分享' }).first().click()
    await page1.locator('.modal').waitFor({ state: 'visible' })
    await page1.getByRole('button', { name: '生成链接' }).click()
    await page1.locator('.share-url').first().waitFor({ state: 'visible', timeout: 8000 })
    const shareUrl = (await page1.locator('.share-url').first().textContent()).trim()
    shareViewerId = shareUrl.split('/share/')[1]
    check('生成 viewer 分享链接', shareUrl.includes('/share/'), shareUrl)
    await shot(page1, '05-share-dialog.png')
    await page1.locator('.modal-close').click()

    // ---------- 四、匿名分享查看（第二个浏览器上下文） ----------
    console.log('\n[分享访问（匿名）]')
    const context2 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page2 = await context2.newPage()
    await page2.goto(`${BASE}/share/${shareViewerId}`, { waitUntil: 'networkidle' })
    await waitCanvas(page2)
    await waitWsConnected(page2)
    check('匿名访问分享页可加载内容', (await objectCount(page2)) === 2, `count=${await objectCount(page2)}`)
    check('匿名访问显示只读提示', await page2.locator('.readonly-banner').isVisible())
    await shot(page2, '06-share-view.png')

    // ---------- 五、实时协作：owner 继续编辑，匿名分享页实时看到 ----------
    console.log('\n[实时协作]')
    const card = page1.locator('.board-card', { hasText: newTitle }).first()
    await card.getByRole('button', { name: '打开' }).click()
    await page1.waitForURL(/\/board\//, { timeout: 10000 })
    await waitCanvas(page1)
    await waitWsConnected(page1)
    await drawRect(page1)
    const liveSeenByViewer = await waitObjectCount(page2, 3, 8000)
    check('匿名分享页实时看到 owner 新绘制的对象', liveSeenByViewer, `viewer count=${await objectCount(page2)}`)
    check('owner 端对象数为 3', (await objectCount(page1)) === 3)

    // 远端光标：owner 在画布移动鼠标，匿名分享页显示对方光标
    const upper1 = page1.locator('canvas.upper-canvas').first()
    const box1 = await upper1.boundingBox()
    await page1.mouse.move(box1.x + 300, box1.y + 200)
    await page1.mouse.move(box1.x + 322, box1.y + 222)
    await page2.locator('.remote-cursor').first().waitFor({ timeout: 8000 })
    check('远端光标实时显示', true)

    // ---------- 五-1、断线自动重连 ----------
    console.log('\n[断线重连]')
    // 先等待自动保存完成，避免重连后的全量拉取丢失未保存操作
    await page1.waitForFunction(
      () => document.querySelector('.save-state')?.textContent?.includes('已保存'),
      null,
      { timeout: 10000 },
    )
    await page1.evaluate(() => {
      const collab = window.__getWbCollab && window.__getWbCollab()
      if (collab && collab.ws) collab.ws.close()
    })
    await page1.waitForFunction(() => document.querySelector('.conn')?.textContent?.includes('重连中'), null, { timeout: 5000 }).catch(() => {})
    await page1.waitForFunction(() => document.querySelector('.conn')?.textContent?.includes('实时协作中'), null, { timeout: 15000 })
    // 等待重连后的全量同步完成（同步遮罩消失）且画布恢复为 3 个对象
    await page1.waitForFunction(() => !(window.__getWbSyncing && window.__getWbSyncing()), null, { timeout: 10000 })
    await page1.waitForFunction(
      () => window.__wbCanvas?.value?.getObjects?.().length === 3,
      null,
      { timeout: 10000 },
    )
    check('WebSocket 断线后自动重连并恢复画布', true)
    await drawRect(page1)
    const afterReconnectSync = await waitObjectCount(page2, 4, 8000)
    check('重连后新的编辑继续实时同步', afterReconnectSync, `viewer count=${await objectCount(page2)}`)

    // ---------- 六、第二个登录用户 + 成员授权 + 双端实时协作 ----------
    console.log('\n[成员授权与多人编辑]')
    const context3 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page3 = await context3.newPage()
    await register(page3, editorName)
    await page3.goto(`${BASE}/board/${boardId}`, { waitUntil: 'networkidle' })
    await page3.waitForTimeout(1200)
    check('非成员访问白板被拒绝', await page3.locator('.overlay-error').isVisible())

    // owner 添加 editor 成员
    await page1.getByRole('button', { name: /我的白板/ }).click()
    await page1.waitForURL((url) => url.pathname === '/', { timeout: 10000 })
    await page1.waitForLoadState('networkidle')
    await page1.getByRole('button', { name: '成员' }).first().click()
    await page1.locator('.modal').waitFor({ state: 'visible' })
    await page1.locator('.add-row input').fill(editorName)
    await page1.getByRole('button', { name: '添加' }).click()
    await page1.waitForTimeout(800)
    check('成员添加成功', await page1.locator('.member-item', { hasText: editorName }).isVisible())
    await page1.locator('.modal-close').click()

    // owner 重新打开白板，准备验证双向实时同步
    const ownerCard = page1.locator('.board-card', { hasText: newTitle }).first()
    await ownerCard.getByRole('button', { name: '打开' }).click()
    await page1.waitForURL(/\/board\//, { timeout: 10000 })
    await waitCanvas(page1)
    await waitWsConnected(page1)

    await page3.reload({ waitUntil: 'networkidle' })
    await waitCanvas(page3)
    await waitWsConnected(page3)
    check('editor 成员可以打开白板', !(await page3.locator('.overlay-error').isVisible()))
    await drawRect(page3)
    check('editor 绘制成功', (await objectCount(page3)) === 5, `count=${await objectCount(page3)}`)
    const ownerSeesEditor = await waitObjectCount(page1, 5, 8000)
    check('owner 实时看到 editor 的操作', ownerSeesEditor, `count=${await objectCount(page1)}`)
    const viewerSeesEditor = await waitObjectCount(page2, 5, 8000)
    check('匿名分享页实时看到 editor 的操作', viewerSeesEditor)
    check('协作在线状态为实时协作中', (await page1.locator('.conn').textContent()).includes('实时协作中'))
    const avatarCount = await page1.locator('.members .avatar').count()
    check('在线成员头像显示', avatarCount >= 1, `avatars=${avatarCount}`)

    // 权限：匿名分享页无工具栏
    check('匿名只读用户无编辑工具栏', (await page2.locator('.toolbar').count()) === 0)

    // ---------- 七、AI 面板（根据后端是否配置 AI 分别验证） ----------
    console.log('\n[AI 面板]')
    await page1.getByRole('button', { name: /AI 助手/ }).click()
    await page1.locator('.ai-panel').waitFor({ state: 'visible' })
    check('AI 面板打开', await page1.locator('.ai-panel').isVisible())
    const aiStatusResp = await page1.evaluate(async () => {
      const res = await fetch('/api/ai/status', {
        headers: { Authorization: 'Bearer ' + (localStorage.getItem('wb_token') || '') },
      })
      return res.json()
    })
    if (aiStatusResp?.data?.configured) {
      // 已配置（真实模型或 Mock 提供方）：不显示配置警告，面板显示模型名
      check('AI 已配置时不显示配置提示', (await page1.locator('.ai-warning').count()) === 0)
      check('AI 面板显示模型名称', ((await page1.locator('.ai-model').textContent()) || '').length > 0)
    } else {
      // 未配置：显示配置指引，调用返回明确错误（不伪造成功）
      const aiWarn = await page1.locator('.ai-warning').count()
      check('未配置 AI Key 时显示配置提示', aiWarn === 1)
      await page1.getByRole('button', { name: '总结当前白板' }).click()
      await page1.waitForTimeout(1500)
      const toastsText = await page1.locator('.toast').allTextContents()
      check('未配置 AI 时调用返回明确错误提示', toastsText.some((t) => t.includes('AI') && (t.includes('未配置') || t.includes('AI_API_KEY'))),
        toastsText.join(' | '))
    }
    await shot(page1, '07-ai-panel.png')

    // ---------- 八、分享撤销后失效 ----------
    console.log('\n[分享撤销]')
    await page1.getByRole('button', { name: /我的白板/ }).click()
    await page1.waitForURL((url) => url.pathname === '/', { timeout: 10000 })
    await page1.waitForLoadState('networkidle')
    await page1.getByRole('button', { name: '分享' }).first().click()
    await page1.locator('.modal').waitFor({ state: 'visible' })
    await page1.locator('.share-item .btn-danger').first().click()
    await page1.waitForTimeout(800)
    await page1.locator('.modal-close').click()
    await page2.reload({ waitUntil: 'networkidle' })
    await page2.waitForTimeout(800)
    check('分享撤销后访问链接显示错误', await page2.locator('.share-error').isVisible())

    // ---------- 九、删除白板 ----------
    console.log('\n[删除白板]')
    await page1.getByRole('button', { name: '删除' }).first().click()
    await page1.waitForTimeout(1000)
    check('删除后首页不再显示该白板', (await page1.getByText(newTitle).count()) === 0)

    // 清理其他账号创建的白板（如存在）
    const listEditor = await api('/boards', { token: await getToken(page3) })
    for (const b of listEditor.payload?.data || []) {
      // editor 删不了 owner 的白板，这里仅做记录
    }
    await context1.close()
    await context2.close()
    await context3.close()
  } finally {
    await browser.close()
  }

  console.log(`\n===== E2E 结果：${passed} 通过，${failed} 失败 =====`)
  process.exit(failed > 0 ? 1 : 0)
}

main().catch((e) => {
  console.error('E2E 脚本异常:', e)
  process.exit(1)
})
