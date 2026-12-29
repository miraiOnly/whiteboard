// AI 面板端到端测试（需要后端配置 AI —— 可用 scripts/mock-llm-server.mjs 做集成验证）
// 用法：
//   1) node scripts/mock-llm-server.mjs
//   2) 后端以 AI_API_KEY=mock-test-key AI_BASE_URL=http://127.0.0.1:8099 启动
//   3) cd frontend && npm run dev
//   4) node e2e/ai-panel-test.mjs
// 注意：Mock 提供方返回固定结构数据，本测试验证的是“链路与渲染”，不代表真实模型效果。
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

async function main() {
  console.log(`=== AI 面板 E2E（需要后端已配置 AI / Mock 提供方）@ ${BASE} ===`)
  // 等待后端就绪
  for (let i = 0; i < 60; i++) {
    try {
      const res = await fetch(`${API}/api/test/database`)
      if (res.ok) break
    } catch {
      /* retry */
    }
    await new Promise((r) => setTimeout(r, 500))
  }
  const username = `aipanel_${Math.floor(Math.random() * 1679616).toString(36)}`
  const reg = await api('/auth/register', { method: 'POST', body: { username, password: 'Passw0rd!' } })
  const token = reg.payload?.data?.token
  if (!token) throw new Error('注册失败：' + JSON.stringify(reg.payload))

  const status = await api('/ai/status', { token })
  if (!status.payload?.data?.configured) {
    console.error('\n后端未配置 AI。请先启动 Mock 提供方并用 AI_BASE_URL/AI_API_KEY 重启后端：')
    console.error('  1) node scripts/mock-llm-server.mjs')
    console.error('  2) 后端环境变量：AI_API_KEY=mock-test-key  AI_BASE_URL=http://127.0.0.1:8099')
    process.exit(2)
  }

  // 通过 API 准备白板内容（3 个带 id 的对象）
  const created = await api('/boards', { method: 'POST', body: { title: 'AI 面板测试白板' }, token })
  const boardId = created.payload?.data?.boardId
  const initialContent = {
    version: '6.9.0',
    objects: [
      { type: 'i-text', text: '目标：上线 MVP', left: 80, top: 80, id: 'm1', fill: '#2c3e50' },
      { type: 'i-text', text: '待办：接入登录', left: 80, top: 160, id: 'm2', fill: '#2c3e50' },
      { type: 'rect', left: 320, top: 100, width: 120, height: 80, id: 'm3', stroke: '#3498db', fill: 'rgba(52,152,219,0.08)' },
    ],
  }
  await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content: initialContent }, token })

  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  try {
    const context = await browser.newContext({ viewport: { width: 1500, height: 950 } })
    const page = await context.newPage()
    page.on('dialog', (d) => d.accept())

    await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
    await page.evaluate((t) => localStorage.setItem('wb_token', t), token)
    await page.goto(`${BASE}/board/${boardId}`, { waitUntil: 'networkidle' })
    await waitCanvas(page)
    check('初始画布加载 3 个对象', (await objectCount(page)) === 3, `count=${await objectCount(page)}`)

    // ---------- 打开 AI 面板 ----------
    console.log('\n[AI 面板加载]')
    await page.getByRole('button', { name: /AI 助手/ }).click()
    await page.locator('.ai-panel').waitFor({ state: 'visible', timeout: 10000 })
    await page.waitForTimeout(600)
    check('AI 面板打开', await page.locator('.ai-panel').isVisible())
    check('AI 已配置（无“未配置”提示）', (await page.locator('.ai-warning').count()) === 0)
    check('面板显示模型名称', ((await page.locator('.ai-model').textContent()) || '').length > 0)

    // ---------- 总结 ----------
    console.log('\n[AI 总结]')
    await page.getByRole('button', { name: '总结当前白板' }).click()
    await page.locator('.ai-result h4').waitFor({ state: 'visible', timeout: 20000 })
    check('总结结果显示主题', (await page.locator('.ai-result h4').textContent()).includes('Mock 白板总结'))
    check('总结显示要点/结论/待办', (await page.locator('.ai-result .ai-list li').count()) >= 1)

    // ---------- 问答 ----------
    console.log('\n[AI 问答]')
    await page.locator('.ai-tab', { hasText: '问答' }).click()
    await page.locator('.chat-input-row textarea').fill('白板讲了什么？')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    // 先等待出现“非思考中”的真实回复（避免匹配到加载占位气泡）
    await page.waitForFunction(
      () => {
        const els = [...document.querySelectorAll('.chat-msg.assistant .chat-content')]
        return els.length > 0 && els.some((el) => !el.textContent.includes('思考中'))
      },
      null,
      { timeout: 20000 },
    )
    const replyText = await page.locator('.chat-msg.assistant .chat-content').last().textContent()
    check('问答返回并展示回复', replyText.includes('Mock 模型'), replyText.slice(0, 60))
    check('用户消息显示在对话中', (await page.locator('.chat-msg.user').count()) === 1)

    // ---------- 思维导图 ----------
    console.log('\n[AI 思维导图]')
    await page.locator('.ai-tab', { hasText: '导图' }).click()
    await page.locator('.ai-body input.input').fill('Java 后端学习路线')
    await page.getByRole('button', { name: '生成思维导图' }).click()
    await page.waitForFunction(() => window.__wbCanvas?.value?.getObjects?.().length === 14, null, { timeout: 20000 })
    check('思维导图渲染到画布（6 节点 + 5 连线 = 11 个对象）', (await objectCount(page)) === 14, `count=${await objectCount(page)}`)

    // ---------- 内容生成 ----------
    console.log('\n[AI 内容生成]')
    await page.locator('.ai-tab', { hasText: '生成' }).click()
    await page.locator('.ai-body select').selectOption('flow')
    await page.locator('.ai-body textarea').fill('生成一个注册登录流程图')
    await page.getByRole('button', { name: '生成并添加到画布' }).click()
    await page.waitForFunction(() => window.__wbCanvas?.value?.getObjects?.().length === 18, null, { timeout: 20000 })
    check('生成内容渲染到画布（2 形状 + 1 连线 + 1 便签 = 4 个对象）', (await objectCount(page)) === 18, `count=${await objectCount(page)}`)

    // ---------- 智能整理 ----------
    console.log('\n[AI 智能整理：预览 → 确认应用]')
    await page.locator('.ai-tab', { hasText: '整理' }).click()
    await page.getByRole('button', { name: '生成整理方案' }).click()
    await page.locator('.org-group').first().waitFor({ timeout: 20000 })
    const groupCount = await page.locator('.org-group').count()
    check('整理预览展示分组', groupCount >= 1, `groups=${groupCount}`)
    const previewText = await page.locator('.ai-result').textContent()
    check('整理预览显示逻辑关系（含关系标签）', previewText.includes('逻辑关系') && previewText.includes('关联'), previewText.slice(0, 80))
    check('预览未修改画布（仍为 18 个对象）', (await objectCount(page)) === 18)

    const before = await api(`/boards/${boardId}`, { token })
    const beforeObjs = before.payload?.data?.content?.objects || []
    check('整理前白板已保存 18 个对象', beforeObjs.length === 18, `objects=${beforeObjs.length}`)
    const beforeMap = new Map(beforeObjs.map((o) => [o.id, { left: o.left, top: o.top }]))

    await page.getByRole('button', { name: '确认应用整理' }).click()
    await page.locator('.toast', { hasText: '整理已应用' }).waitFor({ timeout: 20000 })

    // 应用后标注数量取决于连线是否需要绕障（折线会拆成多段），以数据库结果为准等待画布重载完成
    const after = await api(`/boards/${boardId}`, { token })
    const afterObjs = after.payload?.data?.content?.objects || []
    await page.waitForFunction(
      (expected) => window.__wbCanvas?.value?.getObjects?.().length === expected,
      afterObjs.length,
      { timeout: 20000 },
    )
    check('确认后画布重新加载为数据库最新内容（原对象 + 分组/关系标注）', (await objectCount(page)) === afterObjs.length,
      `count=${afterObjs.length}`)
    const realAfter = afterObjs.filter((o) => !String(o.id || '').startsWith('ai-org-'))
    const annotObjs = afterObjs.filter((o) => String(o.id || '').startsWith('ai-org-'))
    const moved = realAfter.filter((o) => {
      const b = beforeMap.get(o.id)
      return b && (Math.abs(b.left - o.left) > 0.5 || Math.abs(b.top - o.top) > 0.5)
    }).length
    check('应用后原对象位置确实发生移动（网格重排）', moved >= 2, `moved=${moved}`)
    check('应用后原始 18 个对象全部保留', realAfter.length === 18, `objects=${realAfter.length}`)
    check('生成 2 个分组框与 2 个分组标题', annotObjs.filter((o) => String(o.id).startsWith('ai-org-frame-')).length === 2
      && annotObjs.filter((o) => String(o.id).startsWith('ai-org-label-')).length === 2,
      `annotations=${annotObjs.length}`)
    const lineCount = annotObjs.filter((o) => String(o.id).startsWith('ai-org-line-')).length
    const arrowCount = annotObjs.filter((o) => String(o.id).startsWith('ai-org-arrow-')).length
    check('每条关系生成 1 个箭头，连线至少 1 段（可绕障拆分为多段）', arrowCount === 2 && lineCount >= 2,
      `lines=${lineCount}, arrows=${arrowCount}`)
    const frameIds = annotObjs.filter((o) => String(o.id).startsWith('ai-org-frame-')).map((o) => o.id)
    check('分组框位于底层（内容顺序前 2 个）', afterObjs[0].id === frameIds[0] && afterObjs[1].id === frameIds[1])
    const idxFirstReal = afterObjs.findIndex((o) => !String(o.id || '').startsWith('ai-org-'))
    const idxLastLine = Math.max(
      ...afterObjs.map((o, i) => (String(o.id || '').startsWith('ai-org-line-') || String(o.id || '').startsWith('ai-org-arrow-') ? i : -1)),
    )
    const idxFirstLabel = afterObjs.findIndex((o) => String(o.id || '').startsWith('ai-org-label-') || String(o.id || '').startsWith('ai-org-rel-label-'))
    check('层次：分组框→连线→对象→标题/标签', idxLastLine < idxFirstReal && idxFirstReal < idxFirstLabel,
      `lastLine=${idxLastLine}, firstReal=${idxFirstReal}, firstLabel=${idxFirstLabel}`)

    // 截图
    await page.locator('.ai-tab', { hasText: '总结' }).click()
    await page.waitForTimeout(400)
    if (process.env.AI_E2E_DEBUG) {
      const dbg = await page.evaluate(() => {
        const textareas = [...document.querySelectorAll('textarea')].map((t) => ({
          cls: t.className,
          style: t.getAttribute('style'),
          rect: t.getBoundingClientRect().toJSON(),
          value: (t.value || '').slice(0, 30),
        }))
        const c = window.__wbCanvas && window.__wbCanvas.value
        const objects = c
          ? c.getObjects().map((o) => ({
              id: o.id,
              type: o.type,
              left: o.left,
              top: o.top,
              fill: typeof o.fill === 'string' ? o.fill : null,
              text: o.text ? String(o.text).slice(0, 20) : null,
            }))
          : []
        return { textareas, objects }
      })
      console.log('[AI_E2E_DEBUG]', JSON.stringify(dbg, null, 2))
    }
    await page.screenshot({ path: path.join(SHOT_DIR, '08-ai-summary.png') }).catch(() => {})

    await context.close()
  } finally {
    await browser.close()
  }

  await api(`/boards/${boardId}`, { method: 'DELETE', token })
  console.log(`\n===== AI 面板 E2E 结果：${passed} 通过，${failed} 失败 =====`)
  process.exit(failed > 0 ? 1 : 0)
}

main().catch((e) => {
  console.error('AI 面板 E2E 脚本异常:', e)
  process.exit(1)
})
