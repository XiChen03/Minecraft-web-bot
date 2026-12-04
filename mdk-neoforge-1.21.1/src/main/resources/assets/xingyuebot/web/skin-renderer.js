/**
 * SkinViewer - CSS 3D Minecraft Skin Renderer
 * Zero external dependencies. Uses CSS 3D transforms for proper 3D rendering.
 */
class SkinViewer {
  constructor(container, options = {}) {
    this.container = container;
    this.scale = options.scale || 4;
    this.model = 'default';
    this.skinUrl = '';
    this.capeUrl = '';
    this.rotX = -15;
    this.rotY = 30;
    this.zoom = 1;
    this.autoRotateId = null;
    this.interactive = options.interactive !== false;
    this.isDragging = false;
    this.lastMouse = { x: 0, y: 0 };
    this._charEl = null;

    container.style.perspective = '800px';
    container.style.overflow = 'hidden';
    container.style.display = 'flex';
    container.style.alignItems = 'center';
    container.style.justifyContent = 'center';
    container.style.userSelect = 'none';
    container.style.cursor = 'grab';

    this._onMouseDown = this._onMouseDown.bind(this);
    this._onMouseMove = this._onMouseMove.bind(this);
    this._onMouseUp = this._onMouseUp.bind(this);
    this._onWheel = this._onWheel.bind(this);
    if (this.interactive) {
      container.addEventListener('mousedown', this._onMouseDown);
      window.addEventListener('mousemove', this._onMouseMove);
      window.addEventListener('mouseup', this._onMouseUp);
      container.addEventListener('wheel', this._onWheel, { passive: false });
    }
  }

  loadSkin(url, model = 'default') {
    this.skinUrl = url;
    this.model = model;
    this._buildCharacter();
  }

  loadCape(url) {
    this.capeUrl = url;
    this._buildCharacter();
  }

  _buildCharacter() {
    if (this._charEl) this._charEl.remove();
    this._charEl = document.createElement('div');
    this._charEl.style.cssText = 'position:relative;transform-style:preserve-3d';
    this.container.appendChild(this._charEl);
    this._render();
  }

