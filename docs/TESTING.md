# 测试记录与质量报告

测试日期：2026-12-29　环境：Windows 11 + Java 25.0.5 + Maven 3.10.0 (wrapper) + Node 24.11.1 + MySQL 8.0（本机服务）+ Edge（Playwright headless）

## 1. 测试总览

| 测试集 | 数量 | 结果 | 命令 |
|---|---|---|---|
| 后端 JUnit（MockMvc 集成 + 单元 + 真实 WebSocket 传输层） | 56 | ✅ 全部通过 | `cd backend && mvnw test`（需 `DB_PASSWORD` 环境变量） |
| REST API 冒烟 | 52 | ✅ 全部通过 | `node scripts/api-smoke-test.mjs` |
| WebSocket 协作协议 | 23 | ✅ 全部通过 | `node scripts/ws-collab-test.mjs` |
| 浏览器 E2E（真实 Edge，含断线重连/远端光标） | 31 | ✅ 全部通过 | `cd frontend && npm run test:e2e` |
| 分享权限 E2E（editor 链接 / viewer 成员 / 非成员） | 13 | ✅ 全部通过 | `cd frontend && npm run test:e2e:share` |
| 前端生产构建 | — | ✅ 成功（vite build） | `cd frontend && npm run build` |
| AI 全链路集成（**Mock 提供方**，非真实模型） | 8 | ✅ 全部通过 | `node scripts/ai-smoke-test.mjs`（后端指向 Mock 服务） |
| AI 面板 E2E（**Mock 提供方**） | 21 | ✅ 全部通过 | `cd frontend && npm run test:e2e:ai` |
| AI 真实模型（**DeepSeek deepseek-chat**，2026-12-29） | 11 项接口 + 浏览器面板总结/问答/整理 | ✅ 全部通过 | `node scripts/ai-smoke-test.mjs` + 手动/Playwright 面板验证 |
| Docker Compose 构建/运行 | — | ⏳ 本机无 Docker，未执行 | `docker compose up -d --build` |

> 后端 JUnit 测试使用独立测试库 `whiteboard_test`（`application-test.properties` 自动创建与建表），不污染开发库。

## 2. 后端 JUnit 测试（41 项）

`backend/src/test/java/com/mirai/whiteboard/`

| 测试类 | 数量 | 覆盖内容 |
|---|---|---|
| `AuthApiTest` | 2 | 注册→登录→me；BCrypt 存储验证；重复用户名 409；非法用户名/密码 400；错误密码 401；未登录 401；无效 Token 401；响应不含密码哈希 |
| `BoardApiTest` | 5 | 白板 CRUD；中文标题与内容；Fabric 对象字段与 id 持久化；越权访问 404/403；viewer/editor/owner 权限矩阵；成员增删改；分享角色/有效期/撤销/过期；匿名通过 editor 分享链接写；历史无主白板认领；旧接口兼容 |
| `CollaborationServiceTest` | 8 | 加入房间与成员列表；广播跳过发送者并回 ack；eventId 去重；viewer 403；匿名只读；非法事件类型/未加入 400；房间隔离；离开通知；保存清空 pendingOps 与补发；光标广播；删除白板关闭会话 |
| `PermissionServiceTest` | 7 | 成员角色优先、分享角色、匿名永不为写、撤销/过期/跨白板链接忽略、viewer 写入被拒、无权限 404、白板不存在 404 |
| `AiServiceTest` | 15 | 总结解析/非 JSON 报错、问答上下文与历史裁剪、导图父节点/自环/重复 id 修复、生成内容类型过滤与坐标裁剪、整理方案 id 过滤与去重与**关系校验**、**整理网格布局（自适应列数/列宽行高/origin/尺寸，文本宽度按中英文字符估算）**、**分组框+标题+连线/箭头/标签生成与位置**、**分组框宽度至少容纳标题**、**关系连线裁到对象边缘**、**连线绕障（穿过对象时走上方/下方折线）**、**层次（框→线→对象→标签）与关系标签避让/白底/无空位则隐藏**、**组间及未分组对象避让**、**组名与对象文字相同时不生成标题、重复关系标签只显示一次**、**再次整理替换旧标注**、空方案 400、空白板总结 |
| `AiClientTest` | 3 | 模拟 `/chat/completions`：Bearer 头与请求体（model/response_format）、429/500 错误映射 502、未配置 503 |
| `CanvasContextExtractorTest` | 5 | 文本/形状/路径提炼、路径坐标过滤、空输入、兜底 id、截断预算 |
| `WebSocketIntegrationTest` | 4 | **真实随机端口 + 真实握手**：JWT/匿名/分享链接鉴权、加入房间与成员列表、广播与 ack、eventId 去重、viewer 403、匿名只读、房间隔离、pendingOps 补发与保存后清空、光标、离开通知、ping/pong、非法消息 |
| `AuthServiceTest` | 6 | 注册成功（BCrypt 哈希、Token）、重复用户名预检 409、并发重复注册（DuplicateKey）409、登录失败统一文案 401、登录成功、me 用户不存在 401 |
| `WhiteboardBackendApplicationTests` | 1 | Spring 上下文加载 |

