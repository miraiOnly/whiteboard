// ============================================================
// Mock OpenAI 兼容模型服务 —— 仅用于集成测试 / 离线演示
// 不要把它当作“真实 AI”：它返回固定结构数据，用于验证
// 后端请求/解析/校验与前端 AI 面板渲染、预览、应用的完整链路。
//
// 用法：
//   node scripts/mock-llm-server.mjs            # 默认 127.0.0.1:8099
//   MOCK_LLM_PORT=8099 MOCK_LLM_KEY=mock-test-key node scripts/mock-llm-server.mjs
//
// 搭配后端：
//   AI_API_KEY=mock-test-key AI_BASE_URL=http://127.0.0.1:8099 <启动后端>
// ============================================================
import http from 'node:http'

const PORT = Number(process.env.MOCK_LLM_PORT || 8099)
const KEY = process.env.MOCK_LLM_KEY || 'mock-test-key'

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj)
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) })
  res.end(body)
}

function completion(model, content) {
  return {
    id: 'chatcmpl-mock',
    object: 'chat.completion',
    created: Math.floor(Date.now() / 1000),
    model,
    choices: [{ index: 0, message: { role: 'assistant', content }, finish_reason: 'stop' }],
    usage: { prompt_tokens: 0, completion_tokens: 0, total_tokens: 0 },
  }
}

function summarize() {
  return {
    title: 'Mock 白板总结',
    keyPoints: ['要点一：白板包含文本与图形对象', '要点二：用于验证 AI 链路'],
    conclusion: '结论：AI 链路（Mock 提供方）工作正常',
    todos: ['待办一：接入真实模型 Key 后复测'],
  }
}

function mindmap() {
  return {
    nodes: [
      { id: 'n1', text: 'Java 学习路线', parentId: null },
      { id: 'n2', text: '基础语法', parentId: 'n1' },
      { id: 'n3', text: 'Spring Boot', parentId: 'n1' },
      { id: 'n4', text: '数据库', parentId: 'n1' },
      { id: 'n5', text: 'JVM 基础', parentId: 'n2' },
      { id: 'n6', text: 'MyBatis', parentId: 'n4' },
    ],
  }
}

function generateFlow() {
  return {
    title: 'Mock 流程图',
    objects: [
      { kind: 'shape', text: 'Mock 步骤一', x: 200, y: 320, width: 160, height: 70 },
      { kind: 'shape', text: 'Mock 步骤二', x: 460, y: 320, width: 160, height: 70 },
      { kind: 'line', fromIndex: 0, toIndex: 1 },
      { kind: 'sticky', text: 'Mock 便签', x: 760, y: 320, width: 180, height: 100, color: '#f1c40f' },
    ],
  }
}

function organize(userPrompt) {
  // 从后端发来的紧凑对象清单中提取 id
  const ids = [...userPrompt.matchAll(/"id"\s*:\s*"([^"]+)"/g)].map((m) => m[1])
  const groups = []
  if (ids.length > 0) {
    const half = Math.ceil(ids.length / 2)
    groups.push({ name: 'Mock 分组一', objectIds: ids.slice(0, half), targetLeft: 80, targetTop: 80 })
    if (ids.length > half) {
      groups.push({ name: 'Mock 分组二', objectIds: ids.slice(half), targetLeft: 80, targetTop: 480 })
    }
  }
  // 逻辑关系（用于验证关系连线）：首两个对象、以及第二组首尾对象
  const relations = []
  if (ids.length >= 2) {
    relations.push({ fromId: ids[0], toId: ids[1], label: '关联' })
  }
  if (ids.length >= 4) {
    relations.push({ fromId: ids[2], toId: ids[ids.length - 1], label: '后续' })
  }
  return { groups, relations, note: 'Mock 整理：按对象顺序分为两组，并标注两条逻辑关系' }
}

const server = http.createServer((req, res) => {
  if (req.method === 'POST' && req.url === '/chat/completions') {
    let body = ''
    req.on('data', (c) => {
      body += c
    })
    req.on('end', () => {
      const auth = req.headers.authorization || ''
      if (auth !== `Bearer ${KEY}`) {
        console.log('[mock-llm] 401：Authorization 与 MOCK_LLM_KEY 不一致')
        return sendJson(res, 401, { error: { message: 'invalid api key' } })
      }
      let payload
      try {
        payload = JSON.parse(body)
      } catch {
        return sendJson(res, 400, { error: { message: 'invalid json' } })
      }
      const messages = Array.isArray(payload.messages) ? payload.messages : []
      const system = (messages.find((m) => m.role === 'system')?.content) || ''
      const user = (messages.filter((m) => m.role !== 'system').pop()?.content) || ''

      let kind
      let content
      if (system.includes('白板内容分析助手')) {
        kind = 'summarize'
        content = JSON.stringify(summarize())
      } else if (system.includes('思维导图生成助手')) {
        kind = 'mindmap'
        content = JSON.stringify(mindmap())
      } else if (system.includes('白板内容生成助手')) {
        kind = 'generate'
        content = JSON.stringify(generateFlow())
      } else if (system.includes('白板整理助手')) {
        kind = 'organize'
        content = JSON.stringify(organize(user))
      } else {
        kind = 'chat'
        content = `这是 Mock 模型的回答（非真实大模型）：白板内容已提供上下文，共 ${messages.length} 条消息。`
      }

      console.log(
        `[mock-llm] ${kind} 请求：model=${payload.model}, messages=${messages.length}, jsonMode=${!!payload.response_format}`,
      )
      sendJson(res, 200, completion(payload.model || 'mock-model', content))
    })
    return
  }
  sendJson(res, 404, { error: { message: 'not found' } })
})

server.listen(PORT, '127.0.0.1', () => {
  console.log(`Mock LLM 服务运行在 http://127.0.0.1:${PORT}（确定性响应，仅用于集成测试，非真实模型）`)
  console.log(`期望的 API Key：${KEY}（通过环境变量 MOCK_LLM_KEY 修改）`)
})
