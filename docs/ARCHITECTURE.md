# 系统架构与设计说明

## 1. 总体架构

```mermaid
flowchart TB
    subgraph Client["浏览器（Vue 3）"]
        Login["登录/注册页"] --> Home["个人白板首页"]
        Home --> Editor["编辑器\n(Fabric.js 画布 + AI 面板)"]
        Home --> Share["分享访问页\n(只读/可编辑)"]
        Editor -. "WebSocket /ws" .-> Collab
        Share -. "WebSocket /ws" .-> Collab
        Editor --> API
        Share --> API
        Home --> API
    end

    subgraph Server["Spring Boot 4（单进程）"]
        API["REST Controller"] --> Service["Service 层"]
        Service --> Mapper["MyBatis Mapper"]
        Service --> Perm["PermissionService\n(角色判定)"]
        Service --> Auth["AuthService / JwtUtil"]
        Service --> Collab["CollaborationService\n(房间/广播/去重/pendingOps)"]
        Service --> AI["AiService\n(提炼/调用/校验)"]
        Collab --- WSEndpoint["WebSocket /ws\nHandshakeInterceptor"]
        API --- SecFilter["Spring Security JWT Filter"]
    end

    subgraph Infra["基础设施"]
        DB[("MySQL 8\nwhiteboard_db")]
        LLM["大模型 API\n(OpenAI 兼容)"]
        Nginx["Nginx\n静态资源 + 反向代理"]
    end

    Client --> Nginx --> API
    Mapper --> DB
    AI --> LLM
```

### 请求链路

- **HTTP**：Nginx → Spring Security（JWT 过滤器）→ Controller → Service（权限/事务）→ Mapper → MySQL
- **WebSocket**：Nginx（Upgrade）→ `/ws` 握手拦截器（解析 `?token=`）→ Handler → CollaborationService（加入/广播）→ 各客户端会话
- **AI**：Controller → AiService（权限、限流、上下文提炼、调用模型、结构校验）→ AiClient → 模型 API；整理应用再写库并广播 `reload`

## 2. 数据库 ER 图

```mermaid
erDiagram
    users ||--o{ whiteboards : "owns (owner_id)"
    users ||--o{ whiteboard_members : "is member"
    users ||--o{ whiteboard_shares : "created_by"
    whiteboards ||--o{ whiteboard_members : "has"
    whiteboards ||--o{ whiteboard_shares : "has"
    whiteboards ||--o{ boards_content_history : "" 

    users {
        BIGINT user_id PK
        VARCHAR username UK
        VARCHAR password_hash "BCrypt"
        VARCHAR email
        DATETIME created_at
    }
    whiteboards {
        VARCHAR board_id PK
        VARCHAR title
        BIGINT owner_id FK "历史无主可为 NULL"
        JSON content "Fabric.js 画布"
        DATETIME created_at
        DATETIME updated_at
    }
    whiteboard_members {
        BIGINT id PK
        VARCHAR board_id FK
        BIGINT user_id FK
        VARCHAR role "owner/editor/viewer"
        DATETIME created_at
        UNIQUE board_id+user_id
    }
    whiteboard_shares {
        VARCHAR share_id PK
        VARCHAR board_id FK
        VARCHAR role "viewer/editor"
        BIGINT created_by
        DATETIME created_at
        DATETIME expires_at "NULL=永久"
        TINYINT revoked
    }
```

> 说明：ER 图中的 `boards_content_history` 为占位（未实现）；实际表共 4 张：`users`、`whiteboards`、`whiteboard_members`、`whiteboard_shares`。

关系与约束：

- `whiteboards.owner_id` → `users.user_id`，`ON DELETE SET NULL`（删除用户不删白板）
- `whiteboard_members` 与 `whiteboard_shares` 对 `whiteboards` 级联删除
- 成员唯一键 `(board_id, user_id)`，owner 也以一行 `role='owner'` 存在（与 `owner_id` 同步维护，便于统一权限查询）
- 分享链接 `revoked` + `expires_at` 决定有效性；`created_by` 记录创建人

## 3. 后端分层

```
controller  —— 参数校验(@Valid)、取当前用户、调用 Service、包装 ApiResponse
service     —— 业务规则、事务(@Transactional)、权限校验（PermissionService）、日志
mapper      —— MyBatis 注解 SQL（全部 #{} 参数绑定）+ JsonMapTypeHandler（JSON 列 ⇄ Map）
entity      —— 数据库实体（无 Lombok，显式 getter/setter）
dto         —— record 请求/响应对象 + jakarta.validation 约束
security    —— JwtUtil / JwtAuthFilter / SecurityUtil（SecurityContext 读取当前用户）
websocket   —— 握手鉴权、消息分发、协作服务调用
ai          —— 模型客户端、上下文提炼、结构化校验、限流
config      —— SecurityFilterChain、CORS、@ConfigurationProperties（AppProperties、AiProperties）
exception   —— BizException + GlobalExceptionHandler（统一错误格式）
```

### 关键设计决策

