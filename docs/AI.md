# AI 模块说明

AI 模块是后端独立的 `com.mirai.whiteboard.ai` 包，前端通过 `AIPanel.vue` 提供入口。
目标：让模型真正理解白板内容并产出**结构化、可校验、可编辑**的结果，而不是一段描述文字或写死的演示。

## 1. 模型接入方式（可配置）

- 协议：OpenAI 兼容 `POST {AI_BASE_URL}/chat/completions`
- 默认：DeepSeek（`https://api.deepseek.com`，模型 `deepseek-chat`）——中文效果好、支持 `response_format: json_object`
- 可替换为任何 OpenAI 兼容服务：修改 `AI_BASE_URL` / `AI_MODEL` 即可
- 配置只来自后端环境变量（`application.properties` 映射）：

| 环境变量 | 说明 | 默认 |
|---|---|---|
| `AI_API_KEY` | API Key（必填才可用） | 空（未配置） |
| `AI_BASE_URL` | 兼容服务地址 | `https://api.deepseek.com` |
| `AI_MODEL` | 模型名 | `deepseek-chat` |
| `AI_TIMEOUT_SECONDS` | 读超时 | `120` |

- Key 仅保存在服务端，**不会**返回前端、不会写入日志；`GET /api/ai/status` 只返回 `configured/model/baseUrl`
- 未配置 Key：`AiClient` 直接抛 `503 AI 服务未配置：请设置环境变量 AI_API_KEY...`，前端显示配置提示与错误 toast

## 2. 白板上下文提炼（`CanvasContextExtractor`）

不把整份 Fabric JSON 直接发给模型。提取规则：

- 遍历 `content.objects`（最多 150 个对象，文本上下文总长限制 6000 字符）
- 保留：对象类型、`text` 文本（截断 200 字符）、对象 `id`、`left/top` 位置、类型统计
- 忽略：`path` 的路径坐标细节（手绘线只标注为“手绘线条”）、颜色/缩放/变换等细节
- 同时提供 `compactObjects(content, max)`：`{id, type, text(≤120), left, top}` 用于整理分析，最多 80 个

这样模型看到的是“白板上写了什么”，而不是大量无意义的坐标。

## 3. 五类能力

### 3.1 总结 `POST /api/ai/summarize`

- 输入：白板标题 + 对象清单
- 提示词要求模型只输出 JSON：
  `{title, keyPoints[], conclusion, todos[]}`
- 校验：字段缺失时给默认值；非法 JSON 抛 `502 AI 返回结果不是有效 JSON`
- 返回：上述字段 + `objectCount` + `typeCounts`

### 3.2 问答 `POST /api/ai/chat`

- 系统提示包含完整白板上下文与约束（“不要编造白板没有的内容”）
- 客户端可带 `history`（最多取最近 8 条，仅接受 `user/assistant` 角色，单条截断 2000 字符）
- 输出纯文本回答；不要求 JSON
- 与白板无关的通用回答会被系统提示约束，但仍可能发生，属于提示词层面保障

### 3.3 思维导图 `POST /api/ai/mindmap`

- 输入：主题
- 模型输出：`{nodes:[{id,text,parentId}]}`
- 结构校验与修复：
  - 最多 60 个节点；缺失/重复 id 自动重编为 `nX`
  - 必须有根节点（`parentId=null`），缺失则指定第一个节点
  - `parentId` 指向不存在节点、指向自己、形成环 → 自动挂到根节点
  - 文本为空给默认值
- 前端 `renderMindmap` 计算布局（按深度向右展开，纵向按叶子数均分），创建「矩形+文本」分组节点与连线，全部是可编辑 Fabric 对象，并作为本地操作广播给协作者

### 3.4 内容生成 `POST /api/ai/generate`

- `kind`：`sticky`（便签）/ `flow`（流程图）/ `plan`（计划）/ `structure`（知识结构）
- 模型输出：`{title, objects:[{kind:"sticky|shape|text|line", text, x, y, width, height, color, fromIndex, toIndex}]}`
- 服务端约束：
  - 最多 40 个对象；未知 `kind` 丢弃；空文本丢弃
  - 坐标裁剪：x∈[0,1600]、y∈[0,900]；宽高按类型裁剪（便签 100-300 × 60-200 等）
  - 颜色仅接受 `#rrggbb`，否则用默认色
  - 文本截断 120 字符
- 前端渲染为可编辑对象（便签=圆角矩形+文字、shape=矩形+文字、line=按 fromIndex/toIndex 连接 shape 中心）

### 3.5 智能整理

**预览** `POST /api/ai/organize`（只读，不修改白板）

