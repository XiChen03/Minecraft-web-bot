/* 星玥未眠 · 全站统一登录弹窗（与首页登录弹窗样式/排版/注册/找回密码完全一致）
 * 用法：页面引入 <script src="/login-modal.js"></script>
 *   然后调用 showLoginModal() / closeLoginModal()；
 *   登录成功后默认刷新页面，可通过 window.__lmAfterLogin(data) 自定义（返回 true 则不刷新）。
 */
(function () {
  if (window.__lmInited) return;
  window.__lmInited = true;

  // ---------- 样式（与首页 .modal-* 视觉一致；按 body.theme-light 切换） ----------
  var css = `
.lm-overlay{position:fixed;top:0;left:0;width:100%;height:100%;background:rgba(0,0,0,.7);backdrop-filter:blur(4px);display:none;align-items:center;justify-content:center;z-index:99999}
.lm-overlay.lm-open{display:flex}
.lm-box{background:#fff;border:1px solid #f0e0e0;border-radius:16px;padding:36px;width:400px;max-width:calc(100vw - 32px);position:relative;box-shadow:0 18px 50px rgba(0,0,0,.12);font-family:'Segoe UI','Microsoft YaHei',sans-serif;box-sizing:border-box}
.lm-close{position:absolute;top:12px;right:16px;font-size:22px;line-height:1;color:#b09898;background:none;border:none;cursor:pointer;padding:0}
.lm-box h2{font-size:20px;margin:0 0 24px;text-align:center;font-weight:700;background:linear-gradient(135deg,#e080a0,#d06080);-webkit-background-clip:text;background-clip:text;-webkit-text-fill-color:transparent;color:transparent}
.lm-box .lm-group{margin-bottom:14px}
.lm-box .lm-group label{display:block;font-size:13px;color:#7a6060;margin-bottom:4px}
.lm-box input{width:100%;padding:10px 12px;background:#fefafa;border:1px solid #f0e0e0;border-radius:8px;color:#3a2a2a;font-size:14px;outline:none;transition:border-color .2s;font-family:inherit;box-sizing:border-box}
.lm-box input:focus{border-color:#e080a0}
.lm-btn{width:100%;padding:10px;border-radius:8px;font-size:14px;font-weight:600;cursor:pointer;border:none;background:linear-gradient(135deg,#e080a0,#d06080);color:#fff;margin-top:4px;font-family:inherit;transition:all .2s}
.lm-btn:hover{filter:brightness(1.08)}
.lm-code{display:flex;gap:8px}
.lm-code button{flex-shrink:0;padding:10px 16px;border-radius:8px;background:#e080a0;color:#fff;font-size:13px;font-weight:600;border:none;cursor:pointer;white-space:nowrap;font-family:inherit}
.lm-code button:disabled{opacity:.65;cursor:default}
.lm-err{color:#f44336;font-size:13px;text-align:center;margin-top:8px;display:none}
.lm-foot{text-align:center;margin-top:16px;font-size:13px;color:#b09898}
.lm-foot a{color:#e080a0;cursor:pointer}
.lm-toast{position:fixed;left:50%;bottom:56px;transform:translateX(-50%);padding:10px 22px;border-radius:8px;color:#fff;background:#4caf50;font-size:13px;z-index:100000;box-shadow:0 6px 20px rgba(0,0,0,.35);max-width:86vw;text-align:center;font-family:'Segoe UI','Microsoft YaHei',sans-serif}
.lm-toast.lm-toast-err{background:#f44336}
`;
  var style = document.createElement('style');
  style.id = 'lm-style';
  style.textContent = css;
  document.head.appendChild(style);

  // ---------- 弹窗标记（结构与首页一致） ----------
  var html = `
<div id="lmLoginModal" class="lm-overlay">
  <div class="lm-box">
    <button class="lm-close" type="button" onclick="closeLoginModal()">&times;</button>
    <h2>登录账号</h2>
    <div class="lm-group">
      <label>用户名 / 邮箱</label>
      <input id="lmLoginUser" type="text" autocomplete="username" placeholder="">
    </div>
    <div class="lm-group">
      <label>密码</label>
      <input id="lmLoginPass" type="password" autocomplete="current-password" placeholder="">
    </div>
    <button class="lm-btn" type="button" onclick="doLogin()">登录</button>
    <div id="lmLoginError" class="lm-err"></div>
    <div class="lm-foot">
      还没有账号？<a onclick="closeLoginModal();showRegisterModal()">立即注册</a>
      &nbsp;|&nbsp; <a onclick="closeLoginModal();showResetPassModal()">找回密码</a>
    </div>
  </div>
</div>

<div id="lmRegisterModal" class="lm-overlay">
  <div class="lm-box">
    <button class="lm-close" type="button" onclick="closeRegisterModal()">&times;</button>
    <h2>注册账号</h2>
    <div class="lm-group">
      <label>昵称（本站通用昵称，后续可在博客修改）</label>
      <input id="lmRegNickname" type="text" maxlength="24" placeholder="此处可留空">
    </div>
    <div class="lm-group">
      <label>邮箱（请使用市面上的主流邮箱）</label>
      <input id="lmRegEmail" type="email" placeholder="you@example.com">
    </div>
    <div class="lm-group">
      <label>验证码</label>
      <div class="lm-code">
        <input id="lmRegCode" type="text" placeholder="输入6位验证码" maxlength="6">
        <button id="lmSendCodeBtn" type="button" onclick="sendVerifyCode()">获取验证码</button>
      </div>
    </div>
    <div class="lm-group">
      <label>设置密码（至少6位）</label>
      <input id="lmRegPassword" type="password" autocomplete="new-password" placeholder="输入密码" onkeydown="if(event.key==='Enter')doRegister()">
    </div>
    <button class="lm-btn" type="button" onclick="doRegister()">注册</button>
    <div id="lmRegisterError" class="lm-err"></div>
    <div class="lm-foot">已有账号？<a onclick="closeRegisterModal();showLoginModal()">去登录</a></div>
  </div>
</div>

<div id="lmResetModal" class="lm-overlay">
  <div class="lm-box">
    <button class="lm-close" type="button" onclick="closeResetPassModal()">&times;</button>
    <h2>找回密码</h2>
    <div class="lm-group">
      <label>邮箱</label>
      <input id="lmResetEmail" type="email" placeholder="you@example.com">
    </div>
    <div class="lm-group">
      <label>验证码</label>
      <div class="lm-code">
        <input id="lmResetCode" type="text" placeholder="输入6位验证码" maxlength="6">
        <button id="lmResetCodeBtn" type="button" onclick="sendResetCode()">获取验证码</button>
      </div>
    </div>
    <div class="lm-group">
      <label>新密码（至少6位）</label>
      <input id="lmResetPassword" type="password" autocomplete="new-password" placeholder="输入新密码" onkeydown="if(event.key==='Enter')doResetPass()">
    </div>
    <button class="lm-btn" type="button" onclick="doResetPass()">重置密码</button>
    <div id="lmResetError" class="lm-err"></div>
    <div class="lm-foot">想起密码了？<a onclick="closeResetPassModal();showLoginModal()">去登录</a></div>
  </div>
</div>`;
  var wrap = document.createElement('div');
  wrap.innerHTML = html;
  document.body.appendChild(wrap);

  // ---------- 工具 ----------
  function el(id) { return document.getElementById(id); }
  var toastTimer = null;
  function lmToast(msg, err) {
    var t = el('lmToast');
    if (!t) { t = document.createElement('div'); t.id = 'lmToast'; document.body.appendChild(t); }
    t.className = 'lm-toast' + (err ? ' lm-toast-err' : '');
    t.textContent = msg;
    t.style.display = 'block';
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { t.style.display = 'none'; }, 2600);
  }
  function open(id) {
    var m = el(id);
    if (!m) return;
    m.classList.add('lm-open');
    document.body.style.overflow = 'hidden';
  }
  function close(id) {
    var m = el(id);
    if (m) m.classList.remove('lm-open');
    if (!document.querySelector('.lm-overlay.lm-open')) document.body.style.overflow = '';
  }
  function post(path, body) {
    return fetch('/api' + path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    }).then(function (r) { return r.json(); });
  }

  // ---------- 登录 ----------
  window.showLoginModal = function () {
    open('lmLoginModal');
    el('lmLoginError').style.display = 'none';
    el('lmLoginUser').value = '';
    el('lmLoginPass').value = '';
    setTimeout(function () { try { el('lmLoginUser').focus(); } catch (e) {} }, 30);
  };
  window.closeLoginModal = function () { close('lmLoginModal'); };

  window.doLogin = function () {
    var username = el('lmLoginUser').value.trim();
    var password = el('lmLoginPass').value;
    var errEl = el('lmLoginError');
    if (!username || !password) {
      errEl.textContent = '请填写完整';
      errEl.style.display = 'block';
      return;
    }
    post('/login', { username: username, password: password }).then(function (d) {
      if (d && d.token) {
        localStorage.setItem('xingyue_token', d.token);
        localStorage.setItem('xingyue_user', JSON.stringify({ username: d.username, role: d.role || 'user' }));
        close('lmLoginModal');
        var handled = false;
        try { if (typeof window.__lmAfterLogin === 'function') handled = window.__lmAfterLogin(d) === true; } catch (e) {}
        if (!handled) location.reload();
      } else {
        errEl.textContent = '';
        errEl.style.display = 'none';
        lmToast((d && d.error) || '用户名或密码错误', true);
      }
    }).catch(function () { lmToast('连接失败', true); });
  };

  // ---------- 注册 ----------
  var regTimer = null;
  window.showRegisterModal = function () {
    open('lmRegisterModal');
    el('lmRegisterError').style.display = 'none';
    el('lmRegEmail').value = '';
    el('lmRegCode').value = '';
    el('lmRegPassword').value = '';
    el('lmSendCodeBtn').disabled = false;
    el('lmSendCodeBtn').textContent = '获取验证码';
    if (regTimer) { clearInterval(regTimer); regTimer = null; }
  };
  window.closeRegisterModal = function () {
    close('lmRegisterModal');
    if (regTimer) { clearInterval(regTimer); regTimer = null; }
    el('lmSendCodeBtn').disabled = false;
    el('lmSendCodeBtn').textContent = '获取验证码';
  };
  window.sendVerifyCode = function () {
    var email = el('lmRegEmail').value.trim();
    if (!email || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) { lmToast('请输入正确的邮箱地址', true); return; }
    var btn = el('lmSendCodeBtn');
    btn.disabled = true;
    btn.textContent = '检查中...';
    post('/check-email', { email: email }).then(function (check) {
      if (check && check.exists) {
        lmToast('该邮箱已被注册', true);
        btn.disabled = false; btn.textContent = '获取验证码';
        return;
      }
      btn.textContent = '发送中...';
      return post('/send-code', { email: email }).then(function (data) {
        if (data && data.ok) {
          lmToast('验证码已发送到 ' + email);
          var count = 60;
          btn.textContent = count + 's';
          if (regTimer) clearInterval(regTimer);
          regTimer = setInterval(function () {
            count--;
            if (count <= 0) {
              clearInterval(regTimer); regTimer = null;
              btn.disabled = false; btn.textContent = '重新获取';
            } else btn.textContent = count + 's';
          }, 1000);
        } else {
          lmToast((data && data.error) || '发送失败', true);
          btn.disabled = false; btn.textContent = '获取验证码';
        }
      });
    }).catch(function () {
      btn.disabled = false; btn.textContent = '获取验证码';
      lmToast('请求失败', true);
    });
  };
  window.doRegister = function () {
    var email = el('lmRegEmail').value.trim();
    var code = el('lmRegCode').value.trim();
    var password = el('lmRegPassword').value;
    if (!email || !code || !password) { lmToast('请填写完整信息', true); return; }
    if (password.length < 6) { lmToast('密码至少6位', true); return; }
    var nickname = '';
    try { nickname = (el('lmRegNickname') || {}).value ? el('lmRegNickname').value.trim() : ''; } catch (e) {}
    post('/register', { email: email, password: password, code: code, nickname: nickname }).then(function (data) {
      if (data && data.ok) {
        lmToast('注册成功，请登录');
        close('lmRegisterModal');
        showLoginModal();
        el('lmLoginUser').value = email;
      } else {
        lmToast((data && data.error) || '注册失败', true);
      }
    }).catch(function () { lmToast('请求失败', true); });
  };

  // ---------- 找回密码 ----------
  var resetTimer = null;
  window.showResetPassModal = function () {
    open('lmResetModal');
    el('lmResetError').style.display = 'none';
    el('lmResetEmail').value = '';
    el('lmResetCode').value = '';
    el('lmResetPassword').value = '';
    el('lmResetCodeBtn').disabled = false;
    el('lmResetCodeBtn').textContent = '获取验证码';
    if (resetTimer) { clearInterval(resetTimer); resetTimer = null; }
  };
  window.closeResetPassModal = function () {
    close('lmResetModal');
    if (resetTimer) { clearInterval(resetTimer); resetTimer = null; }
    el('lmResetCodeBtn').disabled = false;
    el('lmResetCodeBtn').textContent = '获取验证码';
  };
  window.sendResetCode = function () {
    var email = el('lmResetEmail').value.trim();
    if (!email || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) { lmToast('请输入正确的邮箱地址', true); return; }
    var btn = el('lmResetCodeBtn');
    btn.disabled = true;
    btn.textContent = '检查中...';
    post('/check-email', { email: email }).then(function (check) {
      if (check && !check.exists) {
        lmToast('该邮箱未注册', true);
        btn.disabled = false; btn.textContent = '获取验证码';
        return;
      }
      btn.textContent = '发送中...';
      return post('/send-code', { email: email }).then(function (data) {
        if (data && data.ok) {
          lmToast('验证码已发送到 ' + email);
          var count = 60;
          btn.textContent = count + 's';
          if (resetTimer) clearInterval(resetTimer);
          resetTimer = setInterval(function () {
            count--;
            if (count <= 0) {
              clearInterval(resetTimer); resetTimer = null;
              btn.disabled = false; btn.textContent = '重新获取';
            } else btn.textContent = count + 's';
          }, 1000);
        } else {
          lmToast((data && data.error) || '发送失败', true);
          btn.disabled = false; btn.textContent = '获取验证码';
        }
      });
    }).catch(function () {
      btn.disabled = false; btn.textContent = '获取验证码';
      lmToast('请求失败', true);
    });
  };
  window.doResetPass = function () {
    var email = el('lmResetEmail').value.trim();
    var code = el('lmResetCode').value.trim();
    var newPassword = el('lmResetPassword').value;
    if (!email || !code || !newPassword) { lmToast('请填写完整信息', true); return; }
    if (newPassword.length < 6) { lmToast('密码至少6位', true); return; }
    post('/reset-password', { email: email, code: code, newPassword: newPassword }).then(function (data) {
      if (data && data.ok) {
        lmToast('密码已重置，请登录');
        close('lmResetModal');
        showLoginModal();
        el('lmLoginUser').value = email;
      } else {
        lmToast((data && data.error) || '重置失败', true);
      }
    }).catch(function () { lmToast('请求失败', true); });
  };

  // ---------- 交互细节：回车 / 点遮罩 / Esc ----------
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Enter') {
      var openId = (document.querySelector('.lm-overlay.lm-open') || {}).id;
      if (openId === 'lmLoginModal') doLogin();
    }
    if (e.key === 'Escape') {
      ['lmLoginModal', 'lmRegisterModal', 'lmResetModal'].forEach(function (id) {
        var m = el(id);
        if (m && m.classList.contains('lm-open')) {
          if (id === 'lmLoginModal') closeLoginModal();
          else if (id === 'lmRegisterModal') closeRegisterModal();
          else closeResetPassModal();
        }
      });
    }
  });
  document.querySelectorAll('.lm-overlay').forEach(function (m) {
    m.addEventListener('click', function (e) {
      if (e.target !== m) return;
      if (m.id === 'lmLoginModal') closeLoginModal();
      else if (m.id === 'lmRegisterModal') closeRegisterModal();
      else closeResetPassModal();
    });
  });
})();
