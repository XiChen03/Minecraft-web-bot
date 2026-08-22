# 星玥未眠 — Xingyue Bot

> 版本 1.2.0 | Forge 1.20.1 | 作者：曦辰

---

## 📋 目录

- [功能概览](#功能概览)
- [快速开始](#快速开始)
- [Web 管理面板](#web-管理面板)
- [QQ 指令列表](#qq-指令列表)
- [游戏内指令](#游戏内指令)
- [配置说明](#配置说明)
- [连接模式](#连接模式)
- [Cloudflare Tunnel 内网穿透](#cloudflare-tunnel-内网穿透)
- [强制绑定系统](#强制绑定系统)
- [技术栈](#技术栈)
- [构建](#构建)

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

---

## 快速开始

### 安装

1. 服务端需为 **Forge 1.20.1**（推荐 47.4.20+）
2. 将 `xingyuebot-1.2.0-forge-1.20.1.jar` 放入 `mods/` 目录
3. 启动服务器，模组自动生成配置文件
4. 访问 `http://你的服务器IP:8080` 进入 Web 管理面板
5. 默认管理员账号：`admin` / `admin`（登录后请立即修改密码）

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
| **AI 设置** | AI 对话配置（API Key、模型、前缀、联网搜索、对话预览） |
| **更多功能** | 每日签到、查服设置、踢人开关、点赞开关、强制绑定开关 |
| **实时消息** | QQ↔MC 消息日志，支持搜索和过滤 |
| **主页布局设置** | 首页落地页内容编辑、特色卡片、背景、按钮样式、文字颜色、favicon |
| **悬浮按钮设置** | 右下角按钮名称/显示开关/悬停提示/透明度 |
| **用户配置** | Web 后台用户管理、SMTP 邮箱设置 |
| **内网穿透** | Cloudflare Tunnel 启动/停止/状态/日志 |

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

### 主页布局设置

- **首页编辑**：修改服务器名称、主副标题、服务器 IP、底部版权文字等
- **特色卡片管理**：增删改首页特色展示卡片
- **如何加入卡片编辑**：管理「如何加入」步骤卡片
- **文字颜色 & 大小**：各区域文字颜色/透明度/字号，支持渐变
- **按钮样式**：毛玻璃/实色/渐变/描边，区域不透明度
- **页面背景**：主题背景选择 + 自定义图片上传
- **网页标签图标**：上传自定义 favicon（PNG/GIF/JPG，≤600x600，≤10MB）

### 悬浮按钮设置

- **按钮名称**：自定义各按钮显示文字
- **按钮显示开关**：登录后/未登录/后台三种场景分别控制
- **按钮悬停提示**：鼠标悬停提示文字
- **快捷链接**：管理导航链接列表
- **服务器状态**：MOTD 地址设置
- **悬浮按钮不透明度**：统一调节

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
| 通知 | 玩家加入/离开/死亡通知 |
| AI | API 地址, 模型, Key, 系统提示词, 温度, 前缀, 联网搜索 |
| 签到 | 开关, 金币范围, 周期天数 |
| Web 面板 | 端口, 公网域名, 按钮配置 |
| 绑定 | 强制绑定开关 |
| SMTP | 邮箱, 授权码 |
| 内网穿透 | Tunnel Token |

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
| 模组框架 | Minecraft Forge 47.4.20 |
| Java 版本 | 21 |
| 前端 | 原生 HTML/CSS/JavaScript |
| 后端 | Java 内置 HttpServer |
| AI 集成 | OpenAI 兼容 API |
| QQ 机器人 | 官方 WebSocket API / OneBot V11 |
| 数据存储 | JSON 文件 |
| 可选依赖 | SellBox 经济模组 |
| 内网穿透 | Cloudflare Tunnel |

---

## 构建

```bash
# 完整构建（含重混淆）
cd D:\Minecraft\MDK\1.20.1-ceshi
gradlew.bat build -x test

# 仅编译 Java
gradlew.bat compileJava

# 清理后构建
gradlew.bat clean build -x test
```

构建产物：`build/libs/xingyuebot-1.2.0-forge-1.20.1.jar`

---

## 许可

All Rights Reserved © 2026 曦辰
