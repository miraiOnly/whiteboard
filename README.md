# AI 协作白板（Java 全栈项目）

一个基于 **Vue 3 + Fabric.js + Spring Boot 4 + MySQL + WebSocket + 大语言模型** 的在线协作白板系统。
在原 Node.js 白板项目（[miraiOnly/whiteboard](https://github.com/miraiOnly/whiteboard)）基础上，完成后端整体迁移到 Java，并新增用户体系、权限管理、多人在线实时协作、AI 白板助手与 Docker 部署能力。

![编辑器界面](docs/screenshots/03-editor.png)

## 目录

- [功能特性](#功能特性)
- [技术栈](#技术栈)
- [系统架构](#系统架构)
- [项目结构](#项目结构)
- [本地启动](#本地启动)
- [数据库](#数据库)
- [AI 配置（重要）](#ai-配置重要)
- [测试](#测试)
- [Docker 部署](#docker-部署)
- [API 与协议文档](#api-与协议文档)
- [截图](#截图)
- [已知问题与后续优化](#已知问题与后续优化)

## 功能特性

**画布（保留并增强原项目能力）**
- 画笔、橡皮擦、文本、便签、矩形、圆形、线段；颜色 / 粗细 / 虚线样式
- 撤销 / 重做（Ctrl+Z / Ctrl+Y）、Ctrl+滚轮缩放、Alt+拖动平移、Delete 删除选中
- 自动保存 + 手动保存、刷新恢复、离线保存队列（网络恢复后自动同步）
- 画布内容为 Fabric.js JSON，完整保存与恢复；每个对象带稳定 `id` 用于协作同步
- **自动适配视图**：打开/同步白板、AI 生成思维导图/内容、AI 整理应用后，内容较小时自动放大并居中（最多 2.5×，按当前可见区域计算），不再需要手动放大

**用户与权限**
- 注册 / 登录（BCrypt 密码哈希 + JWT 无状态认证），登录态持久化
- 个人白板首页：创建、重命名、删除、分享、成员管理
- 角色模型：`owner` / `editor` / `viewer`，**全部在后端强制校验**
- 分享链接支持角色（只读/可编辑）、有效期（永久/1/7/30 天）、撤销
- 历史匿名白板首次被登录用户访问时自动认领，不丢老数据

**多人实时协作**
- WebSocket `/ws`：白板房间、在线成员、加入/离开通知
- 画布操作按事件广播：`object:added` / `object:modified` / `object:removed` / `canvas:cleared` + 光标位置
- `eventId` 服务端与客户端双重去重；发送者只收到 ack，不会回环
- 断线自动重连 + 重连后全量拉取 + `pendingOps` 补发
- 房间隔离；viewer 与匿名用户无法发送编辑事件；在线成员头像 + 远端光标

**AI 白板助手（真实接入 OpenAI 兼容大模型）**
- 白板总结（主题/核心观点/结论/待办）
- 结合白板上下文的 AI 问答
- 思维导图生成：AI 返回 {节点, 父子关系} → 前端绘制可编辑节点与连线
- 内容生成：便签 / 流程图 / 学习计划 / 知识点结构（全部为可编辑 Fabric 对象）
- 智能整理：AI 按主题分组并识别对象间逻辑关系 → 预览分组与关系清单 → 确认后**组内网格重排、生成分组框与标题、按关系绘制带标签的箭头连线**（连线绕障、标签避让/白底）；再次整理自动替换旧标注，分组框自动避让重叠与未分组对象；组名与对象文字相同时不重复生成标题，重复的关系标签只显示一次
- 安全：API Key 只放后端环境变量；画布内容先经过结构化提炼再发送（不传坐标/路径细节）；模型返回 JSON 严格校验（对象 id、坐标范围、节点成环等）；按用户限流
- 未配置 Key 时接口返回明确错误（不会伪造成功）

## 技术栈

| 层 | 技术 |
|---|---|
| 前端 | Vue 3.5、Vue Router 4、Fabric.js 6、Vite 7 |
| 后端 | Java 25、Spring Boot 4.1.2、Spring Security 7、Spring WebSocket、MyBatis 4.1、JJWT 0.12 |
| 数据库 | MySQL 8（JSON 类型存画布内容） |
| AI | OpenAI 兼容 `/chat/completions` 接口（默认 DeepSeek `deepseek-chat`，可配置） |
| 部署 | Docker / Docker Compose / Nginx |
| 测试 | JUnit 5 + Mockito + MockMvc；Node 脚本（API/WS/AI）；Playwright + Edge（浏览器 E2E） |

## 系统架构

```mermaid
flowchart LR
    subgraph Browser["浏览器"]
        UI["Vue3 前端\n(编辑器/首页/分享页/AI面板)"]
        Fabric["Fabric.js 画布"]
        UI --- Fabric
    end

    subgraph Docker["Docker Compose"]
        Nginx["Nginx\n静态资源 + /api + /ws 反向代理"]
        Backend["Spring Boot 4 后端\nController / Service / Security"]
        WS["WebSocket /ws\n房间 + 广播"]
        DB[("MySQL 8\nusers / whiteboards /\nwhiteboard_members / whiteboard_shares")]
        Backend --- WS
        Backend --> DB
    end

    LLM["大模型 API\nDeepSeek / OpenAI 兼容"]

    UI -- "HTTPS: REST /api/**" --> Nginx
    UI -- "WSS: 实时协作 + 光标" --> Nginx
    Nginx --> Backend
    Nginx --> WS
    Backend -- "HTTP: /chat/completions\n(仅服务端, Key 在服务端)" --> LLM
```

数据流要点：
- **画布持久化**：前端自动保存整份 Fabric JSON（`PUT /api/boards/{id}/content`）→ MySQL JSON 列；
- **实时协作**：本地操作生成事件 → WebSocket 广播 → 其他客户端按 `id` 增量应用；
- **重连一致性**：重连先 HTTP 拉取全量状态，再重放服务器保存后的 `pendingOps`（事件幂等）；
- **AI**：后端读取已保存画布 → 提炼文本上下文 → 调模型 → 校验 JSON → 返回前端；整理应用由后端落库并通知客户端 reload。

## 项目结构

```
whiteboard/
├── backend/                     Java Spring Boot 4 后端
│   ├── src/main/java/com/mirai/whiteboard/
│   │   ├── controller/          HTTP 接口（Auth/Board/Share/AI/Legacy 兼容）
│   │   ├── service/             业务逻辑（认证/白板/分享/成员/权限/协作）
│   │   ├── mapper/              MyBatis Mapper + JsonMapTypeHandler
│   │   ├── entity/              数据库实体
│   │   ├── dto/                 请求/响应 DTO（record + 参数校验）
│   │   ├── security/            JWT 生成/解析/过滤/上下文
│   │   ├── websocket/           握手鉴权 + 消息处理器
│   │   ├── ai/                  AI 客户端、上下文提炼、内容/导图/整理校验
│   │   ├── config/              Security / CORS / 配置属性
│   │   ├── exception/           统一异常处理
│   │   └── common/              ApiResponse 统一响应
│   ├── src/main/resources/      application.properties（环境变量驱动）
│   ├── src/test/                JUnit 测试（41 个）
│   └── Dockerfile
├── frontend/                    Vue 3 + Fabric.js 前端
│   ├── src/views/               Login / Register / Home / Editor / Share
│   ├── src/components/          AIPanel / ShareDialog / MembersDialog / Toast
│   ├── src/composables/         useEditorCanvas（画布核心）/ useToast
│   ├── src/api/                 http.js / ws.js
│   ├── src/stores/              auth.js
│   ├── e2e/browser-test.mjs     Playwright 浏览器 E2E
│   ├── nginx.conf / Dockerfile
├── db/init.sql                  建表 + 旧库迁移脚本（幂等）
├── docs/                        API / WebSocket / AI / 部署 / 测试 / 架构 / 审计报告
├── scripts/                     API 冒烟 / WS 协作 / AI 真实调用 验证脚本
├── docker-compose.yml
├── .env.example
└── README.md
```

## 本地启动

### 0. 环境要求

- JDK 25（项目自带 Maven Wrapper，无需安装 Maven）
- Node.js 20+（本项目使用 24）
- MySQL 8.0（或 Docker）

### 1. 初始化数据库

```bash
mysql -uroot -p < db/init.sql
```

脚本会创建 `whiteboard_db`、四张表，并对已有旧库做幂等迁移（补 `owner_id`、分享角色/有效期等字段）。

### 2. 配置本地环境变量

后端默认读取环境变量（数据库密码不入库）。本地开发可在 `backend/src/main/resources/application-local.properties` 中配置（**该文件已被 .gitignore 排除**）：

```properties
spring.datasource.username=root
spring.datasource.password=你的MySQL密码
app.jwt.secret=local-dev-secret-please-change
```

或者使用环境变量：`DB_USERNAME`、`DB_PASSWORD`、`JWT_SECRET`。

### 3. 启动后端

```bash
cd backend
# Windows
.\mvnw.cmd -Dspring-boot.run.profiles=local spring-boot:run
# macOS / Linux
./mvnw -Dspring-boot.run.profiles=local spring-boot:run
```

后端启动在 `http://localhost:8080`。

### 4. 启动前端

```bash
cd frontend
npm install
npm run dev
```

打开 `http://localhost:5173`。Vite 已配置把 `/api` 与 `/ws` 代理到 `http://localhost:8080`。

> 生产构建：`npm run build` → `frontend/dist/`。

## 数据库

| 表 | 说明 |
|---|---|
| `users` | 用户：用户名、BCrypt 密码哈希、邮箱、创建时间 |
| `whiteboards` | 白板：`board_id`、标题、`owner_id`、`content`(JSON)、创建/更新时间 |
| `whiteboard_members` | 成员关系：`board_id + user_id` 唯一，`role` = owner/editor/viewer |
| `whiteboard_shares` | 分享链接：`role`、`expires_at`、`revoked`、创建人 |

ER 图与说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## AI 配置（重要）

AI 模块**已经完整实现并接入真实 OpenAI 兼容大模型调用**，但需要你在后端配置 API Key 才会真正生效（本仓库不包含任何密钥）：

```bash
# 后端环境变量
AI_API_KEY=sk-xxxxxxxxxxxxxxxx        # 必填，DeepSeek / OpenAI 等兼容服务
AI_BASE_URL=https://api.deepseek.com  # 可选，默认 DeepSeek
AI_MODEL=deepseek-chat                # 可选，默认 deepseek-chat
AI_TIMEOUT_SECONDS=120                # 可选
```

- 本地：写入 `application-local.properties` 或系统环境变量后重启后端；
- Docker：写入项目根目录 `.env` 后 `docker compose up -d backend`（会重建容器）；
- 未配置时：`GET /api/ai/status` 返回 `configured=false`，AI 接口返回 `503` 和明确提示，前端 AI 面板会显示配置说明。

**真实调用验证步骤**（配置 Key 并重启后端后）：

```bash
node scripts/ai-smoke-test.mjs
```

脚本会依次验证：AI 总结 → 结合白板问答 → 思维导图 → 内容生成 → 整理预览并应用，并打印结果。

> 说明：开发机最初没有模型 API Key，因此先用 Mock 提供方验证了完整链路；**随后已配置真实 DeepSeek API（`deepseek-chat`）完成验证**：后端 AI 接口 11 项全部通过（总结、结合白板问答、24 节点思维导图、12 对象流程图、整理预览→应用：4 分组/6 条关系、网格重排、26 个分组与连线标注），浏览器 AI 面板的真实总结、问答与整理也已通过；另用编程语言白板验证了自动放大（164%→117% 适配可见区域）、重复标题/重复关系标签去重、连线绕障与无空分组框（见 `docs/screenshots/09-ai-real-deepseek.png`、`docs/screenshots/10-ai-organize-real.png`、`docs/screenshots/12-ai-organize-autofit.png` 与 `docs/TESTING.md` 5-2 节）。本地 Key 只写在被 gitignore 的 `application-local.properties` 中，未进入仓库。

**无 Key 时的全链路集成验证（Mock 提供方）**：仓库自带一个确定性的 OpenAI 兼容 Mock 服务，用于验证“后端配置 → HTTP 调用 → JSON 解析与校验 → 前端 AI 面板渲染/预览/应用”的完整链路（不代表真实模型效果）：

```bash
# 终端 1：启动 Mock 模型服务（127.0.0.1:8099）
node scripts/mock-llm-server.mjs
# 终端 2：后端以 Mock 配置启动
AI_API_KEY=mock-test-key AI_BASE_URL=http://127.0.0.1:8099 <启动后端>
# 终端 3：验证
node scripts/ai-smoke-test.mjs            # 后端 AI 接口全链路（11 项）
cd frontend && npm run test:e2e:ai        # AI 面板浏览器 E2E（21 项）
```

已实测通过：总结展示、结合白板问答、思维导图渲染 6 节点+5 连线并自动放大、流程图生成 4 个对象并自动放大、整理预览 2 组（含 2 条逻辑关系）→ 确认应用后原 18 个对象按网格重排、新增 2 个分组框/2 个标题/2 条带箭头连线与标签（共 28 个对象），无丢失，视图自动适配可见区域（不裁切）。

详细设计见 [docs/AI.md](docs/AI.md)。

## 测试

| 测试 | 数量 | 命令 | 结果 |
|---|---|---|---|
| 后端 JUnit（认证/白板/权限/协作/AI 校验 + 真实 WebSocket 传输层） | 56 | `cd backend && mvnw test`（需设置 `DB_PASSWORD`） | ✅ 全部通过 |
| API 冒烟（注册登录/CRUD/越权/分享/旧接口兼容） | 52 | `node scripts/api-smoke-test.mjs` | ✅ 全部通过 |
| WebSocket 协作（房间/广播/去重/权限/隔离/重放） | 23 | `node scripts/ws-collab-test.mjs` | ✅ 全部通过 |
| 浏览器 E2E（注册→绘图→保存→分享→双端协作→断线重连→远端光标→AI 面板） | 31 | `cd frontend && npm run test:e2e`（需后端 + dev server） | ✅ 全部通过 |
| 分享权限 E2E（editor 分享链接编辑 / viewer 成员只读 / 非成员拒绝） | 13 | `cd frontend && npm run test:e2e:share`（需后端 + dev server） | ✅ 全部通过 |
| AI 真实模型验证（**DeepSeek deepseek-chat**，2026-12-29） | 11 项接口 + 浏览器面板总结/问答/整理 | `node scripts/ai-smoke-test.mjs` | ✅ 全部通过 |
| AI 全链路集成（**Mock 提供方**，非真实模型） | 11 | `node scripts/ai-smoke-test.mjs` | ✅ 全部通过 |
| AI 面板 E2E（**Mock 提供方**） | 21 | `cd frontend && npm run test:e2e:ai` | ✅ 全部通过 |
| 前端生产构建 | — | `cd frontend && npm run build` | ✅ 通过 |

测试细节与记录见 [docs/TESTING.md](docs/TESTING.md)。

## Docker 部署

```bash
cp .env.example .env      # 修改数据库密码、JWT_SECRET、AI_API_KEY
docker compose up -d --build
```

访问 `http://localhost`（或 `.env` 中 `WEB_PORT` 指定端口）。架构：Nginx（前端 + 反向代理）→ Spring Boot（8080，内部）→ MySQL（数据卷持久化）。WebSocket 已配置升级代理。

> 说明：开发机未安装 Docker，`docker-compose.yml` 与 Dockerfile 已按上述结构编写但**未在本机实际构建验证**；公网部署同样需要你提供服务器/域名。完整步骤见 [docs/DEPLOY.md](docs/DEPLOY.md)。

## API 与协议文档

- [docs/API.md](docs/API.md) — REST 接口（含请求/响应示例、权限要求）
- [docs/WEBSOCKET.md](docs/WEBSOCKET.md) — WebSocket 消息协议
- [docs/AI.md](docs/AI.md) — AI 模块设计、提示词策略、JSON 校验
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — 架构图、ER 图、关键设计决策
- [docs/DEPLOY.md](docs/DEPLOY.md) — 本地/Docker/公网部署、HTTPS、备份、排障
- [docs/TESTING.md](docs/TESTING.md) — 测试报告与安全检查
- [docs/AUDIT.md](docs/AUDIT.md) — 迁移前的项目审计报告

兼容旧接口：`/api/whiteboards`、`/api/whiteboard?id=`、`/api/whiteboard/new`、`/api/whiteboard/save`、`/api/whiteboard/{id}`(DELETE)、`/api/whiteboard/generate-share`、`/api/whiteboard/get-by-share` 均保留（走新鉴权与权限校验）。

## 截图

| 登录 | 首页 | 分享查看 |
|---|---|---|
| ![登录](docs/screenshots/01-login.png) | ![首页](docs/screenshots/04-home-boards.png) | ![分享](docs/screenshots/06-share-view.png) |

| 编辑器 | 分享管理 | AI 面板 |
|---|---|---|
| ![编辑器](docs/screenshots/03-editor.png) | ![分享管理](docs/screenshots/05-share-dialog.png) | ![AI 面板](docs/screenshots/07-ai-panel.png) |

| AI 真实模型（DeepSeek）总结 + 问答 |
|---|
| ![AI 真实模型](docs/screenshots/09-ai-real-deepseek.png) |

| AI 智能整理（真实 DeepSeek）：分组框 + 标题 + 网格重排 + 逻辑连线 |
|---|
| ![AI 智能整理](docs/screenshots/10-ai-organize-real.png) |

| AI 智能整理（优化后）：连线绕障、标签避让、线不压字 |
|---|
| ![AI 智能整理优化](docs/screenshots/11-ai-organize-labels.png) |

| AI 智能整理（最新）：重复标题/标签去重、自动放大可见区域 |
|---|
| ![AI 智能整理最新](docs/screenshots/12-ai-organize-autofit.png) |

## 已知问题与后续优化

1. **AI 真实调用已验证**：真实 DeepSeek API（`deepseek-chat`）验证通过；部署时仍需配置你自己的 `AI_API_KEY`（成本与额度由你的模型账号决定）。AI 问答回复按纯文本展示，Markdown 标记（如 `**加粗**`）不会渲染为样式。
2. **Docker 未在本机实际构建**：Docker 未安装；文件已按标准结构编写，需在安装 Docker 的环境执行 `docker compose up -d --build` 验证。
3. **公网部署未执行**：需要云服务器 + 域名；步骤见 [docs/DEPLOY.md](docs/DEPLOY.md)。
4. 协作冲突策略为「对象级最后写入生效」，未引入 CRDT/OT；同一对象并发编辑以最后到达的 `object:modified` 为准（适合本项目规模）。
5. AI 整理会生成可删除的标注对象（分组框、标题、关系连线/箭头/标签，id 前缀 `ai-org-`），再次整理会自动替换旧标注，且这些标注不会进入下一次 AI 上下文；连线会尽量绕开其他对象（直线被挡时走上方/下方折线），标签带底色并自动避让对象/分组标题/已放置标签；找不到空位的关系标签会被隐藏（只保留箭头）；组名与组内对象文字相同时不生成分组标题（避免重复）；组内对象之外的未分组对象保持原位且分组框会避开它们；图形非常密集时仍可能有少量交叉。
6. 便签（Fabric Group）内的文本不支持双击就地编辑（可拖动/删除/重建）。
7. 撤销/重做仅针对本端历史；远端事件不进入本地撤销栈，撤销后会以全量覆盖方式同步给其他人。
8. 图片上传/贴图未实现（原项目也无此功能）。
9. 历史提交中包含原仓库的 `node_modules`（已从当前树删除，但 Git 历史仍有体积），如需瘦身可用 `git filter-repo` 清理历史。
10. 单实例内存房间：多实例部署需引入 Redis Pub/Sub 等，当前面向单机部署。
11. 自动适配视图只放大不缩小；每次加载/同步/生成后会重新适配，会重置手动设置的缩放与平移（若需要保留手动视图可关闭/调整该行为）。

## License

原项目未声明 License；本仓库延续其用途，仅用于学习/展示。
