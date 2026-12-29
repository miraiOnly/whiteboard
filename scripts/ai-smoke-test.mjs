// AI 真实调用验证脚本（需要后端已配置 AI_API_KEY 并重启）
// 用法：node scripts/ai-smoke-test.mjs [baseUrl]
// 退出码：0=全部通过；1=失败；2=AI 未配置（明确提示需要的环境变量）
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

async function main() {
  console.log(`=== AI 真实调用验证 @ ${BASE} ===`)
  const username = `ai_${Math.floor(Math.random() * 1679616).toString(36)}`
  const reg = await api('/auth/register', { method: 'POST', body: { username, password: 'Passw0rd!' } })
  const token = reg.payload?.data?.token
  if (!token) throw new Error('注册失败：' + JSON.stringify(reg.payload))

  const status = await api('/ai/status', { token })
  console.log(`AI 状态：configured=${status.payload?.data?.configured}, model=${status.payload?.data?.model}, baseUrl=${status.payload?.data?.baseUrl}`)
  if (!status.payload?.data?.configured) {
    console.log('\n[未配置] 请在后端环境中设置以下变量后重启后端，再重新运行本脚本：')
    console.log('  AI_API_KEY=<你的密钥>')
    console.log('  AI_BASE_URL=https://api.deepseek.com   # 或其他 OpenAI 兼容服务地址')
    console.log('  AI_MODEL=deepseek-chat')
    console.log('本地开发：在 IntelliJ 运行配置或 PowerShell 中设置环境变量后运行 spring-boot:run。')
    console.log('Docker：写入项目根目录 .env 后 docker compose up -d backend')
    process.exit(2)
  }

  const created = await api('/boards', { method: 'POST', body: { title: 'AI 验证白板' }, token })
  const boardId = created.payload?.data?.boardId
  const content = {
    version: '6.9.0',
    objects: [
      { type: 'i-text', text: '目标：完成一个在线协作白板项目', left: 80, top: 60, id: 'o1', fill: '#2c3e50' },
      { type: 'i-text', text: '待办：接入用户登录', left: 80, top: 160, id: 'o2', fill: '#2c3e50' },
      { type: 'i-text', text: '待办：实现实时协作', left: 80, top: 240, id: 'o3', fill: '#2c3e50' },
      { type: 'i-text', text: '风险：部署与测试时间不足', left: 80, top: 320, id: 'o4', fill: '#e74c3c' },
    ],
  }
  await api(`/boards/${boardId}/content`, { method: 'PUT', body: { content }, token })

  console.log('\n[1] AI 总结')
  const sum = await api('/ai/summarize', { method: 'POST', body: { boardId }, token })
  check('总结接口返回成功', sum.payload?.code === 0 && !!sum.payload?.data?.title)
  if (sum.payload?.code === 0) console.log(JSON.stringify(sum.payload.data, null, 2))

  console.log('\n[2] AI 问答（结合白板）')
  const chat = await api('/ai/chat', {
    method: 'POST',
    body: { boardId, message: '这个白板主要讲什么？有哪些待办？', history: [] },
    token,
  })
  check('问答接口返回成功', chat.payload?.code === 0 && !!chat.payload?.data?.reply)
  if (chat.payload?.code === 0) console.log(chat.payload.data.reply.slice(0, 800))

  console.log('\n[3] AI 思维导图')
  const mind = await api('/ai/mindmap', {
    method: 'POST',
    body: { boardId, topic: 'Java 后端开发学习路线' },
    token,
  })
  const nodes = mind.payload?.data?.nodes || []
  check('思维导图返回节点', mind.payload?.code === 0 && nodes.length > 1, `nodes=${nodes.length}`)
  if (nodes.length) console.log(JSON.stringify(nodes.slice(0, 5), null, 2))
  check('思维导图节点结构合法', nodes.every((n) => n.id && n.text && (n.parentId === null || typeof n.parentId === 'string')))

  console.log('\n[4] AI 内容生成（流程图）')
  const gen = await api('/ai/generate', {
    method: 'POST',
    body: { boardId, kind: 'flow', prompt: '用户注册登录流程图：访问页面→注册账号→登录→进入白板' },
    token,
  })
  const genObjs = gen.payload?.data?.objects || []
  check('生成接口返回对象', gen.payload?.code === 0 && genObjs.length > 0, `objects=${genObjs.length}`)

  console.log('\n[5] AI 整理（预览 + 应用）')
  const org = await api('/ai/organize', { method: 'POST', body: { boardId }, token })
  const groups = org.payload?.data?.groups || []
  const relations = org.payload?.data?.relations || []
  check('整理预览返回分组', org.payload?.code === 0 && groups.length > 0, `groups=${groups.length}`)
  check('整理预览返回关系数组（可为空）', Array.isArray(relations), `relations=${relations.length}`)
  if (groups.length) {
    const apply = await api('/ai/organize/apply', { method: 'POST', body: { boardId, plan: org.payload.data }, token })
    const applyData = apply.payload?.data || {}
    check('整理应用成功', apply.payload?.code === 0 && applyData.moved > 0,
      `moved=${applyData.moved}, annotations=${applyData.annotations}, relations=${applyData.relations}`)
    const after = await api(`/boards/${boardId}`, { token })
    const afterObjs = after.payload?.data?.content?.objects || []
    const realAfter = afterObjs.filter((o) => !String(o.id || '').startsWith('ai-org-'))
    const annot = afterObjs.filter((o) => String(o.id || '').startsWith('ai-org-'))
    check('整理后原对象全部保留', realAfter.length === 4, `objects=${realAfter.length}`)
    check('生成分组框与分组标题', groups.every((g) => annot.some((o) => String(o.id).startsWith('ai-org-frame-'))
        && annot.some((o) => String(o.id).startsWith('ai-org-label-') && o.text === g.name)),
      `annotations=${annot.length}`)
    const lineCount = annot.filter((o) => String(o.id).startsWith('ai-org-line-')).length
    const arrowCount = annot.filter((o) => String(o.id).startsWith('ai-org-arrow-')).length
    check('每条关系生成 1 个箭头，连线至少 1 段（可绕障拆分）', arrowCount === (applyData.relations || 0) && lineCount >= arrowCount,
      `lines=${lineCount}, arrows=${arrowCount}, relations=${applyData.relations}`)
  }

  await api(`/boards/${boardId}`, { method: 'DELETE', token })
  console.log(`\n===== AI 验证结果：${passed} 通过，${failed} 失败 =====`)
  process.exit(failed > 0 ? 1 : 0)
}

main().catch((e) => {
  console.error('AI 验证脚本异常:', e)
  process.exit(1)
})