执行输出（节选）：

```
Tests run: 3,  Failures: 0 -- AiClientTest
Tests run: 15, Failures: 0 -- AiServiceTest
Tests run: 5,  Failures: 0 -- CanvasContextExtractorTest
Tests run: 2,  Failures: 0 -- AuthApiTest
Tests run: 5,  Failures: 0 -- BoardApiTest
Tests run: 8,  Failures: 0 -- CollaborationServiceTest
Tests run: 7,  Failures: 0 -- PermissionServiceTest
Tests run: 4,  Failures: 0 -- WebSocketIntegrationTest
Tests run: 6,  Failures: 0 -- AuthServiceTest
Tests run: 1,  Failures: 0 -- WhiteboardBackendApplicationTests
Tests run: 56, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

## 3. REST API 冒烟测试（52 项）

`node scripts/api-smoke-test.mjs` 对真实运行的后端 + MySQL 验证：

- 认证：注册/重复用户名/非法参数/登录/错误密码/me/密码哈希不泄露/未登录 401
- 白板：创建（中文标题）、保存画布 JSON（对象字段、id）、列表、重命名、访问隔离、删除
- 权限：他人访问 404、他人保存 404、他人删除 403、列表不可见；viewer 可读不可写/改名/删；editor 可保存不可改名/删除；成员升级
- 分享：editor/viewer 链接、有效期、匿名可读、非成员保存需 shareId、owner 列表、editor 不能管理、撤销后链接失效且旧 shareId 不能再写
- 兼容：旧 `/api/whiteboards` 鉴权、旧创建/分享/按分享查询/删除
- AI 状态接口

结果：`52 通过，0 失败`。

## 4. WebSocket 协作测试（23 项）

`node scripts/ws-collab-test.mjs` 用 Node 内置 WebSocket 模拟多客户端：

- 连接与加入：4 客户端连接、owner/editor 加入、加入通知（不发给本人）、非成员 join 404
- 广播：editor/viewer 实时收到 owner 操作、事件含 userId/username、发送者只收 ack 不收广播
- 去重：重复 eventId 不重复广播
- 权限：viewer 发送 op → 403 且不被广播；匿名 viewer 可看不可写；匿名用户不能发 op；通过 editor 分享链接的登录用户可广播
- 重连补发：保存后 pendingOps 只含保存后事件；新加入者收到补发
- 房间隔离：不同白板不串消息
- 离开通知；未知消息类型 400；ping/pong

结果：`23 通过，0 失败`。

## 5. 浏览器 E2E（31 项，真实 Edge）

`frontend/e2e/browser-test.mjs`，3 个独立浏览器上下文（owner / editor / 匿名分享访问）：

- 未登录访问首页跳转登录页；注册成功进入首页；Token 持久化
- 编辑器：绘制矩形 + 便签（2 个对象）；标题重命名；自动保存到数据库（含中文 + 对象 id）；刷新后画布恢复
- 首页显示新白板；生成 viewer 分享链接
- 匿名访问分享链接：加载内容、显示只读提示、无编辑工具栏
- 实时协作：owner 继续绘制 → 匿名分享页实时看到（2→3）；owner 对象数正确
- 远端光标：owner 在画布移动鼠标 → 匿名分享页显示对方光标
- **断线重连**：自动保存后强制关闭 owner 的 WebSocket → 状态变为“重连中” → 自动恢复“实时协作中” → 画布从服务端全量同步回 3 个对象 → 重连后继续绘制，匿名分享页实时看到（3→4）
- 成员授权：非成员打开白板被拒；owner 添加 editor 成员；editor 打开并绘制（4→5）；owner 与匿名分享页都实时看到；在线状态“实时协作中”；在线成员头像 3 个
- AI 面板：打开面板、未配置 Key 显示配置提示、点击总结返回明确错误提示
- 分享撤销：撤销后访问链接显示错误页
- 删除白板后首页不再显示

结果：`31 通过，0 失败`（截图见 `docs/screenshots/`）。稳定性：修复重连竞态后连续 3 次 + 后端冷启动后 1 次运行均 30/30（当时为 30 项；后续新增远端光标断言后为 31 项，亦已通过）。

> 重连竞态修复说明：原实现 WebSocket 一打开就显示“实时协作中”，而重新加入房间与全量拉取尚未完成，此窗口内的绘制会被全量状态覆盖。现改为收到服务端 `joined` 才置为已连接、在 `joined` 后触发全量拉取，并在重载期间显示“正在同步…”遮罩阻止交互、同时缓冲重载期间的本地编辑（重载后重放），彻底消除该窗口丢失编辑的问题。

## 5-1. 分享权限 E2E（13 项，真实 Edge）

`frontend/e2e/share-permissions-test.mjs`（`npm run test:e2e:share`）：

- owner 通过 API 建白板（1 个对象）、生成 editor 分享链接、添加 viewer 成员
- **已登录非成员 + editor 分享链接**：打开 `/share/{id}` → 加载内容、显示编辑工具栏、不显示只读提示 → 浏览器内拖拽绘制成功（1→2）→ 自动保存到数据库（对象带稳定 id）
- **viewer 成员**：打开 `/board/{id}` → 可见内容、显示只读提示、无编辑工具栏、标题输入框禁用
- **非成员直接访问 `/board/{id}`**：显示无权限错误页

结果：`13 通过，0 失败`。

本轮由该 E2E 发现并修复的两个真实缺陷：
1. ShareView 模板使用了 `setTool/undo/redo/deleteActiveElement`，但脚本未从画布 composable 解构 → 通过分享链接进入编辑模式时工具栏按钮无效（此前该路径从未在浏览器中验证）。已补齐解构。
2. 画布 composable 在切换工具时 `canvas.off('mouse:move')` 会连带移除远端光标监听 → 实际使用中光标不会广播。已改为切换工具后重新绑定光标监听，主 E2E 增加光标断言。

## 5-2. 真实模型验证（DeepSeek，2026-12-29）

用户在本地 `application-local.properties` 配置了真实 `ai.api-key`（DeepSeek，`ai.base-url=https://api.deepseek.com`，`ai.model=deepseek-chat`；该文件被 gitignore，未进入仓库）。后端重启后验证：

