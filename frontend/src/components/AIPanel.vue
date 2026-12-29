<template>
  <aside class="ai-panel">
    <div class="ai-head">
      <div class="ai-title">
        <span>✨ AI 助手</span>
        <span v-if="aiStatus" class="ai-model" :title="aiStatus.baseUrl">{{ aiStatus.model }}</span>
      </div>
      <button class="modal-close" @click="$emit('close')">×</button>
    </div>

    <div v-if="aiStatus && !aiStatus.configured" class="ai-warning">
      AI 服务未配置：请在服务端设置环境变量 <code>AI_API_KEY</code>（可选 <code>AI_BASE_URL</code>、<code>AI_MODEL</code>）后重启后端。
    </div>

    <nav class="ai-tabs">
      <button v-for="t in tabs" :key="t.key" class="ai-tab" :class="{ active: tab === t.key }" @click="tab = t.key">
        {{ t.label }}
      </button>
    </nav>

    <div class="ai-body">
      <!-- 总结 -->
      <section v-if="tab === 'summary'">
        <p class="ai-desc">读取当前白板的文字与对象，生成主题、核心观点、结论和待办事项。</p>
        <button class="btn btn-primary btn-block" :disabled="busy.summary" @click="runSummary">
          {{ busy.summary ? 'AI 总结中…' : '总结当前白板' }}
        </button>
        <div v-if="summary" class="ai-result">
          <h4>{{ summary.title }}</h4>
          <div class="ai-label">核心观点</div>
          <ul class="ai-list">
            <li v-for="(p, i) in summary.keyPoints" :key="i">{{ p }}</li>
          </ul>
          <template v-if="summary.conclusion">
            <div class="ai-label">结论</div>
            <p class="ai-text">{{ summary.conclusion }}</p>
          </template>
          <template v-if="summary.todos && summary.todos.length">
            <div class="ai-label">待办</div>
            <ul class="ai-list todo">
              <li v-for="(t, i) in summary.todos" :key="i">{{ t }}</li>
            </ul>
          </template>
          <div class="text-muted">基于 {{ summary.objectCount }} 个画布对象</div>
        </div>
      </section>

      <!-- 问答 -->
      <section v-if="tab === 'chat'" class="chat-section">
        <div class="chat-messages">
          <div v-if="chatMessages.length === 0" class="ai-empty">
            向 AI 提问，回答会结合当前白板内容。<br />
            例如：“帮我总结所有观点”“这些内容有哪些逻辑问题”“根据白板生成行动计划”
          </div>
          <div v-for="(m, i) in chatMessages" :key="i" class="chat-msg" :class="m.role">
            <div class="chat-role">{{ m.role === 'user' ? '我' : 'AI' }}</div>
            <div class="chat-content">{{ m.content }}</div>
          </div>
          <div v-if="busy.chat" class="chat-msg assistant">
            <div class="chat-role">AI</div>
            <div class="chat-content"><span class="spinner"></span> 思考中…</div>
          </div>
        </div>
        <div class="chat-input-row">
          <textarea
            v-model="chatInput"
            class="textarea"
            rows="2"
            placeholder="输入问题，Enter 发送（Shift+Enter 换行）"
            @keydown.enter.exact.prevent="sendChat"
          ></textarea>
          <button class="btn btn-primary" :disabled="busy.chat || !chatInput.trim()" @click="sendChat">发送</button>
        </div>
      </section>

      <!-- 思维导图 -->
      <section v-if="tab === 'mindmap'">
        <p class="ai-desc">输入主题，AI 生成层级思维导图，自动绘制为可编辑的画布对象（节点 + 连线）。</p>
        <div class="field">
          <label>主题</label>
          <input v-model.trim="topic" class="input" placeholder="例如：Java 后端开发学习路线" @keyup.enter="runMindmap" />
        </div>
        <button class="btn btn-primary btn-block" :disabled="busy.mindmap || !topic" @click="runMindmap">
          {{ busy.mindmap ? '生成中…' : '生成思维导图' }}
        </button>
        <div v-if="mindmapPreview" class="ai-result">
          <div class="ai-label">已生成并绘制 {{ mindmapPreview.length }} 个节点</div>
          <ul class="ai-list">
            <li v-for="n in mindmapPreview.slice(0, 12)" :key="n.id">
              {{ n.parentId ? '↳ ' : '★ ' }}{{ n.text }}
            </li>
          </ul>
          <div class="text-muted">节点可直接在画布上拖动、编辑样式。</div>
        </div>
      </section>

      <!-- 内容生成 -->
      <section v-if="tab === 'generate'">
        <p class="ai-desc">根据主题生成可编辑的白板内容（便签、流程图形、文本）。</p>
        <div class="field">
          <label>内容类型</label>
          <select v-model="genKind" class="select">
            <option value="sticky">头脑风暴便签</option>
            <option value="flow">项目流程图</option>
            <option value="plan">学习计划</option>
            <option value="structure">知识点结构</option>
          </select>
        </div>
        <div class="field">
          <label>描述</label>
          <textarea v-model.trim="genPrompt" class="textarea" rows="3" placeholder="例如：生成一个用户注册登录的业务流程图"></textarea>
        </div>
        <button class="btn btn-primary btn-block" :disabled="busy.generate || !genPrompt" @click="runGenerate">
          {{ busy.generate ? '生成中…' : '生成并添加到画布' }}
        </button>
        <div v-if="generatedInfo" class="ai-result">
          <div class="ai-label">{{ generatedInfo.title }}</div>
          <div class="text-muted">已添加 {{ generatedInfo.count }} 个对象到画布</div>
        </div>
      </section>

      <!-- 智能整理 -->
      <section v-if="tab === 'organize'">
        <p class="ai-desc">
          AI 按主题分组并识别对象间逻辑关系。确认后会把每组按网格重新排布，生成分组框/标题，并按关系绘制带箭头的连线。先预览，确认后才会修改画布。
        </p>
        <button class="btn btn-primary btn-block" :disabled="busy.organize" @click="runOrganize">
          {{ busy.organize ? '分析白板中…' : '生成整理方案' }}
        </button>
        <div v-if="organizePlan" class="ai-result">
          <div v-if="organizePlan.note" class="ai-text">{{ organizePlan.note }}</div>
          <div v-for="(g, gi) in organizePlan.groups" :key="gi" class="org-group">
            <div class="org-group-head">
              <strong>{{ g.name }}</strong>
              <span class="text-muted">{{ g.objectIds.length }} 个对象 → ({{ Math.round(g.targetLeft) }}, {{ Math.round(g.targetTop) }})</span>
            </div>
            <div class="org-items">
              <span v-for="id in g.objectIds" :key="id" class="org-item">{{ previewObject(id) }}</span>
            </div>
          </div>
          <template v-if="organizePlan.relations && organizePlan.relations.length">
            <div class="ai-label">逻辑关系（{{ organizePlan.relations.length }} 条）</div>
            <ul class="ai-list">
              <li v-for="(r, ri) in organizePlan.relations" :key="ri">
                {{ previewObject(r.fromId) }} → {{ previewObject(r.toId) }}<span v-if="r.label">（{{ r.label }}）</span>
              </li>
            </ul>
          </template>
          <div v-else class="ai-label">逻辑关系：未识别到明确的逻辑关系</div>
          <div class="org-actions">
            <button class="btn btn-ghost btn-sm" :disabled="busy.apply" @click="organizePlan = null">放弃</button>
            <button class="btn btn-success btn-sm" :disabled="busy.apply || !canEdit" @click="applyOrganize">
              {{ busy.apply ? '应用中…' : '确认应用整理' }}
            </button>
          </div>
          <div v-if="!canEdit" class="text-muted">当前为只读权限，不能应用整理方案。</div>
        </div>
      </section>
    </div>
  </aside>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { api } from '../api/http'
