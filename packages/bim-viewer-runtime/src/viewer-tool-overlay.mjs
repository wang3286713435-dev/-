import { Vector4 } from 'three';
import { createViewerMobileFloatingDock } from './viewer-mobile-floating-dock.mjs';

const GAP = 8;
const ANCHOR_RADIUS = 24;
const overlaps = (a, b) => a.x < b.x + b.width + GAP && a.x + a.width + GAP > b.x
  && a.y < b.y + b.height + GAP && a.y + a.height + GAP > b.y;
const clamp = (value, min, max) => Math.min(Math.max(value, min), max);
const copyAnchor = anchor => {
  if (anchor === undefined || anchor === null) return null;
  if (!Array.isArray(anchor) || anchor.length !== 3 || !anchor.every(Number.isFinite)) throw new TypeError('Viewer tool anchor must contain three finite world coordinates.');
  return [...anchor];
};
const normalizeTool = value => {
  if (!value || typeof value.id !== 'string' || !value.id.trim()) throw new TypeError('Viewer tool requires a nonempty string ID.');
  let avoidAnchors;
  if(value.avoidAnchors!==undefined){
    if(!Array.isArray(value.avoidAnchors)||value.avoidAnchors.length>6)throw new TypeError('Viewer tool supports at most six manipulator anchors.');
    avoidAnchors=value.avoidAnchors.map(anchor=>{const point=copyAnchor(anchor);if(!point)throw new TypeError('Manipulator anchor is required.');return point;});
  }
  let controls;
  if (value.controls != null) {
    const { min, max, value: current, step, noRange } = value.controls;
    if (noRange !== true && (![min, max, current].every(Number.isFinite) || min > max || (step != null && (!Number.isFinite(step) || step <= 0)))) {
      throw new TypeError('Viewer tool controls require finite min <= max, value, and a positive step.');
    }
    const flipped = value.flipped ?? value.controls.flipped;
    controls = { ...(noRange === true ? { noRange: true } : { min, max, value: clamp(current, min, max), step }),
      ...(typeof value.controls.showBox === 'boolean' ? { showBox: value.controls.showBox } : {}),
      ...(value.kind !== 'box' && typeof flipped === 'boolean' ? { flipped } : {}) };
  }
  if (value.kind === 'box' && value.bounds && (!['min','max'].every(side => Array.isArray(value.bounds[side]) && value.bounds[side].length === 3 && value.bounds[side].every(Number.isFinite))
    || value.bounds.min.some((v,i)=>v>=value.bounds.max[i]))) throw new TypeError('Box controls require finite positive bounds.');
  return { id: value.id, kind: String(value.kind ?? 'tool'), label: String(value.label ?? value.kind ?? '工具'),
    anchor: copyAnchor(value.anchor), controls, axis: value.axis,
    ...(value.kind === 'box' && value.bounds ? {bounds:{min:[...value.bounds.min],max:[...value.bounds.max]}} : {}), ...(avoidAnchors===undefined?{}:{avoidAnchors}) };
};

/** Presentation only: commands are requests; the host retains permission and model checks.
 * Anchors are world coordinates. Call update(camera) after camera/viewport changes.
 * Import viewer-tool-overlay.css in the host; this module intentionally has no CSS side effects.
 */