**后端接口（`node scripts/ai-smoke-test.mjs`，11 项全部通过）**
- `/ai/status` → `configured=true, model=deepseek-chat, baseUrl=https://api.deepseek.com`
- 总结：返回主题/要点/结论/待办（基于 4 个文本对象）
- 结合白板问答：回答准确还原白板中的目标、待办与风险
- 思维导图：返回 24 个合法节点（无重复 id、父节点存在、无环）
- 内容生成（flow）：返回 12 个对象
- 整理（升级后，最近一次）：预览 3 组 + 4 条关系 → 应用 moved=4、annotations=18、relations=4；原对象全部保留；生成分组框/标题（标题文本与组名一致）；4 条关系生成 4 个箭头、4 段连线（模型每次返回的分组数/关系数可能不同）

**浏览器 AI 面板（Edge headless 真实操作，真实模型）**
- 面板无“未配置”提示
- 点击“总结当前白板” → 展示标题“真实 AI 面板验证”、6 条要点
- “问答”发送“这个白板讲了什么？” → 回复准确概括白板三条内容（真实模型输出）
- 整理（真实 8 条文本）：预览 4 个分组（项目目标/核心需求/待办事项/风险项）+ 6 条逻辑关系 → 确认应用后原对象网格重排、生成 4 个分组框与标题、6 条带箭头连线与标签（共 26 个标注、34 个对象）
- 整理（真实编程语言白板 7 条文本，优化验证）：预览 2 组（编程语言/操作系统）+ 5 条关系（属于/抽象层级/实例）→ 应用后 2 个分组框 + 2 个标题 + 23 个标注（9 段绕障连线 + 5 箭头 + 5 关系标签），原 7 个对象全部保留
- 视觉检查：连线若穿过中间文字会自动绕到对象上方折行；关系标签带白底并避让对象/分组标题/已放置标签，文本不再被线压住
- 整理（真实编程语言白板，最终验证，2026-12-29）：预览 2 组（编程语言/操作系统）+ 5 条关系 → 应用后对象 27 个、标注 20 个、2 个分组框；由于组名“操作系统”与组内对象文字相同，仅生成 1 个分组标题（“编程语言”），不再重复；关系标签只出现“属于 / 抽象层次 / 实例”各一次（重复标签去重）；无空分组框、无文字溢出；
- 自动适配视图：加载后自动放大 164%，整理应用后按当前可见区域自动适配为 117%，整理后的两个分组框完整显示在可见画布内（不会因侧栏打开而裁掉右侧）

