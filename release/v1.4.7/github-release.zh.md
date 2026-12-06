## 本版更新

### 通知与提示可配置
- **通知设置**：游戏内、QQ 两条通道各一套文案模板，占位符 `{player}` `{event}` `{message}` `{server}`
- 游戏内公告默认关闭（原版已有进服/死亡提示，重复时可再打开）
- **绑定验证提示** 6 条全部可配（游戏内 / QQ 各一套），`{confirm}` 自动按侧渲染
- 文案留空时保持原值，避免玩家收不到验证码导致绑定卡死

### 游戏内 AI 对话改为私信
- 回答以 `/msg` 式私信发给提问者，**不广播、不推 QQ 群**
- 新增「游戏内私信格式」，占位符 `{name}` `{reply}`

### TG 云储存 Worker
- CORS 白名单补上 `X-File-Name`，修复 `/upload-raw` 预检失败导致快通道退化成 multipart
- 预检加 `Access-Control-Max-Age: 86400`，分片上传不再每片付一次 OPTIONS
- 206 分段响应改为 `immutable`，播放器拖进度条不再重复回源
- 修正缩略图响应的 `Content-Type`
- 分片视频/文件补齐缩略图登记，显著降低 Worker 调用量

---

## 下载

| 形态 | 文件 | 适用 |
|---|---|---|
| 独立运行 | `xingyuebot-1.4.7.jar` | 任意机器，`java -jar xingyuebot-1.4.7.jar --port 8080`（Java 17+） |
| Forge | `xingyuebot-1.4.7-forge-1.20.1.jar` | Minecraft Forge 1.20.1 服务端（Java 17） |
| NeoForge | `xingyuebot-1.4.7-neoforge-1.21.1.jar` | Minecraft NeoForge 1.21.1 服务端（Java 21） |

> 升级提示：进服/死亡通知默认只推 QQ，与原版行为一致；需要游戏内也公告请在「通知设置」勾选开启。