import { toastError, toastSuccess } from '../composables/useToast'

const props = defineProps({
  boardId: { type: String, required: true },
  shareId: { type: String, default: '' },
  canEdit: { type: Boolean, default: false },
  ensureSaved: { type: Function, default: null },
  getObjectText: { type: Function, default: null },
})
const emit = defineEmits(['close', 'apply-mindmap', 'apply-generated', 'refreshed'])

const tabs = [
  { key: 'summary', label: '总结' },
  { key: 'chat', label: '问答' },
  { key: 'mindmap', label: '导图' },
  { key: 'generate', label: '生成' },
  { key: 'organize', label: '整理' },
]
const tab = ref('summary')
const aiStatus = ref(null)
const busy = reactive({ summary: false, chat: false, mindmap: false, generate: false, organize: false, apply: false })

const summary = ref(null)
const chatInput = ref('')
const chatMessages = ref([])
const topic = ref('')
const mindmapPreview = ref(null)
const genKind = ref('sticky')
const genPrompt = ref('')
const generatedInfo = ref(null)
const organizePlan = ref(null)

onMounted(async () => {
  try {
    aiStatus.value = await api('/ai/status')
  } catch (e) {
    /* 状态接口失败不影响面板使用 */
  }
})

const flush = async () => {
  if (props.ensureSaved) {
    try {
      await props.ensureSaved()
    } catch (e) {
      /* 保存失败不阻断 AI 调用，后端读取最近已保存内容 */
    }
  }
}