截图：`docs/screenshots/09-ai-real-deepseek.png`、`docs/screenshots/10-ai-organize-real.png`、`docs/screenshots/11-ai-organize-labels.png`、`docs/screenshots/12-ai-organize-autofit.png`。

> 说明：本次调用产生少量 DeepSeek API 用量。AI 问答回复按纯文本展示（Markdown 标记不渲染）；Mock 全链路验证（见 5-3）仍保留，用于无 Key 环境回归。验证过程中观察到 DeepSeek 偶发返回 500 `internal_error`（两次，重试后成功），属于模型服务波动，前端会提示错误；不影响本地代码链路。

## 5-3. AI 全链路验证（Mock 提供方，非真实模型）

开发机没有真实模型 API Key，因此使用仓库自带的 **确定性 OpenAI 兼容 Mock 服务** `scripts/mock-llm-server.mjs` 验证完整链路（配置读取 → HTTP 调用 → OpenAI 响应解析 → JSON 结构校验 → 前端渲染/预览/应用）。**该验证不代表真实模型输出质量**，真实模型请在配置 `AI_API_KEY` 后执行 `scripts/ai-smoke-test.mjs`。

启动方式：

```bash
node scripts/mock-llm-server.mjs                            # 127.0.0.1:8099，校验 Bearer Key
# 后端环境变量
AI_API_KEY=mock-test-key AI_BASE_URL=http://127.0.0.1:8099 <启动后端>
```

### 后端 AI 接口（11 项，全部通过）

`node scripts/ai-smoke-test.mjs`：

- `/ai/status` 返回 `configured=true`、模型与 baseUrl（不暴露 Key）
- 总结：返回标题/要点/结论/待办 + 对象统计
- 结合白板问答：返回回复
- 思维导图：6 个节点，结构合法（唯一 id、父节点存在、无环）
- 内容生成（flow）：4 个对象
- 整理：预览 2 组 + 关系数组 → 应用 moved=4 → 原对象全部保留 → 生成分组框/标题 → 每条关系 1 个箭头、连线至少 1 段（绕障时可拆分）
- 请求头 `Authorization: Bearer mock-test-key` 经 Mock 服务校验通过（验证 Key 正确透传）