  _render() {
    if (!this._charEl || !this.skinUrl) return;
    const s = this.scale;
    const skin = this.skinUrl;
    const isAlex = this.model === 'alex';
    const armW = isAlex ? 3 : 4;

    this._charEl.innerHTML = '';
    this._charEl.style.transform = `scale(${this.zoom}) rotateX(${this.rotX}deg) rotateY(${this.rotY}deg) translateZ(-${s * 8}px)`;
    // 濡€崇€烽崙鐘辩秿娑擃厼绺鹃崷?y=+2閿涘牆銇旀�?-14閿涘矁鍓兼惔?+18閿涘绱濋崥鎴滅瑐鐞涖儱浼╂担鑳潒鐟欏鐪虫�?    this._charEl.style.marginTop = `${-2 * s * this.zoom}px`;

    // Helper: create a centered face div
    // w,h: face size in MC pixels; tx,ty,tz: offset from part center in MC pixels; rx,ry: rotation
    const mkFace = (w, h, tx, ty, tz, rx, ry, bgX, bgY) => {
      const d = document.createElement('div');
      const ws = w * s, hs = h * s;
      d.style.cssText = `position:absolute;width:${ws}px;height:${hs}px;` +
        `left:50%;top:50%;margin-left:${-ws / 2}px;margin-top:${-hs / 2}px;` +
        `background-image:url(${skin});background-size:${64 * s}px ${64 * s}px;` +
        `background-position:${-bgX * s}px ${-bgY * s}px;` +
        `backface-visibility:hidden;image-rendering:pixelated`;
      let tf = `translateX(${tx * s}px) translateY(${ty * s}px)`;
      if (tz) tf += ` translateZ(${tz * s}px)`;
      if (ry) tf += ` rotateY(${ry}deg)`;
      if (rx) tf += ` rotateX(${rx}deg)`;
      d.style.transform = tf;
      return d;
    };

    // Helper: create a body part (cube) centered at (cx, cy) in MC pixels
    const mkCube = (w, h, d, cx, cy, uxFn) => {
      const part = document.createElement('div');
      part.style.cssText = `position:absolute;width:0;height:0;left:50%;top:50%;` +
        `margin-left:${cx * s}px;margin-top:${cy * s}px;transform-style:preserve-3d`;
      const uvs = uxFn();
      // Front face (w鑴砲 at z=+d/2)
      part.appendChild(mkFace(w, h, 0, 0, d / 2, 0, 0, uvs.front.x, uvs.front.y));
      // Back face (w鑴砲 at z=-d/2, rotated 180�?
      part.appendChild(mkFace(w, h, 0, 0, d / 2, 0, 180, uvs.back.x, uvs.back.y));
      // Left face (d鑴砲 at x=-w/2, rotated -90�?
      part.appendChild(mkFace(d, h, -w / 2, 0, 0, 0, -90, uvs.left.x, uvs.left.y));
      // Right face (d鑴砲 at x=+w/2, rotated 90�?
      part.appendChild(mkFace(d, h, w / 2, 0, 0, 0, 90, uvs.right.x, uvs.right.y));
      // Top face (w鑴砫 at y=-h/2, rotated 90�?X)
      part.appendChild(mkFace(w, d, 0, -h / 2, 0, 90, 0, uvs.top.x, uvs.top.y));
      // Bottom face (w鑴砫 at y=+h/2, rotated -90�?X)
      part.appendChild(mkFace(w, d, 0, h / 2, 0, -90, 0, uvs.bottom.x, uvs.bottom.y));
      this._charEl.appendChild(part);
    };

    // === Head (8�?�?) center at (0, -10) ===
    mkCube(8, 8, 8, 0, -10, () => ({
      front: { x: 8, y: 8 }, back: { x: 24, y: 8 },
      left: { x: 16, y: 8 }, right: { x: 0, y: 8 },
      top: { x: 8, y: 0 }, bottom: { x: 16, y: 0 }
    }));

    // === Body (8�?2�?) center at (0, 0) ===
    mkCube(8, 12, 4, 0, 0, () => ({
      front: { x: 20, y: 20 }, back: { x: 28, y: 20 },
      left: { x: 24, y: 20 }, right: { x: 16, y: 20 },
      top: { x: 20, y: 16 }, bottom: { x: 28, y: 16 }
    }));

    // === Right Arm (armW�?2�?) center at (-6, 0) Steve / (-5.5, 0) Alex ===
    const rArmCx = isAlex ? -5.5 : -6;
    if (isAlex) {
      mkCube(3, 12, 4, rArmCx, 0, () => ({
        front: { x: 44, y: 20 }, back: { x: 53, y: 20 },
        left: { x: 47, y: 20 }, right: { x: 40, y: 20 },
        top: { x: 44, y: 16 }, bottom: { x: 47, y: 16 }
      }));
    } else {
      mkCube(4, 12, 4, rArmCx, 0, () => ({
        front: { x: 44, y: 20 }, back: { x: 52, y: 20 },
        left: { x: 48, y: 20 }, right: { x: 40, y: 20 },
        top: { x: 44, y: 16 }, bottom: { x: 48, y: 16 }
      }));
    }

    // === Left Arm (armW�?2�?) center at (+6, 0) Steve / (+5.5, 0) Alex ===
    const lArmCx = isAlex ? 5.5 : 6;
    if (isAlex) {
      mkCube(3, 12, 4, lArmCx, 0, () => ({
        front: { x: 36, y: 52 }, back: { x: 40, y: 52 },
        left: { x: 43, y: 52 }, right: { x: 33, y: 52 },
        top: { x: 36, y: 48 }, bottom: { x: 39, y: 48 }
      }));
    } else {
      mkCube(4, 12, 4, lArmCx, 0, () => ({
        front: { x: 36, y: 52 }, back: { x: 44, y: 52 },
        left: { x: 40, y: 52 }, right: { x: 32, y: 52 },
        top: { x: 36, y: 48 }, bottom: { x: 40, y: 48 }
      }));
    }

    // === Right Leg (4�?2�?) center at (-2, 12) ===
    mkCube(4, 12, 4, -2, 12, () => ({
      front: { x: 4, y: 20 }, back: { x: 12, y: 20 },
      left: { x: 8, y: 20 }, right: { x: 0, y: 20 },
      top: { x: 4, y: 16 }, bottom: { x: 8, y: 16 }
    }));

    // === Left Leg (4�?2�?) center at (+2, 12) ===
    mkCube(4, 12, 4, 2, 12, () => ({
      front: { x: 20, y: 52 }, back: { x: 24, y: 52 },
      left: { x: 28, y: 52 }, right: { x: 16, y: 52 },
      top: { x: 20, y: 48 }, bottom: { x: 24, y: 48 }
    }));

    // === Overlay Layer (slightly larger, offset UVs) ===
    const overlayEl = document.createElement('div');
    overlayEl.style.cssText = 'position:absolute;width:0;height:0;left:50%;top:50%;transform-style:preserve-3d;opacity:0.9';
    this._charEl.appendChild(overlayEl);

    const mkOverlay = (w, h, d, cx, cy, uxFn) => {
      const ow = w + 1, oh = h + 1, od = d + 1;
      const part = document.createElement('div');
      part.style.cssText = `position:absolute;width:0;height:0;left:50%;top:50%;` +
        `margin-left:${cx * s}px;margin-top:${cy * s}px;transform-style:preserve-3d`;
      const uvs = uxFn();
      const of = (fw, fh, tx, ty, tz, rx, ry, bgX, bgY) => {
        const dd = document.createElement('div');
        const ws2 = fw * s, hs2 = fh * s;
        dd.style.cssText = `position:absolute;width:${ws2}px;height:${hs2}px;` +
          `left:50%;top:50%;margin-left:${-ws2 / 2}px;margin-top:${-hs2 / 2}px;` +
          `background-image:url(${skin});background-size:${64 * s}px ${64 * s}px;` +
          `background-position:${-bgX * s}px ${-bgY * s}px;image-rendering:pixelated`;
        let tf = `translateX(${tx * s}px) translateY(${ty * s}px)`;
        if (tz) tf += ` translateZ(${tz * s}px)`;
        if (ry) tf += ` rotateY(${ry}deg)`;
        if (rx) tf += ` rotateX(${rx}deg)`;
        dd.style.transform = tf;
        return dd;
      };
      part.appendChild(of(ow, oh, 0, 0, od / 2, 0, 0, uvs.front.x, uvs.front.y));
      part.appendChild(of(ow, oh, 0, 0, od / 2, 0, 180, uvs.back.x, uvs.back.y));
      part.appendChild(of(od, oh, -ow / 2, 0, 0, 0, -90, uvs.left.x, uvs.left.y));
      part.appendChild(of(od, oh, ow / 2, 0, 0, 0, 90, uvs.right.x, uvs.right.y));
      part.appendChild(of(ow, od, 0, -oh / 2, 0, 90, 0, uvs.top.x, uvs.top.y));
      part.appendChild(of(ow, od, 0, oh / 2, 0, -90, 0, uvs.bottom.x, uvs.bottom.y));
      overlayEl.appendChild(part);
    };

    // Head overlay
    mkOverlay(8, 8, 8, 0, -10, () => ({
      front: { x: 40, y: 8 }, back: { x: 48, y: 8 },
      left: { x: 32, y: 8 }, right: { x: 56, y: 8 },
      top: { x: 40, y: 0 }, bottom: { x: 48, y: 0 }
    }));
    // Body overlay
    mkOverlay(8, 12, 4, 0, 0, () => ({
      front: { x: 20, y: 36 }, back: { x: 28, y: 36 },
      left: { x: 24, y: 36 }, right: { x: 16, y: 36 },
      top: { x: 20, y: 32 }, bottom: { x: 28, y: 32 }
    }));
    // Right arm overlay
    const rOvCx = isAlex ? -5.5 : -6;
    const rOvW = isAlex ? 3 : 4;
    mkOverlay(rOvW, 12, 4, rOvCx, 0, () => ({
      front: { x: 44, y: 36 }, back: { x: 52, y: 36 },
      left: { x: 48, y: 36 }, right: { x: 40, y: 36 },
      top: { x: 44, y: 32 }, bottom: { x: 48, y: 32 }
    }));
    // Left arm overlay
    const lOvCx = isAlex ? 5.5 : 6;
    mkOverlay(rOvW, 12, 4, lOvCx, 0, () => ({
      front: { x: 52, y: 52 }, back: { x: 60, y: 52 },
      left: { x: 56, y: 52 }, right: { x: 48, y: 52 },
      top: { x: 52, y: 48 }, bottom: { x: 56, y: 48 }
    }));
    // Right leg overlay
    mkOverlay(4, 12, 4, -2, 12, () => ({
      front: { x: 4, y: 36 }, back: { x: 12, y: 36 },
      left: { x: 8, y: 36 }, right: { x: 0, y: 36 },
      top: { x: 4, y: 32 }, bottom: { x: 8, y: 32 }
    }));
    // Left leg overlay
    mkOverlay(4, 12, 4, 2, 12, () => ({
      front: { x: 20, y: 52 }, back: { x: 24, y: 52 },
      left: { x: 28, y: 52 }, right: { x: 16, y: 52 },
      top: { x: 20, y: 48 }, bottom: { x: 24, y: 48 }
    }));

    // === Cape (10�?6�?) on back, behind body ===
    if (this.capeUrl) {
      const cape = document.createElement('div');
      cape.style.cssText = `position:absolute;width:0;height:0;left:50%;top:50%;` +
        `margin-left:${0}px;margin-top:${0}px;transform-style:preserve-3d`;
      const capeStyle = `background-image:url(${this.capeUrl});background-size:${64 * s}px ${32 * s}px;image-rendering:pixelated;backface-visibility:hidden`;
      const mkCapeFace = (w, h, tx, ty, tz, rx, ry, bgX, bgY) => {
        const d = document.createElement('div');
        const ws = w * s, hs = h * s;
        d.style.cssText = `position:absolute;width:${ws}px;height:${hs}px;` +
          `left:50%;top:50%;margin-left:${-ws / 2}px;margin-top:${-hs / 2}px;` +
          `${capeStyle};background-position:${-bgX * s}px ${-bgY * s}px`;
        let tf = `translateX(${tx * s}px) translateY(${ty * s}px)`;
        if (tz) tf += ` translateZ(${tz * s}px)`;
        if (ry) tf += ` rotateY(${ry}deg)`;
        if (rx) tf += ` rotateX(${rx}deg)`;
        d.style.transform = tf;
        return d;
      };
      cape.appendChild(mkCapeFace(10, 16, 0, 0, -3, 0, 0, 0, 0));
      cape.appendChild(mkCapeFace(10, 16, 0, 0, -2.5, 0, 180, 20, 0));
      cape.appendChild(mkCapeFace(1, 16, -5, 0, -2.5, 0, -90, 11, 0));
      cape.appendChild(mkCapeFace(1, 16, 5, 0, -2.5, 0, 90, 19, 0));
      cape.appendChild(mkCapeFace(10, 1, 0, -8, -2.5, 90, 0, 0, 16));
      cape.appendChild(mkCapeFace(10, 1, 0, 8, -2.5, -90, 0, 10, 16));
      this._charEl.appendChild(cape);
    }
  }

