# LaPlace List Server（纯 Rust 轻量无头服务端）

`laplace-server` 是 LaPlace List 的核心数据与同步服务端，采用纯 Rust 编写，零 Node.js/JVM 运行时依赖，内置 HTTP/1.1 API、RFC 6455 WebSocket 实时广播、SQLite WAL 存储、CalDAV 服务端、第三方节假日/ICS 自动订阅与 MCP 工具端点。

- 编译配置已启用 `opt-level = "z"`、`lto = true`、`codegen-units = 1`、`strip = true`，Release 单二进制体积仅数 MB，常驻内存个位数 MB。
- 本仓库仅分发源码，以下提供 **Debian 13 (Trixie, x86_64)** 环境下的完整**源码编译**与**生产部署**方案。

---

## 目录

1. [环境变量配置](#1-环境变量配置)
2. [方案一：Debian 13 (x86_64) 原生源码编译 + systemd 部署（推荐）](#2-方案一debian-13-x86_64-原生源码编译--systemd-部署推荐)
3. [方案二：HTTPS 反向代理配置（Caddy / Nginx）](#3-方案二https-反向代理配置caddy--nginx)
4. [方案三：Debian 13 (x86_64) Docker Compose 源码构建部署](#4-方案三debian-13-x86_64-docker-compose-源码构建部署)
5. [日常更新、备份与恢复](#5-日常更新备份与恢复)
6. [核心端点一览](#6-核心端点一览)
7. [常见问题排查](#7-常见问题排查)

---

## 1. 环境变量配置

服务端启动时会自动读取当前工作目录下的 `.env`（若系统已注入同名环境变量，则以系统环境变量优先）：

| 变量名 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `HOST` | `0.0.0.0` | 监听地址。若前置 Nginx/Caddy 反代，建议设为 `127.0.0.1` |
| `PORT` | `3721` | 监听端口 |
| `DATA_DIR` | `./data` | 数据目录（存放 `laplace-list.sqlite`、`laplace-list.sqlite-wal` 及 `uploads/`） |
| `LAPLACE_API_KEY` | 空（首次自动生成） | 主访问密钥（MasterKey）。留空时首次启动自动生成高强度随机密钥并打印到日志 |

---

## 2. 方案一：Debian 13 (x86_64) 原生源码编译 + systemd 部署（推荐）

### 2.1 安装系统编译与运行依赖

```bash
sudo apt update
sudo apt install -y \
  build-essential \
  pkg-config \
  libsqlite3-dev \
  libsqlite3-0 \
  sqlite3 \
  curl \
  git \
  ca-certificates
```

> 说明：`rusqlite` 链接系统 `libsqlite3`，编译期需要 `libsqlite3-dev` + `pkg-config`；运行期第三方节假日/ICS 订阅拉取依赖 `curl` 与 `ca-certificates`。

### 2.2 安装 Rust 工具链（x86_64-unknown-linux-gnu）

Debian 13 软件源自带的 `rustc` 版本可能滞后于 `Cargo.lock` 所需版本，推荐使用官方 `rustup` 安装最新稳定版：

```bash
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y
source "$HOME/.cargo/env"
rustc --version
cargo --version
```

### 2.3 拉取源码、运行测试并编译 Release 二进制

```bash
git clone https://github.com/LaPlaceMidori/LaPlace-List.git ~/src/LaPlace-List
cd ~/src/LaPlace-List/server

# 运行服务端全量单元测试（包含 SQLite WAL 并发、CalDAV、订阅、备份与 MCP 测试）
cargo test

# 编译优化后的 Release 单二进制（x86_64）
cargo build --release

# 查看编译产物
ls -lh target/release/laplace-server
```

### 2.4 创建专用运行用户、目录与密钥配置

```bash
# 创建无登录权限的系统用户
sudo useradd --system --home-dir /var/lib/laplace-list --shell /usr/sbin/nologin laplace

# 创建程序、配置与数据目录
sudo mkdir -p /opt/laplace-list/bin /etc/laplace-list /var/lib/laplace-list

# 安装可执行文件
sudo install -m 0755 target/release/laplace-server /opt/laplace-list/bin/laplace-server

# 生成强随机主密钥（请妥善保存输出内容，客户端连接时使用）
MASTER_KEY="lp_live_$(openssl rand -hex 24)"
echo "你的 MasterKey: $MASTER_KEY"

# 写入受保护的环境配置文件
sudo tee /etc/laplace-list/server.env > /dev/null <<EOF
HOST=127.0.0.1
PORT=3721
DATA_DIR=/var/lib/laplace-list
LAPLACE_API_KEY=${MASTER_KEY}
EOF

# 严格收紧权限
sudo chown -R laplace:laplace /var/lib/laplace-list
sudo chown root:laplace /etc/laplace-list/server.env
sudo chmod 0640 /etc/laplace-list/server.env
```

> 如果暂不使用反向代理、需要局域网直连，可将 `/etc/laplace-list/server.env` 中的 `HOST` 改为 `0.0.0.0`。

### 2.5 配置并启动 systemd 服务

```bash
sudo tee /etc/systemd/system/laplace-list.service > /dev/null <<'EOF'
[Unit]
Description=LaPlace List Headless Rust Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=laplace
Group=laplace
WorkingDirectory=/var/lib/laplace-list
EnvironmentFile=/etc/laplace-list/server.env
ExecStart=/opt/laplace-list/bin/laplace-server
Restart=on-failure
RestartSec=3

# 安全加固
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=/var/lib/laplace-list
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF

sudo systemctl daemon-reload
sudo systemctl enable --now laplace-list
```

### 2.6 验证服务状态

```bash
# 检查运行状态与启动日志
sudo systemctl status laplace-list --no-pager
sudo journalctl -u laplace-list -n 30 --no-pager

# 健康检查
curl -fsS http://127.0.0.1:3721/api/v1/health
echo ""
```

正常响应示例：`{"ok":true,"name":"LaPlace List Server",...}`。

---

## 3. 方案二：HTTPS 反向代理配置（Caddy / Nginx）

公网访问强烈建议通过 HTTPS 暴露，并确保正确转发 WebSocket（`/ws`）与 CalDAV（`/caldav/`）。

### 3.1 Caddy（自动签发 HTTPS 证书，最简配置）

```bash
sudo apt install -y caddy
```

编辑 `/etc/caddy/Caddyfile`：

```caddyfile
list.example.com {
    encode zstd gzip
    reverse_proxy 127.0.0.1:3721
}
```

重载生效：

```bash
sudo systemctl reload caddy
```

> Caddy 原生自动透传 WebSocket Upgrade、CalDAV 方法（`PROPFIND` / `REPORT` / `PUT` / `DELETE`）及 JSON-RPC `/mcp`。

### 3.2 Nginx + Certbot

```bash
sudo apt install -y nginx certbot python3-certbot-nginx
```

新建 `/etc/nginx/sites-available/laplace-list.conf`：

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}

server {
    listen 80;
    server_name list.example.com;

    # 允许上传较大的工作区备份 JSON
    client_max_body_size 50m;

    # Apple Calendar 等客户端 CalDAV 自动发现
    location = /.well-known/caldav {
        return 301 /caldav/;
    }

    # WebSocket 实时同步通道
    location = /ws {
        proxy_pass http://127.0.0.1:3721;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $connection_upgrade;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 3600s;
        proxy_send_timeout 3600s;
    }

    # REST API / MCP / CalDAV / ICS
    location / {
        proxy_pass http://127.0.0.1:3721;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 120s;
    }
}
```

启用站点并申请 HTTPS 证书：

```bash
sudo ln -sf /etc/nginx/sites-available/laplace-list.conf /etc/nginx/sites-enabled/laplace-list.conf
sudo nginx -t
sudo systemctl reload nginx
sudo certbot --nginx -d list.example.com
```

### 防火墙建议（UFW）

```bash
sudo apt install -y ufw
sudo ufw allow OpenSSH
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
# 若已配置反向代理，无需对外开放 3721 端口
sudo ufw enable
```

---

## 4. 方案三：Debian 13 (x86_64) Docker Compose 源码构建部署

### 4.1 安装 Docker 与 Compose 插件

```bash
sudo apt update
sudo apt install -y ca-certificates curl gnupg git
sudo install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/debian/gpg | sudo gpg --dearmor -o /etc/apt/keyrings/docker.gpg
sudo chmod a+r /etc/apt/keyrings/docker.gpg

echo \
  "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/debian \
  $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | \
  sudo tee /etc/apt/sources.list.d/docker.list > /dev/null

sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
sudo systemctl enable --now docker
```

### 4.2 拉取源码并构建启动

```bash
git clone https://github.com/LaPlaceMidori/LaPlace-List.git /opt/laplace-list-repo
cd /opt/laplace-list-repo

# 生成主密钥写入根目录 .env（供 docker-compose.yml 读取）
echo "LAPLACE_API_KEY=lp_live_$(openssl rand -hex 24)" > .env
chmod 600 .env
cat .env

# 仅本机反代可先将 docker-compose.yml 的端口映射改为 "127.0.0.1:3721:3721"
docker compose up -d --build

# 查看日志与健康检查
docker compose logs -f --tail 50
curl -fsS http://127.0.0.1:3721/api/v1/health
```

> 数据持久化在宿主机的 `./server-data/` 目录中（映射到容器 `/data`），升级镜像不会丢失数据。

---

## 5. 日常更新、备份与恢复

### 5.1 源码升级（systemd 方式）

```bash
cd ~/src/LaPlace-List
git pull
cd server
cargo test
cargo build --release
sudo systemctl stop laplace-list
sudo install -m 0755 target/release/laplace-server /opt/laplace-list/bin/laplace-server
sudo systemctl start laplace-list
sudo systemctl status laplace-list --no-pager
```

### 5.2 源码升级（Docker Compose 方式）

```bash
cd /opt/laplace-list-repo
git pull
docker compose up -d --build
```

### 5.3 数据库热备份

推荐直接通过客户端「设置 → 服务器与备份 → 导出备份」导出标准 JSON，或在服务器上使用 SQLite 在线一致性热备（切勿在运行中直接 `cp` 忽略 `-wal` 文件）：

```bash
BACKUP_DIR="/var/backups/laplace-list"
sudo mkdir -p "$BACKUP_DIR"
sudo sqlite3 /var/lib/laplace-list/laplace-list.sqlite ".backup '${BACKUP_DIR}/laplace-$(date +%F-%H%M).sqlite'"
```

---

## 6. 核心端点一览

除 `/api/v1/health` 外，其余接口均支持通过 `Authorization: Bearer <API_KEY>` 或 `X-API-Key: <API_KEY>` 鉴权：

| 路径 | 方法 / 协议 | 用途 |
| :--- | :--- | :--- |
| `/api/v1/health` | `GET` | 节点健康检查（无需鉴权） |
| `/api/v1/bootstrap` | `GET` | 全量工作区快照（含 `calendars.calendar_type`） |
| `/api/v1/calendars` | `POST` / `PATCH /:id` / `DELETE /:id` | 日历本管理（支持 `calendar_type`: `normal` / `holiday` / `special`） |
| `/api/v1/calendar-events` | `POST` / `PATCH /:id` / `DELETE /:id` | 日程 CRUD |
| `/api/v1/calendar-subscriptions` | `POST` / `POST /:id/sync` / `DELETE /:id` | 国家节假日预设与第三方 `.ics` 订阅 |
| `/api/v1/tasks` | `POST` / `PATCH /:id` / `DELETE /:id` | 任务与清单管理 |
| `/api/v1/backup/export` / `import` | `GET` / `POST` | 全量 JSON 备份导出与导入 |
| `/ws` | `GET` (WebSocket) | 实时增量同步事件推送 |
| `/mcp` | `POST` (JSON-RPC 2.0) | 服务端内置 MCP 工具集（供客户端 AI 静默调用） |
| `/caldav/` | WebDAV / CalDAV | 标准 CalDAV 双向同步（Basic Auth 密码填入 API Key） |

---

## 7. 常见问题排查

- **编译报错找不到 `sqlite3.h` 或 `libsqlite3`**：确认已执行 `sudo apt install -y build-essential pkg-config libsqlite3-dev`。
- **节假日订阅同步失败**：确认服务器安装了 `curl` 与 `ca-certificates`，且服务器能够访问外网 HTTPS 订阅源。
- **WebSocket 频繁重连**：检查 Nginx 反代是否包含 `proxy_http_version 1.1`、`Upgrade`、`Connection` 头以及较长的 `proxy_read_timeout`。
- **忘记首次自动生成的 MasterKey**：通过 `sudo journalctl -u laplace-list | grep -i key` 查看首次启动日志，或在 `/etc/laplace-list/server.env` 中显式设置新的 `LAPLACE_API_KEY` 后重启服务。
