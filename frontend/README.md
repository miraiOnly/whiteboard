# 前端（Vue 3 + Fabric.js）

详细说明见仓库根目录 [README.md](../README.md)。本目录仅记录前端自身的启动与脚本。

## 启动

```bash
npm install
npm run dev        # http://localhost:5173，/api 与 /ws 代理到 http://localhost:8080
```

## 脚本

| 命令 | 说明 |
|---|---|
| `npm run dev` | 开发服务器（Vite 7） |
| `npm run build` | 生产构建到 `dist/` |
| `npm run preview` | 预览生产构建（不含代理，需自行配置反代） |
| `npm run test:e2e` | 浏览器 E2E（需要后端已启动 + `npm run dev` 已运行，使用系统 Edge） |

## 环境变量

- `VITE_WS_BASE`（可选）：WebSocket 地址前缀，默认使用当前站点 `ws(s)://<host>`（经由 Vite/Nginx 代理到后端）。
- API 请求固定走同源 `/api`（由 Vite/Nginx 反向代理）。

## 目录

```
src/
├── api/            http.js（请求封装）/ ws.js（协作客户端）
├── components/     AIPanel / ShareDialog / MembersDialog / Toast
├── composables/    useEditorCanvas（画布核心）/ useToast
├── router/         路由与登录守卫
├── stores/         auth.js（登录态）
├── views/          LoginView / RegisterView / HomeView / EditorView / ShareView
├── main.js         应用入口（401 全局跳转）
├── Main.vue        路由出口 + Toast
└── style.css       全局样式
e2e/browser-test.mjs   Playwright(Edge) 端到端测试
nginx.conf          生产 Nginx 配置（静态资源 + /api + /ws 反代）
Dockerfile          多阶段构建 → Nginx 运行
```