  setRotation(x, y) { this.rotX = x; this.rotY = y; this._render(); }

  startAutoRotate(speed = 0.5) {
    this.stopAutoRotate();
    this.autoRotateSpeed = speed;
    const tick = () => {
      this.rotY += this.autoRotateSpeed;
      this._render();
      this.autoRotateId = requestAnimationFrame(tick);
    };
    this.autoRotateId = requestAnimationFrame(tick);
  }

  stopAutoRotate() {
    if (this.autoRotateId !== null) {
      cancelAnimationFrame(this.autoRotateId);
      this.autoRotateId = null;
    }
  }

  dispose() {
    this.stopAutoRotate();
    this.container.removeEventListener('mousedown', this._onMouseDown);
    window.removeEventListener('mousemove', this._onMouseMove);
    window.removeEventListener('mouseup', this._onMouseUp);
    this.container.removeEventListener('wheel', this._onWheel);
    if (this._charEl) this._charEl.remove();
    this._charEl = null;
  }

  _onMouseDown(e) {
    this.isDragging = true;
    this.lastMouse = { x: e.clientX, y: e.clientY };
    this.stopAutoRotate();
    this.container.style.cursor = 'grabbing';
  }

  _onMouseMove(e) {
    if (!this.isDragging) return;
    const dx = e.clientX - this.lastMouse.x;
    const dy = e.clientY - this.lastMouse.y;
    this.rotY += dx * 0.5;
    this.rotX += dy * 0.5;
    this.rotX = Math.max(-90, Math.min(90, this.rotX));
    this.lastMouse = { x: e.clientX, y: e.clientY };
    this._render();
  }