const baseBody = () => ({ boardId: props.boardId, shareId: props.shareId || undefined })

const runSummary = async () => {
  busy.summary = true
  try {
    await flush()
    summary.value = await api('/ai/summarize', { method: 'POST', body: baseBody() })
  } catch (e) {
    toastError(e.message || 'AI 总结失败')
  } finally {
    busy.summary = false
  }
}

const sendChat = async () => {
  const message = chatInput.value.trim()
  if (!message || busy.chat) return
  chatInput.value = ''
  const history = chatMessages.value.slice(-8).map((m) => ({ role: m.role, content: m.content }))
  chatMessages.value.push({ role: 'user', content: message })
  busy.chat = true
  try {
    await flush()
    const res = await api('/ai/chat', {
      method: 'POST',
      body: { ...baseBody(), message, history },
    })
    chatMessages.value.push({ role: 'assistant', content: res.reply })
  } catch (e) {
    chatMessages.value.push({ role: 'assistant', content: `调用失败：${e.message}` })
  } finally {
    busy.chat = false
  }
}

const runMindmap = async () => {
  if (!topic.value) return
  busy.mindmap = true
  try {
    await flush()
    const res = await api('/ai/mindmap', { method: 'POST', body: { ...baseBody(), topic: topic.value } })
    if (!props.canEdit) {
      toastError('当前为只读权限，不能修改画布')
      return
    }
    mindmapPreview.value = res.nodes
    emit('apply-mindmap', res.nodes)
    toastSuccess(`思维导图已生成（${res.nodes.length} 个节点）`)
  } catch (e) {
    toastError(e.message || '生成思维导图失败')
  } finally {
    busy.mindmap = false
  }
}

const runGenerate = async () => {
  if (!genPrompt.value) return
  busy.generate = true
  try {
    await flush()
    const res = await api('/ai/generate', {
      method: 'POST',
      body: { ...baseBody(), kind: genKind.value, prompt: genPrompt.value },
    })
    if (!props.canEdit) {
      toastError('当前为只读权限，不能修改画布')
      return
    }
    emit('apply-generated', res)
    generatedInfo.value = { title: res.title, count: res.objects.length }
    toastSuccess('AI 内容已添加到画布')
  } catch (e) {
    toastError(e.message || 'AI 生成失败')
  } finally {
    busy.generate = false
  }
}

const runOrganize = async () => {
  busy.organize = true
  organizePlan.value = null
  try {
    await flush()
    organizePlan.value = await api('/ai/organize', { method: 'POST', body: baseBody() })
  } catch (e) {
    toastError(e.message || 'AI 整理分析失败')
  } finally {
    busy.organize = false
  }
}

const applyOrganize = async () => {
  if (!organizePlan.value) return
  busy.apply = true
  try {
    const res = await api('/ai/organize/apply', {
      method: 'POST',
      body: { ...baseBody(), plan: organizePlan.value },
    })
    toastSuccess(
      `整理已应用：移动 ${res.moved} 个对象，生成 ${res.groups || 0} 个分组、${res.relations || 0} 条关系连线`,
    )
    organizePlan.value = null
    emit('refreshed')
  } catch (e) {
    toastError(e.message || '应用整理失败')
  } finally {
    busy.apply = false
  }
}

