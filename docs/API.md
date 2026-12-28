# REST API 文档

Base URL：`http://<host>:8080`（开发环境前端通过 `/api` 代理访问）。

## 通用约定

- 除特别标注「公开」外，全部接口需要请求头 `Authorization: Bearer <JWT>`。
- 统一响应格式：

```json
{ "code": 0, "message": "success", "data": { } }
```

- 失败时 HTTP 状态码与 `code` 一致：`400` 参数错误、`401` 未登录/Token 无效、`403` 无权限、`404` 不存在或无访问权限、`409` 冲突、`429` 限流、`502` AI 服务异常、`503` AI 未配置、`500` 服务端错误。
- 示例错误：

```json
{ "code": 403, "message": "当前为只读权限，不能编辑白板", "data": null }
```

## 1. 认证 `/api/auth`

| 方法 | 路径 | 说明 | 请求体 |
|---|---|---|---|
| POST | `/api/auth/register` | 注册（成功后直接返回 Token） | `{ "username": "2-20位字母/数字/下划线/中文", "password": "≥6位", "email": "可选" }` |
| POST | `/api/auth/login` | 登录 | `{ "username": "...", "password": "..." }` |
| GET | `/api/auth/me` | 当前用户信息 | — |
| POST | `/api/auth/logout` | 退出（无状态 JWT，客户端丢弃 Token） | — |

注册/登录响应：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "token": "eyJhbGciOiJIUzI1NiJ9...",
    "user": { "userId": 1, "username": "alice", "email": "a@example.com", "createdAt": "2026-12-29 06:40:00" }
  }
}
```

安全说明：密码使用 BCrypt 哈希存储；响应与日志不包含密码哈希；用户不存在与密码错误返回相同的 `401` 文案。

## 2. 白板 `/api/boards`

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/boards` | 登录用户 | 我的白板列表（拥有或被授权），含角色 |
| POST | `/api/boards` | 登录用户 | 创建白板，body `{ "title": "可选" }`，返回 `boardId` 等 |
| GET | `/api/boards/{boardId}?shareId=` | owner/editor/viewer；或有效分享链接 | 获取详情与画布内容 |
| PUT | `/api/boards/{boardId}` | owner | 重命名 `{ "title": "..." }` |
| PUT | `/api/boards/{boardId}/content` | owner/editor；或 editor 分享链接 | 保存画布 `{ "content": <Fabric JSON>, "shareId": "可选" }` |
| DELETE | `/api/boards/{boardId}` | owner | 删除白板（级联删除成员与分享） |
| GET | `/api/boards/{boardId}/members` | 成员 | 成员列表 |
| PUT | `/api/boards/{boardId}/members` | owner | 添加/更新成员 `{ "username": "...", "role": "editor\|viewer" }` |
| DELETE | `/api/boards/{boardId}/members/{userId}` | owner | 移除成员（不能移除 owner 本人） |
| POST | `/api/boards/{boardId}/shares` | owner | 创建分享 `{ "role": "viewer\|editor", "expiresInDays": 0/1/7/30... }`（省略或 0 = 永久） |
| GET | `/api/boards/{boardId}/shares` | owner | 分享列表 |
| DELETE | `/api/boards/{boardId}/shares/{shareId}` | owner | 撤销分享 |

列表项：

```json
{ "boardId": "uuid", "title": "未命名白板", "role": "owner", "updatedAt": "2026-12-29 06:42:17" }
```

详情：

```json
{
  "boardId": "uuid",
  "title": "项目白板",
  "role": "editor",
  "ownerName": "alice",
  "content": { "version": "6.9.0", "objects": [ { "type": "i-text", "text": "Hello", "id": "obj-1" } ] }
}
```

分享信息：

```json
{ "shareId": "32位hex", "url": "/share/<shareId>", "role": "viewer", "createdAt": "...", "expiresAt": null, "revoked": false, "expired": false }
```

权限规则（服务端强制）：
- `owner`：全部操作；
- `editor`：读、保存画布；不可重命名/删除/管理成员与分享；
- `viewer`：只读；
- 分享链接 `editor` 仅对**已登录**用户生效；匿名访问一律 `viewer`；
- 分享撤销或过期后立即失效；
- 无权限访问白板返回 `404`（不暴露白板是否存在）。