- 模型输入：紧凑对象清单（id/type/text/left/top；自动跳过 `ai-org-` 前缀的旧标注）
- 模型输出：`{groups:[{name, objectIds[], targetLeft, targetTop}], relations:[{fromId, toId, label}], note}`
- 校验：
  - `objectIds` 只能引用白板真实存在的对象（`id` 或 `idx-<下标>` 兜底），不存在的被过滤
  - 同一对象不能出现在多个分组（先到先得）
  - `relations`：两端必须是真实对象、不能自连、按 from→to 去重、最多 20 条；label 可为空
  - 目标坐标裁剪到 `left∈[40,1400]`、`top∈[40,800]`（作为摆放起点提示）；最多 12 组
  - 无有效分组 → `502`（模型输出无效）；无关系时 `relations` 为空数组，不报错
- 前端展示分组名、对象文本预览、目标位置、**逻辑关系清单（A → B（标签））**，**用户确认前不改动画布**

**应用** `POST /api/ai/organize/apply`（需要 editor 权限）

1. 服务端再次用数据库中的当前画布校验方案（防止客户端篡改 id/坐标）
2. **移除上一次 AI 整理生成的标注**（id 前缀 `ai-org-`），避免重复叠加
3. **组内网格重排**：每组内对象按原阅读顺序（top→left）排序，按对象宽高（缺失时：文本按字符宽度估算——中文/全角 1em、ASCII 0.6em，其他兜底 60×24）自适应列数（最多 3 列、组宽约 ≤600），按列宽/行高紧凑排布，对象在单元格内居中
4. **分组可视化**：每组生成分组框（浅色圆角矩形，`selectable:false`，置于最底层）与分组标题（i-text，`ai-org-label-*`）。
   - 分组框宽度至少容纳标题文字（避免标题溢出框外）
   - 若组名与组内某对象文字相同（如对象“操作系统” + 分组“操作系统”），跳过标题，避免重复文字
5. **逻辑关系连线**：每条 relation 生成
   - 连线（`ai-org-line-*`，蓝色 2.5px，**从对象边缘到对象边缘**）；若直线会穿过其他对象，则自动改走对象上方/下方的折线（一条关系可能拆成多段 `ai-org-line-*`）
   - 箭头（`ai-org-arrow-*`，三角形沿最后一段方向旋转，尖端落在目标对象边缘）
   - 关系标签（`ai-org-rel-label-*`，白色半透明底；沿连线寻找不压住任何对象/分组标题/已放置标签的空白位置）；**相同标签文字只显示一次**（如两条“属于”只标一个），找不到空位时隐藏标签（保留箭头）
6. **层次**：分组框（最底）→ 关系连线/箭头 → 原始对象 → 分组标题/关系标签（最上），避免线压在文字上
7. **组间自动避让**：以 AI 的 target 为起点，若分组框与已放置分组**或未分组对象**重叠，则下移（底部放不下时换到右侧列），尽量不超出 1200×800 画布；未分组对象保持原位
8. 保存到 MySQL，并通过 WebSocket 广播 `state reload`，所有客户端重新拉取画布
9. 返回 `{moved, groups, relations, annotations, note}`（annotations 为本次生成的标注对象总数；重复标签被去重、找不到空位的标签被隐藏、重复标题被跳过时会更少）
10. **前端自动适配视图**：整理应用刷新、加载白板、AI 生成思维导图/内容后，按当前可见区域自动放大并居中（只放大不缩小，最多 2.5×，避免侧栏打开时内容被裁掉）

## 4. 安全与稳健性

- **权限**：AI 接口要求登录 + 白板访问权限（至少 viewer）；应用整理需要 editor；分享链接通过 `shareId` 生效
- **限流**：每用户滑动窗口 60 秒 30 次（`AiRateLimiter`，超限 429）
- **超时**：连接 10s / 读取 `AI_TIMEOUT_SECONDS`
- **错误映射**：HTTP 429 → “AI 服务限流”；401/403 → “AI 服务鉴权失败，请检查 AI_API_KEY”；其他非 2xx → “AI 服务调用失败”；网络异常 → “连接失败或超时”
- **不信任模型输出**：所有结构化输出都经过服务端校验（见上），前端不做安全假设
- **隐私**：白板内容仅作为本次请求的上下文发给模型提供方；服务端不把白板内容持久化到第三方（除模型提供方的标准 API 处理）；不在日志中记录完整白板内容（仅记录对象数量等）
- **日志**：AI 调用失败记录状态码与响应片段（截断 500 字符），不记录 API Key、不在日志打印请求头
- **前端**：AI 输出仅作为文本/画布对象使用，不插入 HTML（无 XSS 面）；整理必须预览确认

## 5. 提示词策略

