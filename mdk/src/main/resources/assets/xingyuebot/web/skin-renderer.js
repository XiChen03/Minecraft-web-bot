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
    // 模型几何中心在 y=+2（头顶 -14，脚底 +18），向上补偿使视觉居中
    this._charEl.style.marginTop = `${-2 * s * this.zoom}px`;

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
      // Front face (w×h at z=+d/2)
      part.appendChild(mkFace(w, h, 0, 0, d / 2, 0, 0, uvs.front.x, uvs.front.y));
      // Back face (w×h at z=-d/2, rotated 180°)
      part.appendChild(mkFace(w, h, 0, 0, d / 2, 0, 180, uvs.back.x, uvs.back.y));
      // Left face (d×h at x=-w/2, rotated -90°)
      part.appendChild(mkFace(d, h, -w / 2, 0, 0, 0, -90, uvs.left.x, uvs.left.y));
      // Right face (d×h at x=+w/2, rotated 90°)
      part.appendChild(mkFace(d, h, w / 2, 0, 0, 0, 90, uvs.right.x, uvs.right.y));
      // Top face (w×d at y=-h/2, rotated 90° X)
      part.appendChild(mkFace(w, d, 0, -h / 2, 0, 90, 0, uvs.top.x, uvs.top.y));
      // Bottom face (w×d at y=+h/2, rotated -90° X)
      part.appendChild(mkFace(w, d, 0, h / 2, 0, -90, 0, uvs.bottom.x, uvs.bottom.y));
      this._charEl.appendChild(part);
    };

    // === Head (8×8×8) center at (0, -10) ===
    mkCube(8, 8, 8, 0, -10, () => ({
      front: { x: 8, y: 8 }, back: { x: 24, y: 8 },
      left: { x: 16, y: 8 }, right: { x: 0, y: 8 },
      top: { x: 8, y: 0 }, bottom: { x: 16, y: 0 }
    }));

    // === Body (8×12×4) center at (0, 0) ===
    mkCube(8, 12, 4, 0, 0, () => ({
      front: { x: 20, y: 20 }, back: { x: 28, y: 20 },
      left: { x: 24, y: 20 }, right: { x: 16, y: 20 },
      top: { x: 20, y: 16 }, bottom: { x: 28, y: 16 }
    }));

    // === Right Arm (armW×12×4) center at (-6, 0) Steve / (-5.5, 0) Alex ===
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

    // === Left Arm (armW×12×4) center at (+6, 0) Steve / (+5.5, 0) Alex ===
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

    // === Right Leg (4×12×4) center at (-2, 12) ===
    mkCube(4, 12, 4, -2, 12, () => ({
      front: { x: 4, y: 20 }, back: { x: 12, y: 20 },
      left: { x: 8, y: 20 }, right: { x: 0, y: 20 },
      top: { x: 4, y: 16 }, bottom: { x: 8, y: 16 }
    }));

    // === Left Leg (4×12×4) center at (+2, 12) ===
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

    // === Cape (10×16×1) on back, behind body ===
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

if (typeof module !== 'undefined' && module.exports) {
  module.exports = SkinViewer;
} else {
  window.SkinViewer = SkinViewer;
}