export function createViewerToolOverlay({ container, document = container?.ownerDocument ?? globalThis.document,
  onCommand = () => {}, mobileSelectionContainer = null,
  mobileMedia = document?.defaultView?.matchMedia?.('(max-width: 900px), (pointer: coarse)'),
  isMobileDetailOpen = () => false } = {}) {
  if (!container || !document?.createElement) throw new TypeError('Viewer tool overlay requires a DOM container.');
  const root = document.createElement('div'); root.classList.add('viewer-tool-overlay');
  const menu = document.createElement('section'); menu.classList.add('viewer-tool-overlay__selection');
  menu.setAttribute('role', 'group'); menu.setAttribute('aria-label', '构件操作'); menu.hidden = true;
  const label = document.createElement('p'); label.classList.add('viewer-tool-overlay__label'); menu.append(label);
  const actions = document.createElement('div'); actions.classList.add('viewer-tool-overlay__actions'); menu.append(actions);
  const toolsHost = document.createElement('div'); toolsHost.classList.add('viewer-tool-overlay__tools');
  const dock = document.createElement('div'); dock.classList.add('viewer-tool-overlay__dock'); dock.hidden = true;
  dock.setAttribute('role','group');dock.setAttribute('aria-label','截面浮窗');dock.setAttribute('tabindex','-1');
  const dockToggle=document.createElement('button');dockToggle.type='button';
  dockToggle.classList.add('viewer-tool-overlay__dock-toggle');
  dockToggle.setAttribute('aria-label','展开截面浮窗');dockToggle.setAttribute('title','展开截面浮窗');dockToggle.hidden=true;dock.append(dockToggle);
  const tabs = document.createElement('div'); tabs.classList.add('viewer-tool-overlay__section-tabs');
  tabs.setAttribute('role','group'); tabs.setAttribute('aria-label','当前截面'); dock.append(tabs);
  const statusTools = document.createElement('div'); statusTools.classList.add('viewer-tool-overlay__status-tools');
  let activeSection = null;
  const sectionTabs = new Map();
  const isSection = tool => ['plane','box','line','section'].includes(tool.value.kind);
  let disposed = false, busy = false, selection = null, menuOpen = false, lastCamera = null;
  let focusedRange = null, lastViewport = null, interactionActive = false;
  const pressedPointers = new Set();
  const releasedPointers = new Set();
  let releaseTimer = null;
  const tools = new Map();
  const cleanups = [];
  const floatingDock=createViewerMobileFloatingDock({dock,viewport:root,toggle:dockToggle,document,
    isEnabled:()=>Boolean(mobileMedia?.matches),
    isBusy:()=>busy||interactionActive||pressedPointers.size>releasedPointers.size});
  const make = (tag, className, text) => {
    const element = document.createElement(tag);
    if (className) element.classList.add(className);
    if (text !== undefined) element.textContent = text;
    return element;
  };
  const syncMobileLayout = () => {
    const mobile = Boolean(mobileMedia?.matches); root.dataset.mobile = String(mobile);
    const parent = mobile && mobileSelectionContainer && isMobileDetailOpen() ? mobileSelectionContainer : root;
    if (menu.parentNode !== parent) parent.append(menu);
    const sections = [...tools.values()].filter(isSection);
    tabs.hidden=sections.length<2;
    if (!sections.some(tool=>tool.value.id===activeSection)) activeSection=sections.at(-1)?.value.id ?? null;
    for (const [id,tab] of sectionTabs) if (!sections.some(tool=>tool.value.id===id)) {
      tab.cleanup(); tab.element.remove(); sectionTabs.delete(id);
    }
    for (const tool of sections) {
      const { id, label, axis, kind } = tool.value;
      let tab = sectionTabs.get(id);
      if (!tab) {
        const element=make('button','viewer-tool-overlay__section-tab'); element.type='button';
        const click=()=>{ activeSection=id; focusedRange=null; element.focus?.({preventScroll:true}); syncMobileLayout(); update(); };
        element.addEventListener('click',click);
        tab={element,cleanup:()=>element.removeEventListener('click',click)}; sectionTabs.set(id,tab); tabs.append(element);
      }
      tab.element.textContent=axis?`${axis.toUpperCase()}截面`:(kind==='box'?'剖面框':kind==='line'?'划线截面':label);
      tab.element.setAttribute('aria-label',`调整${label}`);
      tab.element.setAttribute('aria-pressed',String(activeSection===id));
      tab.element.disabled=busy;
    }
    for (const tool of tools.values()) {
      const section=isSection(tool), host=mobile ? (section?dock:statusTools) : toolsHost;
      if (tool.element.parentNode !== host) host.append(tool.element);
      tool.element.hidden=mobile && section && tool.value.id!==activeSection;
      if (mobile) { tool.element.style.left=''; tool.element.style.top=''; tool.element.style.maxWidth=''; }
    }
    dock.hidden=!mobile || !sections.length || isMobileDetailOpen() || Boolean(selection && menuOpen && menu.parentNode === root);
    statusTools.hidden=!mobile;
    if(!sections.length)floatingDock.reset();
    floatingDock.update();
  };
  const commandControls = new Set([dockToggle]);
  const selectionButtons = new Map();
  function syncSelectionActions() {
    const multi=selection?.multi===true,similar=selectionButtons.get('select-similar');
    if(similar){similar.textContent=multi?'取消多选':'选中相似';similar.setAttribute('aria-label',multi?'取消多选':'选中相似构件');}
    const dimensions=selectionButtons.get('dimensions');
    if(dimensions){dimensions.disabled=busy||multi;dimensions.setAttribute('title',multi?'取消多选后查看单构件尺寸':'查看构件尺寸');}
  }
  const syncBusy = () => {
    root.setAttribute('aria-busy', busy);
    for (const control of commandControls) control.disabled = busy;
    syncSelectionActions();
  };
  const project = (anchor, camera, width, height) => {
    if (!anchor || !camera?.projectionMatrix || !camera.matrixWorldInverse) return null;
    const clip = new Vector4(...anchor, 1).applyMatrix4(camera.matrixWorldInverse).applyMatrix4(camera.projectionMatrix);
    if (![clip.x, clip.y, clip.z, clip.w].every(Number.isFinite) || clip.w <= 0 || Math.abs(clip.z / clip.w) > 1) return { visible: false };
    return { visible: true, x: (clip.x / clip.w + 1) * width / 2, y: (1 - clip.y / clip.w) * height / 2 };
  };
  const update = (camera = lastCamera) => {
    if (disposed) return;
    lastCamera = camera;
    // Parameter edits retain native range/X targets. A resized viewport must
    // still bring focused controls back on screen without replacing their DOM.
    if (focusedRange && !root.contains(focusedRange)) focusedRange = null;
    const width = root.clientWidth || container.clientWidth || container.getBoundingClientRect().width;
    const height = root.clientHeight || container.clientHeight || container.getBoundingClientRect().height;
    if (!(width > 0 && height > 0)) return;
    const frame = container.getBoundingClientRect(), layer = root.getBoundingClientRect();
    const sceneWidth = container.clientWidth || frame.width || width, sceneHeight = container.clientHeight || frame.height || height;
    const offsetX = (layer.left ?? layer.x ?? 0) - (frame.left ?? frame.x ?? 0) - (container.clientLeft || 0);
    const offsetY = (layer.top ?? layer.y ?? 0) - (frame.top ?? frame.y ?? 0) - (container.clientTop || 0);
    const viewport = { width, height, sceneWidth, sceneHeight, offsetX, offsetY };
    const resized = lastViewport && Object.keys(viewport).some(key => viewport[key] !== lastViewport[key]);
    if ((pressedPointers.size || focusedRange || interactionActive) && !resized && root.dataset.mobile === String(Boolean(mobileMedia?.matches))) return;
    lastViewport = viewport;
    syncMobileLayout();
    camera?.updateMatrixWorld?.();
    const pointFor = anchor => {
      const point = project(anchor, camera, sceneWidth, sceneHeight);
      return point?.visible ? { ...point, x: point.x - offsetX, y: point.y - offsetY } : point;
    };
    const selectedPoint = pointFor(selection?.anchor);
    menu.hidden = !selection || !menuOpen || (!mobileMedia?.matches && selectedPoint?.visible === false);
    if (mobileMedia?.matches) {
      root.dataset.layout = 'mobile'; toolsHost.classList.remove('is-stacked');
      return;
    }
    const entries = [
      ...(!menu.hidden ? [{ element: menu, point: selectedPoint, menu: true }] : []),
      ...[...tools.values()].map(tool => ({ element: tool.element, point: pointFor(tool.value.anchor),
        ...(tool.value.avoidAnchors===undefined?{}:{avoidPoints:tool.value.avoidAnchors.map(pointFor)}) })),
    ];
    const sizes = entries.map(entry => {
      entry.element.style.maxWidth = `${width}px`;
      const rect = entry.element.getBoundingClientRect();
      return { ...entry, width: Math.min(rect.width || (entry.menu ? 216 : 260), width), height: rect.height || (entry.menu ? 84 : 52) };
    });
    const targets = sizes.flatMap(entry=>[entry.point,...(entry.avoidPoints??[])]).filter(point => point?.visible && point.x >= 0 && point.x <= width
      && point.y >= 0 && point.y <= height).map(point => ({
      x: point.x - ANCHOR_RADIUS, y: point.y - ANCHOR_RADIUS,
      width: ANCHOR_RADIUS * 2, height: ANCHOR_RADIUS * 2,
    }));
    const placed = []; let canFit = true;
    for (const entry of sizes) {
      const point = entry.point?.visible ? entry.point : null;
      const clearance = ANCHOR_RADIUS + GAP;
      const candidates = point ? [[point.x - entry.width / 2, point.y - entry.height - clearance],
        [point.x - entry.width / 2, point.y + clearance], [point.x + clearance, point.y - entry.height / 2],
        [point.x - entry.width - clearance, point.y - entry.height / 2]] : [];
      candidates.push([0, height - entry.height], [0, 0], [width - entry.width, height - entry.height], [width - entry.width, 0]);
      for (const previous of placed) candidates.push([previous.x, previous.y - entry.height - GAP],
        [previous.x, previous.y + previous.height + GAP], [previous.x + previous.width + GAP, previous.y],
        [previous.x - entry.width - GAP, previous.y]);
      const spot = candidates.map(([x, y]) => ({ ...entry, x: clamp(x, 0, Math.max(0, width - entry.width)),
        y: clamp(y, 0, Math.max(0, height - entry.height)) }))
        .find(candidate => !placed.some(previous => overlaps(candidate, previous))
          && !targets.some(target => overlaps(candidate, target)));
      if (!spot) { canFit = false; break; }
      placed.push(spot);
    }
    root.dataset.layout = canFit ? 'floating' : 'stacked';
    toolsHost.classList.toggle('is-stacked', !canFit);
    toolsHost.style.top = !canFit && !menu.hidden ? `${sizes[0].height + GAP}px` : '0px';
    if (!canFit) {
      if (!menu.hidden) { menu.style.left = '0px'; menu.style.top = '0px'; }
      for (const tool of tools.values()) { tool.element.style.left = ''; tool.element.style.top = ''; }
    } else for (const spot of placed) {
      spot.element.style.left = `${Math.round(spot.x)}px`; spot.element.style.top = `${Math.round(spot.y)}px`;
    }
  };
  for (const [text, name, type] of [['隐藏', '隐藏构件', 'hide'], ['选中相似', '选中相似构件', 'select-similar'], ['尺寸', '查看构件尺寸', 'dimensions'],
    ['淡化隔离', '淡化隔离构件', 'isolate']]) {
    const button = document.createElement('button'); button.type = 'button'; button.textContent = text;
    button.dataset.command = type;
    button.setAttribute('aria-label', name); actions.append(button);
    commandControls.add(button);
    selectionButtons.set(type,button);
    const click = () => { if (!disposed && !busy && !button.disabled && selection && !menu.hidden) onCommand({ type:type==='select-similar'&&selection.multi?'cancel-multi':type }); };
    button.addEventListener('click', click); cleanups.push(() => button.removeEventListener('click', click));
  }
  const removeTool = (tool) => {
    tool.floatingCleanup?.();
    tool.controlCleanups?.forEach(cleanup => cleanup()); tool.cleanups.forEach(cleanup => cleanup());
    for (const control of [tool.close, tool.range, tool.box, tool.flip, ...(tool.boxRanges ?? []), ...(tool.axisButtons ?? [])]) commandControls.delete(control);
    tool.element.remove();
  };
  const updateBoxControls = tool => {
    if (!tool.boxRanges) return;
    const {bounds,label:name}=tool.value, axis=tool.boxAxis ?? 0, axisName=['X','Y','Z'][axis];
    const limits=tool.boxLimits;
    for (let i=0;i<3;i++) {
      limits.min[i]=Math.min(limits.min[i],bounds.min[i]); limits.max[i]=Math.max(limits.max[i],bounds.max[i]);
      tool.axisButtons[i].setAttribute('aria-pressed',String(i===axis));
    }
    const step=Math.min(Math.max((limits.max[axis]-limits.min[axis])/1000,Number.EPSILON), (bounds.max[axis]-bounds.min[axis])/4);
    tool.boxRanges.forEach((range,i)=>{
      range.min=String(i===0?limits.min[axis]:bounds.min[axis]+step);
      range.max=String(i===0?bounds.max[axis]-step:limits.max[axis]);
      range.step=String(step); range.value=String(bounds[i===0?'min':'max'][axis]);
      range.setAttribute('aria-label',`${name}${axisName}${i===0?'下':'上'}边界`);
      tool.boxRangeLabels[i].textContent=`${axisName} ${i===0?'下':'上'}边界`;
    });
  };
  const updateControls = (tool) => {
    const { controls, label: name } = tool.value;
    const shape = [Boolean(controls), controls?.noRange === true, typeof controls?.showBox === 'boolean', typeof controls?.flipped === 'boolean', Boolean(tool.value.bounds)].join(':');
    if (tool.controlsShape !== shape) {
      tool.controlCleanups?.forEach(cleanup => cleanup()); tool.controlsElement?.remove();
      for (const control of [tool.range, tool.box, tool.flip, ...(tool.boxRanges ?? []), ...(tool.axisButtons ?? [])]) commandControls.delete(control);
      tool.controlCleanups = []; tool.controlsShape = shape; tool.range = tool.box = tool.flip = null; tool.boxRanges = tool.axisButtons = null;
      if (controls) {
        const group = make('div', 'viewer-tool-overlay__controls'); tool.controlsElement = group; tool.element.append(group);
        const listen = (element, type, callback) => {
          commandControls.add(element);
          const guarded = event => { if (!disposed && !busy && tools.get(tool.value.id) === tool) callback(event); };
          element.addEventListener(type, guarded); tool.controlCleanups.push(() => element.removeEventListener(type, guarded));
        };
        if (controls.noRange !== true) {
          const range = make('input', 'viewer-tool-overlay__range'); range.type = 'range'; tool.range = range; group.append(range);
          listen(range, 'input', () => {
            const value = Number(range.value);
            if (!Number.isFinite(value) || range.value.trim() === '') return;
            const bounded = Math.min(Number(tool.value.controls.max), Math.max(Number(tool.value.controls.min), value));
            range.value = String(bounded); tool.value = { ...tool.value, controls: { ...tool.value.controls, value: bounded } };
            onCommand({ type: 'move', id: tool.value.id, value: bounded });
          });
        }
        if (tool.value.kind === 'box' && tool.value.bounds) {
          const panel=make('div','viewer-tool-overlay__box-ranges'); group.append(panel);
          const axes=make('div','viewer-tool-overlay__box-axes'); axes.setAttribute('role','group'); axes.setAttribute('aria-label','剖面框调整轴'); panel.append(axes);
          tool.boxAxis=0; tool.boxLimits={min:[...tool.value.bounds.min],max:[...tool.value.bounds.max]};
          tool.axisButtons=['X','Y','Z'].map((axis,i)=>{
            const button=make('button','',axis); button.type='button'; button.setAttribute('aria-label',`调整${name}${axis}范围`); axes.append(button);
            listen(button,'click',()=>{tool.boxAxis=i; updateBoxControls(tool);}); return button;
          });
          tool.boxRangeLabels=[];
          tool.boxRanges=[0,1].map(i=>{
            const label=make('label','viewer-tool-overlay__box-range-label');
            const text=make('span'); const range=make('input','viewer-tool-overlay__range'); range.type='range'; label.append(text,range); panel.append(label); tool.boxRangeLabels.push(text);
            listen(range,'input',()=>{
              const value=Number(range.value); if(!Number.isFinite(value)||range.value.trim()==='')return;
              const bounded=clamp(value,Number(range.min),Number(range.max));
              const bounds={min:[...tool.value.bounds.min],max:[...tool.value.bounds.max]},axis=tool.boxAxis;
              bounds[i===0?'min':'max'][axis]=bounded; tool.value={...tool.value,bounds}; updateBoxControls(tool);
              onCommand({type:'resize',id:tool.value.id,axis:['X','Y','Z'][axis],min:bounds.min[axis],max:bounds.max[axis]});
            }); return range;
          });
        }
        if (typeof controls.showBox === 'boolean') {
          const wrapper = make('label', 'viewer-tool-overlay__check'); const box = make('input'); box.type = 'checkbox';
          wrapper.append(box, make('span', '', '控制框')); group.append(wrapper); tool.box = box;
          listen(box, 'change', () => onCommand({ type: 'toggle-box', id: tool.value.id, value: box.checked }));
        }
        if (typeof controls.flipped === 'boolean') {
          const flip = make('button', 'viewer-tool-overlay__flip', '翻转'); flip.type = 'button'; group.append(flip); tool.flip = flip;
          listen(flip, 'click', () => onCommand({ type: 'flip', id: tool.value.id }));
        }
      }
    }
    updateBoxControls(tool);
    if (tool.range) {
      tool.range.min = String(controls.min); tool.range.max = String(controls.max);
      tool.range.step = String(controls.step ?? 'any'); tool.range.value = String(controls.value);
      tool.range.setAttribute('aria-label', `移动${name}`);
    }
    if (tool.box) { tool.box.checked = controls.showBox; tool.box.setAttribute('aria-label', `显示${name}控制框`); }
    if (tool.flip) { tool.flip.setAttribute('aria-label', `翻转${name}方向`); tool.flip.setAttribute('aria-pressed', controls.flipped); }
  };
  const setTools = (values = [], options = {}) => {
    if (disposed) return;
    if (!Array.isArray(values)) throw new TypeError('Viewer tools must be an array.');
    values = values.map(normalizeTool);
    const ids = new Set(values.map(value => value.id));
    if (ids.size !== values.length) throw new TypeError('Viewer tool IDs must be unique.');
    interactionActive = options.interactionActive === true;
    for (const [id, tool] of tools) if (!ids.has(id)) { removeTool(tool); tools.delete(id); }
    for (const value of values) {
      let tool = tools.get(value.id);
      if (!tool) {
        const element = document.createElement('section'); element.classList.add('viewer-tool-overlay__tool');
        element.setAttribute('role', 'group'); element.dataset.toolId = value.id;
        const title = document.createElement('span'); title.classList.add('viewer-tool-overlay__title');
        const close = document.createElement('button'); close.type = 'button'; close.textContent = '×';
        close.classList.add('viewer-tool-overlay__close'); element.append(title, close);
        tool = { element, title, close, cleanups: [], value };
        const current = tool;
        commandControls.add(close);
        const click = () => { if (!disposed && !busy && tools.get(value.id) === current) onCommand({ type: 'close', id: value.id }); };
        close.addEventListener('click', click); tool.cleanups.push(() => close.removeEventListener('click', click));
        tools.set(value.id, tool);
      }
      tool.value = value; tool.title.setAttribute('title',value.label); tool.title.textContent = value.label ?? value.kind ?? '工具';
      if(isSection(tool)&&!tool.floatingCleanup)tool.floatingCleanup=floatingDock.bindHandle(tool.title);
      else if(!isSection(tool)&&tool.floatingCleanup){tool.floatingCleanup();tool.floatingCleanup=null;}
      tool.close.setAttribute('aria-label', `关闭${tool.title.textContent}`);
      tool.element.setAttribute('aria-label', tool.title.textContent); tool.element.dataset.kind = value.kind;
      updateControls(tool);
      // Preserve native range focus while the host echoes a move value back into the UI.
      const host=mobileMedia?.matches?(isSection(tool)?dock:statusTools):toolsHost;
      if (tool.element.parentNode !== host) host.append(tool.element);
    }
    syncBusy(); syncMobileLayout(); update();
  };
  const closeMenu = () => { menuOpen = false; menu.hidden = true; update(); };
  const escape = event => { if (!disposed && event.key === 'Escape' && !menu.hidden) { closeMenu(); event.preventDefault(); } };
  document.addEventListener('keydown', escape); cleanups.push(() => document.removeEventListener('keydown', escape));
  const clearReleaseTimer = () => {
    if (releaseTimer !== null) { globalThis.clearTimeout(releaseTimer); releaseTimer = null; }
  };
  const flushReleasedPointers = () => {
    clearReleaseTimer();
    if (!releasedPointers.size) return;
    for (const id of releasedPointers) pressedPointers.delete(id);
    releasedPointers.clear(); update();
  };
  const press = event => {
    if (disposed || !Number.isFinite(event.pointerId) || (event.button !== undefined && event.button !== 0)) return;
    if (menu.contains(event.target) || [...tools.values()].some(tool => tool.element.contains(event.target))) {
      pressedPointers.add(event.pointerId); releasedPointers.delete(event.pointerId);
      if (!releasedPointers.size) clearReleaseTimer();
    }
  };
  const release = event => {
    if (!pressedPointers.has(event.pointerId)) return;
    if (event.type === 'pointerup' && !focusedRange) {
      // Native mouseup/click hit testing follows pointerup. Keep the pressed
      // target in place until its click bubbles through this layer, including
      // touch browsers with delayed compatibility clicks. The bounded fallback
      // handles a release that generates no click without leaving the UI pinned.
      releasedPointers.add(event.pointerId); clearReleaseTimer();
      releaseTimer = globalThis.setTimeout(flushReleasedPointers, 500);
      return;
    }
    // Implicit capture loss after a normal up must not unpin before its click.
    if (event.type === 'lostpointercapture' && releasedPointers.has(event.pointerId)) return;
    releasedPointers.delete(event.pointerId); pressedPointers.delete(event.pointerId);
    if (!releasedPointers.size) clearReleaseTimer();
    if (!pressedPointers.size) update();
  };
  const outsideClick = event => { if (!root.contains(event.target)) flushReleasedPointers(); };
  root.addEventListener('click', flushReleasedPointers); cleanups.push(() => root.removeEventListener('click', flushReleasedPointers));
  document.addEventListener('click', outsideClick, true); cleanups.push(() => document.removeEventListener('click', outsideClick, true));
  const isOwnedRange = target => target?.tagName === 'INPUT' && target.type === 'range' && root.contains(target);
  const focusIn = event => { if (isOwnedRange(event.target)) focusedRange = event.target; };
  const focusOut = event => {
    if (event.target !== focusedRange) return;
    focusedRange = isOwnedRange(event.relatedTarget) ? event.relatedTarget : null;
    if (!focusedRange) update();
  };
  const blur = () => {
    clearReleaseTimer(); releasedPointers.clear();
    if (pressedPointers.size || focusedRange) { pressedPointers.clear(); focusedRange = null; update(); }
  };
  const focus = () => { if (isOwnedRange(document.activeElement)) focusedRange = document.activeElement; };
  for (const [type, callback] of [['focusin', focusIn], ['focusout', focusOut]]) {
    root.addEventListener(type, callback); cleanups.push(() => root.removeEventListener(type, callback));
  }
  root.addEventListener('pointerdown', press); cleanups.push(() => root.removeEventListener('pointerdown', press));
  for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) {
    // Capture sees releases outside the card. It neither captures the pointer
    // itself nor stops/prevents unrelated canvas gestures.
    document.addEventListener(type, release, true); cleanups.push(() => document.removeEventListener(type, release, true));
  }
  if (document.defaultView) {
    document.defaultView.addEventListener('blur', blur); cleanups.push(() => document.defaultView.removeEventListener('blur', blur));
    document.defaultView.addEventListener('focus', focus); cleanups.push(() => document.defaultView.removeEventListener('focus', focus));
  }
  // The overlay is a sibling of the canvas, never part of its picking/gesture target.
  for (const type of ['pointerdown', 'pointerup', 'pointercancel', 'click', 'dblclick', 'wheel', 'contextmenu']) {
    const stop = event => event.stopPropagation();
    root.addEventListener(type, stop); cleanups.push(() => root.removeEventListener(type, stop));
  }
  root.append(menu, toolsHost, statusTools, dock); container.append(root);
  const mediaChanged=()=>{
    const active=document.activeElement, restore=isOwnedRange(active);
    focusedRange=null; pressedPointers.clear(); clearReleaseTimer(); releasedPointers.clear();
    syncMobileLayout();
    lastViewport=null; update();
    if(restore && root.contains(active)){active.focus?.({preventScroll:true});focusedRange=active;}
  };
  mobileMedia?.addEventListener?.('change',mediaChanged);
  cleanups.push(()=>mobileMedia?.removeEventListener?.('change',mediaChanged));
  return {
    setSelection(value) { if (disposed) return;
      selection = value == null ? null : { key: value.key, label: String(value.label ?? '所选构件'), multi:value.multi===true, anchor: copyAnchor(value.anchor) };
      menuOpen = Boolean(value); label.textContent = selection?.label ?? '所选构件';syncSelectionActions(); update(); },
    setTools, update, setBusy(value) { if (!disposed) { busy = Boolean(value); syncBusy(); syncMobileLayout(); } },
    closeMenu,
    dispose() { if (disposed) return; disposed = true; floatingDock.dispose();cleanups.splice(0).forEach(cleanup => cleanup());
      clearReleaseTimer(); releasedPointers.clear();
      for (const tool of tools.values()) removeTool(tool); tools.clear(); sectionTabs.forEach(tab=>tab.cleanup()); sectionTabs.clear(); menu.remove(); commandControls.clear(); pressedPointers.clear(); focusedRange = null; root.remove(); },
  };
}
