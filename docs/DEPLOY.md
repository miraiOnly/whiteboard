# 部署指南

## 0. 环境变量一览

| 变量 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `DB_URL` | 否 | `jdbc:mysql://localhost:3306/whiteboard_db?...` | JDBC 地址（Compose 中已注入 `mysql:3306`） |
| `DB_USERNAME` | 否 | `root` | 数据库用户（Compose：`whiteboard`） |
| `DB_PASSWORD` | 是 | 空 | 数据库密码 |
| `JWT_SECRET` | 生产必填 | 空（未配置时启动生成随机密钥并告警） | JWT 签名密钥，建议 ≥48 字节随机串 |
| `JWT_EXPIRE_DAYS` | 否 | `7` | Token 有效期（天） |
| `AI_API_KEY` | AI 功能必填 | 空 | 大模型 API Key |
| `AI_BASE_URL` | 否 | `https://api.deepseek.com` | OpenAI 兼容接口地址 |
| `AI_MODEL` | 否 | `deepseek-chat` | 模型名 |
| `AI_TIMEOUT_SECONDS` | 否 | `120` | AI 请求超时（秒） |
| `SERVER_PORT` | 否 | `8080` | 后端端口 |
| `WEB_PORT`（Compose） | 否 | `80` | 对外 Web 端口 |
| `MYSQL_ROOT_PASSWORD`（Compose） | 是 | 示例值 | MySQL root 密码 |

> 本地开发可以不用环境变量，而是在 `backend/src/main/resources/application-local.properties` 中写本地数据库密码（该文件已被 gitignore）。

## 1. 本地开发部署

```bash
# 1) 数据库（如本机已装 MySQL）
mysql -uroot -p < db/init.sql

# 2) 后端
cd backend
# 方式 A：使用 local profile（需 application-local.properties）
./mvnw -Dspring-boot.run.profiles=local spring-boot:run
# 方式 B：环境变量
#   export DB_PASSWORD=xxx JWT_SECRET=xxx AI_API_KEY=xxx
./mvnw spring-boot:run

# 3) 前端
cd ../frontend
npm install
npm run dev            # http://localhost:5173
```

生产构建：`npm run build` 生成 `frontend/dist/`，可由任意静态服务器托管，并把 `/api`、`/ws` 反向代理到后端（`frontend/nginx.conf` 即示例）。

## 2. Docker Compose 部署（推荐）

### 2.1 前提

- Docker Engine 24+ 与 Docker Compose v2
- 服务器建议 2C4G 以上（AI 请求在外部，本系统较轻）

### 2.2 步骤

```bash
git clone <your-repo-url> whiteboard && cd whiteboard
cp .env.example .env
# 编辑 .env：MYSQL_ROOT_PASSWORD / DB_PASSWORD / JWT_SECRET / AI_API_KEY
docker compose up -d --build
docker compose ps
docker compose logs -f backend
```

访问 `http://<服务器IP>`（或 `WEB_PORT` 指定端口）。

### 2.3 架构与健康检查

- `mysql`：数据卷 `mysql-data`，首次启动自动执行 `db/init.sql`，健康检查 `mysqladmin ping`
- `backend`：多阶段构建（JDK 25 构建 → JRE 25 运行），非 root 用户运行，健康检查 `GET /api/test/database`，`depends_on: mysql(healthy)`
- `frontend`：Node 构建 → Nginx，托管静态资源并反向代理 `/api`（超时 180s）与 `/ws`（`Upgrade/Connection` 头，超时 3600s）
- 数据库不对外暴露端口，仅 Compose 内网访问

### 2.4 常用运维

```bash
# 查看状态
docker compose ps
# 更新代码后重建
git pull && docker compose up -d --build
# 查看日志
docker compose logs -f backend
# 停止（保留数据）
docker compose down
# 停止并删除数据卷（会清空数据库！）
docker compose down -v
```

### 2.5 数据库备份与恢复

```bash
# 备份（宿主机 cron，每天 3 点）
docker compose exec -T mysql mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction whiteboard_db | gzip > backup-$(date +%F).sql.gz

# 恢复
gunzip < backup-2026-12-29.sql.gz | docker compose exec -T mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" whiteboard_db
```

建议 cron 示例（`crontab -e`）：

```
0 3 * * * cd /opt/whiteboard && docker compose exec -T mysql mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction whiteboard_db | gzip > /opt/backup/whiteboard-$(date +\%F).sql.gz
```

## 3. 公网部署（云服务器 + 域名 + HTTPS）

> 当前项目**尚未执行**公网部署（缺少服务器/域名），以下为可执行步骤；完成后可删除本节提示。

### 3.1 资源准备