  _onMouseUp() {
    this.isDragging = false;
    this.container.style.cursor = 'grab';
  }

  _onWheel(e) {
    e.preventDefault();
    this.zoom = Math.max(0.3, Math.min(3, this.zoom - e.deltaY * 0.001));
    this._render();
  }
}

// === Skin/Cape card renderer ===
const DEFAULT_STEVE = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAAXNSR0IArs4c6QAAAARnQU1BAACxjwv8YQUAAAAJcEhZcwAADsMAAA7DAcdvqGQAAAHGSURBVHhe7ZkxTsNAFERdIQ5AQUWNuAASQhFVDkFNkyZ1Co6B0nCXXIArcBcjo0m0+z3Z9c9KXq8yT3oF2vX3zO+IuxwvTw99iRjTLqyUR4xpF1bKI8a0CyvlEWPahZXyiDHtwkp5xJh2YaU8Yky7sFIeMWa5sNBzihj1YKHmFDHqwUKd8+f78192dqmIUQ8WKvRY+pzsGY+IUQ8WKnQoOfC6+42KD38PsGc8IkY9WKjQsDSTPeMRMerBQoWy0qHsGY+IUQ8WKvRYcrt+jgzPSkSMBXG37T3erN8ju8Mh0p5b8dbpZObjVgGkZMpRgExAK946ncx83CqAlEw5CpAJaMVbp5OZj1sFkJIpRwEyAa1463Qy83HLgSl0//gVac+ttx+7SBvQagNbkerEaP5+H2nPc/PGmEJagBagBZQtYLNJagNakerEaL4WoAVoActegDOgFalOhP95XiLGJDCFrm4Bq9VbX6ItqAW0tgAhhBBCCCGEEEKIYsjPZkktmQ8puLVgWMmUFi1AC2hsAabQ3D+rI0VFTCEtQAvQArQALUAL0AImL4B90PSIFBUxha5uAeyTuUdWyiNi1IOV8shKeUSMC+m6Pw9nhEwwdoBiAAAAAElFTkSuQmCC';

// === 缩略图缓存 + 离屏渲染（卡片预览用） ===
const THUMB_PX = 384;               // 离屏渲染目标高度（设备像素，约 2x 卡片）
const THUMB_CACHE = new Map();      // type|url -> Promise<dataURL>
const THUMB_CACHE_MAX = 400;
const TS_PAD = 0.75;
const TS_ISO_H = 0.5, TS_ISO_V = 0.35;

function tsBox(x, y, w, h, d, f, r, t, f2, r2, t2) { return { x, y, w, h, d, f, r, t, f2, r2, t2 }; }

function buildParts(slim, legacy) {
  const H8 = [8, 8], H8T = [8, 0], H8RF = [0, 8], H8RV = [56, 8], H8F = [40, 8], H8T2 = [40, 0];
  const BODY = [20, 20], BODYR = [16, 20], BODYF = [20, 36], BODYRV = [16, 36];
  const RARM = [44, 20], RARMR = [40, 20], RARMF = [44, 36], RARMRV = [40, 36];
  // 左肢体条带为 [右面(朝身), 正面, 左面(外侧), 背面]：正面在 +4，外侧在 +8
  const LARM = [36, 52], LARMR = [40, 52], LARMF = [52, 52], LARMRV = [56, 52];
  const RLEG = [4, 20], RLEGR = [0, 20], RLEGF = [4, 36], RLEGRV = [0, 36];
  const LLEG = [20, 52], LLEGR = [24, 52], LLEGF = [4, 52], LLEGRV = [8, 52];
  const aw = slim ? 3 : 4;
  const rArm = slim
    ? tsBox(4.5, 8, aw, 12, 4, [44, 20], [41, 20], null, [44, 36], [41, 36])
    : tsBox(4, 8, aw, 12, 4, RARM, RARMR, null, RARMF, RARMRV);
  // 老版 64x32 皮肤没有左侧四肢贴图，直接镜像右臂/右腿
  const lArm = legacy
    ? tsBox(-4 - aw, 8, aw, 12, 4, RARM, RARMR, null, RARMF, RARMRV)
    : (slim
      ? tsBox(-7.5, 8, aw, 12, 4, [36, 52], [41, 52], null, [52, 52], [57, 52])
      : tsBox(-8, 8, aw, 12, 4, LARM, LARMR, null, LARMF, LARMRV));
  const lLeg = legacy
    ? tsBox(-4, 20, 4, 12, 4, RLEG, RLEGR, null, RLEGF, RLEGRV)
    : tsBox(-4, 20, 4, 12, 4, LLEG, LLEGR, null, LLEGF, LLEGRV);
  const body = legacy
    ? tsBox(-4, 8, 8, 12, 4, BODY, BODYR, null, null, null)
    : tsBox(-4, 8, 8, 12, 4, BODY, BODYR, null, BODYF, BODYRV);
  return [
    lArm,
    lLeg,
    body,
    tsBox(0, 20, 4, 12, 4, RLEG, RLEGR, null, RLEGF, RLEGRV),
    rArm,
    tsBox(-4, 0, 8, 8, 8, H8, H8RF, H8T, H8F, H8RV, H8T2)
  ];
}

