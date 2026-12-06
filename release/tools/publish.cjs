#!/usr/bin/env node
/**
 * 三平台发布脚本（GitHub / CurseForge / Modrinth）
 *
 * 默认是 dry-run：只打印将要做什么，不发任何网络请求。
 * 真正上传必须显式加 --yes。
 *
 * 用法：
 *   node release/tools/publish.cjs                        # 查看计划（dry-run）
 *   node release/tools/publish.cjs --platform modrinth    # 只看 modrinth 计划
 *   node release/tools/publish.cjs --platform all --yes   # 三平台同步上传
 *
 * 需要的环境变量：
 *   CF_TOKEN   CurseForge 的 API Token（project 设置里生成）
 *   MR_TOKEN   Modrinth 的 Personal Access Token
 *   GitHub 用本机已登录的 gh CLI（/c/AI/gh-cli/bin/gh.exe）
 */
'use strict';

const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '../..');
const REL = path.join(ROOT, 'release');

// ---------- 参数 ----------
const argv = process.argv.slice(2);
const has = (f) => argv.includes(f);
const opt = (name, def) => {
  const i = argv.indexOf(name);
  return i >= 0 && argv[i + 1] ? argv[i + 1] : def;
};

const CONFIRM = has('--yes');
const PLATFORM = opt('--platform', 'all');
const project = JSON.parse(fs.readFileSync(path.join(REL, 'project.json'), 'utf8'));
const VERSION = opt('--version', project.current);
const VDIR = path.join(REL, `v${VERSION}`);

if (!fs.existsSync(VDIR)) {
  console.error(`找不到版本目录: ${VDIR}`);
  process.exit(1);
}

const read = (f) => fs.readFileSync(path.join(VDIR, f), 'utf8');
const exists = (rel) => fs.existsSync(path.join(ROOT, rel));

/** 非 ASCII → \uXXXX，规避 CF/Modrinth 的 multipart 编码问题 */
const ascii = (obj) => JSON.stringify(obj).replace(/[\u007f-\uffff]/g, (ch) =>
  '\\u' + ch.charCodeAt(0).toString(16).padStart(4, '0'));

const UA = `XingyueBot/${VERSION} (release-publish)`;

function log(step, msg) { console.log(`  ${step} ${msg}`); }
function plan(title) { console.log(`\n=== ${title} ===`); }

// ---------- GitHub ----------
function planGithub() {
  plan(`GitHub  ${project.github.repo}  tag v${VERSION}`);
  const jars = [
    `build/libs/xingyuebot-${VERSION}.jar`,
    `mdk-forge-1.20.1/build/libs/xingyuebot-${VERSION}-forge-1.20.1.jar`,
    `mdk-neoforge-1.21.1/build/libs/xingyuebot-${VERSION}-neoforge-1.21.1.jar`
  ];
  jars.forEach(j => log(exists(j) ? '✓' : '✗', j));
  log('·', `正文: v${VERSION}/github-release.zh.md`);
  return jars;
}

async function doGithub(jars) {
  const gh = findGh();
  const repo = project.github.repo;
  const tag = `v${VERSION}`;
  const missing = jars.filter(j => !exists(j));
  if (missing.length) throw new Error('缺少构建产物: ' + missing.join(', '));

  const existing = tryGh(gh, ['release', 'view', tag, '--repo', repo, '--json', 'url', '--jq', '.url']);
  if (existing) {
    console.log('  release 已存在，仅上传附件:', existing.trim());
    execFileSync(gh, ['release', 'upload', tag, ...jars.map(j => path.join(ROOT, j)), '--repo', repo, '--clobber'], { stdio: 'inherit' });
  } else {
    execFileSync(gh, ['release', 'create', tag, ...jars.map(j => path.join(ROOT, j)),
      '--repo', repo,
      '--title', `v${VERSION}`,
      '--notes-file', path.join(VDIR, 'github-release.zh.md')], { stdio: 'inherit' });
  }
}

function findGh() {
  const cands = ['gh', '/c/AI/gh-cli/bin/gh.exe', 'C:/AI/gh-cli/bin/gh.exe'];
  for (const c of cands) {
    try { execFileSync(c, ['--version'], { stdio: 'ignore' }); return c; } catch (_) {}
  }
  throw new Error('找不到 gh CLI（试过 ' + cands.join(', ') + '）');
}
function tryGh(gh, args) {
  try { return execFileSync(gh, args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }); }
  catch (_) { return null; }
}

// ---------- CurseForge ----------
function cfGameVersionIds(keys) {
  const map = project.curseforge.gameVersionIds;
  return keys.map(k => {
    const id = map[k];
    if (!id) throw new Error(`CurseForge 缺少版本 ID 映射: ${k}`);
    return id;
  });
}

function planCurseforge() {
  plan(`CurseForge  项目 ${project.curseforge.projectId} (${project.curseforge.slug})`);
  const meta = JSON.parse(read('curseforge.json'));
  meta.files.forEach(f => {
    log(exists(f.jar) ? '✓' : '✗', `${f.displayName}  ← ${f.jar}`);
    log('·', `   gameVersions: ${JSON.stringify(f.gameVersions)} → ${JSON.stringify(cfGameVersionIds(f.gameVersions))}`);
  });
  return meta;
}

