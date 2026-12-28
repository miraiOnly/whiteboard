# 项目审计报告（2026-12-29）

审计对象：`miraiOnly/whiteboard`（原 Node.js 在线白板）+ `Desktop\whiteboard-java-backend`（Java 迁移进行中的后端）。

## 一、总体结论

| 模块 | 当前状态 | 已验证功能 | 缺失功能 | 下一步 |
|---|---|---|---|---|
| 原前端（Vue3+Fabric6） | 已实现且可运行（原 Node 后端验证过） | 画笔/橡皮/文本/矩形/圆/线段、样式、撤销重做、缩放平移、存档管理、分享链接、离线缓存 | 登录/注册、路由守卫、个人白板、协作编辑、AI 面板、权限 UI | 保留画布逻辑，重构为多页面 + 接入新后端 |
| Java 后端基础 | 已实现 | Spring Boot 4.1.2 启动、MyBatis 连接 MySQL、JSON TypeHandler（Jackson 3 / tools.jackson） | Service 分层、统一响应/异常、校验、事务、日志 | 重构 + 扩展 |
| HTTP 接口（旧 7 个） | 已实现，部分验证 | 列表/查询/新建/保存/分享生成/按分享查询；数据可持久化、重启不丢 | 删除接口未验证；无鉴权；无统一格式；错误处理粗糙 | 全部纳入新 Controller，保留旧路径兼容 |
| WebSocket | 未实现（Java 侧） | — | Spring WebSocket 服务端、房间、事件广播、在线成员、权限、重连 | 从零实现 `/ws` |
| 数据库 | 已建库 `whiteboard_db` | `whiteboards`、`whiteboard_shares`（外键级联删除） | users / whiteboard_members / shares 权限与有效期字段 | init.sql 迁移脚本升级 |
| 用户系统 | 未实现 | — | 注册/登录/BCrypt/JWT/Security | 新开发 |
| 权限系统 | 未实现 | — | owner/editor/viewer、成员管理、越权防护 | 新开发 |
| AI 模块 | 未实现 | — | 总结/问答/思维导图/生成/整理（预览+应用）、可配置模型、限流校验 | 新开发 |
| 测试 | 仅 contextLoads | — | 单元/集成测试 | 新开发 |
| Docker/部署 | 未实现 | — | Dockerfile、Compose、Nginx、HTTPS 说明 | 新开发 |
| 文档 | 原 README（GBK 乱码） | — | 全量文档 | 新开发 |

## 二、环境事实

- Java 25.0.5 LTS（JAVA_HOME 可用）；Maven 不在 PATH，用仓库内 `mvnw.cmd`（Maven 3.10.0）。
- Node v24.11.1 / npm 11.6.2。
- MySQL 8.0 服务运行中（root/本地密码存在于旧 application.properties）。
- 旧后端依赖 express/ws/uuid，数据存在 `whiteboards.json` 文件（内存+文件，无用户概念）。

## 三、原前端 API/WS 依赖清单（迁移对照）

| 原调用 | 方法 | 新后端路由 |
|---|---|---|
| `/api/whiteboards` | GET | `/api/boards`（需登录，仅本人/成员白板） |
| `/api/whiteboard?id=` | GET | `/api/boards/{id}` |
| `/api/whiteboard/new` | POST | `/api/boards` |
| `/api/whiteboard/save` | POST | `PUT /api/boards/{id}/content` |
| `/api/whiteboard/{boardId}` | DELETE | `DELETE /api/boards/{boardId}` |
| `/api/whiteboard/generate-share?boardId=` | GET | `POST /api/boards/{id}/shares` |
| `/api/whiteboard/get-by-share?shareId=` | GET | `GET /api/share/{shareId}`（公开） |
| `ws://host:3000` + `{type:'bind',shareId}` | WS | `ws://host:8080/ws`，协议见 docs/WEBSOCKET.md |

旧路径 `/api/whiteboard*` 在新后端保留为兼容层（同样走鉴权与新逻辑）。

## 四、已知问题（原代码）

1. 旧 `Whiteboard.createdAt` 用 `LocalDateTime.toString()` 写入 DATETIME，格式 `2026-12-29T06:27:22` 可被 MySQL 解析，但新实现统一用 DB 默认 `CURRENT_TIMESTAMP`。
2. 旧 Controller 直接暴露实体、无统一响应、无参数校验、无鉴权。
3. `application.properties` 里存在真实数据库密码 → 必须移出 Git（改为环境变量 + gitignore 的 local 配置）。
4. 原前端 `ws://localhost:3000` 硬编码、只读分享页、`alert()` 交互、无登录。
5. 原仓库把 `node_modules` 提交进了 Git，已在本仓库清除（历史中仍存在，后续可做历史瘦身）。
6. 原 `get-by-share` 返回 `{title, content}`；新 ShareView 需要额外 `boardId/role`，由新接口提供。