// 等距包围盒；mirror=true 时深度沿 -x 方向收进（物理镜像的正面视图）
function tsBounds(parts, mirror) {
  let minX = 1e9, maxX = -1e9, minY = 1e9, maxY = -1e9;
  for (const p of parts) {
    const corners = [
      [p.x, p.y, 0], [p.x + p.w, p.y, 0], [p.x, p.y, p.d],
      [p.x + p.w, p.y, p.d], [p.x, p.y + p.h, 0], [p.x + p.w, p.y + p.h, 0],
      [p.x, p.y + p.h, p.d], [p.x + p.w, p.y + p.h, p.d]
    ];
    for (const c of corners) {
      const sx = c[0] + c[2] * TS_ISO_H * (mirror ? -1 : 1), sy = c[1] - c[2] * TS_ISO_V;
      if (sx < minX) minX = sx; if (sx > maxX) maxX = sx;
      if (sy < minY) minY = sy; if (sy > maxY) maxY = sy;
    }
  }
  return { minX, maxX, minY, maxY };
}

const TS_GAP_U = 3; // 双视图间距（MC 像素单位）

// 组装单视图部件。两个视图的可见侧面统一为箱体 +x 面（物理左侧面）：
//   头(16,8)/帽(48,8)、身体(28,20)+(28,36)、右臂内侧(48,20)+(48,36)、右腿内侧(8,20)+(8,36)、
//   左臂外侧(40|x41,52)+(56|x57,52)、左腿外侧(24,52)+(8,52)。
// front=true：物理镜像放置（右肢画面左、左肢画面右，对应 littleskin 皮肤库正面观感）；
// front=false：背面视图（左肢画面左，主面换成背面贴图）。
function buildViewParts(slim, legacy, front) {
  const parts = buildParts(slim, legacy);
  parts[2].r = [28, 20];                              // 身体侧板
  parts[2].r2 = legacy ? null : [28, 36];
  parts[5].r = [16, 8];                               // 头侧板
  parts[5].r2 = [48, 8];                              // 帽侧板（原 (56,8) 是帽子背面贴图，属错位）
  parts[4].r = [48, 20];                              // 右臂内侧
  parts[4].r2 = [48, 36];
  parts[3].r = [8, 20];                               // 右腿内侧
  parts[3].r2 = [8, 36];
  if (!legacy) {
    parts[0].r = slim ? [41, 52] : [40, 52];          // 左臂外侧（slim 外移 1px）
    parts[0].r2 = slim ? [57, 52] : [56, 52];
    parts[1].r = [24, 52];                            // 左腿外侧
    parts[1].r2 = [8, 52];
  }
  // legacy 64x32 皮肤没有左肢专属贴图，保留 builder 的右肢别名区域
  if (!front) {
    parts[0].f = legacy ? [52, 20] : [44, 52]; parts[0].f2 = legacy ? [52, 36] : [60, 52];
    parts[1].f = legacy ? [12, 20] : [28, 52]; parts[1].f2 = legacy ? [12, 36] : [12, 52];
    parts[2].f = [32, 20]; if (!legacy) parts[2].f2 = [32, 36];
    parts[3].f = [12, 20]; parts[3].f2 = [12, 36];
    parts[4].f = [52, 20]; parts[4].f2 = [52, 36];
    parts[5].f = [24, 8];  parts[5].f2 = [56, 8];
  }
  if (front) for (const q of parts) q.x = -(q.x + q.w);   // 物理镜像：x 轴翻转放置
  return parts;
}