- 1 台云服务器（Ubuntu 22.04/24.04，2C4G 足够），安全组开放 80/443（不要开放 3306/8080 到公网）
- 1 个域名，DNS A 记录指向服务器公网 IP（如 `whiteboard.example.com`）
- 可选：ICP 备案（中国内地服务器必需）

### 3.2 安装 Docker

```bash
curl -fsSL https://get.docker.com | sh
sudo usermod -aG docker $USER && newgrp docker
```

### 3.3 部署应用

```bash
sudo mkdir -p /opt/whiteboard && cd /opt/whiteboard
git clone <repo> .
cp .env.example .env
# 修改非常量密码 / JWT_SECRET / AI_API_KEY，并把 WEB_PORT 设为 127.0.0.1 绑定见下
```

若由宿主机 Nginx 终结 HTTPS，可将 Compose 前端端口只绑本机：

```yaml
# docker-compose.override.yml
services:
  frontend:
    ports:
      - "127.0.0.1:8080:80"
```

然后：

```bash
docker compose -f docker-compose.yml -f docker-compose.override.yml up -d --build
```

### 3.4 宿主机 Nginx + HTTPS（Let's Encrypt）

```nginx
# /etc/nginx/sites-available/whiteboard
server {
    listen 80;
    server_name whiteboard.example.com;
    location / { return 301 https://$host$request_uri; }
}
server {
    listen 443 ssl http2;
    server_name whiteboard.example.com;

    ssl_certificate     /etc/letsencrypt/live/whiteboard.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/whiteboard.example.com/privkey.pem;

    client_max_body_size 20m;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 180s;
    }
}
```

```bash
sudo apt install -y nginx certbot python3-certbot-nginx
sudo ln -s /etc/nginx/sites-available/whiteboard /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
sudo certbot --nginx -d whiteboard.example.com
```

> 如果容器内 Nginx 监听 80 即可满足纯 HTTP 展示，则可以省略宿主机 Nginx，直接把 `WEB_PORT=80` 暴露；但 HTTPS 需要域名证书，推荐上面的宿主机 Nginx 方案。

### 3.5 上线检查清单

- [ ] `https://域名` 打开登录页
- [ ] 注册、登录成功，刷新后登录态保持
- [ ] 创建白板、绘图、自动保存、刷新恢复
- [ ] 分享链接可访问，只读用户不能编辑
- [ ] 两个浏览器（不同账号）实时同步、在线成员显示
- [ ] `wss://域名/ws?token=...` 连接成功（浏览器 DevTools → Network → WS）
- [ ] AI 面板调用成功（已配置 `AI_API_KEY`）
- [ ] 重启 `docker compose restart` 后数据仍在
- [ ] 备份任务已配置

### 3.6 常见问题排查

| 现象 | 排查 |
|---|---|
| 前端 502 | `docker compose ps` 看 backend 是否 healthy；`docker compose logs backend` |
| 登录 401 | 是否设置了 `JWT_SECRET` 且重启过后端；Token 是否 localStorage 中存在 |
| WebSocket 连不上 | Nginx 是否配置 `Upgrade`/`Connection`；HTTPS 下必须 `wss://`（前端自动按协议选择） |
| AI 返回 503 | 后端未配置 `AI_API_KEY` 或容器未重启 |
| AI 返回 502 | 查看后端日志中的模型 HTTP 状态（401=Key 错误，429=限流，超时=网络） |
| 数据库连接失败 | `.env` 的 `DB_PASSWORD` 与 MySQL 容器一致；首次启动等待 healthcheck |
| 中文乱码 | 确认使用 `utf8mb4`（init.sql / Compose 已设置） |
| 修改 .env 不生效 | `docker compose up -d` 会重建变更容器；确认没有旧容器残留 |

## 4. 非 Docker 手动部署（可选）

1. 服务器安装 JDK 25、MySQL 8、Nginx、Node 20+
2. 执行 `db/init.sql`
3. 后端：`./mvnw -q -DskipTests package`，以环境变量运行 `java -jar target/whiteboard-backend-1.0.0.jar`（建议 systemd 托管）
4. 前端：`npm ci && npm run build`，把 `dist/` 交给 Nginx
5. Nginx 参照 `frontend/nginx.conf`，把 `proxy_pass http://backend:8080` 改为 `http://127.0.0.1:8080`
6. 配置 TLS（certbot）

## 5. 交付状态说明

- ✅ 本地开发环境已实际验证（Java 25 + MySQL 8 + Node 24）
- ⚠️ 本机未安装 Docker，`docker compose up --build` **未在本机执行验证**；文件按上述标准结构编写
- ⚠️ 公网部署需要你提供云服务器与域名，尚未执行
