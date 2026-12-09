// Appended to the independent share bootstrap. The gateway validates the
// session on every retry; only fixed model asset requests may follow COS.
(() => {
  const base = new URL('.', document.baseURI);
  const fetchAsset = window.fetch.bind(window);
  const asset = /^(?:models\/[-_A-Za-z0-9]{1,64}\/)?assets\/(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|quality-report\.json|properties\.json|thumbnail\.png|preview\.png|properties\/component-[1-9][0-9]{0,15}\.json)$/;
  const host = 'zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com';
  window.fetch = async function(input, init) {
    const method = String(init?.method ?? (input instanceof Request ? input.method : 'GET')).toUpperCase();
    if (method !== 'GET') return fetchAsset(input, init);
    const target = new URL(input instanceof Request ? input.url : input, base);
    const relative = target.pathname.startsWith(base.pathname)
      ? target.pathname.slice(base.pathname.length) : target.pathname.slice(1);
    if (target.origin !== base.origin || !asset.test(relative) ||
        target.searchParams.has('delivery')) return fetchAsset(input, init);
    const req = new Request(input instanceof Request ? input : target, init);
    const local = new URL(relative, base);
    local.searchParams.set('delivery', 'local');
    const original = (offset = 0) => {
      const headers = new Headers(req.headers);
      if (offset) headers.set('Range', 'bytes=' + offset + '-');
      return fetchAsset(new Request(local, req), { headers, credentials: 'same-origin', redirect: 'error' });
    };
    if ([...req.headers.keys()].some(k => !['accept', 'cache-control', 'pragma'].includes(k))) return original();
    let res;
    try { res = await fetchAsset(input, { ...init, signal: req.signal, redirect: 'follow' }); }
    catch (e) { if (req.signal.aborted) throw e; return original(); }
    if (!res.redirected || new URL(res.url).hostname !== host) return res;
    if (!res.ok || !res.body) return original();
    let reader = res.body.getReader(), delivered = 0, fallback = false, cancelled = false;
    const stream = new ReadableStream({
      async pull(controller) {
        try {
          let chunk;
          try { chunk = await reader.read(); }
          catch (error) {
            if (fallback || cancelled || req.signal.aborted) throw error;
            fallback = true;
            reader.releaseLock();
            const file = await original(delivered);
            if (cancelled || !file.body || (delivered ? file.status !== 206 ||
                !file.headers.get('content-range')?.startsWith('bytes ' + delivered + '-') : !file.ok)) {
              await file.body?.cancel(); throw error;
            }
            reader = file.body.getReader();
            chunk = await reader.read();
          }
          if (chunk.done) { reader.releaseLock(); controller.close(); }
          else { delivered += chunk.value.byteLength; controller.enqueue(chunk.value); }
        } catch (e) { controller.error(e); }
      },
      cancel(reason) { cancelled = true; return reader.cancel(reason); }
    });
    return new Response(stream, { status: res.status, statusText: res.statusText, headers: res.headers });
  };
})();