// 离屏渲染一张皮肤缩略图：默认正面+背面并排（views: 'dual'，可指定 'front'/'back' 只画单视图）。
// 正面视图为镜像投影：右肢画面左、面板向上左收进；背面视图左肢画面左、面板向上右收进。
// 支持 64x64 / 64x32 / 各向 2x/4x。
function drawThumbCanvas(img, opts) {
  const views = (opts && opts.views) || 'dual';
  const dual = views === 'dual';
  const showFront = dual || views === 'front';
  const showBack = dual || views === 'back';
  const legacy = !!img.naturalHeight && img.naturalHeight <= 32;
  const SX = (img.naturalWidth || 64) / 64;      // 水平缩放系数：1 MC 像素 = SX 图像像素
  const SY = (img.naturalHeight || 64) > 32 ? (img.naturalHeight / 64) : 1; // 旧版 32 高材质 y 坐标不放大
  const slim = probeSlim(img);
  const partsF = showFront ? buildViewParts(slim, legacy, true) : null;
  const partsK = showBack ? buildViewParts(slim, legacy, false) : null;
  const bF = partsF ? tsBounds(partsF, true) : null;
  const bK = partsK ? tsBounds(partsK, false) : null;
  const bH = bF || bK;
  const chU = bH.maxY - bH.minY + TS_PAD * 2;
  const S = Math.max(4, Math.floor(THUMB_PX / chU));
  const spanF = bF ? bF.maxX - bF.minX + TS_PAD * 2 : 0;   // 镜像后 span 与原版对称，数值不变
  const spanK = bK ? bK.maxX - bK.minX + TS_PAD * 2 : 0;
  const canvas = document.createElement('canvas');
  canvas.width = showFront && showBack
    ? Math.round((spanF + TS_GAP_U + spanK) * S)
    : Math.round((bF ? spanF : spanK) * S);
  canvas.height = Math.round(chU * S);
  const ctx = canvas.getContext('2d');
  ctx.imageSmoothingEnabled = false;
  ctx.save();

  let MIR = false;   // 当前视图是否镜像（影响面板收进方向与影子偏移）
  const drawShadow = () => {
    const feetY = (33 + TS_PAD - bH.minY) * S;
    const shX = (MIR ? -2.3 : 2.3) * S;
    ctx.save();
    ctx.fillStyle = '#000';
    for (let i = 0; i < 3; i++) {
      ctx.globalAlpha = 0.2 - i * 0.05;
      ctx.beginPath();
      ctx.ellipse(shX, feetY + i * 0.8, 6.4 * S - i * 1.4, 1.3 * S - i * 0.25, 0, 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.restore();
  };

  const HC = Math.round(TS_ISO_H * S), VC = Math.round(TS_ISO_V * S);
  const blockFace = (uv, gW, gH, ox, oy, cx, cy, rx, ry, ext) => {
    const w = gW + (ext ? 1 : 0), h = gH + (ext ? 1 : 0);
    const x0 = Math.round(ox), y0 = Math.round(oy);
    ctx.imageSmoothingEnabled = false;
    for (let c = 0; c < w; c++) {
      for (let g = 0; g < h; g++) {
        const sx = (uv[0] + (c < gW ? c : gW - 1)) * SX;
        const sy = (uv[1] + (g < gH ? g : gH - 1)) * SY;
        ctx.drawImage(img, sx, sy, SX, SY, x0 + c * cx + g * rx, y0 + c * cy + g * ry, S, S);
      }
    }
  };
  // 侧面：镜像视图锚定部件画面左缘、向上左收进；非镜像锚定右缘、向上右收进
  const faceR = (p, uv, ov) =>
    MIR
      ? blockFace(uv, p.d, p.h, p.x * S, p.y * S, -HC, -VC, 0, S, ov)
      : blockFace(uv, p.d, p.h, (p.x + p.w) * S, p.y * S, HC, -VC, 0, S, ov);
  const faceF = (p, uv, ov) => {
    ctx.drawImage(img, uv[0] * SX, uv[1] * SY, p.w * SX, p.h * SY,
      (p.x - (ov ? 0.5 : 0)) * S, (p.y - (ov ? 0.5 : 0)) * S,
      (p.w + (ov ? 1 : 0)) * S, (p.h + (ov ? 1 : 0)) * S);
  };
  const faceT = (p, uv, ov) =>
    blockFace(uv, p.w, p.d, p.x * S, p.y * S, S, 0, MIR ? -HC : HC, -VC, ov);

  const draw = (p) => {
    faceR(p, p.r, false);
    if (p.t) faceT(p, p.t, false);
    faceF(p, p.f, false);
  };
  const drawOv = (p) => {
    if (p.r2) faceR(p, p.r2, true);
    if (p.f2) faceF(p, p.f2, true);
    if (p.t2) faceT(p, p.t2, true);
  };

  const paintView = (viewParts, b, offXU, mir) => {
    MIR = !!mir;
    ctx.save();
    ctx.translate((TS_PAD - b.minX + offXU) * S, (TS_PAD - bH.minY) * S);
    drawShadow();
    draw(viewParts[0]); draw(viewParts[1]);
    draw(viewParts[2]);
    draw(viewParts[3]); draw(viewParts[4]);
    draw(viewParts[5]);
    drawOv(viewParts[0]); drawOv(viewParts[1]);
    drawOv(viewParts[2]);
    drawOv(viewParts[3]); drawOv(viewParts[4]);
    drawOv(viewParts[5]);
    ctx.restore();
  };

  if (showFront) paintView(partsF, bF, 0, true);
  if (showBack) paintView(partsK, bK, dual ? spanF + TS_GAP_U : 0, false);
  ctx.restore();
  return canvas;
}

function drawCapeCanvas(img) {
  const w = img.naturalWidth || 64, h = img.naturalHeight || 32;
  let scale = 0;
  if (w === 2 * h) scale = w / 64;
  else if (17 * w === 22 * h) scale = w / 22;
  else if (11 * w === 23 * h) scale = w / 46;
  const canvas = document.createElement('canvas');
  const ctx = canvas.getContext('2d');
  ctx.imageSmoothingEnabled = false;
  if (!scale) {
    const S = Math.max(4, Math.floor(THUMB_PX / h));
    canvas.width = Math.round(w * S);
    canvas.height = Math.round(h * S);
    ctx.drawImage(img, 0, 0, w, h, 0, 0, canvas.width, canvas.height);
    return canvas;
  }
  const sw = 10 * scale, sh = 16 * scale;
  const S = Math.max(4, Math.floor(THUMB_PX / sh));
  canvas.width = Math.round(sw * S);
  canvas.height = Math.round(sh * S);
  ctx.drawImage(img, 1 * scale, 1 * scale, sw, sh, 0, 0, canvas.width, canvas.height);
  return canvas;
}

// 缓存：同一张纹理只解码/渲染一次，失败不缓存（可重试）
const THUMB_META = new Map(); // key -> { type, slim, legacy }（供卡片徽标使用）

// ===== 3D 快照渲染（使用页面已加载的 skinview3d 真实三维模型正/背面截图，避免手写像素投影的误差）=====
// 失败时由调用方回退到当前像素绘制流程。
let SV3D_QUEUE = Promise.resolve();
let SV3D_VIEWER = null;
let SV3D_WARM = 0;

function sv3dSupported() {
  if (typeof window === 'undefined' || !window.skinview3d || !window.skinview3d.SkinViewer) return false;
  try {
    const c = document.createElement('canvas');
    return !!(c.getContext('webgl2') || c.getContext('webgl'));
  } catch (e) { return false; }
}

// 截取透明边裁剪：去除画面四周的空白，让两张人物尽量靠近
function trimSnap(src) {
  try {
    const w = src.width, h = src.height;
    // WebGL 画布不能再取 2d 上下文，先转到中间 2D 画布再读像素
    const src2d = document.createElement('canvas');
    src2d.width = w; src2d.height = h;
    src2d.getContext('2d').drawImage(src, 0, 0);
    const ctx = src2d.getContext('2d', { willReadFrequently: true });
    const d = ctx.getImageData(0, 0, w, h).data;
    let minX = w, minY = h, maxX = -1, maxY = -1;
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) {
        if (d[(y * w + x) * 4 + 3] > 8) {
          if (x < minX) minX = x; if (x > maxX) maxX = x;
          if (y < minY) minY = y; if (y > maxY) maxY = y;
        }
      }
    }
    if (maxX < 0) return null;
    const tw = maxX - minX + 1, th = maxY - minY + 1;
    const c = document.createElement('canvas');
    c.width = tw; c.height = th;
    c.getContext('2d').drawImage(src, minX, minY, tw, th, 0, 0, tw, th);
    return c;
  } catch (e) { return null; }
}

