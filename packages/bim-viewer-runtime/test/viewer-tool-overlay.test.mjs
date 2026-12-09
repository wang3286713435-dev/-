import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { PerspectiveCamera, Vector3 } from 'three';
import { createViewerToolOverlay } from '../src/viewer-tool-overlay.mjs';

class FakeElement {
  constructor(tag, document) {
    this.tagName = tag.toUpperCase(); this.ownerDocument = document;
    this.children = []; this.parentNode = null; this.listeners = new Map();
    this.attributes = new Map(); this.dataset = {}; this.style = {};
    this.hidden = false; this.disabled = false; this.value = ''; this._text = '';
    const classes = new Set();
    this.classList = { add: (...names) => names.forEach(name => classes.add(name)),
      remove: (...names) => names.forEach(name => classes.delete(name)),
      contains: name => classes.has(name),
      toggle(name, force) { const next = force ?? !classes.has(name); next ? classes.add(name) : classes.delete(name); return next; } };
  }
  set textContent(value) { this._text = String(value); this.children = []; }
  get textContent() { return this._text + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { this.appends = (this.appends ?? 0) + 1; for (const node of nodes) { node.remove(); node.parentNode = this; this.children.push(node); } }
  remove() { if (this.parentNode) this.parentNode.children = this.parentNode.children.filter(child => child !== this); this.parentNode = null; }
  setAttribute(name, value) { this.attributes.set(name, String(value)); }
  getAttribute(name) { return this.attributes.get(name) ?? null; }
  removeAttribute(name) { this.attributes.delete(name); }
  addEventListener(type, callback) { if (!this.listeners.has(type)) this.listeners.set(type, new Set()); this.listeners.get(type).add(callback); }
  removeEventListener(type, callback) { this.listeners.get(type)?.delete(callback); }
  fire(type, values = {}) {
    const event = { type, target: this, currentTarget: this, preventDefault() { this.defaultPrevented = true; }, stopPropagation() { this.propagationStopped = true; }, ...values };
    for (const listener of [...(this.listeners.get(type) ?? [])]) listener(event);
    return event;
  }
  focus() { this.ownerDocument.activeElement = this; }
  contains(node) { return this === node || this.children.some(child => child.contains(node)); }
  getBoundingClientRect() {
    const width = this.clientWidth ?? (this.classList.contains('viewer-tool-overlay__selection') ? 216 : 260);
    const height = this.clientHeight ?? (this.classList.contains('viewer-tool-overlay__selection') ? 84 : 108);
    return { left: Number.parseFloat(this.style.left) || 0, top: Number.parseFloat(this.style.top) || 0, width, height };
  }
}
function fixture(width = 375, height = 812) {
  const document = new FakeElement('document'); document.ownerDocument = document;
  document.defaultView = new FakeElement('window', document);
  document.createElement = tag => new FakeElement(tag, document);
  const container = document.createElement('div'); container.clientWidth = width; container.clientHeight = height;
  document.append(container); const commands = [];
  return { document, container, commands, overlay: createViewerToolOverlay({ container, document, onCommand: command => commands.push(command) }) };
}
function descendants(node) { return node.children.flatMap(child => [child, ...descendants(child)]); }
function find(node, name) { return descendants(node).find(child => child.getAttribute('aria-label') === name); }
function camera() { const value = new PerspectiveCamera(50, 375 / 812, 0.1, 100); value.position.set(0, 0, 10); value.updateMatrixWorld(); return value; }

test('similar selection toggles to cancel-multi and keeps single-component dimensions unavailable until cancelled', () => {
  const { container, overlay, commands } = fixture();
  overlay.setSelection({ key: 'group-a', label: 'B2机电 · 已选中 12 个构件', multi: true, anchor: [0, 0, 0] });
  const cancel=find(container,'取消多选');
  assert.ok(cancel);
  assert.equal(cancel.textContent,'取消多选');
  cancel.fire('click');assert.deepEqual(commands,[{type:'cancel-multi'}]);
  const dimension=find(container,'查看构件尺寸');assert.equal(dimension.disabled,true);
  dimension.fire('click');assert.equal(commands.length,1);
  overlay.setBusy(true);overlay.setBusy(false);assert.equal(dimension.disabled,true);
  overlay.setSelection({ key:'single-a',label:'风管',anchor:[0,0,0] });
  assert.equal(dimension.disabled,false);assert.equal(find(container,'选中相似构件').textContent,'选中相似');
  overlay.dispose();
});

test('selection menu uses inert labels and emits only the four explicit component commands', () => {
  const { container, overlay, commands } = fixture();
  overlay.setSelection({ key: 'ifc-a', label: '<img onerror=alert(1)>', anchor: [0, 0, 0] });
  assert.ok(container.textContent.includes('<img onerror=alert(1)>'));
  for (const [label, type] of [['隐藏构件', 'hide'], ['选中相似构件', 'select-similar'], ['查看构件尺寸', 'dimensions'], ['淡化隔离构件', 'isolate']]) {
    const button = find(container, label); assert.equal(button.tagName, 'BUTTON');
    assert.equal(button.dataset.command, type);
    button.fire('click'); assert.deepEqual(commands.at(-1), { type });
  }
  assert.equal(descendants(container).filter(node => node.tagName === 'IMG').length, 0);
  overlay.setSelection(null);
  assert.equal(find(container, '构件操作').hidden, true);
  overlay.dispose();
});

test('select-similar reuses the phone summary action menu and respects its busy and selection guards', () => {
  const { document, container, overlay: initial } = fixture(); initial.dispose();
  const slot = document.createElement('div'); document.append(slot);
  const media = { matches: true, addEventListener() {}, removeEventListener() {} };
  const commands = [];
  const overlay = createViewerToolOverlay({ container, document, mobileMedia: media,
    mobileSelectionContainer: slot, isMobileDetailOpen: () => true, onCommand: command => commands.push(command) });
  overlay.setSelection({ key: 'ifc-room', label: '房间', anchor: [0, 0, 0] });
  const button = find(slot, '选中相似构件');
  assert.ok(button, 'the existing bottom summary must offer similar selection without a second scene popup');
  assert.equal(button.dataset.command, 'select-similar');
  assert.equal(button.textContent, '选中相似');
  assert.equal(descendants(find(slot, '构件操作')).filter(node => node.tagName === 'BUTTON').length, 4);
  assert.equal(find(container, '构件操作'), undefined);
  button.fire('click'); assert.deepEqual(commands, [{ type: 'select-similar' }]);
  overlay.setBusy(true); assert.equal(button.disabled, true);
  button.fire('click'); assert.equal(commands.length, 1);
  overlay.setBusy(false); overlay.setSelection(null);
  button.fire('click'); assert.equal(commands.length, 1);
  overlay.dispose();
});

test('independent tool close buttons survive Escape and cannot close a sibling tool', () => {
  const { container, document, overlay, commands } = fixture();
  overlay.setSelection({ key: 'a', label: '构件 A', anchor: [0, 0, 0] });
  overlay.setTools([{ id: 'd-1', kind: 'dimensions', label: '尺寸 A' }, { id: 's-2', kind: 'section', label: '<截面 B>' }]);
  assert.ok(container.textContent.includes('<截面 B>'));
  const first = find(container, '关闭尺寸 A'), second = find(container, '关闭<截面 B>');
  document.fire('keydown', { key: 'Escape' });
  assert.equal(find(container, '构件操作').hidden, true);
  assert.equal(first.disabled, false); assert.equal(second.disabled, false);
  first.fire('click'); assert.deepEqual(commands, [{ type: 'close', id: 'd-1' }]);
  assert.ok(descendants(container).includes(second));
  second.fire('click'); assert.deepEqual(commands.at(-1), { type: 'close', id: 's-2' });
  assert.equal(find(container, '构件操作').hidden, true);
  overlay.setTools([{ id: 's-2', kind: 'section', label: '截面 B' }]);
  first.fire('click'); assert.equal(commands.length, 2, 'removed stale buttons cannot issue commands');
  overlay.dispose();
});

test('an isolation X remains at its press location through pointerup until the native click has reached it', () => {
  const { container, document, overlay, commands } = fixture(); const view = camera();
  const descriptor = { id: 'isolate-1', kind: 'isolate', label: '淡化隔离 A', anchor: [0, 0, 0] };
  overlay.setTools([descriptor]); overlay.update(view);
  const root = container.children[0], close = find(container, '关闭淡化隔离 A'), card = close.parentNode;
  const before = [card.style.left, card.style.top];
  root.fire('pointerdown', { target: close, pointerId: 9, button: 0 });
  view.position.x = 2; view.updateMatrixWorld();
  overlay.setTools([{ ...descriptor, anchor: [3, 2, 0] }]);
  document.fire('pointerup', { target: close, pointerId: 9 });
  overlay.update(view);
  assert.deepEqual([card.style.left, card.style.top], before,
    'capture-phase pointerup must not move the X before the following native mouseup/click hit test');
  close.fire('click'); root.fire('click', { target: close });
  assert.deepEqual(commands, [{ type: 'close', id: 'isolate-1' }]);
  assert.notDeepEqual([card.style.left, card.style.top], before, 'after delivery the latest anchor can be projected');
  overlay.dispose();
});

test('capture loss after pointerup preserves the click target while cancellation and clickless release eventually unpin it', async () => {
  const { container, document, overlay } = fixture(); const view = camera();
  const descriptor = { id: 'isolate-1', kind: 'isolate', label: '淡化隔离 A', anchor: [0, 0, 0] };
  overlay.setTools([descriptor]); overlay.update(view);
  const root = container.children[0], close = find(container, '关闭淡化隔离 A'), card = close.parentNode;
  const before = [card.style.left, card.style.top];
  root.fire('pointerdown', { target: close, pointerId: 3, button: 0 });
  overlay.setTools([{ ...descriptor, anchor: [3, 2, 0] }]);
  document.fire('pointerup', { target: close, pointerId: 3 });
  document.fire('lostpointercapture', { target: close, pointerId: 3 });
  assert.deepEqual([card.style.left, card.style.top], before, 'implicit capture loss cannot steal the pending touch click');
  document.fire('pointercancel', { target: close, pointerId: 3 });
  assert.notDeepEqual([card.style.left, card.style.top], before, 'an actual cancellation releases immediately');
  const moved = [card.style.left, card.style.top];
  root.fire('pointerdown', { target: close, pointerId: 4, button: 0 });
  overlay.setTools([{ ...descriptor, anchor: [-3, -2, 0] }]);
  document.fire('pointerup', { target: close, pointerId: 4 });
  assert.deepEqual([card.style.left, card.style.top], moved);
  await new Promise(resolve => setTimeout(resolve, 550));
  assert.notDeepEqual([card.style.left, card.style.top], moved, 'a browser that suppresses click cannot leave the layer pinned');
  overlay.dispose();
  assert.equal(document.listeners.get('click').size, 0);
});

test('section controls emit bounded finite moves and preserve slider focus across host updates', () => {
  const { container, document, overlay, commands } = fixture();
  const descriptor = { id: 'cut', kind: 'section', label: '水平截面', controls: { min: -2, max: 10, value: 3, step: 0.5, showBox: true, flipped: false } };
  overlay.setTools([descriptor]);
  const range = find(container, '移动水平截面');
  assert.equal(range.tagName, 'INPUT'); assert.equal(range.type, 'range');
  assert.equal(range.min, '-2'); assert.equal(range.max, '10'); assert.equal(range.step, '0.5');
  range.focus(); range.value = '9.5'; range.fire('input');
  assert.deepEqual(commands.at(-1), { type: 'move', id: 'cut', value: 9.5 });
  overlay.setTools([{ ...descriptor, controls: { ...descriptor.controls, value: 9.5 } }]);
  assert.equal(find(container, '移动水平截面'), range); assert.equal(document.activeElement, range);
  range.value = '100'; range.fire('input'); assert.equal(commands.at(-1).value, 10);
  const count = commands.length; range.value = 'NaN'; range.fire('input'); assert.equal(commands.length, count);
  const box = find(container, '显示水平截面控制框'); box.checked = false; box.fire('change');
  assert.deepEqual(commands.at(-1), { type: 'toggle-box', id: 'cut', value: false });
  find(container, '翻转水平截面方向').fire('click');
  assert.deepEqual(commands.at(-1), { type: 'flip', id: 'cut' });
  overlay.dispose();
});

test('busy state disables every command while Escape still only dismisses the menu and disposal removes listeners', () => {
  const { container, document, overlay, commands } = fixture();
  overlay.setSelection({ key: 'a', label: 'A', anchor: [0, 0, 0] });
  overlay.setTools([{ id: 'cut', kind: 'section', label: '截面', controls: { min: 0, max: 1, value: 0.5 } }]);
  const buttons = descendants(container).filter(node => ['BUTTON', 'INPUT'].includes(node.tagName));
  overlay.setBusy(true);
  assert.ok(buttons.every(button => button.disabled));
  assert.equal(container.children[0].getAttribute('aria-busy'), 'true');
  for (const button of buttons) { button.fire('click'); button.fire('input'); }
  assert.deepEqual(commands, []);
  document.fire('keydown', { key: 'Escape' }); assert.equal(find(container, '构件操作').hidden, true);
  overlay.setBusy(false); assert.ok(buttons.every(button => !button.disabled));
  overlay.dispose(); overlay.dispose();
  assert.equal(container.children.length, 0);
  for (const button of buttons) { button.fire('click'); button.fire('input'); }
  assert.deepEqual(commands, []);
  assert.equal(document.listeners.get('keydown').size, 0);
  assert.ok(buttons.every(button => [...button.listeners.values()].every(listeners => listeners.size === 0)));
  overlay.setSelection({ key: 'late', label: 'Late' }); overlay.setTools([]); overlay.update(camera());
  assert.equal(container.children.length, 0);
});

test('world anchors follow the camera, remain inside the screen and avoid overlapping tool cards', () => {
  const { container, overlay } = fixture(); const view = camera();
  overlay.setSelection({ key: 'a', label: 'A', anchor: [0, 0, 0] });
  overlay.setTools([{ id: 'dimensions', kind: 'dimensions', label: '尺寸', anchor: [0, 0, 0] },
    { id: 'section', kind: 'section', label: '截面', anchor: [0, 0, 0] }, { id: 'isolate', kind: 'isolate', label: '隔离' }]);
  overlay.update(view);
  const menu = find(container, '构件操作'); const initialLeft = Number.parseFloat(menu.style.left);
  assert.ok(Number.isFinite(initialLeft));
  view.position.x = 2; view.updateMatrixWorld(); overlay.update(view);
  assert.ok(Number.parseFloat(menu.style.left) < initialLeft, 'world point moves left when the camera moves right');
  const cards = [menu, ...descendants(container).filter(node => node.classList.contains('viewer-tool-overlay__tool'))];
  for (const [index, card] of cards.entries()) {
    const rect = card.getBoundingClientRect();
    assert.ok(rect.left >= 0 && rect.top >= 0);
    assert.ok(rect.left + rect.width <= 375 && rect.top + rect.height <= 812);
    for (const other of cards.slice(index + 1)) {
      const b = other.getBoundingClientRect();
      assert.ok(rect.left + rect.width <= b.left || b.left + b.width <= rect.left || rect.top + rect.height <= b.top || b.top + b.height <= rect.top,
        'selection and tool cards cannot cover one another');
    }
  }
  overlay.setSelection({ key: 'edge', label: '屏外', anchor: [100, 100, 0] }); overlay.update(view);
  assert.equal(menu.hidden, false, 'off-screen XY anchors clamp to the edge');
  assert.ok(Number.parseFloat(menu.style.left) >= 0 && Number.parseFloat(menu.style.top) >= 0);
  overlay.setSelection({ key: 'behind', label: '背面', anchor: [0, 0, 20] }); overlay.update(view);
  assert.equal(menu.hidden, true, 'points behind the camera do not appear over the screen');
  overlay.setSelection({ key: 'a', label: 'A', anchor: [0, 0, 0] }); overlay.closeMenu(); overlay.update(view);
  assert.equal(menu.hidden, true, 'camera updates do not reopen an explicitly dismissed menu');
  overlay.dispose();
});

test('invalid descriptors cannot corrupt active tools or produce NaN range commands', () => {
  const { container, overlay } = fixture();
  const good = { id: 'cut', kind: 'section', label: '水平截面', controls: { min: 0, max: 10, value: 5, step: 0.5 } };
  overlay.setTools([good]);
  assert.throws(() => overlay.setTools([{ ...good, controls: { min: 10, max: 0, value: 5 } }]), /controls/i);
  assert.throws(() => overlay.setTools([{ ...good, controls: { min: 0, max: 10, value: NaN } }]), /controls/i);
  assert.throws(() => overlay.setTools([{ ...good, controls: { min: 0, max: 10, value: 5, step: 0 } }]), /controls/i);
  assert.throws(() => overlay.setTools([good, good]), /unique/i);
  assert.throws(() => overlay.setSelection({ key: 'bad', label: 'Bad', anchor: [0, Infinity, 0] }), /anchor/i);
  assert.equal(find(container, '移动水平截面').value, '5', 'validation precedes DOM reconciliation');
  good.controls.value = 7;
  assert.equal(find(container, '移动水平截面').value, '5', 'host-owned descriptor mutation does not change internal state');
  overlay.dispose();
});

test('unchanged tool updates retain the same DOM position instead of detaching the focused input', () => {
  const { container, overlay } = fixture();
  const tool = { id: 'cut', kind: 'section', label: '水平截面', controls: { min: 0, max: 1, value: 0.2 } };
  overlay.setTools([tool]); const range = find(container, '移动水平截面');
  const host = range.parentNode.parentNode.parentNode; const mutations = host.appends;
  overlay.setTools([{ ...tool, controls: { ...tool.controls, value: 0.4 } }]);
  assert.equal(host.appends, mutations, 'append(existingChild) blurs native range inputs in real browsers');
  assert.equal(find(container, '移动水平截面'), range);
  overlay.dispose();
});

test('overlay pointer and wheel events stop before the viewer without preventing native input behavior', () => {
  const { container, overlay } = fixture(); const root = container.children[0];
  for (const type of ['pointerdown', 'pointerup', 'click', 'dblclick', 'wheel', 'contextmenu']) {
    const event = root.fire(type);
    assert.equal(event.propagationStopped, true, `${type} must not initiate a canvas action`);
    assert.notEqual(event.defaultPrevented, true, 'range dragging, focus, and scrolling retain their native default behavior');
  }
  overlay.dispose();
  assert.ok([...root.listeners.values()].every(listeners => listeners.size === 0));
});

test('section state descriptors support a box-only helper toggle and top-level plane flip state', () => {
  const { container, overlay, commands } = fixture();
  overlay.setTools([{ id: 'box', kind: 'box', label: '范围剖切', helpersVisible: true,
    controls: { showBox: true, noRange: true } },
  { id: 'plane', kind: 'plane', label: '水平面', flipped: true, controls: { min: -1, max: 1, value: 0, showBox: false } }]);
  assert.equal(find(container, '移动范围剖切'), undefined);
  assert.equal(find(container, '翻转范围剖切方向'), undefined);
  assert.equal(find(container, '翻转水平面方向').getAttribute('aria-pressed'), 'true');
  const box = find(container, '显示范围剖切控制框'); box.checked = false; box.fire('change');
  assert.deepEqual(commands.at(-1), { type: 'toggle-box', id: 'box', value: false });
  overlay.dispose();
});

test('small viewports use a scrollable tool stack with a separate menu and scoped 44px accessible CSS', () => {
  const { container, overlay } = fixture(320, 240);
  overlay.setSelection({ key: 'a', label: 'A', anchor: [0, 0, 0] });
  overlay.setTools(Array.from({ length: 4 }, (_, index) => ({ id: `tool-${index}`, kind: 'section', label: `截面 ${index}` })));
  overlay.update(camera()); const root = container.children[0];
  assert.equal(root.dataset.layout, 'stacked');
  const host = descendants(root).find(element => element.classList.contains('viewer-tool-overlay__tools'));
  assert.equal(host.classList.contains('is-stacked'), true);
  assert.ok(Number.parseFloat(host.style.top) >= 84 + 8);
  const css = readFileSync(new URL('../src/viewer-tool-overlay.css', import.meta.url), 'utf8');
  assert.match(css, /min-inline-size:\s*44px/); assert.match(css, /min-block-size:\s*44px/);
  assert.match(css, /:focus-visible/); assert.match(css, /safe-area-inset-bottom/);
  assert.match(css, /overflow-y:\s*auto/); assert.match(css, /pointer-events:\s*none/);
  container.clientHeight = 812; overlay.update(camera());
  assert.equal(root.dataset.layout, 'floating', 'resize restores normal floating positions');
  overlay.dispose();
});

test('pressed controls freeze all overlay positions until pointer release and click apply the latest camera and anchors', () => {
  const { container, document, overlay } = fixture(); const view = camera();
  const descriptor = { id: 'cut', kind: 'plane', label: '水平截面', anchor: [0, 0, 0], controls: { min: 0, max: 1, value: 0.5 } };
  overlay.setTools([descriptor]); overlay.update(view);
  const root = container.children[0], range = find(container, '移动水平截面');
  const card = range.parentNode.parentNode, before = [card.style.left, card.style.top];
  root.fire('pointerdown', { target: range, pointerId: 7, button: 0 });
  view.position.x = 2; view.updateMatrixWorld();
  overlay.setTools([{ ...descriptor, anchor: [3, 2, 0] }]); overlay.update(view);
  assert.deepEqual([card.style.left, card.style.top], before, 'the range must not escape its pointer as its world anchor moves');
  const canvasRelease = document.fire('pointerup', { pointerId: 99 });
  assert.notEqual(canvasRelease.propagationStopped, true, 'unrelated canvas input must not be swallowed');
  assert.deepEqual([card.style.left, card.style.top], before);
  const up = document.fire('pointerup', { pointerId: 7 });
  assert.notEqual(up.propagationStopped, true, 'capture release only clears overlay-owned pointers');
  assert.deepEqual([card.style.left, card.style.top], before, 'pointerup retains the native click hit target');
  root.fire('click', { target: range });
  assert.notDeepEqual([card.style.left, card.style.top], before, 'completed click catches up to the latest camera and descriptor');
  const moved = [card.style.left, card.style.top];
  root.fire('pointerdown', { target: find(container, '关闭水平截面'), pointerId: 8, button: 0 });
  view.position.x = 5; view.updateMatrixWorld(); overlay.update(view);
  assert.deepEqual([card.style.left, card.style.top], moved, 'the independent X is stable too');
  document.defaultView.fire('blur');
  assert.notDeepEqual([card.style.left, card.style.top], moved);
  overlay.dispose();
  assert.equal(document.listeners.get('pointerup').size, 0);
  assert.equal(document.defaultView.listeners.get('blur').size, 0);
});

test('a focused range keeps the whole layer fixed through pointer release and continuous keyboard adjustment until blur', () => {
  const { container, document, overlay, commands } = fixture(); const view = camera();
  const descriptor = { id: 'cut', kind: 'plane', label: '水平截面', anchor: [0, 0, 0], controls: { min: 0, max: 1, value: 0.5 } };
  overlay.setTools([descriptor, { id: 'dim', kind: 'dimensions', label: '三轴尺寸', anchor: [0, 0, 0] }]);
  overlay.update(view);
  const root = container.children[0], range = find(container, '移动水平截面');
  const cards = descendants(root).filter(node => node.classList.contains('viewer-tool-overlay__tool'));
  const positions = () => cards.map(card => [card.style.left, card.style.top]); const before = positions();
  range.focus(); root.fire('focusin', { target: range });
  root.fire('pointerdown', { target: range, pointerId: 3, button: 0 });
  overlay.setTools([{ ...descriptor, anchor: [3, 2, 0] }, { id: 'dim', kind: 'dimensions', label: '三轴尺寸', anchor: [3, 2, 0] }]);
  view.position.x = 2; view.updateMatrixWorld(); overlay.update(view);
  document.fire('pointerup', { pointerId: 3 });
  assert.deepEqual(positions(), before, 'a still-focused range must not jump after pointerup');
  range.value = '0.75'; range.fire('input'); overlay.update(view);
  assert.deepEqual(commands.at(-1), { type: 'move', id: 'cut', value: 0.75 });
  assert.deepEqual(positions(), before, 'keyboard range input must not move its own floating card or its peers');
  container.focus(); root.fire('focusout', { target: range, relatedTarget: container });
  assert.notDeepEqual(positions(), before, 'leaving the range restores the latest projected anchors');
  overlay.dispose();
});

test('a section card in a short landscape viewport leaves its projected 44px manipulator target reachable', () => {
  const {container,overlay}=fixture(844,244),view=camera();view.aspect=844/244;view.updateProjectionMatrix();
  overlay.setTools([{id:'cut',kind:'plane',label:'X截面',anchor:[0,0,0],controls:{min:0,max:1,value:.5}}]);
  const card=descendants(container).find(node=>node.dataset.toolId==='cut');card.clientHeight=148;
  overlay.update(view);const rect=card.getBoundingClientRect(),point={x:422,y:122},radius=22;
  assert(rect.left>=0&&rect.top>=0&&rect.left+rect.width<=844&&rect.top+rect.height<=244);
  assert(rect.left+rect.width<=point.x-radius||rect.left>=point.x+radius||rect.top+rect.height<=point.y-radius||rect.top>=point.y+radius,
    'landscape clamping must not place an interactive card over its own world-space drag target');
  overlay.dispose();
});

test('viewport resize reflows a focused range once without losing focus or resuming parameter-driven card motion', () => {
  const {container,document,overlay,commands}=fixture(),view=camera();
  const descriptor={id:'cut',kind:'plane',label:'X截面',anchor:[0,0,0],controls:{min:0,max:1,value:.5}};
  overlay.setTools([descriptor]);overlay.update(view);const root=container.children[0],range=find(container,'移动X截面'),card=range.parentNode.parentNode;
  range.focus();root.fire('focusin',{target:range});root.fire('pointerdown',{target:range,pointerId:4,button:0});
  const before=[card.style.left,card.style.top];container.clientWidth=844;container.clientHeight=244;view.aspect=844/244;view.updateProjectionMatrix();
  overlay.update(view);const rect=card.getBoundingClientRect();
  assert(rect.left>=0&&rect.top>=0&&rect.left+rect.width<=844&&rect.top+rect.height<=244,'a focused portrait card must remain usable after a landscape resize');
  assert.notDeepEqual([card.style.left,card.style.top],before);assert.equal(document.activeElement,range);
  const resized=[card.style.left,card.style.top];document.fire('pointerup',{pointerId:4});
  overlay.setTools([{...descriptor,anchor:[3,2,0],controls:{...descriptor.controls,value:.75}}]);range.value='.8';range.fire('input');overlay.update(view);
  assert.equal(find(container,'移动X截面'),range);assert.equal(document.activeElement,range);
  assert.deepEqual([card.style.left,card.style.top],resized,'parameter edits in the same viewport stay fixed after the resize');
  assert.deepEqual(commands.at(-1),{type:'move',id:'cut',value:.8});overlay.dispose();
});

test('world anchors project through the scene viewport before subtracting overlay safe-area offsets',()=>{
  const {container,overlay}=fixture(),view=camera(),anchor=[.3,0,0];
  overlay.setTools([{id:'cut',kind:'plane',label:'X截面',anchor,controls:{min:0,max:1,value:.5}}]);
  const root=container.children[0],card=descendants(root).find(node=>node.dataset.toolId==='cut');
  root.clientWidth=323;root.clientHeight=766;root.getBoundingClientRect=()=>({left:44,top:34,width:323,height:766});
  overlay.update(view);const projected=new Vector3(...anchor).project(view),expectedX=(projected.x+1)*container.clientWidth/2-44;
  const actualX=Number.parseFloat(card.style.left)+card.getBoundingClientRect().width/2;
  assert(Math.abs(actualX-expectedX)<=.51,'safe-area insets change overlay coordinates, not the camera projection dimensions');
  overlay.dispose();
});

test('a box card avoids every visible face manipulator instead of only its creation center',()=>{
  const {container,overlay}=fixture(),view=camera();
  const handles=[[-1,0,0],[1,0,0],[0,-1,0],[0,1,0],[0,0,-1],[0,0,1]];
  overlay.setTools([{id:'box',kind:'box',label:'剖面框',anchor:[0,0,0],avoidAnchors:handles,controls:{noRange:true,showBox:true}}]);
  overlay.update(view);const card=descendants(container).find(node=>node.dataset.toolId==='box'),rect=card.getBoundingClientRect();
  for(const handle of handles){
    const p=new Vector3(...handle).project(view),x=(p.x+1)*container.clientWidth/2,y=(1-p.y)*container.clientHeight/2,radius=22;
    assert(rect.left+rect.width<=x-radius||rect.left>=x+radius||rect.top+rect.height<=y-radius||rect.top>=y+radius,
      `the actual 44px face target ${handle} must remain reachable`);
  }
  overlay.dispose();
});

test('a 3D manipulator owns input without making its card chase updated handles until release',()=>{
  const {container,overlay}=fixture(),view=camera();
  const tool={id:'box',kind:'box',label:'剖面框',anchor:[0,0,0],avoidAnchors:[[0,0,0]],controls:{noRange:true,showBox:true}};
  overlay.setTools([tool]);overlay.update(view);const card=descendants(container).find(node=>node.dataset.toolId==='box');
  const before=[card.style.left,card.style.top];
  const moved={...tool,anchor:[3,2,0],avoidAnchors:[[3,2,0]]};
  overlay.setTools([moved],{interactionActive:true});overlay.update(view);
  assert.deepEqual([card.style.left,card.style.top],before,'3D pointer capture keeps the existing control card fixed');
  overlay.setTools([moved],{interactionActive:false});overlay.update(view);
  assert.notDeepEqual([card.style.left,card.style.top],before,'release reflows against the latest visible handles');overlay.dispose();
});

test('moving a clipping handle outside the viewport still reserves the original model interaction anchor',()=>{
  const {container,overlay}=fixture(844,244),view=camera();view.aspect=844/244;view.updateProjectionMatrix();
  overlay.setTools([{id:'cut',kind:'plane',label:'X截面',anchor:[0,0,0],avoidAnchors:[[100,0,0]],controls:{min:0,max:100,value:100}}]);
  const card=descendants(container).find(node=>node.dataset.toolId==='cut');card.clientHeight=148;overlay.update(view);
  const rect=card.getBoundingClientRect(),x=422,y=122,radius=22;
  assert(rect.left+rect.width<=x-radius||rect.left>=x+radius||rect.top+rect.height<=y-radius||rect.top>=y+radius,
    'an offscreen plane handle must not let the card cover the original same-pixel model target');overlay.dispose();
});

test('phone selection actions live in the summary slot and return to the scene on desktop', () => {
  const { document, container, overlay: initial } = fixture(); initial.dispose();
  const slot = document.createElement('div'); document.append(slot);
  const media = { matches: true, addEventListener(_, fn) { this.change = fn; }, removeEventListener() {} };
  const overlay = createViewerToolOverlay({container, document, mobileMedia: media, mobileSelectionContainer: slot, isMobileDetailOpen: () => true});
  overlay.setSelection({key:'a',label:'构件 A',anchor:[0,0,0]}); overlay.update(camera());
  const menu = find(slot,'构件操作');
  assert.ok(menu, 'phone must reuse the actual component actions inside the bottom summary');
  assert.equal(find(container,'构件操作'),undefined,'no duplicate scene popup on phone');
  media.matches = false; media.change(); overlay.update(camera());
  assert.equal(find(container,'构件操作'),menu,'responsive change preserves the same action buttons');
  assert.equal(slot.children.length,0); overlay.dispose(); assert.equal(menu.parentNode,null);
});

test('phone section dock offers an edge toggle without replacing section controls or issuing commands',()=>{
 const {document,container,overlay:initial}=fixture();initial.dispose();
 const commands=[],media={matches:true,addEventListener(){},removeEventListener(){}};
 const overlay=createViewerToolOverlay({container,document,mobileMedia:media,onCommand:c=>commands.push(c)});
 const section={id:'Y',kind:'plane',label:'Y截面',axis:'y',controls:{min:0,max:10,value:4,showBox:true,flipped:false}};
 overlay.setTools([section]);
 const dock=descendants(container).find(node=>node.classList.contains('viewer-tool-overlay__dock'));
 const toggle=find(dock,'展开截面浮窗');assert(toggle,'phone sections require a recoverable folded control');
 const range=find(dock,'移动Y截面');assert(range);assert.equal(dock.dataset.floating,'true');
 assert.equal(toggle.hidden,true);assert.equal(dock.dataset.folded,'false');
 overlay.setTools([{...section,controls:{...section.controls,value:5}}]);
 assert.equal(find(dock,'移动Y截面'),range);assert.deepEqual(commands,[]);
 overlay.dispose();
});

test('phone section controls use one bottom panel with stable selectable tabs', () => {
  const { document, container, overlay: initial } = fixture(); initial.dispose();
  const media = { matches:true, addEventListener(){},removeEventListener(){} };
  const commands=[];
  const overlay=createViewerToolOverlay({container,document,mobileMedia:media,onCommand:c=>commands.push(c)});
  const sections=['X','Y'].map(axis=>({id:axis,kind:'plane',label:`${axis}截面`,axis,
    anchor:[0,0,0],controls:{min:-10,max:10,value:0,showBox:true,flipped:false}}));
  overlay.setTools(sections); overlay.update(camera());
  const dock=descendants(container).find(node=>node.classList.contains('viewer-tool-overlay__dock'));
  assert.ok(dock); assert.equal(dock.hidden,false);
  assert.equal(descendants(dock).filter(node=>node.dataset.kind==='plane'&&!node.hidden).length,1);
  const tab=find(dock,'调整X截面'); tab.fire('click');
  assert.equal(tab.getAttribute('aria-pressed'),'true');
  const range=find(dock,'移动X截面'); const node=range.parentNode.parentNode;
  range.value='4'; range.fire('input');
  assert.deepEqual(commands.at(-1),{type:'move',id:'X',value:4});
  overlay.setTools([{...sections[0],controls:{...sections[0].controls,value:4}},sections[1]]);
  assert.equal(find(dock,'移动X截面'),range,'native slider node survives host echoes');
  assert.equal(range.parentNode.parentNode,node);
  overlay.dispose();
});

test('phone hides a redundant single-section tab and names multiple section tabs as controls rather than close marks',()=>{
 const {document,container,overlay:initial}=fixture();initial.dispose();
 const overlay=createViewerToolOverlay({container,document,mobileMedia:{matches:true,addEventListener(){},removeEventListener(){}}});
 const sections=['X','Y'].map(axis=>({id:axis,kind:'plane',label:`${axis}截面`,axis,controls:{min:-10,max:10,value:0,showBox:true,flipped:false}}));
 overlay.setTools([sections[0]]);
 const tabs=find(container,'当前截面'),range=find(container,'移动X截面'),close=find(container,'关闭X截面');
 assert.equal(tabs.hidden,true,'one section already has its name beside the sole close button');
 assert.equal(close.hidden,false);
 overlay.setTools(sections);assert.equal(tabs.hidden,false);
 assert.equal(find(tabs,'调整X截面').textContent,'X截面');assert.equal(find(tabs,'调整Y截面').textContent,'Y截面');
 find(tabs,'调整X截面').fire('click');assert.equal(find(container,'移动X截面'),range);
 overlay.setTools([sections[0]]);assert.equal(tabs.hidden,true);
 assert.equal(find(container,'移动X截面'),range,'compacting the tab row preserves native slider identity');
 assert.equal(find(container,'关闭X截面'),close,'the only close action remains the existing button');overlay.dispose();
});

test('phone box sliders resize the selected axis without losing native controls', () => {
  const { document, container, overlay: initial }=fixture(); initial.dispose();
  const media={matches:true,addEventListener(){},removeEventListener(){}}; const commands=[];
  const overlay=createViewerToolOverlay({container,document,mobileMedia:media,onCommand:c=>commands.push(c)});
  const box={id:'box',kind:'box',label:'剖面框',bounds:{min:[0,0,0],max:[10,20,30]},controls:{noRange:true,showBox:true}};
  overlay.setTools([box]);
  find(container,'调整剖面框Y范围').fire('click');
  const range=find(container,'剖面框Y下边界'); assert.ok(range); range.value='4'; range.fire('input');
  assert.deepEqual(commands.at(-1),{type:'resize',id:'box',axis:'Y',min:4,max:20});
  overlay.setTools([{...box,bounds:{min:[0,4,0],max:[10,20,30]}}]);
  assert.equal(find(container,'剖面框Y下边界'),range); assert.equal(range.value,'4');
  overlay.dispose();
});

test('phone component actions take bottom-panel priority without property permission', () => {
 const {document,container,overlay:old}=fixture();old.dispose();
 const overlay=createViewerToolOverlay({container,document,mobileMedia:{matches:true,addEventListener(){},removeEventListener(){}}});
 overlay.setTools([{id:'x',kind:'plane',label:'X截面',controls:{min:0,max:1,value:.5}}]);
 overlay.setSelection({key:'x',label:'构件',anchor:[0,0,0]});
 assert.equal(descendants(container).find(n=>n.classList.contains('viewer-tool-overlay__dock')).hidden,true,'a section panel must never cover component actions');
 overlay.closeMenu();assert.equal(descendants(container).find(n=>n.classList.contains('viewer-tool-overlay__dock')).hidden,false);overlay.dispose();
});

test('a legally thin box keeps its native min/max sliders valid', () => {
 const {document,container,overlay:old}=fixture();old.dispose();
 const overlay=createViewerToolOverlay({container,document,mobileMedia:{matches:true,addEventListener(){},removeEventListener(){}}});
 const box={id:'box',kind:'box',label:'剖面框',bounds:{min:[0,0,0],max:[10,10,10]},controls:{noRange:true}};
 overlay.setTools([box]);overlay.setTools([{...box,bounds:{min:[9.999,0,0],max:[10,10,10]}}]);
 for(const name of ['剖面框X下边界','剖面框X上边界']){const range=find(container,name);assert(Number(range.min)<=Number(range.value));assert(Number(range.value)<=Number(range.max));assert(Number(range.min)<=Number(range.max));}
 overlay.dispose();
});

test('crossing the phone breakpoint lays out desktop cards before restoring range focus', () => {
 const {document,container,overlay:old}=fixture();old.dispose();
 const media={matches:true,addEventListener(_,fn){this.change=fn;},removeEventListener(){}};
 const overlay=createViewerToolOverlay({container,document,mobileMedia:media});
 overlay.setTools([{id:'x',kind:'plane',label:'X截面',anchor:[0,0,0],controls:{min:0,max:10,value:5}}]);overlay.update(camera());
 const range=find(container,'移动X截面');range.focus();container.children[0].fire('focusin',{target:range});
 media.matches=false;container.clientWidth=1280;media.change();
 assert.equal(document.activeElement,range);assert.notEqual(range.parentNode.parentNode.style.left,'','desktop layout must be complete while the range remains focused');
 overlay.dispose();
});