async function doCurseforge(meta) {
  const token = process.env.CF_TOKEN;
  if (!token) throw new Error('缺少环境变量 CF_TOKEN');
  const changelog = read(meta.changelogFile);

  for (const f of meta.files) {
    const jar = path.join(ROOT, f.jar);
    if (!exists(f.jar)) throw new Error('缺少构建产物: ' + f.jar);
    const payload = ascii({
      changelog,
      changelogType: 'markdown',
      displayName: f.displayName,
      releaseType: 'release',
      gameVersions: cfGameVersionIds(f.gameVersions)
    });
    console.log(`  → 上传 ${f.displayName}`);
    const out = execFileSync('curl', [
      '-sS', '--max-time', '900',
      '-X', 'POST', project.curseforge.uploadEndpoint,
      '-H', `X-Api-Token: ${token}`,
      '-H', `User-Agent: ${UA}`,
      '--form-string', `metadata=${payload}`,
      '-F', `file=@${jar};type=application/java-archive`
    ], { encoding: 'utf8' });
    console.log('    ', out.trim());
  }
}

// ---------- Modrinth ----------
function planModrinth() {
  plan(`Modrinth  项目 ${project.modrinth.projectId} (${project.modrinth.slug})`);
  const meta = JSON.parse(read('modrinth.json'));
  meta.versions.forEach(v => {
    log(exists(v.jar) ? '✓' : '✗', `${v.version_number}  ← ${v.jar}`);
  });
  log('·', `画廊: ${meta.gallery.length} 张（首图 featured）`);
  log('·', `正文: ${path.basename(VDIR)}/modrinth-body.en.md`);
  return meta;
}

async function doModrinth(meta) {
  const token = process.env.MR_TOKEN;
  if (!token) throw new Error('缺少环境变量 MR_TOKEN');
  const changelog = read(meta.changelogFile);
  const base = project.modrinth.api;
  const pid = project.modrinth.projectId;

  // 版本
  for (const v of meta.versions) {
    if (!exists(v.jar)) throw new Error('缺少构建产物: ' + v.jar);
    const data = ascii({
      name: v.name,
      version_number: v.version_number,
      changelog,
      dependencies: [],
      game_versions: v.game_versions,
      version_type: v.version_type,
      loaders: v.loaders,
      featured: v.featured,
      status: v.status,
      project_id: pid,
      file_parts: ['file'],
      primary_file: 'file'
    });
    const fd = new FormData();
    fd.append('data', data);
    fd.append('file', new Blob([fs.readFileSync(path.join(ROOT, v.jar))], { type: 'application/java-archive' }),
      path.basename(v.jar));
    console.log(`  → 上传版本 ${v.version_number}`);
    const res = await fetch(`${base}/version`, { method: 'POST', headers: { Authorization: token, 'User-Agent': UA }, body: fd });
    const t = await res.text();
    console.log('    ', res.status, t.slice(0, 160));
  }

  // 项目正文
  const bodyPath = path.join(VDIR, 'modrinth-body.en.md');
  if (fs.existsSync(bodyPath)) {
    console.log('  → 更新项目正文');
    const res = await fetch(`${base}/project/${pid}`, {
      method: 'PATCH',
      headers: { Authorization: token, 'User-Agent': UA, 'Content-Type': 'application/json' },
      body: JSON.stringify({ body: fs.readFileSync(bodyPath, 'utf8') })
    });
    console.log('    ', res.status);
  }

  // 画廊
  for (const g of meta.gallery) {
    if (!g.source) continue;
    console.log(`  → 画廊 ${g.order + 1}/${meta.gallery.length}: ${g.title}`);
    const img = Buffer.from(await (await fetch(g.source, { headers: { 'User-Agent': 'Mozilla/5.0' } })).arrayBuffer());
    const qs = new URLSearchParams({
      ext: 'png',
      featured: String(!!g.featured),
      title: g.title,
      description: g.description,
      ordering: String(g.order)
    });
    const res = await fetch(`${base}/project/${pid}/gallery?${qs}`, {
      method: 'POST',
      headers: { Authorization: token, 'User-Agent': UA, 'Content-Type': 'image/png' },
      body: img
    });
    console.log('    ', res.status);
  }
}

// ---------- 主流程 ----------
(async () => {
  console.log(`版本 ${VERSION} | 平台 ${PLATFORM} | ${CONFIRM ? '【真实上传】' : '【dry-run，仅预览】'}`);
  if (!CONFIRM) console.log('提示：确认无误后加 --yes 才会真正发布。');

  const VALID = ['all', 'github', 'curseforge', 'modrinth'];
  if (!VALID.includes(PLATFORM)) {
    console.error(`未知平台: ${PLATFORM}（可选 ${VALID.join(' / ')}）`);
    process.exit(1);
  }
  const want = (p) => PLATFORM === 'all' || PLATFORM === p;

  const gJars = want('github') ? planGithub() : null;
  const cfMeta = want('curseforge') ? planCurseforge() : null;
  const mrMeta = want('modrinth') ? planModrinth() : null;

  if (!CONFIRM) { console.log('\n（未做任何网络请求）'); return; }

  if (gJars) await doGithub(gJars);
  if (cfMeta) await doCurseforge(cfMeta);
  if (mrMeta) await doModrinth(mrMeta);

  console.log('\n全部完成。');
})().catch(e => { console.error('\n失败:', e.message); process.exit(1); });
