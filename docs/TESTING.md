# 测试记录与质量报告

测试日期：2026-12-29　环境：Windows 11 + Java 25.0.5 + Maven 3.10.0 (wrapper) + Node 24.11.1 + MySQL 8.0（本机服务）+ Edge（Playwright headless）

## 1. 测试总览

| 测试集 | 数量 | 结果 | 命令 |
|---|---|---|---|
| 后端 JUnit（MockMvc 集成 + 单元 + 真实 WebSocket 传输层） | 45 | ✅ 全部通过 | `cd backend && mvnw test`（需 `DB_PASSWORD` 环境变量） |
| REST API 冒烟 | 52 | ✅ 全部通过 | `node scripts/api-smoke-test.mjs` |
| WebSocket 协作协议 | 23 | ✅ 全部通过 | `node scripts/ws-collab-test.mjs` |
| 浏览器 E2E（真实 Edge，含断线重连） | 30 | ✅ 全部通过 | `cd frontend && npm run test:e2e` |
| 前端生产构建 | — | ✅ 成功（vite build） | `cd frontend && npm run build` |
| AI 真实联网调用 | 6 步脚本 | ⏳ 待配置 API Key 后执行 | `node scripts/ai-smoke-test.mjs` |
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
| `AiServiceTest` | 10 | 总结解析/非 JSON 报错、问答上下文与历史裁剪、导图父节点/自环/重复 id 修复、生成内容类型过滤与坐标裁剪、整理方案 id 过滤与去重、应用移动坐标、空方案 400、空白板总结 |
| `AiClientTest` | 3 | 模拟 `/chat/completions`：Bearer 头与请求体（model/response_format）、429/500 错误映射 502、未配置 503 |
| `CanvasContextExtractorTest` | 5 | 文本/形状/路径提炼、路径坐标过滤、空输入、兜底 id、截断预算 |
| `WebSocketIntegrationTest` | 4 | **真实随机端口 + 真实握手**：JWT/匿名/分享链接鉴权、加入房间与成员列表、广播与 ack、eventId 去重、viewer 403、匿名只读、房间隔离、pendingOps 补发与保存后清空、光标、离开通知、ping/pong、非法消息 |
| `WhiteboardBackendApplicationTests` | 1 | Spring 上下文加载 |

执行输出（节选）：

```
Tests run: 3,  Failures: 0 -- AiClientTest
Tests run: 10, Failures: 0 -- AiServiceTest
Tests run: 5,  Failures: 0 -- CanvasContextExtractorTest
Tests run: 2,  Failures: 0 -- AuthApiTest
Tests run: 5,  Failures: 0 -- BoardApiTest
Tests run: 8,  Failures: 0 -- CollaborationServiceTest
Tests run: 7,  Failures: 0 -- PermissionServiceTest
Tests run: 4,  Failures: 0 -- WebSocketIntegrationTest
Tests run: 1,  Failures: 0 -- WhiteboardBackendApplicationTests
Tests run: 45, Failures: 0, Errors: 0, Skipped: 0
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

## 5. 浏览器 E2E（30 项，真实 Edge）

`frontend/e2e/browser-test.mjs`，3 个独立浏览器上下文（owner / editor / 匿名分享访问）：

- 未登录访问首页跳转登录页；注册成功进入首页；Token 持久化
- 编辑器：绘制矩形 + 便签（2 个对象）；标题重命名；自动保存到数据库（含中文 + 对象 id）；刷新后画布恢复
- 首页显示新白板；生成 viewer 分享链接
- 匿名访问分享链接：加载内容、显示只读提示、无编辑工具栏
- 实时协作：owner 继续绘制 → 匿名分享页实时看到（2→3）；owner 对象数正确
- **断线重连**：自动保存后强制关闭 owner 的 WebSocket → 状态变为“重连中” → 自动恢复“实时协作中” → 画布从服务端全量同步回 3 个对象 → 重连后继续绘制，匿名分享页实时看到（3→4）
- 成员授权：非成员打开白板被拒；owner 添加 editor 成员；editor 打开并绘制（4→5）；owner 与匿名分享页都实时看到；在线状态“实时协作中”；在线成员头像 3 个
- AI 面板：打开面板、未配置 Key 显示配置提示、点击总结返回明确错误提示
- 分享撤销：撤销后访问链接显示错误页
- 删除白板后首页不再显示

结果：`30 通过，0 失败`（截图见 `docs/screenshots/`）。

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
| 两个用户实时看到操作；成员在线显示；断线重连 | ✅ | WS 测试（pendingOps 补发）+ 浏览器 E2E（强制断线→自动重连→全量恢复→继续同步）+ WebSocketIntegrationTest |
| 不同白板消息不串 | ✅ | WS 测试 |
| AI 总结 / 问答 / 导图 / 内容生成 / 整理预览应用（真实模型） | ⏳ 需 API Key | Mock 测试已覆盖链路；`scripts/ai-smoke-test.mjs` 待执行 |
| AI 调用失败系统不崩溃、未配置有明确提示 | ✅ | E2E（未配置提示）+ AiClientTest（429/500/未配置） |
| 模型输出结构校验（id/坐标/成环） | ✅ | AiServiceTest |
| API Key 不出现在前端/仓库/日志 | ✅ | 配置走环境变量；仓库扫描无 Key；前端无 Key；status 不返回 Key；日志不打印 Key |
| Sql 注入 | ✅ | 全部 MyBatis `#{}` 参数绑定，无 `${}` 拼接 |
| XSS | ✅ | 无 `v-html`；所有文本用 Vue 文本插值或 Fabric 文本对象渲染 |
| 密码安全 | ✅ | BCrypt；不返回哈希；日志不打印密码/Token |
| WebSocket 未授权访问 | ✅ | 握手 Token 解析；join 权限校验；viewer/匿名禁写；房间隔离 |
| 用户上传文件安全 | N/A | 项目不支持文件上传 |
| Maven 测试通过 | ✅ | 45 项 BUILD SUCCESS |
| 前端生产构建通过 | ✅ | vite build 成功 |

## 7. 已知未验证项（如实记录）

1. **AI 真实联网调用**：开发机无 `AI_API_KEY`，未实际请求模型服务；配置后执行 `scripts/ai-smoke-test.mjs` 即可验证。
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
npm run dev          # 终端 A
npm run test:e2e     # 终端 B

# 5) 前端构建
npm run build

# 6) 配置 AI_API_KEY 后重启后端，验证 AI 真实调用
node ../scripts/ai-smoke-test.mjs
```