- 所有 JSON 场景使用 `response_format: {"type":"json_object"}`，并在 prompt 中写明 JSON Schema 与约束
- 使用中文系统提示，明确“只输出 JSON，不要 markdown 代码块”
- 解析时仍会兜底去除 ```json 代码块围栏，并捕获非法 JSON
- 温度 0.3，降低不稳定输出

## 6. 验证方式

### 6.1 真实模型调用（已用 DeepSeek 验证，2026-12-29 ✅）

开发机最初没有 API Key；随后用户配置了真实 DeepSeek Key（`application-local.properties` 中的 `ai.api-key`，该文件被 gitignore），重启后端后完成验证：

- 后端 `scripts/ai-smoke-test.mjs` **11 项全部通过**：status=configured（deepseek-chat）、总结、结合白板问答、思维导图 24 节点、内容生成 12 对象、整理预览（含关系数组）→ 应用（moved=4、3 组、4 条关系、18 个标注；分组/关系数随模型每次输出略有不同）；
- 浏览器 AI 面板真实总结（标题“真实 AI 面板验证”，6 条要点）与问答（准确概括白板三条内容）通过，截图 `docs/screenshots/09-ai-real-deepseek.png`；
- 真实整理升级验证（8 条文本 → 4 个分组「项目目标/核心需求/待办事项/风险项」+ 6 条逻辑关系）：应用后原 8 个对象网格重排、生成 4 个分组框与标题、6 条带箭头连线与标签（共 26 个标注），截图 `docs/screenshots/10-ai-organize-real.png`；
- 真实整理“线不穿字”验证（编程语言白板 7 条文本 → 2 组 + 5 条关系）：连线绕到对象上方/下方折线、标签白底避让对象与标题、层次正确，截图 `docs/screenshots/11-ai-organize-labels.png`；
- 真实整理去重/自动放大验证（编程语言白板）：对象 27、标注 20、2 个分组框、无空分组框；组名“操作系统”与对象文字相同 → 只生成 1 个分组标题；关系标签“属于/抽象层次/实例”各显示一次；加载后自动缩放 164%，整理后按可见区域适配为 117% 且两个分组完整可见，截图 `docs/screenshots/12-ai-organize-autofit.png`。

更换提供商或模型后可重新运行：

```bash
node scripts/ai-smoke-test.mjs
```

该脚本会注册测试用户、创建含文本的白板，依次调用：
`/ai/status` → `/ai/summarize` → `/ai/chat` → `/ai/mindmap` → `/ai/generate` → `/ai/organize` → `/ai/organize/apply`，
打印结果并校验（未配置 Key 时会明确提示所需环境变量并以退出码 2 结束）。

### 6.2 Mock 提供方全链路集成（已验证 ✅）

仓库自带确定性 OpenAI 兼容 Mock 服务 `scripts/mock-llm-server.mjs`，用于在无 Key 时验证完整链路（**不代表真实模型效果**）：

```bash
node scripts/mock-llm-server.mjs
# 后端：AI_API_KEY=mock-test-key AI_BASE_URL=http://127.0.0.1:8099
node scripts/ai-smoke-test.mjs            # 11 项通过
cd frontend && npm run test:e2e:ai        # AI 面板 E2E 21 项通过
```

验证内容：
- 后端：配置读取、`Authorization: Bearer` 透传（Mock 校验 Key）、OpenAI 响应解析、结构化输出校验；
- 前端：总结展示、问答回复、思维导图渲染（6 节点 + 5 连线）、流程图生成（4 个对象）、整理预览（2 组 + 2 条关系，不改画布）→ 确认应用（原 18 个对象网格重排、生成 2 个分组框/2 个标题/2 条连线+箭头+标签 = 10 个标注，共 28 个对象，无丢失，画布重新同步）；
- Mock 默认按系统提示词识别请求类型，整理方案从请求中的对象清单提取真实 id 返回，并返回 2 条关系用于验证连线。

### 6.3 自动化单元/集成测试（不依赖真实 Key）

- `AiClientTest`：用 JDK `HttpServer` 模拟 `/chat/completions`，验证请求头、`response_format`、响应解析、429/500 错误映射 502、未配置 503；
- `AiServiceTest`：用 Mock 模型输出验证总结解析、问答上下文与历史裁剪、导图 id/环/父节点修复、生成内容过滤与裁剪、整理方案 id 校验与去重、应用移动坐标计算、无效方案 400；
- `CanvasContextExtractorTest`：上下文提炼、路径细节过滤、截断预算。

## 7. 代价与限制

- 每次调用模型耗时数秒到数十秒；前端按钮有 loading 状态
- 整理为自动网格布局（按阅读顺序），不做语义排版（如流程从左到右）；连线会绕障（越过对象上下方折线），但图形非常密集时仍可能存在交叉或标签贴近；重复关系标签只显示一次、找不到空位的标签会被隐藏；组名与对象文字相同时不生成标题
- 自动适配视图只放大不缩小；每次加载/同步/生成后会重新适配，会重置手动缩放与平移；关系/分组框均不进入 AI 上下文
- 未分组对象保持原位，分组框会避开它们；AI 若漏掉某些对象，它们不会被自动纳入分组
- 旧标注（分组框/标题/连线）由 id 前缀 `ai-org-` 标识，再次整理会被替换；用户可像普通对象一样删除/移动标题与连线（分组框不可交互）
- 模型可能给出语义不合理的分组或关系，需用户预览确认
- 未实现多轮会话记忆持久化（历史由前端每次携带最近 8 条）
- AI 问答回复按纯文本展示，Markdown 标记（如 `**加粗**`、`- 列表`）不会渲染为富文本样式
