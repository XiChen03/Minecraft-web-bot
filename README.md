# 星玥未眠 — Xingyue Bot

> 版本 1.4.10 | Forge 1.20.1 / NeoForge 1.21.1 / 独立运行 | 作者：曦辰

---

## 📋 目录

- [功能概览](#功能概览)
- [快速开始](#快速开始)
- [Web 管理面板](#web-管理面板)
- [皮肤站](#皮肤站)
- [图床](#图床)
- [文件库](#文件库)
- [博客与社区](#博客与社区)
- [QQ 指令列表](#qq-指令列表)
- [游戏内指令](#游戏内指令)
- [配置说明](#配置说明)
- [连接模式](#连接模式)
- [Cloudflare Tunnel 内网穿透](#cloudflare-tunnel-内网穿透)
- [强制绑定系统](#强制绑定系统)
- [技术栈](#技术栈)
- [构建](#构建)
- [许可](#许可)

---

## 功能概览

| 功能 | 说明 |
|------|------|
| 💬 QQ↔MC 消息互通 | 双向实时转发，支持自定义格式 |
| 🤖 AI 对话 | 多 API 提供商，联网搜索，@触发或前缀触发 |
| 🌐 Web 管理面板 | 内置 HTTP 服务器，可视化配置管理 |
| ⛏️ 游戏内指令 | /xingyue bind / confirm / unbind / info |
| 🔐 QQ-MC 绑定 | 双向绑定流程，验证码确认 |
| 🎁 每日签到 | 可配置金币范围，支持 SellBox 经济模组 |
| 📊 服务器状态查询 | /motd / 查服，Minecraft 协议直连查询 |
| 🔄 双连接模式 | QQ 官方 API / NapCatQQ (OneBot V11) |
| 🔓 内网穿透 | Cloudflare Tunnel 集成，Web 面板一键管理 |
| ⛓️ 强制绑定 | 玩家未绑定QQ时限制游戏操作 |
| 👍 QQ 点赞 | /赞我 每日 10 次点赞 |
| 👢 群踢人 | NapCat 模式 /kick QQ号 |
| 🎨 皮肤站 | 角色管理 3D 预览、皮肤/披风上传、收藏夹、皮肤库、CSL/Yggdrasil 兼容 |
| 🖼️ 图床 | 图片上传、多格式直链、TG 云存储、相册管理 |
| 📁 文件库 | 文件上传/分享/下载、权限控制 |
| ✍️ 博客 | 文章、分类、标签、评论、搜索、归档 |
| 👥 社区 | 发现、关注、私信、通知、个人主页 |

---

## 快速开始

### 运行形态

项目同时提供三种构建产物，按需选择：

| 形态 | 产物 | 适用场景 | Java |
|------|------|----------|------|
| 独立运行 | `xingyuebot-1.4.10.jar` | 任意机器单独跑 Web 面板（`java -jar xingyuebot-1.4.10.jar --port 8080`） | 17+ |
| Forge | `xingyuebot-1.4.10-forge-1.20.1.jar` | Minecraft Forge 1.20.1 服务端 | 17 |
| NeoForge | `xingyuebot-1.4.10-neoforge-1.21.1.jar` | Minecraft NeoForge 1.21.1 服务端 | 21 |

### 安装（Forge / NeoForge）

1. 服务端需为 **Forge 1.20.1**（推荐 47.4.20+）或 **NeoForge 1.21.1**
2. 将对应 jar 放入 `mods/` 目录
3. 启动服务器，模组自动生成配置文件
4. 访问 `http://你的服务器IP:8080` 进入 Web 管理面板
5. 默认管理员账号：`admin` / `admin`（登录后请立即修改密码）

### 安装（独立运行）

1. 把 `xingyuebot-1.4.10.jar` 放到任意目录
2. 执行 `java -jar xingyuebot-1.4.10.jar --port 8080`
3. 首次启动会在当前目录生成 `config/xingyuebot/`、`mcskin/` 等数据目录
4. 浏览器访问 `http://localhost:8080`

### 连接机器人

#### 方式一：QQ 官方 API
1. 登录 [QQ 开放平台](https://q.qq.com/) 创建机器人应用
2. 获取 AppID、AppSecret / Token
3. Web 面板 → 控制台 → 选择「QQ 官方 API」→ 填写参数 → 连接
4. 在 QQ 群管理中添加机器人，开启「获取群内全部消息」权限

#### 方式二：自部署 Bot（推荐）
1. 在服务器上部署 [SnowLuma](https://snowluma.github.io/) 或 [NapCatQQ](https://napneko.github.io/guide/start-install)
2. 配置 WebSocket 服务端（端口 3001）+ HTTP 服务（端口 3000）
3. 设置 token，配置监听地址为 `0.0.0.0`
4. Web 面板 → 控制台 → 选择「自部署Bot」→ 填写地址和 token → 连接

---

## Web 管理面板

### 标签页说明

| 标签页 | 功能 |
|--------|------|
| **控制台** | QQ 机器人连接配置、群组管理、管理员设置、消息格式、绑定管理、消息测试 |
| **AI设置** | AI 对话配置（API Key、模型、前缀、联网搜索、对话预览） |
| **更多功能** | 每日签到、查服设置、踢人开关、点赞开关、强制绑定开关 |
| **实时消息** | QQ↔MC 消息日志，支持搜索和过滤 |
| **主页布局设置** | 首页落地页内容编辑、特色卡片、背景、按钮样式、文字颜色、favicon |
| **悬浮按钮设置** | 右下角按钮名称/显示开关/悬停提示/透明度/快捷链接 |
| **用户配置** | Web 后台用户管理、角色权限、SMTP 邮箱设置 |
| **储存渠道配置** | Telegram 云存储参数（供图床、文件库、皮肤站使用） |

### 控制台

**QQ Bot 连接：**
- 选择连接方式（QQ 官方 API / NapCatQQ）
- QQ 官方 API：填写 AppID + Token / AppSecret
- NapCatQQ：填写 WebSocket 地址 + HTTP 地址 + Token
- 连接成功状态变为绿色

**QQ 群管理：**
- 绑定需要互通的 QQ 群
- NapCat 模式下群 ID 为 QQ 群号
- QQ 官方 API 模式下为 openID
- 未绑定的群不会收到机器人回复

**QQ 管理员：**
- 添加后可执行后台指令（`/cmd`、`/kick` 等）
- NapCat 模式添加 QQ 号
- QQ 官方添加 member_openid

**QQ-MC 绑定管理：**
- 查看和管理 QQ 号与游戏 ID 的绑定关系
- 支持解绑操作

### AI 设置

- **接口提供商**：支持硅基流动、DeepSeek、OpenAI 等
- **AI 触发前缀**：默认 `#`，如 `#你好`
- **@触发**：@机器人 也可触发 AI 对话
- **联网搜索**：自动获取互联网信息辅助回答
- **对话预览**：在面板内测试 AI 对话效果
- **当前北京时间**：AI 上下文包含北京时间信息

### 更多功能

| 功能 | 配置 | 说明 |
|------|------|------|
| 每日签到 | 签到开关、金币范围、周期 | /sign 或 /签到 |
| 查服 | 查服开关、默认地址 | /motd 或 /查服 |
| 踢人 | 踢人开关 | /kick QQ号 或 /踢 QQ号（NapCat 模式） |
| 点赞 | 点赞开关 | /赞我 每日限一次 |
| 强制绑定 | 强制绑定开关 | 玩家需绑定QQ后才能正常游戏 |

---

## 皮肤站

访问路径：`/mcskin`，管理入口：右上角 ⚙️（需 admin / skinadmin 角色）

### 页面标签

| 标签 | 功能 |
|------|------|
| **角色管理** | 绑定角色、设置皮肤/披风，内置 3D 模型预览（旋转、行走/待机动画） |
| **我的上传** | 皮肤、披风上传与管理（64×32 / 64×64，2:1 披风），支持公开/私有 |
| **收藏夹** | 从皮肤库收藏纹理，快速分配给角色 |
| **皮肤库** | 浏览所有公开纹理，支持搜索、类型筛选、收藏；每页数量按窗口列数自动铺满网格 |
| **接入指南** | CSL CustomSkinAPI / Yggdrasil 第三方登录配置说明 |

### 预览缩略图（列表卡片）

- 列表卡片不再使用像素拼图，而是用页面内置的 **skinview3d 真实 3D 模型**截取「正面 + 背面」两张图，自动裁剪透明边后合成
- 皮肤、披风都支持缓存；渲染失败会退避无限重试，不会用默认皮肤冒充
- 渲染结果回传服务器缓存（按内容 SHA-256 哈希寻址），之后的访客直接读缓存，秒开
- 缓存目录：`mcskin/thumbs/<渲染版本>.<缓存代次>/<hash>.png`
- 浏览器侧使用 `Cache-Control: immutable`；失效通过「缓存代次」控制，不依赖过期时间

### 皮肤站设置（`/mcskin-settings`）

| 设置项 | 说明 |
|--------|------|
| 外观设置 | 主页皮肤站按钮名称、左上角 Logo、浏览器标签标题 |
| 登录 Token 有效期 | Yggdrasil 第三方登录 Token 持续天数（7/30/90/365/永久） |
| 预览缩略图缓存 | 查看缓存文件数与体积、手动设置缓存版本号、一键清空缓存（自动 +1 版本号，让所有浏览器立即拉新图） |

---

## 图床

访问路径：`/image-hosting`，设置：`/image-host-settings`

| 功能 | 说明 |
|------|------|
| 图片上传 | 拖拽/粘贴/选择文件，支持常见图片格式 |
| 直链管理 | 复制链接，弹窗提供「原始链接 / 带后缀直链（.png/.jpg 等）」两种 |
| TG 云存储 | 图片存入 Telegram 云存储，下载 302 跳转到 Worker 直链，几乎不占服务器带宽 |
| 相册/删除 | 按用户管理自己的图片，可删除 |

---

## 文件库

访问路径：`/files`（分享页 `/s/<分享ID>`），设置：`/file-library-settings`

- 文件上传、目录管理、批量操作
- 生成分享链接（可设提取码/有效期）
- 下载支持鉴权与 `?t=` 临时 token（供 `<a>` 直接下载）
- 文件同样可走 TG 云存储，减轻服务器磁盘与带宽压力

---

## 博客与社区

| 模块 | 路径 | 功能 |
|------|------|------|
| 博客 | `/blog` | 文章发布/编辑、分类、标签、评论、搜索、归档、草稿 |
| 博客设置 | `/blog-settings` | 站点信息、评论开关、审核策略等 |
| 个人中心 | `/profile` | 资料修改、头像、密码、账号安全 |
| 用户主页 | `/user?username=<name>` | 展示该用户的文章、图片等公开内容 |
| 发现 | `/discover` | 发现文章与用户 |
| 关注 | `/follow` | 关注/粉丝列表 |
| 消息 | `/messages` | 私信会话、通知（评论/关注等） |

---

## QQ 指令列表

带 `[参数]` 为可选参数，管理员指令红色标记。

### 玩家指令

| 英文 | 中文 | 功能 |
|------|------|------|
| `/help` | `/帮助` | 显示帮助 |
| `/list` | `/在线` | 在线玩家 |
| `/status` | `/状态` | 服务器状态 |
| `/sign` | `/签到` | 每日签到 |
| `/signinfo` | `/签到信息` | 签到状态 |
| `/motd [ip]` | `/查服 [ip]` | 查询服务器 |
| `/whois [id]` | `/查询 [id]` | 查询绑定 |
| `/me` | `/我的信息` | 我的绑定信息 |
| `/bind [id]` | `/绑定 [id]` | 绑定游戏ID |
| `/unbind` | `/解绑` | 解绑QQ |
| `/confirm [验证码]` | `/确认 [验证码]` | 确认绑定 |

### 管理员指令（NapCat 模式）

| 英文 | 中文 | 功能 |
|------|------|------|
| `/say [消息]` | `/说 [消息]` | 发送公告 |
| `/cmd [指令]` | `/指令 [指令]` | 执行后台指令 |
| `/kick [QQ号]` | `/踢 [QQ号]` | 踢出群成员 |
| `/givecoins [id] [数量]` | `/给钱 [id] [数量]` | 给予金币 |
| `/takecoins [id] [数量]` | `/扣钱 [id] [数量]` | 扣除金币 |

### 特殊指令

| 指令 | 功能 |
|------|------|
| `/赞我` | QQ 点赞 10 次（NapCat 模式） |
| `#消息` | 触发 AI 对话（前缀可配置） |

---

## 游戏内指令

| 指令 | 功能 |
|------|------|
| `/xingyue bind <QQ号>` | 发起绑定 |
| `/xingyue confirm <验证码>` | 确认绑定 |
| `/xingyue unbind` | 解绑 |
| `/xingyue info` | 查看绑定信息 |

---

## 配置说明

配置文件位于 `config/xingyuebot/config.json`，所有配置均可通过 Web 面板修改。

### 主要配置分类

| 分类 | 配置项 |
|------|--------|
| QQ 机器人 | AppID, Token, AppSecret, 群 ID, 连接模式 |
| 消息格式 | MC→QQ 格式, QQ→MC 格式, 指令前缀 |
| 通知 | 玩家加入/离开/死亡通知；**游戏内**与 **QQ** 两套独立文案模板（占位符 `{player}` `{event}` `{message}` `{server}`） |
| AI | API 地址, 模型, Key, 系统提示词, 温度, 前缀, 联网搜索, **游戏内私信格式** |
| 签到 | 开关, 金币范围, 周期天数 |
| Web 面板 | 端口, 公网域名, 按钮配置 |
| 绑定 | 强制绑定开关；**绑定验证提示**文案（游戏内 / QQ 两套，含验证码、发起、成功） |
| SMTP | 邮箱, 授权码 |
| 内网穿透 | Tunnel Token |
| 储存渠道 | Telegram Bot Token, Chat ID 等（图床/文件库/皮肤站共用） |
| 皮肤站 | 外观文案、Yggdrasil Token 有效期、预览缓存版本号 |

### 数据目录

| 目录/文件 | 说明 |
|-----------|------|
| `config/xingyuebot/users.json` | 后台用户、角色、登录 Token |
| `mcskin/data.json` | 角色、纹理、收藏夹等皮肤站数据 |
| `mcskin/textures/` | 本地纹理文件（未启用 TG 时） |
| `mcskin/thumbs/` | 预览缩略图缓存（按版本/代次分目录） |
| `mcskin/thumb-gen.txt` | 缩略图缓存代次 |
| `tg-storage/` | TG 云存储清单缓存 |

> 建议备份 `config/`、`mcskin/data.json`、`mcskin/thumbs/`。

---

## 连接模式

### QQ 官方 API

| 项目 | 说明 |
|------|------|
| 协议 | QQ 官方 WebSocket Gateway |
| 群 ID 格式 | openID（字符串） |
| 连接地址 | wss://api.sgroup.qq.com/ |
| 鉴权 | AppID + AppSecret / Token |
| 踢人 | 不支持 |

### NapCatQQ (OneBot V11)

| 项目 | 说明 |
|------|------|
| 协议 | OneBot V11 |
| 群 ID 格式 | QQ 群号（数字） |
| 连接方式 | 正向 WebSocket |
| 默认端口 | WS: 3001, HTTP: 3000 |
| 鉴权 | access_token |
| 踢人 | 支持 `/kick QQ号` |
| 点赞 | 支持 `/赞我` |

---

## Cloudflare Tunnel 内网穿透

### 功能介绍

无需公网服务器即可将内网服务暴露到外网。通过 Cloudflare 全球 CDN 节点转发，自带 HTTPS。

### 前置要求

1. **安装 cloudflared**：
   - Linux: `curl -L https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64 -o /usr/local/bin/cloudflared && chmod +x /usr/local/bin/cloudflared`
   - Windows: 从 [GitHub Releases](https://github.com/cloudflare/cloudflared/releases/latest) 下载 `.exe`
   - Docker: `docker run cloudflare/cloudflared`

2. **获取 Tunnel Token**：
   - 登录 [Cloudflare Zero Trust](https://one.dash.cloudflare.com/)
   - Networks → Tunnels → 创建隧道
   - 选择 cloudflared 方式 → 命名隧道 → 复制 Token

### 使用方法

1. Web 面板 → 内网穿透
2. 填入 Tunnel Token → 启动
3. 在 Cloudflare 面板配置域名和端口转发规则
4. 示例：`你的域名.com` → `http://localhost:8080`（Web 面板）

---

## 强制绑定系统

启用后，未绑定 QQ 的玩家登录游戏会：

| 效果 | 说明 |
|------|------|
| 失明 III | 屏幕黑屏，看不清画面 |
| 移动限制 | 每 tick 重置速度，原地不动 |
| 屏幕警告 | ActionBar 显示红色提示 |
| 绑定教程 | 左下角发送绑定方式说明 |
| 解除 | 绑定后自动移除所有限制 |

---

## 技术栈

| 项目 | 技术 |
|------|------|
| 模组框架 | Minecraft Forge 47.x (1.20.1) / NeoForge (1.21.1) |
| Java 版本 | 17（Forge / 独立运行）、21（NeoForge） |
| 前端 | 原生 HTML/CSS/JavaScript |
| 后端 | Java 内置 HttpServer |
| 3D 渲染 | three.js + skinview3d |
| AI 集成 | OpenAI 兼容 API |
| QQ 机器人 | 官方 WebSocket API / OneBot V11 |
| 数据存储 | JSON 文件 + Telegram 云存储（可选） |
| 可选依赖 | SellBox 经济模组 |
| 内网穿透 | Cloudflare Tunnel |

---

## 构建

三个工作目录各自独立构建，产物互不覆盖：

```bash
# 独立运行版（根目录）
cd C:\AI\web-bot
gradlew.bat build -x test
# 产物：build/libs/xingyuebot-1.4.10.jar（含主清单，可直接 java -jar）

# Forge 1.20.1
cd mdk-forge-1.20.1
gradlew.bat build -x test
# 产物：build/libs/xingyuebot-1.4.10-forge-1.20.1.jar

# NeoForge 1.21.1
cd mdk-neoforge-1.21.1
gradlew.bat build -x test
# 产物：build/libs/xingyuebot-1.4.10-neoforge-1.21.1.jar
```

> 修改源码后需同步到两个 MDK 目录的 `src/main/java/com/xingyuebot/...` 与
> `src/main/resources/assets/xingyuebot/web/`，再分别构建。

---

## 许可

All Rights Reserved © 2026 曦辰
