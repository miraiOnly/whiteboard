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
{
  "groups": [ { "name": "学习", "objectIds": ["o1", "o2"], "targetLeft": 80, "targetTop": 80 } ],
  "relations": [ { "fromId": "o1", "toId": "o2", "label": "包含" } ],
  "note": "按主题分组",
  "boardId": "uuid"
}
```

> - `groups[].targetLeft/targetTop` 是 AI 给出的**摆放起点提示**；应用时服务端会把组内对象按网格重排（自适应列数、列宽/行高布局），生成分组框与分组标题，并自动避让与已放置分组及未分组对象的重叠（必要时下移或换列）。
> - `relations` 是对象间逻辑关系（可为空数组，最多 20 条）；应用时为每条关系生成 1 个箭头 + 至少 1 段连线（直线会穿过其他对象时自动改为上方/下方折线，可能拆成多段 `ai-org-line-*`）+ 可选关系标签（白底、自动避让对象/分组标题/已放置标签；相同标签文字只显示一次，无空位时隐藏标签）。
> - 分组标题：分组框宽度至少容纳标题；若组名与组内对象文字相同则不生成标题（避免重复）。
> - 层次：分组框 → 关系连线/箭头 → 原始对象 → 分组标题/关系标签（线不压在文字上）。
> - 生成的标注对象 id 均以 `ai-org-` 开头（`ai-org-frame-*`、`ai-org-label-*`、`ai-org-line-*`、`ai-org-arrow-*`、`ai-org-rel-label-*`），再次应用会自动替换旧标注；这些标注不会进入下一次 AI 上下文。未分组对象保持原位。
> - 前端在加载/同步/生成后自动适配视图（只放大、按可见区域计算，最多 2.5×）。

整理应用响应：

```json
{ "moved": 2, "groups": 1, "relations": 1, "annotations": 5, "note": "按主题分组" }
```

`moved` 原对象移动数、`groups` 分组数、`relations` 生成的关系数（= 箭头数）、`annotations` 生成的标注对象总数（分组框 + 标题 + 连线段 + 箭头 + 关系标签；绕障时连线可能拆成多段，故 annotations 会更大）。应用后服务端会通过 WebSocket 广播 `{"type":"state","action":"reload"}`，客户端重新拉取画布。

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
