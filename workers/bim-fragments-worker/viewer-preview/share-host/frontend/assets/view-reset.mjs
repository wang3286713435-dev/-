// The legacy SDK retains references and also looks up #fullscreen by ID during
// explosion and fullscreen transitions. Keep that node outside the visible toolbar flow.
export function attachViewReset({document, viewer, initialSnapshot}) {
  const original = document.getElementById('fullscreen');
  const previousHidden = original.hidden;
  const button = document.createElement('button');
  button.id = 'view-reset';
  button.type = 'button';
  button.className = 'viewer-toolbar__button';
  button.title = '重置视图';
  button.setAttribute('aria-label','重置视图');
  button.disabled = true;
  const svg = document.createElementNS('http://www.w3.org/2000/svg','svg');
  for (const [key,value] of Object.entries({width:20,height:20,viewBox:'0 0 24 24',fill:'none',stroke:'currentColor','stroke-width':2,'stroke-linecap':'round','stroke-linejoin':'round','aria-hidden':'true'})) {
    svg.setAttribute(key,String(value));
  }
  const arrow = document.createElementNS(svg.namespaceURI,'path');
  arrow.setAttribute('d','M3 10a9 9 0 1 1 2.8 8.6 M3 4v6h6');
  svg.append(arrow);
  const label = document.createElement('span');
  label.className = 'viewer-toolbar__label';
  label.textContent = '重置';
  button.append(svg,label);
  original.before(button);
  original.hidden = true;

  const life = new AbortController();
  const status = document.getElementById('status');
  let launch = initialSnapshot, resetting = false;
  function initialize() {
    if (life.signal.aborted || !viewer.getState().ready) return;
    // The main model's fitted pose includes this viewport's aspect ratio.
    // For a branch its signed snapshot is authoritative, including its appearance.
    if (!launch) launch = viewer.captureViewpoint();
    button.disabled = false;
  }
  let unsubscribe;
  function onReady() {
    if (life.signal.aborted) return;
    try { initialize(); } catch { return; } // The semantic index can arrive after the geometry.
    if (!button.disabled) { unsubscribe?.(); unsubscribe = null; }
  }
  viewer.ready.then(() => {
    if (life.signal.aborted) return;
    unsubscribe = viewer.subscribe(onReady);
    onReady();
  }, () => {});

  async function collapseExplosion() {
    const slider = document.getElementById('explode');
    const state = viewer.getState();
    if (!state.explosion && !Number(slider.value) && !state.busy) return;
    // Use the same immediate confirmation path as releasing the native range.
    slider.value = '0';
    slider.dispatchEvent(new document.defaultView.Event('change',{bubbles:true}));
    const deadline = performance.now()+30000;
    for (;;) {
      life.signal.throwIfAborted();
      const current = viewer.getState();
      if (!current.busy && !current.explosion && !Number(slider.value)) return;
      if (document.documentElement.dataset.explosionState==='error' || performance.now()>deadline) {
        throw new Error('构件展开尚未还原，请再试一次');
      }
      await new Promise(resolve => setTimeout(resolve,50));
    }
  }

  button.addEventListener('click', async () => {
    if (resetting || !launch || !viewer.getState().ready) return;
    resetting = true;
    button.disabled = true;
    button.setAttribute('aria-busy','true');
    try {
      if (viewer.getState().roaming?.active) await viewer.execute({type:'roam.exit'});
      await collapseExplosion();
      // Clearing measurements and dimensions first also keeps a deliberate reset
      // from prompting the user a second time inside restoreViewpoint.
      await viewer.execute({type:'measurement.clear'});
      for (const tool of viewer.getState().tools) {
        if (tool.kind==='dimensions') await viewer.execute({type:'tool.close',id:tool.id});
      }
      const restored = await viewer.restoreViewpoint(launch,{signal:life.signal});
      if (!restored) throw new Error('视图尚未重置，请重试');
      const search = document.getElementById('component-tree-search');
      if (search?.value) {
        search.value = '';
        search.dispatchEvent(new document.defaultView.Event('input',{bubbles:true}));
      }
      status.textContent = '已重置视图';
    } catch (error) {
      if (!life.signal.aborted) status.textContent = '重置失败：' + (error?.message || '请重试');
    } finally {
      resetting = false;
      if (!life.signal.aborted) { button.disabled=false;button.removeAttribute('aria-busy'); }
    }
  },{signal:life.signal});
  return {dispose(){life.abort();unsubscribe?.();button.remove();original.hidden=previousHidden;}};
}