const previewObject = (id) => {
  if (!props.getObjectText) return id
  const text = props.getObjectText(id)
  if (!text) return `[对象 ${id.slice(0, 8)}]`
  return text.length > 18 ? text.slice(0, 18) + '…' : text
}
</script>

<style scoped>
.ai-panel {
  width: 380px;
  max-width: 92vw;
  height: calc(100vh - 108px);
  min-height: 420px;
  background: #fff;
  border-left: 1px solid var(--wb-border);
  display: flex;
  flex-direction: column;
  box-shadow: -4px 0 18px rgba(0, 0, 0, 0.05);
}

.ai-head {
  padding: 14px 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--wb-border);
}

.ai-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  font-size: 15px;
}

.ai-model {
  font-size: 11px;
  color: var(--wb-text-light);
  background: #f1f5f9;
  padding: 2px 7px;
  border-radius: 8px;
  font-weight: 400;
}

.ai-warning {
  margin: 10px 14px 0;
  padding: 9px 11px;
  font-size: 12px;
  background: #fef5e7;
  color: #9a6614;
  border-radius: 6px;
  line-height: 1.5;
}

.ai-warning code {
  background: rgba(0, 0, 0, 0.06);
  padding: 1px 4px;
  border-radius: 3px;
}

.ai-tabs {
  display: flex;
  gap: 4px;
  padding: 10px 12px 0;
  border-bottom: 1px solid var(--wb-border);
}

.ai-tab {
  padding: 7px 12px;
  border: none;
  background: transparent;
  border-bottom: 2px solid transparent;
  cursor: pointer;
  font-size: 13px;
  color: var(--wb-text-light);
  font-family: inherit;
}

.ai-tab.active {
  color: var(--wb-primary);
  border-bottom-color: var(--wb-primary);
  font-weight: 600;
}

.ai-body {
  flex: 1;
  overflow-y: auto;
  padding: 14px 16px 24px;
}

.ai-desc {
  font-size: 13px;
  color: var(--wb-text-light);
  margin: 0 0 12px;
  line-height: 1.55;
}

.ai-result {
  margin-top: 14px;
  background: #f8fafc;
  border: 1px solid #edf1f6;
  border-radius: 8px;
  padding: 12px;
  font-size: 13px;
}

.ai-result h4 {
  margin: 0 0 8px;
  font-size: 14px;
}

.ai-label {
  font-weight: 600;
  font-size: 12px;
  color: #5b6b7c;
  margin: 8px 0 4px;
}

.ai-list {
  margin: 4px 0 8px;
  padding-left: 18px;
  line-height: 1.65;
}

.ai-list.todo {
  list-style: none;
  padding-left: 2px;
}

.ai-list.todo li::before {
  content: '☐ ';
}

.ai-text {
  margin: 4px 0 8px;
  line-height: 1.6;
}

.chat-section {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 430px;
}

.chat-messages {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-bottom: 10px;
}

.ai-empty {
  font-size: 13px;
  color: var(--wb-text-light);
  text-align: center;
  padding: 26px 8px;
  line-height: 1.7;
}

.chat-msg {
  max-width: 92%;
  border-radius: 10px;
  padding: 8px 11px;
  font-size: 13px;
  line-height: 1.55;
}

.chat-msg.user {
  align-self: flex-end;
  background: #d6eaf8;
  color: #1b4f72;
}

.chat-msg.assistant {
  align-self: flex-start;
  background: #f4f6f8;
  color: var(--wb-text);
}

.chat-role {
  font-size: 11px;
  font-weight: 600;
  opacity: 0.65;
  margin-bottom: 3px;
}

.chat-content {
  white-space: pre-wrap;
  word-break: break-word;
}

.chat-input-row {
  display: flex;
  gap: 8px;
  align-items: flex-end;
  padding-top: 8px;
  border-top: 1px solid var(--wb-border);
}

.chat-input-row .textarea {
  flex: 1;
  min-height: 54px;
}

.org-group {
  border-top: 1px dashed #e2e8f0;
  padding: 9px 0;
}

.org-group-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  align-items: center;
  font-size: 13px;
  margin-bottom: 6px;
}

.org-items {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.org-item {
  background: #eef5fc;
  color: #2c5d85;
  border-radius: 4px;
  padding: 2px 6px;
  font-size: 12px;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.org-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 10px;
}
</style>
