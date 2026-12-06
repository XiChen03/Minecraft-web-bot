# 发布资料（release/）

这里集中存放**三个平台发布时需要的全部内容**，代码改动不再直接上传。

## ⚠️ 铁律

**未经明确指令，不要发布。**
每次改代码只需更新本目录里的文案/元信息；等收到「三平台同步上传」这类指令再执行 `tools/publish.cjs --yes`。

脚本默认是 **dry-run**（只打印计划、不发任何请求），必须显式加 `--yes` 才会真正上传。

## 目录结构

```
release/
├── README.md                  ← 本文件
├── project.json               ← 三平台的固定标识（项目 ID / slug / 版本 ID 映射）
├── v1.4.7/                    ← 每个版本一个目录
│   ├── changelog.zh.md        ← 中文更新日志（GitHub / CurseForge 用）
│   ├── changelog.en.md        ← 英文更新日志（Modrinth 用）
│   ├── github-release.zh.md   ← GitHub Release 正文
│   ├── curseforge.json        ← CurseForge 两个文件的元信息
│   ├── modrinth.json          ← Modrinth 两个版本 + 画廊清单
│   └── modrinth-body.en.md    ← Modrinth 项目正文（英文）
└── tools/
    ├── publish.cjs            ← 统一发布脚本
    └── README.md              ← 脚本用法
```

## 发布产物（构建后生成，不入库）

| 形态 | 路径 |
|---|---|
| 独立运行 | `build/libs/xingyuebot-<版本>.jar` |
| Forge 1.20.1 | `mdk-forge-1.20.1/build/libs/xingyuebot-<版本>-forge-1.20.1.jar` |
| NeoForge 1.21.1 | `mdk-neoforge-1.21.1/build/libs/xingyuebot-<版本>-neoforge-1.21.1.jar` |

三个平台上传的是**后两个模组 jar**；独立运行版只传 GitHub Release。

## 各平台要点（踩过的坑）

| 平台 | 关键点 |
|---|---|
| GitHub | 用 `gh` CLI（本机 `/c/AI/gh-cli/bin/gh.exe` 已登录 XiChen03） |
| CurseForge | 端点是 `/api/projects/{id}/upload-file`（**不是** `/upload`）；`gameVersions` 要填**数字 ID**；必须带浏览器 UA，否则被 Cloudflare 拦 |
| Modrinth | 版本用 multipart（`data` + `file`）；画廊是**原始二进制** + `ext=png` 查询参数，不是表单字段 |
| 编码 | 两个站点的 metadata 都用 `\uXXXX` 转义成纯 ASCII 再发，否则中文会变 `�` |

## 新增版本时

1. 复制 `v1.4.7/` 为 `v<新版本>/`
2. 改里面的版本号、文案
3. `project.json` 一般不用动（除非换项目）
4. 等指令再发布