## 3. 公开分享 `/api/share`

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/share/{shareId}` | 公开 | 返回白板标题、内容、分享角色、所有者 |

```json
{
  "boardId": "uuid",
  "title": "项目白板",
  "role": "editor",
  "ownerName": "alice",
  "content": { "objects": [ ] },
  "shareId": "..."
}
```

## 4. AI `/api/ai`

除 `/status` 外均需登录，且对目标白板有访问权限（至少 viewer）。写画布的操作（整理应用）需要 editor 及以上。

| 方法 | 路径 | 请求体 | 说明 |
|---|---|---|---|
| GET | `/api/ai/status` | — | `{configured, model, baseUrl}`（不暴露 Key） |
| POST | `/api/ai/summarize` | `{ "boardId": "...", "shareId": "可选" }` | 白板总结 |
| POST | `/api/ai/chat` | `{ "boardId", "message", "history": [{"role":"user\|assistant","content":"..."}], "shareId": "可选" }` | 结合白板上下文问答 |
| POST | `/api/ai/mindmap` | `{ "boardId", "topic", "shareId": "可选" }` | 生成思维导图节点 |
| POST | `/api/ai/generate` | `{ "boardId", "kind": "sticky\|flow\|plan\|structure", "prompt", "shareId": "可选" }` | 生成可编辑对象 |
| POST | `/api/ai/organize` | `{ "boardId", "shareId": "可选" }` | 生成整理方案（不修改白板） |
| POST | `/api/ai/organize/apply` | `{ "boardId", "plan": <organize 返回值>, "shareId": "可选" }` | 用户确认后应用整理 |

总结响应：

```json
{ "title": "白板主题", "keyPoints": ["..."], "conclusion": "...", "todos": ["..."], "objectCount": 12, "typeCounts": {"i-text": 5, "rect": 7} }
```

问答响应：`{ "reply": "..." }`

思维导图响应：`{ "topic": "...", "nodes": [ { "id": "n1", "text": "中心主题", "parentId": null }, { "id": "n2", "text": "分支", "parentId": "n1" } ] }`

内容生成响应：

```json
{ "title": "流程图", "objects": [
  { "kind": "shape", "text": "步骤一", "x": 80, "y": 100, "width": 160, "height": 70 },
  { "kind": "line", "fromIndex": 0, "toIndex": 1 },
  { "kind": "sticky", "text": "便签", "x": 300, "y": 100, "width": 180, "height": 100, "color": "#f1c40f" },
  { "kind": "text", "text": "说明", "x": 500, "y": 100 }
] }
```

整理方案响应：

```json
{ "groups": [ { "name": "学习", "objectIds": ["o1", "o2"], "targetLeft": 80, "targetTop": 80 } ], "note": "按主题分组", "boardId": "uuid" }
```

> `targetLeft/targetTop` 表示该分组**包围盒的左上角目标位置**（服务端按对象位置与尺寸估算包围盒后整体平移，组内相对布局不变）。

整理应用响应：`{ "moved": 2, "groups": 1, "note": "按主题分组" }`；应用后服务端会通过 WebSocket 广播 `{"type":"state","action":"reload"}`，客户端重新拉取画布。

## 5. 兼容旧接口

| 方法 | 路径 | 等价新接口 |
|---|---|---|
| GET | `/api/whiteboards` | GET `/api/boards` |
| GET | `/api/whiteboard?id=` | GET `/api/boards/{id}` |
| POST | `/api/whiteboard/new` | POST `/api/boards`（返回 `{success, boardId}`） |
| POST | `/api/whiteboard/save` | PUT `/api/boards/{id}/content`（兼容 body `{boardId,title,content}`） |
| DELETE | `/api/whiteboard/{boardId}` | DELETE `/api/boards/{id}` |
| GET | `/api/whiteboard/generate-share?boardId=` | POST `/api/boards/{id}/shares`（viewer 永久） |
| GET | `/api/whiteboard/get-by-share?shareId=` | GET `/api/share/{shareId}` |
| GET | `/api/test/database` | 公开健康检查，返回白板数量 |

旧接口同样走 JWT 鉴权与权限校验（`get-by-share` 公开）。

## 6. 状态码速查

| HTTP | 场景 |
|---|---|
| 200 | 成功（`code=0`） |
| 400 | 参数校验失败、格式错误、非法角色、无效整理方案 |
| 401 | 未登录、Token 失效、用户名或密码错误 |
| 403 | 权限不足（viewer 写操作、非 owner 管理操作） |
| 404 | 白板/分享/成员不存在，或无权访问 |
| 409 | 用户名已存在 |
| 429 | AI 调用过于频繁（每用户每分钟 30 次） |
| 502 | AI 服务调用失败/返回超时/输出不合法 |
| 503 | AI 未配置（缺少 `AI_API_KEY`） |
| 500 | 服务器内部错误 |
