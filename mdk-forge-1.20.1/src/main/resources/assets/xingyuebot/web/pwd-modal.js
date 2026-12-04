/* 星玥未眠 · 通用输入弹窗（密码模板，可多处调用）
 * ------------------------------------------------------------------
 * 用法（都是 Promise，用户取消返回 null）：
 *   const pwd = await xyPassword({ title:'文件夹已加密', desc:'「相册」需要访问密码',
 *                                  verify: async v => true  // 返回 true 表示通过，返回字符串表示错误提示
 *                                });
 *   const name = await xyPrompt({ title:'重命名', type:'text', value:'旧名称', maxlength:40 });
 *
 * 特点：
 *   - 样式全部读取页面自己的主题变量（--bg-card / --border / --accent / --gradient …），
 *     所以 .theme-light 与深色主题自动跟随，不需要额外切换代码；
 *   - 单例复用：同一个 overlay 每次重新填充内容，不会在 DOM 里堆一堆节点；
 *   - 支持 Enter 提交、Esc 取消、点击遮罩取消、密码明文切换、异步校验（按钮进 loading）；
 *   - z-index 100000，永远盖在视频播放弹窗（1000）和 toast（9999）之上。
 */
(function () {
  'use strict';
  if (window.xyPrompt) return;

  var CSS_ID = 'xyPwdModalCss';

  var CSS = [
    '.xy-pwd-ov{position:fixed;inset:0;z-index:100000;display:flex;align-items:center;justify-content:center;',
    'padding:20px;background:rgba(8,6,12,.6);-webkit-backdrop-filter:blur(7px);backdrop-filter:blur(7px);',
    'animation:xyPwdFade .16s ease both}',
    '.xy-pwd-ov[hidden]{display:none}',
    /* 主题变量：取页面自己的，取不到就用深色兜底；不要把颜色写死在这里 */
    '.xy-pwd-box{position:relative;width:min(382px,100%);text-align:center;',
    'background:var(--bg-card,#1a1a2e);border:1px solid var(--border,#2a2a3e);border-radius:18px;',
    'padding:26px 24px 18px;box-shadow:0 26px 72px rgba(0,0,0,.46),0 2px 0 rgba(255,255,255,.04) inset;',
    'animation:xyPwdPop .24s cubic-bezier(.2,.9,.3,1.18) both;font-family:inherit}',
    '.xy-pwd-box.shake{animation:xyPwdShake .34s cubic-bezier(.36,.07,.19,.97) both}',
    /* 图标：渐变圆 + 柔光 */
    '.xy-pwd-ico{width:54px;height:54px;margin:0 auto 12px;border-radius:16px;display:flex;align-items:center;',
    'justify-content:center;font-size:24px;line-height:1;color:#fff;',
    'background:var(--gradient,linear-gradient(135deg,#667eea,#764ba2));',
    'box-shadow:0 8px 22px rgba(120,90,170,.36)}',
    '.xy-pwd-title{font-size:15.5px;font-weight:700;color:var(--text-primary,#e0e0e0);line-height:1.4;',
    'word-break:break-word}',
    '.xy-pwd-desc{font-size:12.5px;color:var(--text-secondary,#8888aa);line-height:1.6;margin-top:6px;',
    'word-break:break-word}',
    '.xy-pwd-desc:empty{display:none}',
    /* 输入框：右侧留出眼睛按钮位置 */
    '.xy-pwd-field{position:relative;margin-top:16px}',
    '.xy-pwd-input{width:100%;height:44px;padding:0 42px 0 14px;border-radius:11px;font-size:13.5px;',
    'font-family:inherit;color:var(--text-primary,#e0e0e0);background:var(--bg-input,#16162a);',
    'border:1px solid var(--border,#2a2a3e);outline:none;transition:border-color .16s,box-shadow .16s;',
    'letter-spacing:.5px}',
    '.xy-pwd-input::placeholder{color:var(--text-muted,#666);letter-spacing:0}',
    '.xy-pwd-input:focus{border-color:var(--accent,#667eea);box-shadow:0 0 0 3px rgba(102,126,234,.16)}',
    '.xy-pwd-eye{position:absolute;top:0;right:4px;width:38px;height:44px;border:none;background:transparent;',
    'color:var(--text-muted,#777);font-size:15px;line-height:1;display:flex;align-items:center;',
    'justify-content:center;border-radius:9px;transition:color .15s,background .15s}',
    '.xy-pwd-eye:hover{color:var(--accent,#667eea);background:rgba(128,128,160,.12)}',
    '.xy-pwd-hint{font-size:11px;color:var(--text-muted,#666);line-height:1.5;margin-top:8px;text-align:left}',
    '.xy-pwd-hint:empty{display:none}',
    '.xy-pwd-err{font-size:11.5px;color:#f0566b;line-height:1.5;margin-top:8px;min-height:0;',
    'text-align:left;word-break:break-word}',
    '.xy-pwd-err:empty{display:none}',
    '.xy-pwd-acts{display:flex;gap:10px;margin-top:18px}',
    '.xy-pwd-btn{flex:1;height:40px;border-radius:11px;font-size:13px;font-weight:600;font-family:inherit;',
    'border:1px solid transparent;transition:transform .14s,opacity .14s,background .16s,color .16s,border-color .16s}',
    '.xy-pwd-btn:active{transform:scale(.985)}',
    '.xy-pwd-btn.ghost{background:transparent;border-color:var(--border,#2a2a3e);',
    'color:var(--text-secondary,#8888aa)}',
    '.xy-pwd-btn.ghost:hover{border-color:var(--accent,#667eea);color:var(--accent,#667eea)}',
    '.xy-pwd-btn.pri{background:var(--gradient,linear-gradient(135deg,#667eea,#764ba2));color:#fff;',
    'box-shadow:0 8px 20px rgba(120,90,170,.3)}',
    '.xy-pwd-btn.pri:hover{filter:brightness(1.06)}',
    '.xy-pwd-btn:disabled{opacity:.55;cursor:not-allowed;filter:none;transform:none}',
    '@keyframes xyPwdFade{from{opacity:0}to{opacity:1}}',
    '@keyframes xyPwdPop{from{opacity:0;transform:translateY(10px) scale(.97)}to{opacity:1;transform:none}}',
    '@keyframes xyPwdShake{10%,90%{transform:translateX(-2px)}20%,80%{transform:translateX(4px)}',
    '30%,50%,70%{transform:translateX(-6px)}40%,60%{transform:translateX(6px)}}',
    '@media(max-width:480px){.xy-pwd-box{padding:22px 18px 16px;border-radius:16px}',
    '.xy-pwd-ico{width:48px;height:48px;font-size:21px;border-radius:14px}}',
    '@media(prefers-reduced-motion:reduce){.xy-pwd-ov,.xy-pwd-box,.xy-pwd-box.shake{animation:none}}'
  ].join('');

  function injectCss() {
    if (document.getElementById(CSS_ID)) return;
    var st = document.createElement('style');
    st.id = CSS_ID;
    st.textContent = CSS;
    (document.head || document.documentElement).appendChild(st);
  }

  var ov = null, box, icoEl, titleEl, descEl, fieldEl, inputEl, eyeEl, hintEl, errEl, okBtn, cancelEl;
  var cur = null;       // 当前这次调用的 {opts, resolve}
  var lastFocus = null;
  var shownPwd = false;

  function build() {
    if (ov) return;
    injectCss();
    ov = document.createElement('div');
    ov.className = 'xy-pwd-ov';
    ov.hidden = true;
    ov.innerHTML =
      '<div class="xy-pwd-box" role="dialog" aria-modal="true">' +
        '<div class="xy-pwd-ico"></div>' +
        '<div class="xy-pwd-title"></div>' +
        '<div class="xy-pwd-desc"></div>' +
        '<div class="xy-pwd-field">' +
          '<input class="xy-pwd-input" autocomplete="new-password" spellcheck="false">' +
          '<button class="xy-pwd-eye" type="button" tabindex="-1" title="显示/隐藏"></button>' +
        '</div>' +
        '<div class="xy-pwd-err"></div>' +
        '<div class="xy-pwd-hint"></div>' +
        '<div class="xy-pwd-acts">' +
          '<button class="xy-pwd-btn ghost" type="button"></button>' +
          '<button class="xy-pwd-btn pri" type="button"></button>' +
        '</div>' +
      '</div>';

    box     = ov.querySelector('.xy-pwd-box');
    icoEl   = ov.querySelector('.xy-pwd-ico');
    titleEl = ov.querySelector('.xy-pwd-title');
    descEl  = ov.querySelector('.xy-pwd-desc');
    fieldEl = ov.querySelector('.xy-pwd-field');
    inputEl = ov.querySelector('.xy-pwd-input');
    eyeEl   = ov.querySelector('.xy-pwd-eye');
    errEl   = ov.querySelector('.xy-pwd-err');
    hintEl  = ov.querySelector('.xy-pwd-hint');
    okBtn   = ov.querySelector('.xy-pwd-btn.pri');
    cancelEl= ov.querySelector('.xy-pwd-btn.ghost');

    // 点遮罩空白处 = 取消（点 box 内部不算）
    ov.addEventListener('mousedown', function (e) { if (e.target === ov) cancel(); });
    cancelEl.addEventListener('click', cancel);
    okBtn.addEventListener('click', submit);
    eyeEl.addEventListener('click', function () {
      shownPwd = !shownPwd;
      inputEl.type = shownPwd ? 'text' : 'password';
      eyeEl.textContent = shownPwd ? '🙈' : '👁';
      try { inputEl.focus({ preventScroll: true }); } catch (e) { inputEl.focus(); }
    });
    inputEl.addEventListener('keydown', function (e) {
      if (e.key === 'Enter') { e.preventDefault(); submit(); }
    });
    ov.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); cancel(); }
    });

    document.body.appendChild(ov);
  }

  function setError(msg) {
    errEl.textContent = msg || '';
    if (!msg) return;
    box.classList.remove('shake');
    void box.offsetWidth;      // 强制回流，让动画可以重复播放
    box.classList.add('shake');
  }

  function finish(val) {
    var c = cur;
    cur = null;
    if (ov) ov.hidden = true;
    document.removeEventListener('keydown', onDocKey, true);
    if (document.body.dataset.xyPwdLock === '1') {
      document.body.style.overflow = '';
      delete document.body.dataset.xyPwdLock;
    }
    if (lastFocus && lastFocus.focus) { try { lastFocus.focus({ preventScroll: true }); } catch (e) {} }
    if (c && c.resolve) c.resolve(val);
  }

  function cancel() { if (cur) finish(null); }

  function submitting(on) {
    if (!ov) return;
    inputEl.disabled = !!on;
    if (on) {
      okBtn.disabled = true;
      okBtn.dataset.keep = okBtn.textContent;
      okBtn.textContent = cur && cur.opts.okLoading ? cur.opts.okLoading : '校验中…';
    } else {
      okBtn.disabled = false;
      if (okBtn.dataset.keep) { okBtn.textContent = okBtn.dataset.keep; delete okBtn.dataset.keep; }
    }
  }

  function submit() {
    if (!cur || okBtn.disabled) return;
    var opts = cur.opts;
    var val = inputEl.value;
    var trimmed = val.trim();
    setError('');
    if (!trimmed && !opts.allowEmpty) { setError(opts.emptyText || '请输入内容'); return; }
    if (opts.minlength && trimmed.length < opts.minlength) {
      setError('至少需要 ' + opts.minlength + ' 个字符'); return;
    }
    if (!opts.verify) { finish(trimmed); return; }
    // 异步校验：按钮进 loading，失败就留在弹窗里显示错误
    submitting(true);
    Promise.resolve()
      .then(function () { return opts.verify(trimmed); })
      .then(function (r) {
        if (!cur) return;
        submitting(false);
        if (r === true || r === undefined || r === null) finish(trimmed);
        else setError(typeof r === 'string' && r ? r : '校验失败');
      }, function (e) {
        if (!cur) return;
        submitting(false);
        setError((e && e.message) || '校验失败，请重试');
      });
  }

  function onDocKey(e) {
    if (!cur) return;
    if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); cancel(); }
  }

  /** 打开弹窗；opts 见文件顶部注释 */
  function open(opts) {
    build();
    opts = opts || {};
    // 前一次还没关就再来一次：先把旧的当成取消
    if (cur) finish(null);

    lastFocus = document.activeElement;
    var type = opts.type === 'text' ? 'text' : 'password';
    shownPwd = (type === 'text');
    inputEl.type = shownPwd ? 'text' : 'password';
    inputEl.value = opts.value == null ? '' : String(opts.value);
    inputEl.placeholder = opts.placeholder || (type === 'text' ? '请输入内容' : '请输入密码');
    inputEl.maxLength = opts.maxlength || 64;
    inputEl.autocomplete = type === 'text' ? 'off' : 'new-password';
    inputEl.autocapitalize = 'off';
    inputEl.disabled = false;
    inputEl.setAttribute('aria-label', opts.title || inputEl.placeholder);

    icoEl.textContent = opts.icon || (type === 'text' ? '✏️' : '🔒');
    icoEl.style.display = opts.hideIcon ? 'none' : '';
    titleEl.textContent = opts.title || (type === 'text' ? '请输入' : '需要密码');
    descEl.textContent = opts.desc || '';
    errEl.textContent = '';
    hintEl.textContent = opts.hint || '';
    cancelEl.textContent = opts.cancelText || '取消';
    okBtn.textContent = opts.okText || (type === 'text' ? '确定' : '进入');
    okBtn.dataset.keep = okBtn.textContent;
    okBtn.disabled = false;
    eyeEl.style.display = type === 'text' ? 'none' : '';
    eyeEl.textContent = shownPwd ? '🙈' : '👁';

    ov.hidden = false;
    if (document.body.dataset.xyPwdLock !== '1') {
      document.body.style.overflow = 'hidden';
      document.body.dataset.xyPwdLock = '1';
    }
    document.addEventListener('keydown', onDocKey, true);

    var p = new Promise(function (resolve) { cur = { opts: opts, resolve: resolve }; });
    // 等一帧再聚焦，避免移动端键盘把刚出现的弹窗顶上去
    requestAnimationFrame(function () {
      try { inputEl.focus({ preventScroll: true }); } catch (e) { try { inputEl.focus(); } catch (e2) {} }
      if (opts.select !== false && inputEl.value) { try { inputEl.select(); } catch (e) {} }
    });
    return p;
  }

  function xyPrompt(opts) {
    var o = {};
    for (var k in (opts || {})) if (Object.prototype.hasOwnProperty.call(opts, k)) o[k] = opts[k];
    if (!o.type) o.type = 'text';
    return open(o);
  }
  function xyPassword(opts) {
    var o = {};
    for (var k in (opts || {})) if (Object.prototype.hasOwnProperty.call(opts, k)) o[k] = opts[k];
    o.type = 'password';
    return open(o);
  }

  window.xyPrompt = xyPrompt;
  window.xyPassword = xyPassword;
  window.xyModalClose = function () { if (cur) cancel(); };
})();
