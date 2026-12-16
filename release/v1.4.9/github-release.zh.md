## 本版更新

### 控制台用户管理
- **昵称双击编辑**：在「用户配置」列表中双击昵称即可修改
  - `Enter` / 失焦提交，`Esc` 取消；**留空保存 = 清除昵称**
  - 修改后点「保存更改」才真正保存（与权限修改一起提交）
- 沿用昵称校验：最长 24 字，禁止 `admin` / `管理员` 等保留词

### 定时备份
- 新增「控制台 → 定时备份」卡片，定时备份网页配置与用户数据
- 备份范围：`config/xingyuebot/`（config.json、users.json、landing.json、ai_providers.json、signins.json、bindings.json、member_cache.json、bg/ 等）
- **执行间隔可选**：按小时 / 按天（如每 24 小时、每 3 天）
- 可设保留份数，超出自动删除最旧备份
- 备份保存为 `backups/backup-<日期>-<时间>.zip`
- 支持立即备份、刷新列表、删除单个备份
- 最近一次备份时间重启后不重置

---

## 下载

| 形态 | 文件 | 适用 |
|---|---|---|
| 独立运行 | `xingyuebot-1.4.9.jar` | 任意机器，`java -jar xingyuebot-1.4.9.jar --port 8080`（Java 17+） |
| Forge | `xingyuebot-1.4.9-forge-1.20.1.jar` | Minecraft Forge 1.20.1 服务端（Java 17） |
| NeoForge | `xingyuebot-1.4.9-neoforge-1.21.1.jar` | Minecraft NeoForge 1.21.1 服务端（Java 21） |

> 升级提示：备份默认关闭，需要在「控制台 → 定时备份」中开启并设置间隔。
