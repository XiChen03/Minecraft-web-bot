/* 星玥未眠 · 主题跟随脚本
 * 1) 页面加载/返回主页过渡页：跟随当前页面主题（主页/博客 = blog_theme）
 * 2) 悬浮按钮面板 / 账号下拉菜单：跟随当前页面主题（主页 = 博客主题），不再跟随控制台
 * 3) 控制台页面(/admin)才使用 admin_theme
 * 4) 未设置主题时一律默认亮色（含皮肤站）
 */
(function () {
  if (window.__adminThemeSync) return;
  window.__adminThemeSync = true;

  // 当前页面是否使用亮色主题（与各页面自身的主题键保持一致）
  // 主页/博客：blog_theme；图床/文件库：imagehost_theme；皮肤站：mcskin_theme；控制台：admin_theme
  // 未设置时默认亮色。
  function pageThemeLight(p) {
    try {
      if (p === '/' || p === '') return localStorage.getItem('blog_theme') !== 'dark';
      if (p.indexOf('/blog') === 0) return localStorage.getItem('blog_theme') !== 'dark';
      if (p.indexOf('/image-hosting') === 0 || p.indexOf('/image-host-settings') === 0) return localStorage.getItem('imagehost_theme') !== 'dark';
      if (p.indexOf('/files') === 0 || p.indexOf('/file-library') === 0) return localStorage.getItem('imagehost_theme') !== 'dark';
      if (p.indexOf('/mcskin') === 0) return localStorage.getItem('mcskin_theme') !== 'dark';
      if (p === '/admin') { var a = localStorage.getItem('admin_theme'); return a === null || a === 'light'; }
    } catch (e) {}
    return true;
  }

  var root = document.documentElement;
  var path = location.pathname;
  var pageLight = pageThemeLight(path);
  if (pageLight) root.classList.add('page-light');

  // 面板/下拉菜单跟随当前页面主题：主页 = 博客主题；控制台才用 admin_theme
  root.classList.add('admin-theme-' + (pageLight ? 'light' : 'dark'));

  // 动态同步：主页/博客主题变化或控制台切换主题后立即生效
  function syncAdminTheme() {
    var light = pageThemeLight(location.pathname);
    root.classList.remove('admin-theme-light', 'admin-theme-dark');
    root.classList.add('admin-theme-' + (light ? 'light' : 'dark'));
  }
  window.__syncAdminTheme = syncAdminTheme;
  window.addEventListener('storage', function (e) {
    if (e.key === 'admin_theme' || e.key === 'blog_theme' || e.key === 'imagehost_theme' || e.key === 'mcskin_theme') syncAdminTheme();
  });

  var css = [
    /* ===== 过渡页：浅色（跟随页面主题） ===== */
    'html.page-light #loader-wrapper .loader-section,body.theme-light #loader-wrapper .loader-section{background:#faf5f5!important}',
    'html.page-light #loader-wrapper .loader .loader-text,body.theme-light #loader-wrapper .loader .loader-text{color:#3a2a2a!important}',
    'html.page-light #loader-wrapper .loader .loader-text .tip,body.theme-light #loader-wrapper .loader .loader-text .tip{color:#7a6060!important}',
    'html.page-light #loader-wrapper .loader .loader-circle,body.theme-light #loader-wrapper .loader .loader-circle{border-top-color:#e080a0!important}',
    'html.page-light #loader-wrapper .loader .loader-circle:before,body.theme-light #loader-wrapper .loader .loader-circle:before{border-top-color:#d06080!important}',
    'html.page-light #loader-wrapper .loader .loader-circle:after,body.theme-light #loader-wrapper .loader .loader-circle:after{border-top-color:#f093b3!important}',

    /* ===== 悬浮按钮面板（服务器状态/实时消息/快捷链接/教程/服主）：跟随控制台主题 ===== */
    'html.admin-theme-light .floating-panel{background:rgba(255,255,255,.97)!important;border-color:#f0e0e0!important;box-shadow:0 8px 40px rgba(0,0,0,.14)!important}',
    'html.admin-theme-light .floating-panel .panel-header{background:rgba(255,255,255,.97)!important;border-bottom-color:#f0e0e0!important}',
    'html.admin-theme-light .floating-panel .panel-header span{color:#3a2a2a!important}',
    'html.admin-theme-light .floating-panel .panel-header button{color:#7a6060!important}',
    'html.admin-theme-light .floating-panel .panel-header #floatUserDisplay{color:#7a6060!important}',
    /* 快捷链接 */
    'html.admin-theme-light #floatingNavList a.nav-btn{background:rgba(224,128,160,.10)!important;border-color:#f0e0e0!important;color:#3a2a2a!important}',
    'html.admin-theme-light #floatingNavList div{color:#7a6060!important}',
    /* 实时日志输入框 + 发送按钮 */
    'html.admin-theme-light #floatingMsgInputArea{border-top-color:#f0e0e0!important}',
    'html.admin-theme-light #webMsgInput{background:#fefafa!important;border-color:#f0e0e0!important;color:#3a2a2a!important}',
    'html.admin-theme-light #webMsgInput::placeholder{color:#b09898!important}',
    'html.admin-theme-light #floatingMsgInputArea button{background:#e080a0!important;color:#fff!important}',
    /* 教程 */
    'html.admin-theme-light #floatingGuideContent{color:#3a2a2a!important}',
    /* 教程面板 */
    'html.admin-theme-light .guide-nav{background:rgba(255,255,255,.97)!important;border-bottom-color:#f0e0e0!important}',
    'html.admin-theme-light .guide-nav button{background:rgba(224,128,160,.10)!important;border-color:#f0e0e0!important;color:#5a4444!important}',
    'html.admin-theme-light .guide-nav button:hover{border-color:#e080a0!important;color:#3a2a2a!important}',
    'html.admin-theme-light #floatingGuideContent{color:#3a2a2a!important}',
    'html.admin-theme-light .guide-section{background:#fefafa!important;border-color:#f0e0e0!important}',
    'html.admin-theme-light .guide-section h4{color:#3a2a2a!important}',
    'html.admin-theme-light .guide-section p,html.admin-theme-light .guide-section ul,html.admin-theme-light .guide-section li{color:#5a4444!important}',
    'html.admin-theme-light .guide-kbd{background:rgba(224,128,160,.14)!important;border-color:rgba(224,128,160,.35)!important;color:#b04e6e!important}',
    'html.admin-theme-light .guide-link{color:#d06080!important}',
    'html.admin-theme-light .guide-tip,html.admin-theme-light .guide-top{color:#7a6060!important}',
    /* 实时消息 */
    'html.admin-theme-light .floating-panel .msg-controls{border-bottom-color:#f0e0e0!important}',
    'html.admin-theme-light .floating-panel .msg-controls .filter-btn{color:#7a6060!important;border-color:#f0e0e0!important;background:transparent!important}',
    'html.admin-theme-light .floating-panel .msg-controls .filter-btn.active{background:#e080a0!important;color:#fff!important;border-color:#e080a0!important}',
    'html.admin-theme-light .floating-panel .msg-controls .search-input{background:#fefafa!important;color:#3a2a2a!important;border-color:#f0e0e0!important}',
    'html.admin-theme-light .floating-panel .msg-log{background:rgba(255,255,255,.97)!important}',
    'html.admin-theme-light .floating-panel .msg-log .msg-entry{border-bottom-color:#f0e0e0!important}',
    'html.admin-theme-light .floating-panel .msg-log .msg-time,html.admin-theme-light .floating-panel .msg-log .msg-nick,html.admin-theme-light .floating-panel .msg-log .msg-text{color:#3a2a2a!important}',
    'html.admin-theme-light .floating-panel .msg-log .empty-state{color:#7a6060!important}',
    'html.admin-theme-light .floating-panel .msg-log::-webkit-scrollbar-track{background:#fff!important}',
    'html.admin-theme-light .floating-panel .msg-log::-webkit-scrollbar-thumb{background:#e0c8d0!important}',

    /* 按钮反转：亮色主题→深底白字；暗色主题→浅底粉字 */
    /* ===== MOTD：默认随主题（亮色浅底粉字 / 暗色深底白字） ===== */
    'html.admin-theme-light #floatServerAddr{color:#3a2a2a!important}',
    'html.admin-theme-light #floatMotdCard{background:#fefafa!important;border-color:#f0e0e0!important}',
    'html.admin-theme-light #floatMotdIcon{background:#f5e8ec!important}',
    'html.admin-theme-light #floatMotdText{color:#e080a0!important}',
    'html.admin-theme-light #floatMotdInfo{color:#b08890!important}',
    'html.admin-theme-light #floatPlayerList{background:#fefafa!important}',
    'html.admin-theme-light #floatPlayerList div{color:#5a4444!important}',
    'html.admin-theme-light .motd-refresh-btn{background:rgba(224,128,160,.14)!important;border-color:#f0e0e0!important;color:#3a2a2a!important}',
    'html.admin-theme-dark #floatServerAddr{color:#fff!important}',
    'html.admin-theme-dark #floatMotdCard{background:rgba(20,20,34,.92)!important;border-color:#33334d!important}',
    'html.admin-theme-dark #floatMotdIcon{background:rgba(255,255,255,.08)!important}',
    'html.admin-theme-dark #floatMotdText{color:#fff!important}',
    'html.admin-theme-dark #floatMotdInfo{color:#d8d8ea!important}',
    'html.admin-theme-dark #floatPlayerList{background:rgba(20,20,34,.92)!important}',
    'html.admin-theme-dark #floatPlayerList div{color:#e0e0ee!important}',
    /* 手动切换：亮色=浅底粉字 / 暗色=深底白字（后置，优先级更高） */
    'html #floatMotdCard.motd-light{background:#fefafa!important;border-color:#f0e0e0!important}',
    'html #floatMotdCard.motd-light #floatMotdText{color:#e080a0!important}',
    'html #floatMotdCard.motd-light #floatMotdInfo{color:#b08890!important}',
    'html #floatMotdCard.motd-light #floatMotdIcon{background:#f5e8ec!important}',
    'html #floatPlayerList.motd-light{background:#fefafa!important}',
    'html #floatPlayerList.motd-light div{color:#5a4444!important}',
    'html #floatMotdCard.motd-dark{background:rgba(20,20,34,.92)!important;border-color:#33334d!important}',
    'html #floatMotdCard.motd-dark #floatMotdText{color:#fff!important}',
    'html #floatMotdCard.motd-dark #floatMotdInfo{color:#d8d8ea!important}',
    'html #floatMotdCard.motd-dark #floatMotdIcon{background:rgba(255,255,255,.08)!important}',
    'html #floatPlayerList.motd-dark{background:rgba(20,20,34,.92)!important}',
    'html #floatPlayerList.motd-dark div{color:#e0e0ee!important}',
    /* ===== 账号下拉菜单：跟随控制台主题 ===== */
    'html.admin-theme-light .user-dropdown{background:#fff!important;border-color:#f0e0e0!important;box-shadow:0 8px 30px rgba(0,0,0,.12)!important}',
    'html.admin-theme-light .user-dropdown .dropdown-item{color:#3a2a2a!important}',
    'html.admin-theme-light .user-dropdown .dropdown-item:hover{background:rgba(224,128,160,.12)!important}',
    'html.admin-theme-light .user-dropdown .dropdown-item.danger{color:#d05070!important}',
    'html.admin-theme-dark .user-dropdown{background:#1a1a2e!important;border-color:#2a2a3e!important;box-shadow:0 8px 30px rgba(0,0,0,.5)!important}',
    'html.admin-theme-dark .user-dropdown .dropdown-item{color:#ccc!important}',
    'html.admin-theme-dark .user-dropdown .dropdown-item:hover{background:rgba(255,255,255,.06)!important}',
    'html.admin-theme-dark .user-dropdown .dropdown-item.danger{color:#f44336!important}',

    /* ===== 账号按钮展开/收起指示 ===== */
    '.user-menu-trigger .user-menu-arrow::after{content:"\\25BE";display:inline-block;line-height:1;transform:translateY(-1px)}',
    '.user-menu-trigger.open .user-menu-arrow::after{content:"\\25B4"}'
  ].join('\n');

  var style = document.createElement('style');
  style.id = 'admin-theme-sync-style';
  style.textContent = css;
  (document.head || root).appendChild(style);
})();
