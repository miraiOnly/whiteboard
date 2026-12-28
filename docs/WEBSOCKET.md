# WebSocket 协作协议文档

- 地址：`ws://<host>:8080/ws?token=<JWT>`（生产经 Nginx：`wss://<domain>/ws?token=<JWT>`）
- 编码：UTF-8 JSON 文本帧
- 鉴权：握手时通过 query 参数 `token` 携带 JWT；未登录/无效 Token 允许连接，但以匿名身份只读（需 `shareId` 才能加入房间）
- 每个连接可加入一个或多个房间（正常业务只用一个），一个白板 = 一个房间

## 连接流程

```
客户端                                   服务端
  |--- WebSocket 握手 /ws?token=xxx ----->|
  |<-------------- {"type":"hello"} ------|
  |--- {"type":"join","boardId",...} ---->|
  |<--- {"type":"joined","members",...} --|
  |<--- {"type":"ops", ...}（如有待同步）--|
  |--- {"type":"op",...} ---------------->|
  |<--- {"type":"op-ack",...}（自己）      |
  |<--- {"type":"op",...}（其他人）        |
```

## 权限规则（服务端强制）

| 身份 | 说明 | 可发操作事件 |
|---|---|---|
| owner / editor 成员 | 白板所有者或被添加为编辑者 | ✅ |
| viewer 成员 | 只读成员 | ❌（403 错误） |
| 通过 `editor` 分享链接的**已登录**用户 | 非成员临时编辑权限 | ✅ |
| 匿名用户（无 Token 或 Token 无效） | 只能通过有效分享链接加入 | ❌ 永远只读 |
| 非成员且无有效分享链接 | 加入房间被拒绝 | ❌ |

分享链接被撤销/过期后：已连接会话**不会**被立即踢出（连接期内仍保留加入时的角色），但新的 join 与后续 HTTP 写操作会被拒绝；重新加入需有效链接。（生产可在撤销时主动通知连接断开，见「已知限制」）

## 客户端 → 服务端

### 加入房间

```json
{
  "type": "join",
  "boardId": "uuid",
  "shareId": "可选，通过分享链接进入时传",
  "requestId": "可选，原样返回用于对应请求"
}
```

### 发送操作事件

```json
{
  "type": "op",
  "boardId": "uuid",
  "eventId": "客户端生成 UUID（用于去重，≤64 字符）",
  "eventType": "object:added | object:modified | object:removed | canvas:cleared",
  "payload": { }
}
```

payload 约定：

| eventType | payload | 说明 |
|---|---|---|
| `object:added` | `{ "object": <Fabric 对象 JSON，必须含 id> }` | 新增对象（画笔路径、形状、文本、便签等） |
| `object:modified` | `{ "object": <Fabric 对象 JSON，含 id> }` | 修改（移动/缩放/旋转/文本编辑） |
| `object:removed` | `{ "objectId": "..." }` | 删除对象 |
| `canvas:cleared` | `{}` | 清空画布（通常后跟若干 `object:added` 用于撤销后的全量覆盖） |

- 事件大小上限：512KB；对象 id 必填，否则接收端忽略
- 处理策略：接收端按 `id` **替换/新增**对象（最后写入生效），并按 `eventId` 去重

### 光标位置

```json
{ "type": "cursor", "boardId": "uuid", "x": 423.5, "y": 188.2 }
```

客户端已节流（≥80ms 一次）；匿名/只读用户不发送。

### 离开房间 / 心跳

```json
{ "type": "leave", "boardId": "uuid" }
{ "type": "ping" }
```

### 退出（直接关闭连接即可）

服务端在连接关闭时自动退出所有已加入房间并广播离开通知。

## 服务端 → 客户端

### 连接欢迎

```json
{ "type": "hello", "protocol": 1 }
```

### 加入成功

```json
{
  "type": "joined",
  "boardId": "uuid",
  "members": [
    { "userId": 1, "username": "alice", "role": "owner" },
    { "userId": "", "username": "游客ab12", "role": "viewer" }
  ],
  "version": 12,
  "requestId": "原样返回"
}
```

`members` 为当前房间所有连接的成员列表（同一用户多标签页会重复出现；匿名用户显示为「游客xxxx」）。

