/* 星玥未眠 · 页面级悬浮滚动条
 * 原生页面滚动条已在 ui-enhance.css 中隐藏，这里在视口右侧画一条 4px 的悬浮滑块：
 * 位置 fixed、不参与布局，因此永远不会把页面撑宽或溢出面板。
 */
(function () {
  'use strict';
  if (window.__xySbReady) return;
  window.__xySbReady = true;

  var W_IDLE = 4, W_HOVER = 6, MIN_H = 28, FADE_MS = 800, HIT = 12;

  var thumb = null, hideTimer = 0, pollTimer = 0;
  var dragging = false, dragY0 = 0, dragScroll0 = 0, dragMaxScroll = 0, dragMaxTop = 0;
  var lastY = -999, lastH = -999, lastOp = '';

  function page() { return document.scrollingElement || document.documentElement; }
  function scrollTop() { return window.pageYOffset || page().scrollTop || 0; }
  function maxScroll() { return Math.max(0, page().scrollHeight - window.innerHeight); }

  function compute() {
    var ms = maxScroll();
    if (ms <= 2) return null;
    var ch = window.innerHeight;
    var h = Math.max(MIN_H, Math.round(ch * ch / (ch + ms)));
    var maxTop = ch - h;
    var top = Math.round((scrollTop() / ms) * maxTop);
    return { h: h, top: Math.max(0, Math.min(maxTop, top)), maxTop: maxTop, ms: ms };
  }

  function paint() {
    if (!thumb) return;
    var m = compute();
    if (!m) { thumb.style.opacity = '0'; lastOp = '0'; return; }
    if (m.h !== lastH) { thumb.style.height = m.h + 'px'; lastH = m.h; }
    if (m.top !== lastY) { thumb.style.top = m.top + 'px'; lastY = m.top; }
  }

  function setVisible(on) {
    if (!thumb) return;
    var v = on ? '1' : '0';
    if (v !== lastOp) { thumb.style.opacity = v; lastOp = v; }
  }

  function show(sticky) {
    paint();
    setVisible(true);
    clearTimeout(hideTimer);
    if (!sticky) {
      hideTimer = setTimeout(function () { if (!dragging) setVisible(false); }, FADE_MS);
    }
  }

  function nearThumb(e) {
    if (!thumb) return false;
    return e.clientX >= window.innerWidth - HIT && e.clientY >= lastY - 6 && e.clientY <= lastY + lastH + 6;
  }

  function onDown(e) {
    if (!nearThumb(e)) return;
    var m = compute();
    if (!m) return;
    dragging = true;
    dragY0 = e.clientY;
    dragScroll0 = scrollTop();
    dragMaxTop = m.maxTop;
    dragMaxScroll = m.ms;
    if (thumb) { thumb.classList.add('drag'); thumb.style.width = W_HOVER + 'px'; }
    show(true);
    e.preventDefault();
    e.stopPropagation();
  }

  function onMove(e) {
    if (dragging) {
      var dy = e.clientY - dragY0;
      var ratio = dragMaxTop > 0 ? dy / dragMaxTop : 0;
      var target = dragScroll0 + ratio * dragMaxScroll;
      window.scrollTo(0, Math.max(0, Math.min(dragMaxScroll, target)));
      paint();
      e.preventDefault();
      return;
    }
    if (!thumb) return;
    if (e.clientX >= window.innerWidth - HIT) {
      thumb.classList.add('hover');
      show(true);
    } else if (thumb.classList.contains('hover')) {
      thumb.classList.remove('hover');
      show(false);
    }
  }

  function onUp() {
    if (!dragging) return;
    dragging = false;
    if (thumb) { thumb.classList.remove('drag'); thumb.style.width = W_IDLE + 'px'; }
    show(false);
  }

  function init() {
    thumb = document.createElement('div');
    thumb.id = 'xySbThumb';
    thumb.setAttribute('aria-hidden', 'true');
    document.body.appendChild(thumb);
    paint();
    show(false);

    window.addEventListener('scroll', function () { show(false); }, { passive: true });
    document.addEventListener('scroll', function () { show(false); }, { passive: true, capture: true });
    window.addEventListener('wheel', function () { show(false); }, { passive: true });
    window.addEventListener('touchmove', function () { show(false); }, { passive: true });
    window.addEventListener('resize', function () { lastY = -999; lastH = -999; paint(); show(false); }, { passive: true });
    document.addEventListener('mousemove', onMove, { passive: false });
    document.addEventListener('mousedown', onDown, { passive: false, capture: true });
    document.addEventListener('mouseup', onUp, { passive: true, capture: true });

    // 兜底轮询：极轻（120ms 一次，只做数值比较），保证懒加载/程序化滚动时也能跟上
    pollTimer = setInterval(function () {
      var m = compute();
      if (!m) { if (lastOp !== '0') setVisible(false); lastH = -999; return; }
      if (m.h !== lastH) { thumb.style.height = m.h + 'px'; lastH = m.h; }
      if (m.top !== lastY) {
        thumb.style.top = m.top + 'px'; lastY = m.top;
        if (lastOp !== '1') show(false); else clearTimeout(hideTimer);
      }
    }, 120);
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();

/* ===== 光标兜底 =====
 * 目的：让所有"本该是自定义小手指/文本光标"的元素都用 /cur 里的图，
 * 不被页面自身零散的 .xxx{cursor:pointer} 规则顶回系统样式。
 *
 * 做法不是塞 CSS 属性选择器（那要靠扫描打标记、容易漏掉后来才渲染的节点），
 * 而是在捕获阶段拦截 mouseover，直接给"当前鼠标所在元素"写内联 cursor。
 * 内联样式带 !important 是最高优先级，一定压过页面自己的类规则；
 * 鼠标一移开就清掉标记，不会长期污染 DOM。
 */
(function () {
  'use strict';
  if (window.__xyCursorFix && window.__xyCursorFix.v === 2) return;
  if (window.__xyCursorFix && window.__xyCursorFix.destroy) {
    try { window.__xyCursorFix.destroy(); } catch (e) {}
  }

  var CUR = {
    default:   ['/cur/default.png?v=3',    '0 0',  'auto'],
    pointer:   ['/cur/pointer.png?v=3',    '11 5', 'pointer'],
    text:      ['/cur/text.png?v=3',       '15 15','text'],
    move:      ['/cur/move.png?v=3',       '15 16','move'],
    grab:      ['/cur/hand.png?v=3',       '2 2',  'grab'],
    grabbing:  ['/cur/hand.png?v=3',       '2 2',  'grabbing'],
    crosshair: ['/cur/crosshair.png?v=3',  '16 16','crosshair'],
    copy:      ['/cur/copy.png?v=3',       '15 4', 'copy'],
    help:      ['/cur/help.png?v=3',       '1 1',  'help'],
    wait:      ['/cur/busy.png?v=3',       '16 16','wait'],
    progress:  ['/cur/working.png?v=3',    '0 0',  'progress'],
    'not-allowed': ['/cur/notallowed.png?v=3','15 15','not-allowed'],
    ns:   ['/cur/ns.png?v=3',   '16 15','ns-resize'],
    ew:   ['/cur/ew.png?v=3',   '15 16','ew-resize'],
    nwse: ['/cur/nwse.png?v=3', '15 16','nwse-resize'],
    nesw: ['/cur/nesw.png?v=3', '16 16','nesw-resize']
  };

  function css(k) {
    var c = CUR[k] || CUR.default;
    return 'url("' + c[0] + '") ' + c[1] + ', ' + c[2];
  }

  var POINTER_TAGS = { A: 1, BUTTON: 1, LABEL: 1, SELECT: 1, SUMMARY: 1, VIDEO: 1, AUDIO: 1 };
  var POINTER_TYPES = { submit: 1, button: 1, reset: 1, checkbox: 1, radio: 1, file: 1, color: 1, range: 1 };
  var TEXT_TAGS = { TEXTAREA: 1 };
  var TEXT_TYPES = { text: 1, search: 1, password: 1, email: 1, url: 1, tel: 1, number: 1,
                     date: 1, 'datetime-local': 1, time: 1, month: 1, week: 1 };

  // 系统光标关键字 → 我们的光标种类。
  // 页面里大量元素是「普通 CSS/inline 写 cursor:pointer」的，点不点名靠猜总会漏，
  // 所以最后一步直接读浏览器算出来的值，只要是系统光标就换掉。
  var KEYMAP = {
    'pointer': 'pointer', 'text': 'text', 'move': 'move', 'all-scroll': 'move',
    'grab': 'grab', 'grabbing': 'grabbing', 'crosshair': 'crosshair', 'copy': 'copy',
    'alias': 'copy', 'cell': 'crosshair', 'help': 'help', 'context-menu': 'pointer',
    'wait': 'wait', 'progress': 'progress', 'not-allowed': 'not-allowed', 'no-drop': 'not-allowed',
    'ns-resize': 'ns', 'ew-resize': 'ew', 'nwse-resize': 'nwse', 'nesw-resize': 'nesw',
    'col-resize': 'ew', 'row-resize': 'ns', 'n-resize': 'ns', 's-resize': 'ns',
    'e-resize': 'ew', 'w-resize': 'ew', 'ne-resize': 'nesw', 'sw-resize': 'nesw',
    'nw-resize': 'nwse', 'se-resize': 'nwse', 'zoom-in': 'crosshair', 'zoom-out': 'crosshair'
  };

  /** 读元素最终生效的光标：已是我们自己的 url(...) 就返回 null（别自我覆盖）。 */
  function computedKind(el) {
    var cs;
    try { cs = window.getComputedStyle(el); } catch (e) { return null; }
    var v = (cs && cs.cursor) || '';
    if (!v) return null;
    if (v.indexOf('url(') === 0) return null;   // 已经换成自定义图了
    v = v.split(',')[0].trim().toLowerCase();
    return KEYMAP[v] || null;
  }

  function cursorFor(el) {
    if (!el || el.nodeType !== 1) return null;
    var tag = el.tagName;

    // 显式声明优先（页面作者用意就是这些）
    if (el.classList) {
      if (el.classList.contains('cursor-pointer') || el.classList.contains('clickable')) return 'pointer';
      if (el.classList.contains('cursor-text')) return 'text';
      if (el.classList.contains('cursor-not-allowed') || el.classList.contains('not-allowed')) return 'not-allowed';
      if (el.classList.contains('cursor-move') || el.classList.contains('dragging')) return 'move';
      if (el.classList.contains('grab') || el.classList.contains('drag-handle')) return 'grab';
      if (el.classList.contains('crosshair')) return 'crosshair';
      if (el.classList.contains('cursor-copy')) return 'copy';
      if (el.classList.contains('cursor-help') || el.classList.contains('help')) return 'help';
      if (el.classList.contains('busy')) return 'wait';
      if (el.classList.contains('loading')) return 'progress';
    }
    if (el.getAttribute && el.getAttribute('data-xy-cur')) {
      return el.getAttribute('data-xy-cur');
    }

    // 禁用态
    if (el.disabled || (el.getAttribute && el.getAttribute('aria-disabled') === 'true')) return 'not-allowed';

    if (POINTER_TAGS[tag]) return 'pointer';
    if (tag === 'INPUT') {
      var ty = (el.getAttribute('type') || 'text').toLowerCase();
      if (POINTER_TYPES[ty]) return 'pointer';
      if (TEXT_TYPES[ty]) return 'text';
      return 'text';
    }
    if (TEXT_TAGS[tag]) return 'text';
    if (el.isContentEditable) return 'text';
    if (el.hasAttribute && (el.hasAttribute('onclick') || el.hasAttribute('role') && el.getAttribute('role') === 'button')) {
      return 'pointer';
    }
    if (el.hasAttribute && el.hasAttribute('draggable') && el.getAttribute('draggable') === 'true') return 'move';
    // 兜底：页面用自己的规则/inline 声明了系统光标（.feature-card{cursor:pointer} 这类），
    // 这里读到什么就换成对应的自定义图。
    return computedKind(el);
  }

  var applied = null;

  function apply(el) {
    var k = cursorFor(el);
    if (!k) return false;
    if (applied === el) return true;
    if (applied) applied.style.removeProperty('cursor');
    applied = el;
    el.style.setProperty('cursor', css(k), 'important');
    return true;
  }

  function onOver(e) {
    var el = e.target;
    while (el && el.nodeType === 1) {
      if (apply(el)) return;
      el = el.parentElement;
    }
  }

  function onOut(e) {
    if (applied && (!e.relatedTarget || !applied.contains(e.relatedTarget))) {
      applied.style.removeProperty('cursor');
      applied = null;
    }
  }

  function destroy() {
    document.removeEventListener('mouseover', onOver, true);
    document.removeEventListener('mouseout', onOut, true);
    if (applied) { try { applied.style.removeProperty('cursor'); } catch (e) {} applied = null; }
  }

  function init() {
    document.addEventListener('mouseover', onOver, true);
    document.addEventListener('mouseout', onOut, true);
  }

  window.__xyCursorFix = { v: 2, destroy: destroy };

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