### AI 面板浏览器 E2E（21 项，全部通过）

`cd frontend && npm run test:e2e:ai`（Edge headless，真实页面操作）：

- 初始画布 3 个对象加载；AI 面板打开、无“未配置”提示、显示模型名
- 总结结果渲染（主题/要点）
- 问答：用户消息 + Mock 回复展示（等待真实回复，排除“思考中”占位）
- 思维导图：点击生成 → 画布 3→14 个对象（6 节点 + 5 连线），可继续编辑
- 内容生成（流程图）：画布 14→18 个对象（2 形状 + 1 连线 + 1 便签）
- 整理预览：2 个分组 + 逻辑关系清单（含“关联”标签）且**不修改画布**；整理前白板已保存 18 个对象
- 整理应用：toast 提示；画布重新加载为 28 个对象（原 18 + 10 个标注）；原 18 个对象全部移动且全部保留；2 个分组框 + 2 个分组标题；每条关系 1 个箭头、连线至少 1 段；分组框位于内容最底层
- 层次检查：分组框 → 关系连线/箭头 → 原始对象 → 分组标题/关系标签（线不压在字上、标签在最上层）
- 加载/生成/整理后视图自动适配（真实浏览器验证见 5-2 与截图 12）；自动适配按当前可见区域计算，避免侧栏打开时右侧被裁切

截图：`docs/screenshots/08-ai-summary.png`。

> 说明：Mock 服务返回固定结构数据；它验证了代码链路与前端渲染/应用逻辑，但模型语义质量仍需接入真实模型后评估。验证过程中发现并修复了多轮问题：整理目标点语义与提示词不一致、对象缺宽高导致重叠、真实模型组坐标重叠、**关系连线穿过中间文字**、**关系标签压在文字上**（现：网格重排、组间避让、连线绕障折线、标签白底+避让对象/标题、明确层次）。

## 6. 功能验收对照

| 验收点 | 状态 | 证据 |
|---|---|---|
| 前端正常启动、Java 后端正常启动 | ✅ | Vite 5173 / Spring Boot 8080 启动日志 |
| 创建、编辑、保存、重新打开、删除白板 | ✅ | E2E + API 测试 |
| 分享链接可用、支持角色/有效期/撤销 | ✅ | API + E2E + WS 测试 |
| 重启后数据仍在 | ✅ | MySQL 持久化（重启后端后数据仍可查询；`docker compose restart` 场景由数据卷保障） |
| 登录注册、刷新保持、未登录拦截 | ✅ | API + E2E |
| 不同用户不能越权访问 | ✅ | API 测试（404/403）+ E2E |
| viewer 不能修改；editor 不能删除/改名 | ✅ | API + WS + E2E |
| 已登录非成员通过 editor 分享链接可编辑；viewer 成员只读 | ✅ | 分享权限 E2E（13 项）+ API/WS 测试 |
| 两个用户实时看到操作；成员在线显示；断线重连 | ✅ | WS 测试（pendingOps 补发）+ 浏览器 E2E（强制断线→自动重连→全量恢复→继续同步）+ WebSocketIntegrationTest |
| 不同白板消息不串 | ✅ | WS 测试 |
| AI 总结 / 问答 / 导图 / 内容生成 / 整理预览应用（真实模型） | ✅ | 真实 DeepSeek 验证：后端 11 项 + 浏览器面板总结/问答/整理（见 5-2）；Mock 全链路 11 项 + AI 面板 E2E 21 项 + AiServiceTest/AiClientTest |
| AI 整理体现结构：组内网格重排 + 分组框/标题 + 关系连线/箭头/标签 + 组间避让 + 预览确认 | ✅ | 真实 DeepSeek：4 组/6 关系/26 标注（截图 10）；Mock E2E：2 组/2 关系/10 标注，原 18 对象全部保留；AiServiceTest 覆盖布局、关系、避让、替换旧标注 |
| AI 整理去重/框内/自动放大：组名=对象文字不重复标题、重复关系标签只显示一次、标题不溢出框、未分组对象不被框盖住、生成后自动适配视图不裁切 | ✅ | AiServiceTest（去重/标题宽度/未分组对象/标签无空位隐藏）+ 真实 DeepSeek 编程语言白板（标题仅“编程语言”、标签“属于/抽象层次/实例”各 1 次、自动缩放 164%→117%、可见区域内完整显示，截图 12） |
| AI 调用失败系统不崩溃、未配置有明确提示 | ✅ | E2E（未配置提示）+ AiClientTest（429/500/未配置） |
| 模型输出结构校验（id/坐标/成环） | ✅ | AiServiceTest |
| API Key 不出现在前端/仓库/日志 | ✅ | 配置走环境变量；仓库扫描无 Key；前端无 Key；status 不返回 Key；日志不打印 Key |
| Sql 注入 | ✅ | 全部 MyBatis `#{}` 参数绑定，无 `${}` 拼接 |
| XSS | ✅ | 无 `v-html`；所有文本用 Vue 文本插值或 Fabric 文本对象渲染 |
| 密码安全 | ✅ | BCrypt；不返回哈希；日志不打印密码/Token |
| WebSocket 未授权访问 | ✅ | 握手 Token 解析；join 权限校验；viewer/匿名禁写；房间隔离 |
| 用户上传文件安全 | N/A | 项目不支持文件上传 |
| Maven 测试通过 | ✅ | 56 项 BUILD SUCCESS |
| 前端生产构建通过 | ✅ | vite build 成功 |

