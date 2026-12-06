# 发布脚本用法

## 默认行为

**dry-run**。不加 `--yes` 只打印「将要上传什么」，不发任何网络请求。

```bash
# 看全部计划
node release/tools/publish.cjs

# 只看某一个平台
node release/tools/publish.cjs --platform github
node release/tools/publish.cjs --platform curseforge
node release/tools/publish.cjs --platform modrinth

# 指定版本（默认取 project.json 的 current）
node release/tools/publish.cjs --version 1.4.7
```

## 真正上传

必须显式加 `--yes`：

```bash
export CF_TOKEN='...'
export MR_TOKEN='...'
node release/tools/publish.cjs --platform all --yes
```

## 各平台做什么

| 平台 | 动作 | 依赖 |
|---|---|---|
| `github` | 有 tag 则只补附件，否则建 Release 并上传 3 个 jar | 本机已登录的 `gh` |
| `curseforge` | 用 `upload-file` 上传 2 个模组 jar | `CF_TOKEN` |
| `modrinth` | 上传 2 个版本 + 更新项目正文 + 补画廊 | `MR_TOKEN` |

## 前提

1. 先构建：`./gradlew build`（根目录）、`cd mdk-forge-1.20.1 && ./gradlew build`、`cd mdk-neoforge-1.21.1 && ./gradlew build`
2. 版本号已同步到 `build.gradle` / `gradle.properties` / 两个 mdk 的 `gradle.properties`
3. `release/v<版本>/` 下的文案已经改好

## 编码

两站的 metadata 都会自动转成 `\uXXXX` 纯 ASCII 再发送 —— 不这么做中文会变成 `�`（CurseForge 上踩过）。

## 平台坑位备忘

- **CurseForge**：端点必须是 `upload-file`；`gameVersions` 是**数字 ID**（见 `project.json` 的 `gameVersionIds`）；不带浏览器 UA 会被 Cloudflare 拦。
- **Modrinth**：版本是 multipart（`data` + `file`）；画廊是**原始二进制**加 `?ext=png`，不是表单字段；`slug` 是创建项目的必填项。