### 待同步事件（仅当房间有未保存事件时）

```json
{
  "type": "ops",
  "version": 12,
  "ops": [
    {
      "eventId": "e-1",
      "userId": 1,
      "username": "alice",
      "eventType": "object:added",
      "payload": { "object": { } },
      "timestamp": 1767000000000,
      "version": 1
    }
  ]
}
```

### 广播操作（其他人收到）

```json
{
  "type": "op",
  "eventId": "e-1",
  "userId": 1,
  "username": "alice",
  "eventType": "object:added",
  "payload": { "object": { } },
  "timestamp": 1767000000000,
  "version": 1
}
```

### 自己发送操作的确认

```json
{ "type": "op-ack", "eventId": "e-1", "version": 1 }
```

### 在线成员变化

```json
{
  "type": "presence",
  "action": "join | leave",
  "member": { "userId": 2, "username": "bob", "role": "editor" },
  "members": [ ]
}
```

- 新成员加入时：**加入者本人不收到**自己的 presence，而是通过 `joined` 获取列表；
- 同一用户第二个标签页加入不会重复广播 join（按 userId 去重）；
- 离开时若该用户仍有其他连接，不广播 leave。

### 远端光标

```json
{ "type": "cursor", "userId": 1, "username": "alice", "x": 423.5, "y": 188.2 }
```

### 服务端状态通知

```json
{ "type": "state", "boardId": "uuid", "action": "saved" }
{ "type": "state", "boardId": "uuid", "action": "reload" }
{ "type": "state", "boardId": "uuid", "action": "board-deleted" }
```

| action | 触发 | 客户端行为 |
|---|---|---|
| `saved` | 有人通过 HTTP 保存白板 | 可忽略（服务器已清空 pendingOps） |
| `reload` | AI 整理应用等**服务端**修改了画布 | 重新 GET `/api/boards/{id}` 并重绘 |
| `board-deleted` | 所有者删除白板 | 提示并跳转首页 |

### 错误

```json
{ "type": "error", "code": 403, "message": "当前为只读权限，不能编辑白板", "requestId": "可选" }
```

| code | 场景 |
|---|---|
| 400 | 消息不是合法 JSON / 缺少字段 / 事件类型不支持 / 未加入房间 |
| 403 | viewer 或匿名用户发送操作事件 |
| 404 | 白板不存在或无权加入 |
| 500 | 服务端内部错误 |

### 心跳

`ping` → `{"type":"pong"}`

## 去重与一致性机制

1. **服务端去重**：房间内保存最近 2000 个 `eventId`，重复事件静默忽略（不广播、不重复计数）；返回 ack 也不会再发。
2. **客户端去重**：应用事件前检查 `eventId`（保留最近 2000 个）。
3. **重连**：
   - 客户端先通过 HTTP 重新拉取整份画布；
   - 再应用服务端补发的 `pendingOps`（自上次保存以来房间内的事件）；
   - 期间到达的新事件先缓冲，拉取完成后按序应用；
   - 因为事件按对象 `id` 替换，重复应用是幂等的。
4. **保存与清理**：任何成员通过 HTTP 保存（`PUT /api/boards/{id}/content`）成功后，服务端清空该房间 `pendingOps`（全量状态已落库）；`pendingOps` 上限 500 条，超出时丢弃最旧事件。
5. **断线排队**：客户端断线期间产生的本地操作进入本地队列（上限 300），重连后带相同 `eventId` 重发，服务端去重保证不重复。

## 版本号

`version` 是房间内事件的单调递增序号（从 1 开始），用于客户端判断顺序与调试；不代表画布全量版本。`join` 时返回当前 `version`。

## 已知限制

- 无跨实例支持：房间状态在单个 Spring Boot 进程内存中，多实例需 Redis Pub/Sub 等（当前面向单机/Compose 单后端部署）。
- 分享被撤销时不会主动踢出已连接会话（新写入会被拒绝）。
- 冲突解决为对象级最后写入生效，不支持同一对象的字段级合并/CRDT。
- 光标坐标是画布逻辑坐标（应用 viewport 变换后显示），不广播选区/拖动预览。