## 7. 已知未验证项（如实记录）

1. ~~AI 真实模型联网调用~~ **已验证**（2026-12-29，DeepSeek `deepseek-chat`）：后端 11 项 + 浏览器面板真实总结/问答/整理通过，见 5-2 节。后续若更换模型提供商，可重新运行 `scripts/ai-smoke-test.mjs` 回归。
2. **Docker 构建/Compose 运行**：开发机未安装 Docker，未实际执行；已在安装 Docker 的环境需验证 `docker compose up -d --build`。
3. **公网部署与 HTTPS**：无服务器/域名，未执行。
4. **多人同时修改同一对象**：采用对象级最后写入生效，未做并发时序专项压测。

## 8. 如何重跑全部测试

```powershell
# 0) 启动 MySQL，导入 db/init.sql
$env:MYSQL_PWD='<root密码>'; mysql -uroot < db/init.sql

# 1) 后端单测（会使用 whiteboard_test 库）
cd backend
$env:DB_PASSWORD='<MySQL密码>'
.\mvnw.cmd test

# 2) 启动后端（local profile 或环境变量）
.\mvnw.cmd "-Dspring-boot.run.profiles=local" spring-boot:run

# 3) 另一个终端：API / WS 测试
cd ..
node scripts/api-smoke-test.mjs
node scripts/ws-collab-test.mjs

# 4) 前端 dev server + E2E
cd frontend
npm install
npm run dev            # 终端 A
npm run test:e2e       # 终端 B：主 E2E 31 项
npm run test:e2e:share # 分享权限 E2E 13 项

# 5) 前端构建
npm run build

# 6) AI 全链路（Mock 提供方，无 Key 也可跑）
node ../scripts/mock-llm-server.mjs        # 终端 A：127.0.0.1:8099
# 终端 B：AI_API_KEY=mock-test-key AI_BASE_URL=http://127.0.0.1:8099 启动后端
node ../scripts/ai-smoke-test.mjs          # 后端 AI 接口 11 项
npm run test:e2e:ai                        # AI 面板 E2E 21 项（需 dev server）

# 7) 配置真实 AI_API_KEY 后重启后端，验证 AI 真实调用
node ../scripts/ai-smoke-test.mjs
```