function composeDualSnap(a, b) {
  if (!a || !b) return null;
  const gap = 10, margin = 6;
  const h = Math.max(a.height, b.height) + margin * 2;
  const w = a.width + gap + b.width + margin * 2;
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  const ctx = c.getContext('2d');
  ctx.drawImage(a, margin, h - a.height - margin);
  ctx.drawImage(b, margin + a.width + gap, h - b.height - margin);
  return c.toDataURL('image/png');
}

// 串行队列：全页共用一个隐藏 3D 查看器，逐个载入皮肤并截正/背面两张图
function snapshot3d(img) {
  const job = SV3D_QUEUE.then(function() {
    return new Promise(function(resolve) {
      let viewer = SV3D_VIEWER;
      if (!viewer) {
        const canvas = document.createElement('canvas');
        try {
          viewer = new window.skinview3d.SkinViewer({
            canvas: canvas, width: 256, height: 340,
            pixelRatio: 1, fov: 50, zoom: 0.9,
            preserveDrawingBuffer: true,
            enableControls: false
          });
          SV3D_VIEWER = viewer;
        } catch (e) { resolve(null); return; }
      }
      const warm = SV3D_WARM > 0;
      SV3D_WARM++;
      setTimeout(function() {
        try {
          viewer.loadSkin(img, {});   // model 缺省 = auto-detect（slim 自动识别）
          viewer.playerWrapper.rotation.y = 0;   // 正面
          viewer.render();
          const f = trimSnap(viewer.canvas);
          viewer.playerWrapper.rotation.y = Math.PI;   // 背面
          viewer.render();
          const b = trimSnap(viewer.canvas);
          resolve(composeDualSnap(f, b));
        } catch (e) {
          try { if (SV3D_VIEWER) { SV3D_VIEWER.dispose(); SV3D_VIEWER = null; } } catch (e2) {}
          resolve(null);
        }
      }, warm ? 40 : 150);   // 等纹理上传完成（首次：等初始化）
    });
  });
  SV3D_QUEUE = job;
  return job;
}
// ===== 预览缩略图服务端缓存 =====
// 页面端首次用真实 3D 模型渲染后回传给服务端（按内容哈希存储），
// 之后任何人打开都直接命中缓存，不再重复 WebGL 渲染。
const THUMB_VER = '2';            // 渲染逻辑变更时 +1，自动使旧缓存失效
const THUMB_API = '/mcskin/thumb/';

// 从纹理 URL 中提取内容哈希（/mcskin/textures/<hash>?proxy=1）
// 仅单测环境允许回退到像素绘制（页面中始终使用 3D 截图）
function pixelFallbackAllowed() {
  try { return typeof window !== 'undefined' && window.__XY_THUMB_PIXEL__ === true; } catch (e) { return false; }
}