| 主题 | 决策 | 理由 |
|---|---|---|
| 响应格式 | 统一 `{code,message,data}` | 前端错误处理简单一致；HTTP 状态码与 code 对齐 |
| 认证 | 无状态 JWT（HS256）+ Spring Security Filter | 无需服务端会话；适配 WebSocket 握手 query token |
| 密码 | BCrypt | 行业标准、自带盐 |
| 权限 | 成员表 + 分享表 + 服务层强制校验 | 前端隐藏按钮不算权限；分享链接可撤销、带角色/有效期 |
| 无权访问 | 返回 404 | 避免泄露白板是否存在 |
| 画布存储 | MySQL JSON 列 + Map + 自定义 TypeHandler | 完整保留 Fabric JSON，灵活无需迁移列 |
| 协作协议 | 对象级事件广播 + eventId 去重 + LWW | 满足多人协作且实现成本可控，避免引入 CRDT/OT 的复杂度 |
| 重连 | HTTP 全量 + 服务端 pendingOps 补发 | 逻辑简单、结果收敛、事件幂等 |
| 广播范围 | 发送者不收自己的 broadcast，只收 ack | 避免回环重复应用 |
| viewer | 服务端拒绝 op；前端隐藏工具栏 | 双重保障 |
| 匿名分享 | 只读；editor 分享链接仅登录用户可写 | 无身份不能写库/广播，避免匿名污染 |
| AI 上下文 | 文本提炼，不传坐标细节 | 控制 token、提高理解质量、降低隐私暴露 |
| AI 输出 | 强制 JSON + 服务端校验 + 整理需预览确认 | 防止模型输出破坏画布或越权 |
| AI Key | 仅后端环境变量，status 不回传 Key | 安全要求 |
| 中文编码 | MySQL utf8mb4 + UTF-8 响应 | 中文标题/内容正常 |
| 本地密码 | `application-local.properties`（gitignore） | 不把真实密码提交仓库 |
| 旧接口 | 保留并接入新权限 | 兼容旧前端/脚本，不破坏原功能 |

## 4. 前端结构

```
router: /login /register / (首页, 需登录) /board/:boardId (需登录) /share/:shareId (公开)
stores/auth.js        登录态（token in localStorage + user）
api/http.js           fetch 封装：JWT、统一解包、401 事件、错误类
api/ws.js             CollabClient：连接、join、sendOp（离线队列）、光标节流、重连退避
composables/useEditorCanvas.js
   画布实例生命周期、工具（选择/画笔/橡皮/文本/便签/矩形/圆/线段）、撤销重做、
   zoom/pan、对象稳定 id、本地操作事件、远端事件串行应用、批量渲染（导图/生成内容）、
   只读切换
views/EditorView.vue  加载/自动保存/协作事件分发/在线成员/远端光标/AI 面板/快捷键
views/ShareView.vue   分享加载、角色判定（成员优先/匿名只读）、只读或编辑、协作
views/HomeView.vue    我的白板列表、创建、重命名、删除、分享与成员管理
components/AIPanel.vue 总结/问答/导图/生成/整理预览与应用
components/ShareDialog.vue / MembersDialog.vue / Toast.vue
```

### 画布事件模型（前端）

- 每个对象带 `id`（UUID，新增对象时生成；远端对象保留原 id）
- 本地操作（`object:added/modified/removed`、清空、撤销重做后的全量覆盖）→ `CollabClient.sendOp`
- 远端事件按序串行应用：`fabric.util.enlivenObjects` 反序列化 → 按 id 替换/新增/删除
- 自动保存：本地变化后 1.5s 防抖 → `PUT content`；保存中产生新变化会排队再保存
- 断线：本地操作进入 `pendingQueue`；重连后带原 eventId 重发（服务端去重）
- 重连成功：先重新 GET 全量内容，缓冲期间到达的事件，拉取后应用

## 5. 安全设计

- JWT 过滤器解析失败按匿名处理；受保护接口由 Spring Security 返回 401 JSON
- 所有 Service 写方法入口做权限校验（`requireOwner/requireEditor/requireViewer`）
- 分享链接 `role` 与 `expiresAt`、`revoked` 在服务端判断
- AI 接口额外限流；模型输出全部结构校验
- SQL 全部 `#{}` 绑定；无字符串拼接 SQL
- 前端无 `v-html`；文本通过 Vue 插值和 Fabric 文本渲染
- 日志不含密码/Token/API Key；AI 请求失败日志截断响应
- WebSocket：握手解析 Token；join 时按分享/成员权限判定；匿名强制 viewer

## 6. 单机限制与演进方向

- 房间状态存于 JVM 内存 → 多实例需要 Redis（发布订阅 + 会话粘滞或全量状态广播）
- 无对象级版本向量 → 并发编辑为 LWW；可演进为 OT/CRDT（如 Yjs）
- 画布 JSON 整份保存（无增量）→ 大画布可考虑压缩/分片/对象表
- 备份：当前依赖 MySQL 数据卷 + 文档中的 mysqldump 方案
- 可观测性：当前用 SLF4J 日志，未接入 Micrometer/Prometheus（Boot Actuator 可按需添加）
