/*!
 * XYSShare 下载器
 *
 * 为什么不能用「一个请求整包拉完」：
 * 走的是 Cloudflare Worker + Telegram 分片直链，实测吞吐约 1.2MB/s，而 Cloudflare
 * 会在响应开始约 60 秒时掐断仍在传输的连接。199MB 的文件需要 160 秒以上，于是浏览器
 * 拿到的是「头里写着 199MB、实际只有几 MB」的半截响应 —— 下载器判定文件损坏/失败。
 * 而且每次断在哪一字节取决于当时网速，所以表现为「每次都失败、且位置随机」。
 *
 * 正确做法是标准 Range 分段：每段 16MB（实测约 13 秒），远低于掐断线；
 * 逐段校验字节数、失败自动重试并逐步缩小段长；能拿到 File System Access API
 * 时直接流式落盘，避免整包驻留内存。
 *
 * 本站本机文件（/s/{id}/dl/ 命中本地盘）不接受 Range，一次性吐整份，
 * 这种情况直接交给浏览器原生下载，别在内存里攒一份。
 */
(function (global) {
  'use strict';

  var SEG_DEFAULT = 16 * 1024 * 1024;   // 单段上限，留在 60s 掐断线内
  var SEG_MIN = 2 * 1024 * 1024;        // 反复失败时的最小段长
  var RETRY = 4;
  var DIRECT_LIMIT = 48 * 1024 * 1024;  // 不支持 Range 时，超过这个大小改用浏览器原生下载

  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

  /** 用 Range: bytes=0-0 探测：ranged=true 表示服务端支持分段 */
  async function probe(url) {
    try {
      var r = await fetch(url, { headers: { 'Range': 'bytes=0-0' }, cache: 'no-store' });
      if (r.status === 206) {
        var cr = r.headers.get('Content-Range') || '';
        var m = /\/(\d+)\s*$/.exec(cr);
        try { await r.body.cancel(); } catch (e) { /* ignore */ }
        return { ranged: true, size: m ? parseInt(m[1], 10) : 0 };
      }
      if (r.status === 200) {
        var cl = parseInt(r.headers.get('Content-Length') || '0', 10) || 0;
        try { await r.body.cancel(); } catch (e) { /* ignore */ }
        return { ranged: false, size: cl };
      }
      return { ranged: false, size: 0, error: 'HTTP ' + r.status };
    } catch (e) {
      return { ranged: false, size: 0, error: e && e.message };
    }
  }

  /**
   * 拉一段 [start, end]，长度必须严格等于请求长度，否则重试。
   * 服务端忽略 Range 返回 200 时，body 是完整文件，自己切。
   */
  async function fetchSeg(url, start, end, state) {
    var want = end - start + 1;
    var lastErr = null;
    for (var i = 0; i < RETRY; i++) {
      if (state.canceled) throw new Error('已取消');
      try {
        var r = await fetch(url, {
          headers: { 'Range': 'bytes=' + start + '-' + end },
          cache: 'no-store',
        });
        if (r.status === 200) {
          var full = new Uint8Array(await r.arrayBuffer());
          if (full.length <= start) throw new Error('短读 ' + full.length + '/' + (start + want));
          return { data: full.subarray(start, Math.min(full.length, start + want)), whole: full };
        }
        if (r.status !== 206) throw new Error('HTTP ' + r.status);
        var buf = new Uint8Array(await r.arrayBuffer());
        if (buf.length < want) throw new Error('短读 ' + buf.length + '/' + want);
        return { data: buf.length === want ? buf : buf.subarray(0, want), whole: null };
      } catch (e) {
        lastErr = e;
        if (i < RETRY - 1) await sleep(600 * (i + 1));
      }
    }
    throw lastErr || new Error('下载失败');
  }

  /** 没有 File System Access API 时的兜底：整包拼成 Blob 再触发下载 */
  function saveAsBlob(chunks, name) {
    var blob = new Blob(chunks, { type: 'application/octet-stream' });
    var u = URL.createObjectURL(blob);
    var a = document.createElement('a');
    a.href = u;
    a.download = name;
    document.body.appendChild(a);
    a.click();
    setTimeout(function () { URL.revokeObjectURL(u); }, 120000);
    return true;
  }

  /** 交给浏览器原生下载（可续传、流式落盘、不占内存） */
  function nativeDownload(url, name) {
    var a = document.createElement('a');
    a.href = url;
    if (name) a.download = name;
    document.body.appendChild(a);
    a.click();
    return true;
  }

  /**
   * 下载一个文件。
   * @param {object} opt {url, name, size, onProgress(info), onNote(text)}
   * 返回 {promise, cancel()}；onProgress 收到 {done,total,speed,segs}。
   */
  function download(opt) {
    var url = opt.url;
    var name = opt.name || 'download.bin';
    var state = { canceled: false };
    var note = opt.onNote || function () {};
    var progress = opt.onProgress || function () {};

    var promise = (async function () {
      var info = await probe(url);
      if (info.error && !info.size) throw new Error(info.error);

      // 本机文件：浏览器原生下载即可（流式落盘、可断点续传、零内存压力）
      if (!info.ranged) {
        if (info.size > DIRECT_LIMIT || !global.showSaveFilePicker) {
          nativeDownload(url, name);
          progress({ done: info.size, total: info.size, speed: 0, segs: 0, native: true });
          return true;
        }
      }

      var total = opt.size > 0 ? opt.size : info.size;
      if (!total) {
        // 长度未知又不能分段：退化为整包（仅适合小文件）
        var r = await fetch(url, { cache: 'no-store' });
        if (!r.ok) throw new Error('HTTP ' + r.status);
        var all = new Uint8Array(await r.arrayBuffer());
        saveAsBlob([all], name);
        progress({ done: all.length, total: all.length, speed: 0, segs: 1 });
        return true;
      }

      var seg = Math.min(SEG_DEFAULT, Math.max(SEG_MIN, total));
      var writer = null;
      if (global.showSaveFilePicker) {
        try {
          var fh = await global.showSaveFilePicker({ suggestedName: name });
          writer = await fh.createWritable();
        } catch (e) {
          if (e && e.name === 'AbortError') throw new Error('已取消');
          writer = null; // 权限/兼容问题 → 退回内存拼装
        }
      }

      var chunks = [];
      var done = 0;
      var segs = 0;
      var t0 = Date.now();
      while (done < total) {
        if (state.canceled) throw new Error('已取消');
        var end = Math.min(done + seg - 1, total - 1);
        var got;
        try {
          got = await fetchSeg(url, done, end, state);
        } catch (e) {
          // 段太大被掐断 → 减半再试，仍然失败就把错误抛给调用方
          if (seg > SEG_MIN) {
            seg = Math.max(SEG_MIN, Math.floor(seg / 2));
            note('网络不稳，改用 ' + Math.round(seg / 1048576) + 'MB 分段重试');
            continue;
          }
          throw e;
        }
        if (got.whole) {
          // 服务端忽略了 Range，一次拿到整份
          if (writer) await writer.write(got.whole);
          else chunks.push(got.whole);
          done = got.whole.length;
          total = got.whole.length;
          segs++;
          progress({ done: done, total: total, speed: done / Math.max(0.001, (Date.now() - t0) / 1000), segs: segs });
          break;
        }
        if (writer) await writer.write(got.data);
        else chunks.push(got.data);
        done += got.data.length;
        segs++;
        progress({ done: done, total: total, speed: done / Math.max(0.001, (Date.now() - t0) / 1000), segs: segs });
      }

      if (writer) await writer.close();
      else saveAsBlob(chunks, name);
      return true;
    })();

    return {
      promise: promise,
      cancel: function () { state.canceled = true; },
    };
  }

  global.XYSShare = { download: download, probe: probe };

})(typeof window !== 'undefined' ? window : this);