function thumbHashOf(url) {
  const m = /\/([0-9a-f]{32,128})(?:[.?#]|$)/i.exec(url || '');
  return m ? m[1].toLowerCase() : '';
}

let THUMB_GEN_P = null;
// 缓存代次（服务端清理缓存后 +1，使浏览器 immutable 缓存自动失效）
function thumbGen() {
  if (!THUMB_GEN_P) {
    THUMB_GEN_P = fetch('/mcskin/thumbver', { cache: 'no-store' })
      .then(function(r) { return r.ok ? r.text() : '0'; })
      .then(function(t) { const v = String(t).trim(); return /^[0-9]{1,9}$/.test(v) ? v : '0'; })
      .catch(function() { return '0'; });
  }
  return THUMB_GEN_P;
}

function thumbServerUrl(hash, gen) { return THUMB_API + hash + '?v=' + THUMB_VER + '.' + gen; }

// 查询服务端是否已有该皮肤的缩略图缓存
function serverThumbExists(serverUrl) {
  return fetch(serverUrl, { method: 'HEAD', cache: 'no-store' })
    .then(function(r) { return r.ok; })
    .catch(function() { return false; });
}

// 生成后回传服务端缓存（未登录跳过，不影响展示）
function uploadThumbCache(serverUrl, dataUrl) {
  if (!serverUrl || !dataUrl) return;
  let tok = '';
  try { tok = localStorage.getItem('xingyue_token') || ''; } catch (e) {}
  if (!tok) return;
  try {
    fetch(serverUrl, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Auth-Token': tok },
      body: JSON.stringify({ data: dataUrl })
    }).catch(function() {});
  } catch (e) {}
}

function getSkinThumb(url, type) {
  type = type === 'cape' ? 'cape' : 'skin';
  const key = type + '|' + url;
  if (THUMB_CACHE.has(key)) return THUMB_CACHE.get(key);
  const p = new Promise(function(resolve) {
    const hash = thumbHashOf(url);   // 皮肤/披风都可缓存（内容哈希寻址，不会冲突）
    const loadImage = function(attempt) {
      const img = new Image();
      img.decoding = 'async';
      img.onload = function() {
        if (type === 'cape') {
          THUMB_META.set(key, { type: type });
          const renderCape = function(serverUrl) {
            let out = '';
            try { out = drawCapeCanvas(img).toDataURL('image/png'); } catch (e) { out = ''; }
            if (out && serverUrl) uploadThumbCache(serverUrl, out);
            resolve(out);
          };
          if (hash) {
            thumbGen().then(function(gen) {
              const serverUrl = thumbServerUrl(hash, gen);
              serverThumbExists(serverUrl).then(function(exists) {
                if (exists) resolve(serverUrl);
                else renderCape(serverUrl);
              });
            });
          } else {
            renderCape('');
          }
          return;
        }
        THUMB_META.set(key, { type: type, slim: probeSlim(img), legacy: !!img.naturalHeight && img.naturalHeight <= 32 });
        // 渲染（优先用页面已加载的 skinview3d 真实 3D 模型）
        let genAttempt = 0;
        const generate = function(serverUrl) {
          (sv3dSupported() ? snapshot3d(img) : Promise.resolve(null)).then(function(snap) {
            if (!snap) {
              if (pixelFallbackAllowed()) {
                try { snap = drawThumbCanvas(img).toDataURL('image/png'); } catch (e2) { snap = ''; }
                resolve(snap);
                return;
              }
              // 3D 渲染失败：退避后继续重试（始终使用 3D，不降级像素图）
              const delay = Math.min(8000, 400 * Math.pow(2, Math.min(genAttempt, 5)));
              genAttempt++;
              setTimeout(function() { generate(serverUrl); }, delay);
              return;
            }
            if (serverUrl) uploadThumbCache(serverUrl, snap);
            resolve(snap);
          });
        };
        if (hash) {
          thumbGen().then(function(gen) {
            const serverUrl = thumbServerUrl(hash, gen);
            serverThumbExists(serverUrl).then(function(exists) {
              if (exists) resolve(serverUrl);
              else generate(serverUrl);
            });
          });
        } else {
          generate('');
        }
      };
      img.onerror = function() {
        // 纹理加载失败：无限重试（退避，不做任何假皮肤兜底）
        const delay = Math.min(10000, 600 * Math.pow(2, Math.min(attempt, 4)));
        setTimeout(function() { loadImage(attempt + 1); }, delay);
      };
      const sep = url.indexOf('?') >= 0 ? '&' : '?';
      img.src = attempt ? url + sep + '_r=' + attempt : url;
    };
    loadImage(0);
  }).then(function(data) {
    if (!data) {
      THUMB_CACHE.delete(key);
      THUMB_META.delete(key);
    }
    return data;
  });
  THUMB_CACHE.set(key, p);
  if (THUMB_CACHE.size > THUMB_CACHE_MAX) {
    const first = THUMB_CACHE.keys().next().value;
    if (first !== key) {
      THUMB_CACHE.delete(first);
      THUMB_META.delete(first);
    }
  }
  return p;
}

function renderSkinCard(container, url, type, oninfo) {
  if (!container) return;
  type = type === 'cape' ? 'cape' : 'skin';
  const key = type + '|' + url;
  container.classList.add('thumb-loading');
  getSkinThumb(url, type).then(function(data) {
    if (!container.isConnected) return;
    container.classList.remove('thumb-loading');
    if (typeof oninfo === 'function') oninfo(THUMB_META.get(key) || null);
    if (!data) {
      container.classList.add('thumb-fail');
      container.innerHTML = '';
      return;
    }
    container.classList.remove('thumb-fail');
    const img = new Image();
    img.src = data;
    img.alt = '';
    img.draggable = false;
    container.innerHTML = '';
    container.appendChild(img);
  });
}

function probeSlim(img) {
  // 老版 64x32 一律经典模型
  if (img.naturalHeight && img.naturalHeight <= 32) return false;
  if (img.naturalWidth && img.naturalWidth < 64) return false;
  const SX = (img.naturalWidth || 64) / 64;
  const SY = (img.naturalHeight || 64) / 64; // 现代 64x64 布局；高清(128x128 等)按比例采样
  const c = document.createElement('canvas');
  c.width = Math.max(64, Math.round(64 * SX));
  c.height = Math.max(64, Math.round(64 * SY));
  const cc = c.getContext('2d', { willReadFrequently: true });
  cc.clearRect(0, 0, c.width, c.height);
  cc.drawImage(img, 0, 0, img.naturalWidth || 64, img.naturalHeight || 64, 0, 0, c.width, c.height);
  try {
    // 与 skinview3d 一致：右手臂外侧 2x4 区域全透明 => 瘦模型(Alex)
    const d = cc.getImageData(Math.round(50 * SX), Math.round(16 * SY), Math.max(1, Math.round(2 * SX)), Math.max(1, Math.round(4 * SY))).data;
    for (let i = 3; i < d.length; i += 4) if (d[i] !== 0) return false;
    return true;
  } catch (e) {
    return false;
  }
}

if (typeof module !== 'undefined' && module.exports) {
  module.exports = SkinViewer;
} else {
  window.SkinViewer = SkinViewer;
  // 清空本页内存缩略图缓存（服务端清理后可调用）
  window.clearSkinThumbCache = function() { THUMB_CACHE.clear(); THUMB_META.clear(); THUMB_GEN_P = null; };
  window.SkinViewer.DEFAULT_STEVE = DEFAULT_STEVE;
  window.renderSkinCard = renderSkinCard;
  window.getSkinThumb = getSkinThumb;
  window.DEFAULT_STEVE = DEFAULT_STEVE;
}