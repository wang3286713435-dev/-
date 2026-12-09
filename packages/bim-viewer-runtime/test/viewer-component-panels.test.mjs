import {createViewerFloorFilter} from '../src/viewer-floor-filter.mjs';
import {createFederatedComponentData} from '../src/viewer-federation-data.mjs';
import { createViewerComponentData } from '../src/viewer-component-data.mjs';
import { renderViewerShell, revealFocusedMobileCanvas } from '../src/viewer-shell.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createComponentPanels } from '../src/viewer-component-panels.mjs';

class FakeElement {
  constructor(tagName, document) {
    this.tagName = tagName.toUpperCase(); this.ownerDocument = document;
    this.children = []; this.attributes = new Map(); this.listeners = new Map();
    this.hidden = false; this.disabled = false; this.value = ''; this.dataset = {};
    this._text = ''; this.parentNode = null; this.tabIndex = -1;
    const styles = new Map();
    this.style = { setProperty: (key, value) => styles.set(key, String(value)),
      getPropertyValue: key => styles.get(key) ?? '', removeProperty: key => styles.delete(key) };
    const classes = new Set();
    this.classList = { add: (...values) => values.forEach((value) => classes.add(value)),
      remove: (...values) => values.forEach((value) => classes.delete(value)),
      contains: (value) => classes.has(value),
      toggle(value, force) { const active = force ?? !classes.has(value); active ? classes.add(value) : classes.delete(value); return active; } };
  }
  set textContent(value) { this._text = String(value); this.children = []; }
  get textContent() { return this._text + this.children.map((child) => child.textContent).join(''); }
  append(...children) { for (const child of children) { child.parentNode = this; this.children.push(child); } }
  appendChild(child) { this.append(child); return child; }
  replaceChildren(...children) { this._text = ''; this.children = []; this.append(...children); }
  setAttribute(name, value) { this.attributes.set(name, String(value)); if (name === 'id') this.id = String(value); }
  getAttribute(name) { return this.attributes.get(name) ?? null; }
  removeAttribute(name) { this.attributes.delete(name); }
  addEventListener(type, callback) { if (!this.listeners.has(type)) this.listeners.set(type, new Set()); this.listeners.get(type).add(callback); }
  removeEventListener(type, callback) { this.listeners.get(type)?.delete(callback); }
  fire(type, extra = {}) {
    const event = { type, target: this, currentTarget: this, detail: 1,
      preventDefault() { this.defaultPrevented = true; }, stopPropagation() {}, ...extra };
    for (const callback of [...(this.listeners.get(type) ?? [])]) callback(event);
    return event;
  }
  focus() { this.ownerDocument.activeElement = this; }
  click() { this.fire('click'); }
  scrollIntoView() { this.scrolled = true; }
  setPointerCapture(id) { (this.capturedPointers ??= new Set()).add(id); }
  hasPointerCapture(id) { return this.capturedPointers?.has(id) ?? false; }
  releasePointerCapture(id) { this.capturedPointers?.delete(id); }
  contains(element) { return this === element || this.children.some((child) => child.contains(element)); }
  querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }
  querySelectorAll(selector) {
    const matches = (element) => selector.startsWith('#') ? element.id === selector.slice(1)
      : selector.startsWith('[role=') ? element.getAttribute('role') === selector.match(/\[role=['"]?([^'"\]]+)/)[1]
        : element.tagName.toLowerCase() === selector.toLowerCase();
    const found = [];
    const visit = (node) => { for (const child of node.children) { if (matches(child)) found.push(child); visit(child); } };
    visit(this); return found;
  }
}

function fixture() {
  const document = { activeElement: null, createElement(tag) { return new FakeElement(tag, document); } };
  const root = document.createElement('main');
  for (const [id, tag] of [
    ['component-tree-toggle', 'button'], ['component-tree-panel', 'aside'],
    ['component-tree-close', 'button'], ['component-tree-search', 'input'],
    ['component-tree-list', 'ul'], ['component-tree-status', 'p'],
    ['component-tree-pagination', 'div'], ['component-tree-retry', 'button'],
    ['component-details-panel', 'aside'],
    ['component-details-title', 'h2'], ['component-details-drag-handle', 'button'],
    ['component-details-summary-meta', 'p'], ['component-mobile-actions', 'div'],
    ['component-details-close', 'button'], ['component-details-content', 'div'],
    ['component-details-status', 'p'],
    ['component-reveal', 'button'], ['component-detail-retry', 'button'],
  ]) { const element = document.createElement(tag); element.setAttribute('id', id); root.append(element); }
  document.querySelector = root.querySelector.bind(root);
  return { document, root, get: (id) => root.querySelector(`#${id}`) };
}

test('panels default to no authority and expose no tree or property contents', () => {
  const dom = fixture();
  const panels = createComponentPanels(dom);
  assert.equal(dom.get('component-tree-panel').hidden, true);
  assert.equal(dom.get('component-tree-toggle').hidden, true);
  assert.equal(dom.get('component-details-panel').hidden, true);
  panels.dispose();
});

function componentData(count = 3) {
  const components = Array.from({ length: count }, (_, index) => ({ stableId: `ifc-${index}`,
    name: `Pipe ${index}`, ifcClass: 'IFCPIPESEGMENT', localIds: [index + 1],
    identifiers: { sourceStableId: `ifc-${index}`, geometryLocalIds: [index + 1],
      workerComponentCode: null, filePlatformCode: null } }));
  const leaves = components.map((component, index) => ({ nodeId: `leaf-${index}`, kind: 'component',
    stableId: component.stableId, name: component.name, ifcClass: component.ifcClass }));
  const group = { nodeId: 'pipes', kind: 'group', name: '管道', childCount: count, hasChildren: true };
  const page = (items, { offset = 0, limit = 100 } = {}) => ({ items: items.slice(offset, offset + limit),
    total: items.length, hasMore: offset + limit < items.length,
    nextOffset: offset + limit < items.length ? offset + limit : null });
  return { state: 'type-groups', diagnostics: [], getRoots: (options) => page([group], options),
    getChildren: (id, options) => page(id === 'pipes' ? leaves : [], options),
    getComponent: (id) => components.find((component) => component.stableId === id) ?? null,
    ancestors: () => [group], search: (query, options) => page(leaves.filter((leaf) => leaf.name.includes(query)), options) };
}

test('multi selection marks every visible member and retains its mobile count title through async details',()=>{
 const dom=fixture(),data=componentData();dom.document.defaultView={matchMedia:()=>({matches:true})};
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewProperties:true});
 panels.select(data.getComponent('ifc-0'));
 assert.equal(panels.setMultiSelection(['ifc-0','ifc-1'],{label:'B2机电 · 已选中 2 个构件'}),true);
 assert.equal(dom.get('component-tree-list').getAttribute('aria-multiselectable'),'true');
 const leaves=()=>dom.get('component-tree-list').children.filter(row=>row.dataset.stableId);
 assert.deepEqual(leaves().filter(row=>row.getAttribute('aria-selected')==='true').map(row=>row.dataset.stableId),['ifc-0','ifc-1']);
 assert.equal(dom.get('component-details-title').textContent,'B2机电 · 已选中 2 个构件');
 panels.setDetail({stableId:'ifc-0',name:'详细名称',groups:[],dimensions:[]});
 assert.equal(dom.get('component-details-title').textContent,'B2机电 · 已选中 2 个构件');
 assert.equal(dom.get('component-details-content').children.length,0,'a multi selection never presents the anchor properties as group properties');
 assert.match(dom.get('component-details-status').textContent,/取消多选/);
 panels.clearMultiSelection();
 assert.deepEqual(leaves().filter(row=>row.getAttribute('aria-selected')==='true').map(row=>row.dataset.stableId),['ifc-0']);
 assert.equal(dom.get('component-details-title').textContent,'详细名称');
 panels.setMultiSelection(['ifc-0','ifc-1'],{label:'B2机电 · 已选中 2 个构件'});
 panels.select(data.getComponent('ifc-2'));
 assert.deepEqual(leaves().filter(row=>row.getAttribute('aria-selected')==='true').map(row=>row.dataset.stableId),['ifc-2']);
 assert.equal(dom.get('component-details-title').textContent,'Pipe 2');
 panels.dispose();
});

test('async search renders one bounded page without synchronously reading every result page', async () => {
  const dom = fixture();
  const source = componentData(450);
  let resolveSearch, calls = 0;
  const data = { ...source,
    search() { throw new Error('The UI must not synchronously scan all search pages.'); },
    searchAsync(query, options) {
      calls++;
      assert.equal(query, 'Pipe');
      assert.equal(options.offset, 0);
      assert.equal(options.limit, 200);
      return new Promise((resolve) => { resolveSearch = resolve; });
    },
  };
  const panels = createComponentPanels({ ...dom, data, canViewTree: true });
  dom.get('component-tree-search').value = 'Pipe';
  dom.get('component-tree-search').fire('input');
  assert.equal(calls, 1);
  assert.equal(dom.get('component-tree-panel').getAttribute('aria-busy'), 'true');
  resolveSearch(source.search('Pipe', { offset: 0, limit: 200 }));
  await new Promise(setImmediate);
  assert.equal(calls, 1);
  assert.equal(dom.get('component-tree-list').children.length, 200);
  assert.match(dom.get('component-tree-status').textContent, /找到 450 个构件/);
  assert.match(dom.get('component-tree-pagination').textContent, /1 \/ 3/);
  panels.dispose();
});

test('new searches and model revocation abort and fence late async pages', async () => {
  const dom = fixture(); const source = componentData(450); const requests = [];
  const data = { ...source, searchAsync(query, options) {
    return new Promise((resolve) => requests.push({ query, options, resolve }));
  } };
  const panels = createComponentPanels({ ...dom, data, canViewTree: true });
  const search = dom.get('component-tree-search');
  search.value = 'Pipe'; search.fire('input');
  search.value = 'Pipe 449'; search.fire('input');
  assert.equal(requests[0].options.signal.aborted, true);
  requests[1].resolve(source.search('Pipe 449', requests[1].options));
  await new Promise(setImmediate);
  requests[0].resolve(source.search('Pipe', requests[0].options));
  await new Promise(setImmediate);
  assert.equal(dom.get('component-tree-list').children.length, 1);
  assert.equal(dom.get('component-tree-list').children[0].textContent, 'Pipe 449');
  search.value = 'Pipe'; search.fire('input');
  panels.setData(null, { canViewTree: false, canViewProperties: false });
  assert.equal(requests[2].options.signal.aborted, true);
  requests[2].resolve(source.search('Pipe', requests[2].options));
  await new Promise(setImmediate);
  assert.equal(dom.get('component-tree-panel').hidden, true);
  assert.equal(dom.get('component-tree-list').children.length, 0);
  assert.equal(dom.get('component-tree-status').textContent, '');
  panels.dispose();
});

test('async search retains complete keyboard paging and native double click targets', async () => {
  const dom = fixture(); const source = componentData(450); const focused = [];
  const offsets = [];
  const data = { ...source, async searchAsync(query, options) {
    offsets.push(options.offset);
    return source.search(query, options);
  } };
  let panels;
  panels = createComponentPanels({ ...dom, data, canViewTree: true,
    onSelect: (id) => panels.select(data.getComponent(id)), onFocus: (id) => focused.push(id) });
  dom.get('component-tree-search').value = 'Pipe';
  dom.get('component-tree-search').fire('input');
  await new Promise(setImmediate);
  dom.get('component-tree-list').children[0].fire('keydown', { key: 'End' });
  await new Promise(setImmediate);
  assert.equal(dom.document.activeElement.textContent, 'Pipe 449');
  assert.equal(dom.document.activeElement.getAttribute('aria-posinset'), '450');
  assert.equal(dom.document.activeElement.getAttribute('aria-setsize'), '450');
  dom.document.activeElement.fire('keydown', { key: 'ArrowLeft' });
  const selectedRow = dom.document.activeElement;
  selectedRow.fire('click', { detail: 1 });
  assert.ok(dom.get('component-tree-list').children.includes(selectedRow));
  selectedRow.fire('click', { detail: 2 }); selectedRow.fire('dblclick');
  assert.deepEqual(focused, [], 'double click must not start a second focus operation');
  assert.equal(dom.get('component-tree-search').value, 'Pipe');
  selectedRow.fire('keydown', { key: 'Home' });
  await new Promise(setImmediate);
  assert.equal(dom.document.activeElement.textContent, 'Pipe 0');
  assert.deepEqual(offsets, [0, 400, 0]);
  panels.dispose();
});

test('authorized tree expands on demand and renders at most 200 paginated rows', () => {
  const dom = fixture();
  const panels = createComponentPanels({ ...dom, data: componentData(500), canViewTree: true });
  assert.equal(dom.get('component-tree-panel').hidden, false);
  assert.equal(dom.get('component-tree-toggle').getAttribute('aria-expanded'), 'true');
  assert.equal(dom.get('component-tree-list').children.length, 1);
  dom.get('component-tree-list').children[0].fire('click');
  assert.equal(dom.get('component-tree-list').children.length, 200);
  const next = dom.get('component-tree-pagination').querySelectorAll('button').at(-1);
  next.fire('click');
  assert.equal(dom.get('component-tree-list').children.length, 200);
  assert.match(dom.get('component-tree-pagination').textContent, /2/);
  panels.dispose();
});

test('tree paging reuses the unchanged flattened view instead of traversing all children again', () => {
  const dom = fixture(); const source = componentData(500); let childPages = 0;
  const data = { ...source, getChildren(...args) { childPages++; return source.getChildren(...args); } };
  const panels = createComponentPanels({ ...dom, data, canViewTree: true });
  dom.get('component-tree-list').children[0].fire('click');
  assert.equal(childPages, 3);
  dom.get('component-tree-pagination').querySelectorAll('button').at(-1).fire('click');
  assert.equal(childPages, 3);
  assert.equal(dom.get('component-tree-list').children.length, 200);
  panels.dispose();
});

test('leaf single/double clicks emit semantic actions while model-confirmed selection reveals ancestors and pages', () => {
  const dom = fixture();
  const data = componentData(500);
  const selections = [], focuses = [];
  const panels = createComponentPanels({ ...dom, data, canViewTree: true,
    onSelect: (id) => selections.push(id), onFocus: (id) => focuses.push(id) });
  panels.select(data.getComponent('ifc-499'));
  const selected = dom.get('component-tree-list').querySelectorAll('[role=treeitem]')
    .find((row) => row.getAttribute('aria-selected') === 'true');
  assert.match(selected.textContent, /Pipe 499/);
  assert.equal(selected.scrolled, true);
  selected.fire('click', { detail: 1 });
  selected.fire('click', { detail: 2 });
  selected.fire('dblclick');
  assert.deepEqual(selections, ['ifc-499']);
  assert.deepEqual(focuses, [], 'single selection owns automatic focus');
  panels.dispose();
});

test('details show only selected truthful identifiers and dimensions as inert text, and reject late replies', () => {
  const dom = fixture(); const data = componentData();
  const panels = createComponentPanels({ ...dom, data, canViewProperties: true });
  assert.equal(dom.get('component-details-panel').hidden, false);
  panels.select(data.getComponent('ifc-0'));
  assert.equal(dom.get('component-details-panel').hidden, false);
  const detail = { stableId: 'ifc-0', name: '<img src=x onerror=alert(1)>',
    identifiers: { sourceStableId: 'ifc-0', geometryLocalIds: [1], sourceCode: 'IFC-TAG-1',
      workerComponentCode: null, filePlatformCode: null },
    dimensions: [{ name: 'Length', value: '12', unit: null }, { name: 'Area', value: null, unit: null }],
    groups: [{ name: 'Pset <script>', items: [{ name: 'Width', value: '5', unit: 'mm' }] }] };
  assert.equal(panels.setDetail(detail), true);
  const content = dom.get('component-details-content');
  assert.match(content.textContent, /<img src=x onerror=alert\(1\)>/);
  assert.equal(content.querySelectorAll('img').length, 0);
  assert.match(content.textContent, /Worker 模型内构件编码未下发/);
  assert.match(content.textContent, /DataHub 文件编码未下发/);
  assert.match(content.textContent, /12.*单位未提供/);
  assert.match(content.textContent, /5 mm/);
  panels.select(data.getComponent('ifc-1'));
  assert.equal(panels.setDetail(detail), false);
  assert.doesNotMatch(content.textContent, /IFC-TAG-1/);
  panels.select(null);
  assert.equal(dom.get('component-details-panel').hidden, false);
  assert.equal(dom.get('component-details-status').textContent,'未选中构件');
  assert.equal(content.textContent, '');
  panels.dispose();
});

test('tree keyboard navigation and labeled search reach semantic leaves without mouse-only controls', () => {
  const dom = fixture(); const selections = [], focuses = [];
  const panels = createComponentPanels({ ...dom, data: componentData(300), canViewTree: true,
    onSelect: (id) => selections.push(id), onFocus: (id) => focuses.push(id) });
  const group = dom.get('component-tree-list').children[0];
  assert.equal(group.tabIndex, 0);
  group.fire('keydown', { key: 'ArrowRight' });
  const rows = dom.get('component-tree-list').children;
  assert.equal(rows[0].getAttribute('aria-expanded'), 'true');
  rows[0].fire('keydown', { key: 'ArrowDown' });
  assert.equal(dom.document.activeElement.textContent, 'Pipe 0');
  dom.document.activeElement.fire('keydown', { key: 'Enter' });
  dom.document.activeElement.fire('keydown', { key: 'Enter', shiftKey: true });
  assert.deepEqual(selections, ['ifc-0','ifc-0']); assert.deepEqual(focuses, []);
  dom.get('component-tree-search').value = 'Pipe 299';
  dom.get('component-tree-search').fire('input');
  assert.equal(dom.get('component-tree-list').children.length, 1);
  assert.equal(dom.get('component-tree-list').children[0].textContent, 'Pipe 299');
  dom.get('component-tree-search').value = 'absent';
  dom.get('component-tree-search').fire('input');
  assert.match(dom.get('component-tree-status').textContent, /未找到/);
  panels.dispose();
});

test('model selection confirmation does not replace the clicked row before its second click', () => {
  const dom = fixture(); const data = componentData(); const focused = [];
  let panels;
  panels = createComponentPanels({ ...dom, data, canViewTree: true,
    onSelect: (id) => panels.select(data.getComponent(id)), onFocus: (id) => focused.push(id) });
  dom.get('component-tree-list').children[0].fire('click');
  const row = dom.get('component-tree-list').children[1];
  row.fire('click', { detail: 1 });
  assert.ok(dom.get('component-tree-list').children.includes(row));
  row.fire('click', { detail: 2 }); row.fire('dblclick');
  assert.deepEqual(focused, [], 'the second click does not duplicate automatic focus');
  panels.dispose();
});

test('model or authorization replacement clears prior state and fences detached old controls', () => {
  const dom = fixture(); const selections = [];
  const panels = createComponentPanels({ ...dom, data: componentData(), canViewTree: true, canViewProperties: true,
    onSelect: (id) => selections.push(id) });
  panels.select(componentData().getComponent('ifc-0'));
  const oldRow = dom.get('component-tree-list').children[1];
  panels.setData(null, { canViewTree: false, canViewProperties: false });
  oldRow.fire('click');
  assert.deepEqual(selections, []);
  assert.equal(dom.get('component-tree-panel').hidden, true);
  assert.equal(dom.get('component-tree-toggle').hidden, true);
  assert.equal(dom.get('component-details-panel').hidden, true);
  assert.equal(dom.get('component-details-content').textContent, '');
  assert.equal(panels.setDetail({ stableId: 'ifc-0' }), false);
  panels.setData(componentData(), { canViewTree: true, canViewProperties: false });
  assert.equal(dom.get('component-tree-panel').hidden, false);
  panels.select(componentData().getComponent('ifc-0'));
  assert.equal(dom.get('component-details-panel').hidden, true);
  panels.dispose(); panels.dispose();
  dom.get('component-tree-toggle').fire('click');
  assert.equal(dom.get('component-tree-panel').hidden, true);
});

test('loading, retry, focus/reveal and close controls are usable and removed on disposal', () => {
  const dom = fixture(); const events = []; const data = componentData();
  dom.document.defaultView={matchMedia:()=>({matches:true})};
  const panels = createComponentPanels({ ...dom, data, canViewTree: true, canViewProperties: true,
    onFocus: (id) => events.push(`focus:${id}`), onReveal: (id) => events.push(`reveal:${id}`),
    onRetry: (panel) => events.push(`retry:${panel}`) });
  panels.select(data.getComponent('ifc-0'), { hidden: true });
  assert.equal(dom.get('component-focus'), null);
  assert.equal(dom.get('component-tree-focus'), null);
  assert.equal(dom.get('component-reveal').hidden, false);
  dom.get('component-reveal').fire('click');
  panels.setLoading('detail', true);
  assert.equal(dom.get('component-details-panel').getAttribute('aria-busy'), 'true');
  panels.setError('detail', '属性读取失败');
  assert.match(dom.get('component-details-status').textContent, /属性读取失败/);
  assert.equal(dom.get('component-detail-retry').hidden, false);
  dom.get('component-detail-retry').fire('click');
  panels.setLoading('detail', false); panels.setError('detail', null);
  panels.select(data.getComponent('ifc-1'));
  dom.get('component-details-close').fire('click');
  assert.equal(dom.get('component-details-panel').hidden, true);
  dom.get('component-tree-panel').fire('keydown', { key: 'Escape' });
  assert.equal(dom.get('component-tree-panel').hidden, true);
  assert.equal(dom.document.activeElement, dom.get('component-tree-toggle'));
  dom.get('component-tree-toggle').fire('click');
  assert.equal(dom.get('component-tree-panel').hidden, false);
  assert.deepEqual(events, ['reveal:ifc-0', 'retry:detail']);
  panels.dispose();
  assert.equal(events.length, 2);
});

test('detail loading and errors preserve the tree click target for native double-click recognition', () => {
  const dom = fixture(); const data = componentData();
  const panels = createComponentPanels({ ...dom, data, canViewTree: true, canViewProperties: true });
  panels.select(data.getComponent('ifc-0'));
  const row = dom.get('component-tree-list').children[1];
  panels.setLoading('detail', true); panels.setError('detail', '读取失败');
  assert.ok(dom.get('component-tree-list').children.includes(row));
  panels.dispose();
});

test('narrow-screen tree starts closed, opens as a nonmodal drawer and closes with Escape', () => {
  const dom = fixture();
  const changes = new Set();
  const media = { matches: true, addEventListener: (_, callback) => changes.add(callback),
    removeEventListener: (_, callback) => changes.delete(callback) };
  dom.document.defaultView = { matchMedia: () => media };
  const panels = createComponentPanels({ ...dom, data: componentData(), canViewTree: true });
  assert.equal(dom.get('component-tree-panel').hidden, true);
  dom.get('component-tree-toggle').fire('click');
  assert.equal(dom.get('component-tree-panel').hidden, false);
  dom.get('component-tree-panel').fire('keydown', { key: 'Escape' });
  assert.equal(dom.get('component-tree-panel').hidden, true);
  assert.equal(dom.document.activeElement, dom.get('component-tree-toggle'));
  assert.equal(dom.get('component-tree-panel').getAttribute('aria-modal'), null);
  panels.dispose();
  assert.equal(changes.size, 0);
});

test('large selected property sets are paginated instead of creating thousands of detail rows', () => {
  const dom = fixture(); const data = componentData();
  const panels = createComponentPanels({ ...dom, data, canViewProperties: true });
  panels.select(data.getComponent('ifc-0'));
  panels.setDetail({ stableId: 'ifc-0', dimensions: [], groups: [{ name: '属性集',
    items: Array.from({ length: 500 }, (_, index) => ({ name: `Attribute ${index}`, value: String(index), unit: null })) }] });
  const content = dom.get('component-details-content');
  assert.ok(content.querySelectorAll('dd').length <= 208);
  assert.doesNotMatch(content.textContent, /Attribute 499/);
  content.querySelectorAll('button').find((button) => button.textContent === '下一页属性').fire('click');
  assert.ok(content.querySelectorAll('dd').length <= 208);
  content.querySelectorAll('button').find((button) => button.textContent === '下一页属性').fire('click');
  assert.match(content.textContent, /Attribute 499/);
  panels.dispose();
});

test('mobile selection preserves its directory while explicit color tools still close inspection panels', () => {
  const dom = fixture(); const data = componentData();
  dom.document.defaultView = { matchMedia: () => ({ matches: true }) };
  for (const id of ['colors-toggle', 'close-colors']) { const element = dom.document.createElement('button'); element.setAttribute('id', id); dom.root.append(element); }
  let colorCloses = 0; dom.get('close-colors').addEventListener('click', () => colorCloses++);
  const panels = createComponentPanels({ ...dom, data, canViewTree: true, canViewProperties: true });
  panels.toggleTree(true); panels.select(data.getComponent('ifc-0'));
  assert.equal(dom.get('component-tree-panel').hidden, false);
  assert.equal(dom.get('component-details-panel').hidden, false);
  panels.toggleTree(true);
  assert.equal(dom.get('component-details-panel').hidden, true);
  panels.select(data.getComponent('ifc-0'));
  dom.get('colors-toggle').fire('click');
  assert.equal(dom.get('component-details-panel').hidden, true);
  assert.ok(colorCloses > 0);
  panels.dispose();
});

test('paginated tree declares true sibling positions and retains focus when a group is expanded', () => {
  const dom = fixture();
  const panels = createComponentPanels({ ...dom, data: componentData(500), canViewTree: true });
  const group = dom.get('component-tree-list').children[0]; group.focus();
  group.fire('keydown', { key: 'ArrowRight' });
  assert.ok(dom.document.activeElement === dom.get('component-tree-list').children[0], 'focus follows the replacement expanded group row');
  const leaf = dom.get('component-tree-list').children[1];
  assert.equal(leaf.getAttribute('aria-posinset'), '1');
  assert.equal(leaf.getAttribute('aria-setsize'), '500');
  dom.get('component-tree-pagination').querySelectorAll('button').at(-1).fire('click');
  const nextLeaf = dom.get('component-tree-list').children[0];
  assert.equal(nextLeaf.getAttribute('aria-posinset'), '200');
  assert.equal(nextLeaf.getAttribute('aria-setsize'), '500');
  panels.dispose();
});

test('the shared Viewer template has labeled panels beside the actual canvas for both entry modes', () => {
  const root = { innerHTML: '', querySelector: () => ({ textContent: '' }) };
  renderViewerShell(root);
  const documents = [root.innerHTML];
  const elements = new Map(), stack = [];
  for (const match of documents[0].matchAll(/<(\/?)([A-Za-z][\w-]*)([^>]*)>/g)) {
    const [, closing, tag, attributes] = match;
    if (closing) { assert.equal(stack.pop()?.tag, tag); continue; }
    const id = attributes.match(/\bid="([^"]+)"/)?.[1];
    const item = { tag, id, attributes, parent: stack.at(-1) };
    if (id) { assert.equal(elements.has(id), false, `duplicate ID ${id}`); elements.set(id, item); }
    if (!['meta', 'input', 'link', 'br', 'hr', 'img'].includes(tag)) stack.push(item);
  }
  assert.equal(stack.length, 0);
  assert.equal(elements.get('component-tree-panel').parent.id, 'viewer-workspace');
  assert.equal(elements.get('component-details-panel').parent.id, 'viewer-workspace');
  assert.equal(elements.get('stage').parent.parent.id, 'viewer-workspace');
  assert.match(elements.get('component-tree-list').attributes, /role="tree"/);
  assert.match(documents[0], /label for="component-tree-search"/);
  assert.match(elements.get('component-tree-toggle').attributes, /aria-controls="component-tree-panel"/);
});

test('mobile automatic focus keeps the bottom summary and late properties cannot expand it', () => {
  const dom=fixture(), data=componentData();
  dom.document.defaultView={matchMedia:()=>({matches:true})};
  const panels=createComponentPanels({...dom,data,canViewTree:true,canViewProperties:true});
  const selected=data.getComponent('ifc-0');
  panels.select(selected);
  assert.equal(dom.get('component-tree-panel').hidden,true);
  assert.equal(dom.get('component-details-panel').hidden,false);
  let focusOptions;
  const canvas={focus:(options)=>{focusOptions=options;dom.document.activeElement=canvas;}};
  revealFocusedMobileCanvas({mobile:true,componentPanels:panels,canvas});
  assert.equal(dom.get('component-tree-panel').hidden,true);
  assert.equal(dom.get('component-details-panel').hidden,false);
  assert.equal(dom.get('component-details-panel').dataset.sheetState,'summary');
  assert.equal(dom.document.activeElement,canvas);
  assert.deepEqual(focusOptions,{preventScroll:true});
  panels.setDetail({stableId:'ifc-0',name:'Pipe 0',groups:[],dimensions:[]});
  assert.equal(dom.get('component-details-panel').hidden,false);
  assert.equal(dom.get('component-details-panel').dataset.sheetState,'summary');
  panels.dispose();
});

test('desktop focus presentation retains the tree and details for engineering inspection', () => {
 const dom=fixture(),data=componentData();
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewProperties:true});
 panels.select(data.getComponent('ifc-0'));
 revealFocusedMobileCanvas({mobile:false,componentPanels:panels,canvas:{focus:()=>assert.fail('desktop focus must not move panel focus')}});
 assert.equal(dom.get('component-tree-panel').hidden,false);
 assert.equal(dom.get('component-details-panel').hidden,false);
 panels.dispose();
});

test('reselecting the same focused component reopens its cached details without replacing them', () => {
 const dom=fixture(),data=componentData();
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewProperties:true});
 panels.select(data.getComponent('ifc-0'));
 panels.setDetail({stableId:'ifc-0',name:'Cached pipe detail',groups:[],dimensions:[]});
 const before=dom.get('component-details-content').textContent;
 panels.closeDetails({restoreFocus:false});
 assert.equal(dom.get('component-details-panel').hidden,false);
 assert.equal(panels.reopenDetails(),true);
 assert.equal(dom.get('component-details-panel').hidden,false);
 assert.equal(dom.get('component-details-content').textContent,before);
 assert.match(before,/Cached pipe detail/);
 panels.dispose();
});

test('modern tree defaults to category/type hierarchy and search retains expanded matching paths',async()=>{
 const dom=fixture();const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[
  {localId:11,sourceStableId:'real-pipe',ifcClass:'IfcPipeSegment',name:'真实实例',typeName:'商业给水管',typeGlobalId:'real-type',typeId:101,typeFamilyName:'圆形管道',ifcTypeClass:'IfcPipeSegmentType'},
 ]}});
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewModel:true});
 let rows=dom.get('component-tree-list').children;assert.equal(rows.length,1);assert.match(rows[0].textContent,/管道/);
 assert.equal(rows[0].dataset.groupKind,'category');assert.equal(rows[0].getAttribute('aria-expanded'),'false');
 rows[0].click();rows=dom.get('component-tree-list').children;assert.match(rows[1].textContent,/商业给水管/);assert.match(rows[1].textContent,/圆形管道/);
 const search=dom.get('component-tree-search');search.value='商业给水管';search.fire('input');await new Promise(setImmediate);
 rows=dom.get('component-tree-list').children;assert.deepEqual(rows.map(r=>r.getAttribute('aria-level')),['1','2','3']);
 assert.equal(rows[2].dataset.stableId,'real-pipe');assert.equal(rows[0].getAttribute('aria-expanded'),'true');
 panels.dispose();
});

test('category controls emit complete scoped group actions only with model authority and fence detached controls',()=>{
 const dom=fixture(),actions=[];const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[
  {localId:11,sourceStableId:'a',ifcClass:'IfcPipeSegment'},{localId:12,sourceStableId:'b',ifcClass:'IfcPipeSegment'},
 ]}});
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewModel:true,onGroupAction:action=>actions.push(action)});
 const root=()=>dom.get('component-tree-list').children[0];
 const hide=root().querySelectorAll('button').find(button=>button.getAttribute('aria-label')?.startsWith('隐藏'));
 assert(hide,'category eye action must be keyboard/touch reachable');hide.click();
 assert.deepEqual(actions[0].localIds,[11,12]);assert.equal(actions[0].action,'hide');
 assert.equal(root().getAttribute('aria-expanded'),'false','group action must not toggle the folder');
 root().querySelectorAll('button').find(button=>button.getAttribute('aria-label')?.startsWith('更多操作')).click();
 root().querySelectorAll('button').find(button=>button.textContent==='仅显示此组').click();assert.equal(actions[1].action,'isolate');
 panels.setHiddenLocalIds([11,12]);root().querySelectorAll('button').find(button=>button.getAttribute('aria-label')?.startsWith('显示')).click();assert.equal(actions[2].action,'show');
 panels.setData(data,{canViewTree:true,canViewModel:false});hide.click();assert.equal(actions.length,3);
 assert.equal(root().querySelectorAll('button').some(button=>/^隐藏|^显示|^更多操作/.test(button.getAttribute('aria-label')??'')),false);
 panels.dispose();
});

test('bulk hidden category collapses only covered branches, keeps the tree open and offers show',()=>{
 const dom=fixture(),actions=[];
 const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[
  {localId:11,sourceStableId:'room-a',ifcClass:'IfcSpace'},
  {localId:12,sourceStableId:'room-b',ifcClass:'IfcSpace'},
  {localId:13,sourceStableId:'pipe',ifcClass:'IfcPipeSegment'},
 ]}});
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewModel:true,onGroupAction:action=>actions.push(action)});
 panels.select(data.getComponent('pipe'));panels.select(data.getComponent('room-a'));
 const row=id=>[...dom.get('component-tree-list').children].find(item=>item.dataset.nodeId===id);
 assert.equal(row('category:SPACE').getAttribute('aria-expanded'),'true');
 assert.equal(row('category:PIPE').getAttribute('aria-expanded'),'true');
 assert.deepEqual(panels.getBrowseFilters(),{mode:'category',floorId:'',systemId:''});
 panels.setHiddenLocalIds([11,12]);panels.select(null);
 panels.collapseHiddenGroups(['room-a','room-b']);
 assert.equal(row('category:SPACE').getAttribute('aria-expanded'),'false');
 assert.equal(row('category:SPACE').dataset.visibility,'hidden');
 assert.equal(row('category:PIPE').getAttribute('aria-expanded'),'true');
 assert.equal(panels.isTreeOpen(),true);
 row('category:SPACE').querySelectorAll('button').find(button=>button.textContent==='显示').click();
 assert.equal(actions[0].action,'show');assert.deepEqual(actions[0].localIds,[11,12]);
 panels.dispose();
});

test('hiding similar slabs collapses their types without claiming mixed architecture is entirely hidden',()=>{
 const dom=fixture();
 const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[
  {localId:21,sourceStableId:'slab-a',ifcClass:'IfcSlab'},
  {localId:22,sourceStableId:'slab-b',ifcClass:'IfcSlab'},
  {localId:23,sourceStableId:'wall',ifcClass:'IfcWall'},
 ]}});
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewModel:true});
 panels.select(data.getComponent('wall'));panels.select(data.getComponent('slab-a'));
 panels.setHiddenLocalIds([21,22]);panels.select(null);panels.collapseHiddenGroups(['slab-a','slab-b']);
 const rows=[...dom.get('component-tree-list').children];
 const architecture=rows.find(row=>row.dataset.nodeId==='category:ARCHITECTURE');
 assert.equal(architecture.getAttribute('aria-expanded'),'true');
 assert.equal(architecture.dataset.visibility,'partial');
 const slabTypeId=data.getBrowseView().ancestors('slab-a').at(-1).nodeId;
 const slabType=rows.find(row=>row.dataset.nodeId===slabTypeId);
 assert.equal(slabType.getAttribute('aria-expanded'),'false');
 assert.equal(slabType.dataset.visibility,'hidden');
 assert(slabType.querySelectorAll('button').some(button=>button.textContent==='显示'));
 assert(rows.some(row=>row.dataset.stableId==='wall'));
 panels.dispose();
});

test('real floor/system selectors scope category counts and keep a separate spatial browsing mode',()=>{
 const dom=fixture();const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[{localId:11,sourceStableId:'a',ifcClass:'IfcPipeSegment'},{localId:12,sourceStableId:'b',ifcClass:'IfcPipeSegment'}]},
  relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[{localId:100,ifcClass:'IfcBuilding',name:'真实建筑',children:[
   {localId:101,ifcClass:'IfcBuildingStorey',name:'B1',children:[{localId:11,sourceStableId:'a',ifcClass:'IfcPipeSegment',children:[]}]},
   {localId:102,ifcClass:'IfcBuildingStorey',name:'B2',children:[{localId:12,sourceStableId:'b',ifcClass:'IfcPipeSegment',children:[]}]},
  ]}]},engineeringClassification:{byLocalId:new Map([[11,{typeId:301,resolvedIfcTypeClass:'IfcPipeSegmentType',systemIds:[501]}],[12,{typeId:302,resolvedIfcTypeClass:'IfcPipeSegmentType',systemIds:[502]}]]),systemsById:new Map([[501,{systemName:'真实系统甲'}],[502,{systemName:'真实系统乙'}]])}});
 const panels=createComponentPanels({...dom,data,canViewTree:true});
 const floor=dom.get('component-floor-filter'),system=dom.get('component-system-filter'),mode=dom.get('component-browse-mode');
 assert(floor&&system&&mode,'only real available floor/system facts should produce selectors');
 floor.value=data.floorOptions[0].id;floor.fire('change');assert.equal(dom.get('component-tree-list').children[0].dataset.componentCount,'1');
 system.value='502';system.fire('change');assert.equal(dom.get('component-tree-list').children.length,0);
 floor.value='';floor.fire('change');assert.equal(dom.get('component-tree-list').children[0].dataset.componentCount,'1');
 mode.value='spatial';mode.fire('change');assert.match(dom.get('component-tree-list').children[0].textContent,/真实建筑/);
 panels.setData(null,{canViewTree:false});floor.fire('change');assert.equal(dom.get('component-tree-list').children.length,0);
 panels.dispose();
});

test('opening the mobile category drawer closes the underlying tools so its close target cannot be covered',()=>{
 const dom=fixture();dom.document.defaultView={matchMedia:()=>({matches:true})};
 const closeTools=dom.document.createElement('button');closeTools.setAttribute('id','close-tools');dom.root.append(closeTools);
 const toolsToggle=dom.document.createElement('button');toolsToggle.setAttribute('id','tools-toggle');dom.root.append(toolsToggle);
 let closed=0;closeTools.addEventListener('click',()=>closed++);
 const panels=createComponentPanels({...dom,data:componentData(),canViewTree:true});
 panels.toggleTree(true);assert.equal(closed,1);assert.equal(dom.get('component-tree-panel').hidden,false);
 toolsToggle.click();assert.equal(dom.get('component-tree-panel').hidden,true,'opening tools must close the mobile drawer');
 panels.dispose();
});

test('base swatches aggregate real group members and refresh in place without rebuilding rows or rescanning colors',()=>{
 const dom=fixture();const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[
  {localId:11,sourceStableId:'pump',ifcClass:'IfcPump',name:'真实泵',typeId:101},
  {localId:12,sourceStableId:'fan',ifcClass:'IfcFan',name:'真实风机',typeId:102},
 ]}});
 const colors=new Map([[11,'#6fa493'],[12,'#7C88A5']]);let reads=0;
 const panels=createComponentPanels({...dom,data,canViewTree:true,getBaseColor:id=>{reads++;return colors.get(id)??null;}});
 const group=dom.get('component-tree-list').children[0],swatch=group.querySelector('[role=img]');
 assert(swatch,'Each row needs a noninteractive accessible base-color swatch');
 assert.equal(swatch.dataset.colorState,'mixed');assert.equal(swatch.dataset.colorCount,'2');assert.match(swatch.getAttribute('aria-label'),/混合.*2/);
 assert.equal(reads,2);group.click();assert.equal(reads,2,'Group expansion reuses the current palette revision');
 const current=dom.get('component-tree-list').children[0],currentSwatch=current.querySelector('[role=img]');current.focus();
 colors.set(12,'#6FA493');panels.refreshColors();
 assert.equal(dom.get('component-tree-list').children[0],current);assert.equal(current.querySelector('[role=img]'),currentSwatch);assert.equal(dom.document.activeElement,current);
 assert.equal(currentSwatch.dataset.colorState,'solid');assert.equal(currentSwatch.style.getPropertyValue('--component-swatch-fill'),'#6FA493');assert.equal(reads,4);
 panels.select(data.getComponent('pump'));assert.equal(reads,4,'Selection never substitutes highlight RGB for the base color');
 panels.dispose();
});

test('tree toggle pressed state is authoritative and optional panel callbacks replace synthetic global close clicks',()=>{
 const dom=fixture();dom.document.defaultView={matchMedia:()=>({matches:true})};
 const opened=[],toggled=[];const panels=createComponentPanels({...dom,data:componentData(),canViewTree:true,canViewProperties:true,
  onOpenPanel:kind=>opened.push(kind),onTreeToggle:open=>toggled.push(open)});
 assert.deepEqual(opened,[],'Initialization must not invoke host callbacks');assert.deepEqual(toggled,[]);
 assert.equal(dom.get('component-tree-toggle').getAttribute('aria-pressed'),'false');
 panels.toggleTree(true);assert.equal(dom.get('component-tree-toggle').getAttribute('aria-pressed'),'true');
 panels.select(componentData().getComponent('ifc-0'));
 assert.equal(dom.get('component-tree-toggle').getAttribute('aria-pressed'),'true');
 assert.deepEqual(toggled,[true]);assert.deepEqual(opened,['tree','details']);
 panels.dispose();
});

test('roaming details slide completely away, and an old close animation cannot hide a new selection',()=>{
 const dom=fixture(),data=componentData(),timers=new Map();let next=0;
 dom.document.defaultView={matchMedia:q=>({matches:!q.includes('prefers-reduced-motion')}),setTimeout:fn=>{timers.set(++next,fn);return next;},clearTimeout:id=>timers.delete(id)};
 const panels=createComponentPanels({...dom,data,canViewProperties:true});panels.select(data.getComponent('ifc-0'));
 panels.setRoaming(true);const panel=dom.get('component-details-panel'),handle=dom.get('component-details-drag-handle');assert(panel.hidden);
 panels.reopenDetails();const p={pointerId:20,button:0,isPrimary:true,pointerType:'touch'};
 handle.fire('pointerdown',{...p,clientY:200});handle.fire('pointermove',{...p,clientY:300});handle.fire('pointerup',{...p,clientY:300});
 assert.equal(panel.dataset.sheetState,'closing');assert.equal(panel.hidden,false);
 const stale=[...timers.values()].at(-1);panels.select(data.getComponent('ifc-1'));stale();assert.equal(panel.hidden,false);assert.equal(panel.dataset.sheetState,'summary');
 handle.fire('keydown',{key:'ArrowUp'});assert.equal(panel.dataset.sheetState,'expanded');
 handle.fire('pointerdown',{...p,clientY:200});handle.fire('pointerup',{...p,clientY:650});
 for(const fn of [...timers.values()])fn();assert.equal(panel.hidden,true,'no summary remains at the bottom');
 assert.equal(panels.reopenDetails(),true);assert.equal(panel.hidden,false);
 panels.setRoaming(false);panels.select(data.getComponent('ifc-0'));handle.fire('keydown',{key:'ArrowUp'});handle.fire('keydown',{key:'ArrowDown'});
 assert.equal(panel.hidden,false);assert.equal(panel.dataset.sheetState,'summary','ordinary viewing keeps its summary');panels.dispose();
});

test('mobile details require drag or keyboard and ignore taps while preserving cached properties',()=>{
 const dom=fixture(),data=componentData(),notices=[];dom.document.defaultView={matchMedia:()=>({matches:true})};
 const panels=createComponentPanels({...dom,data,canViewProperties:true,onDetailsChange:state=>notices.push(state)});
 assert.deepEqual(notices,[],'Constructing panels must not access the host render loop');
 panels.select(data.getComponent('ifc-0'));
 const panel=dom.get('component-details-panel'),content=dom.get('component-details-content'),handle=dom.get('component-details-drag-handle');
 assert.equal(panel.dataset.sheetState,'summary');assert.equal(content.hidden,true);assert.equal(handle.getAttribute('aria-expanded'),'false');
 assert.equal(dom.get('component-details-title').textContent,'Pipe 0');assert.match(dom.get('component-details-summary-meta').textContent,/IFCPIPESEGMENT/);
 panels.setDetail({stableId:'ifc-0',name:'Pipe 0',groups:[{name:'源属性',items:[{name:'来源',value:'真实属性值'}]}]});
 const cachedNode=content.children[0];handle.click();
 assert.equal(panel.dataset.sheetState,'summary','a touch click cannot toggle the sheet');
 handle.fire('keydown',{key:'ArrowUp'});
 assert.equal(panel.dataset.sheetState,'expanded');assert.equal(content.hidden,false);assert.equal(handle.getAttribute('aria-expanded'),'true');assert.equal(content.children[0],cachedNode);
 handle.fire('keydown',{key:'ArrowDown'});assert.equal(content.hidden,true);handle.fire('keydown',{key:'ArrowUp'});assert.equal(content.hidden,false);
 panels.closeDetails();assert.equal(panel.hidden,true);assert.equal(panels.reopenDetails(),true);assert.match(content.textContent,/真实属性值/);
 panels.select(data.getComponent('ifc-1'));assert.equal(panel.dataset.sheetState,'summary');assert.equal(panels.setDetail({stableId:'ifc-0',name:'过期属性'}),false);
 assert(notices.some(state=>state.open&&state.mobile&&state.expanded));panels.dispose();
});

test('only the mobile handle captures drag; cancel and lost capture keep the prior sheet state and release input',()=>{
 const dom=fixture();dom.document.defaultView={matchMedia:()=>({matches:true})};
 const panels=createComponentPanels({...dom,data:componentData(),canViewProperties:true});panels.select(componentData().getComponent('ifc-0'));
 const handle=dom.get('component-details-drag-handle'),panel=dom.get('component-details-panel'),content=dom.get('component-details-content');
 const input=(id,y)=>({pointerId:id,pointerType:'touch',isPrimary:true,button:0,clientY:y});
 const down=handle.fire('pointerdown',input(9,200));assert.equal(down.defaultPrevented,true);assert.equal(handle.hasPointerCapture(9),true);
 handle.fire('pointermove',input(9,130));handle.fire('pointercancel',input(9,130));
 assert.equal(panel.dataset.sheetState,'summary');assert.equal(handle.hasPointerCapture(9),false);
 handle.fire('pointerdown',input(10,200));handle.fire('pointermove',input(10,130));handle.fire('pointerup',input(10,130));
 assert.equal(panel.dataset.sheetState,'expanded');assert.equal(handle.hasPointerCapture(10),false);
 handle.fire('click',{detail:1});assert.equal(panel.dataset.sheetState,'expanded','The native post-drag click cannot toggle a second time');
 handle.fire('pointerdown',input(11,100));handle.fire('pointermove',input(11,170));handle.fire('lostpointercapture',input(11,170));
 assert.equal(panel.dataset.sheetState,'expanded');assert.equal(handle.hasPointerCapture(11),false);
 assert.equal(content.listeners.has('pointerdown'),false);assert.equal(content.listeners.has('pointermove'),false);
 handle.fire('pointerdown',input(12,100));panels.closeDetails();assert.equal(handle.hasPointerCapture(12),false);assert.equal(panel.hidden,true);
 panels.reopenDetails();handle.fire('pointerdown',input(13,100));panels.dispose();assert.equal(handle.hasPointerCapture(13),false);
});

test('unknown base colors stay neutral and large mixed groups expose a bounded gradient with the true distinct count',()=>{
 const dom=fixture();const components=Array.from({length:6},(_,i)=>({localId:i+1,sourceStableId:`p-${i}`,ifcClass:'IfcPipeSegment'}));
 const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components}});
 const values=['#112233','#223344','#334455','#445566','#556677',null];
 const panels=createComponentPanels({...dom,data,canViewTree:true,getBaseColor:id=>values[id-1]});
 const swatch=dom.get('component-tree-list').children[0].querySelector('[role=img]');
 assert.equal(swatch.dataset.colorState,'pending');assert.equal(swatch.style.getPropertyValue('--component-swatch-fill'),'');assert.match(swatch.getAttribute('aria-label'),/待确认/);
 values[5]='#667788';panels.refreshColors();assert.equal(swatch.dataset.colorState,'mixed');assert.equal(swatch.dataset.colorCount,'6');
 assert.equal((swatch.style.getPropertyValue('--component-swatch-fill').match(/#[0-9A-F]{6}/g)??[]).length,8,'At most four colors each have two hard stops');
 values[0]='url(javascript:bad)';panels.refreshColors();assert.equal(swatch.dataset.colorState,'pending');assert.equal(swatch.style.getPropertyValue('--component-swatch-fill'),'');
 panels.setData(null,{canViewTree:false});panels.refreshColors();assert.equal(dom.get('component-tree-list').children.length,0);panels.dispose();
});

test('authorized desktop details stay mounted empty, selected and cleared without changing the workspace columns',()=>{
 const dom=fixture(),data=componentData();
 const panels=createComponentPanels({...dom,data,canViewModel:true,canViewProperties:true});
 const panel=dom.get('component-details-panel');
 assert.equal(panel.hidden,false,'desktop reserves the detail column before any selection');
 assert.equal(dom.get('component-details-status').textContent,'未选中构件');
 assert.equal(dom.get('component-details-close').hidden,true,'desktop detail column has no closing action');
 panels.select(data.getComponent('ifc-0'));assert.equal(panel.hidden,false);
 panels.closeDetails();assert.equal(panel.hidden,false,'generic close cannot collapse a pinned desktop column');
 panels.select(null);assert.equal(panel.hidden,false);assert.equal(dom.get('component-details-status').textContent,'未选中构件');
 panels.setData(null,{canViewProperties:false});assert.equal(panel.hidden,true,'no property UI is exposed without permission');panels.dispose();
});

test('mobile selection, cached details and camera focus preserve the user tree state and open-tree keyboard focus',()=>{
 for(const open of [false,true]){
  const dom=fixture(),data=componentData();dom.document.defaultView={matchMedia:()=>({matches:true})};
  const panels=createComponentPanels({...dom,data,canViewTree:true,canViewProperties:true});
  panels.toggleTree(open);dom.get('component-tree-search').focus();
  panels.select(data.getComponent('ifc-0'));
  assert.equal(dom.get('component-tree-panel').hidden,!open,'selection must preserve user tree visibility');
  assert.equal(dom.get('component-tree-toggle').getAttribute('aria-expanded'),String(open));
  assert.equal(panels.reopenDetails(),true);
  assert.equal(dom.get('component-tree-panel').hidden,!open,'cached re-selection must preserve tree visibility');
  const before=dom.document.activeElement,canvas={focus(){dom.document.activeElement=canvas;}};
  revealFocusedMobileCanvas({mobile:true,componentPanels:panels,canvas});
  assert.equal(dom.get('component-tree-panel').hidden,!open,'camera positioning must preserve tree visibility');
  assert.equal(dom.document.activeElement,open?before:canvas,'an open tree retains its keyboard focus');
  panels.dispose();
 }
});

test('floor changes notify the scene independently of tree mode and fence detached model controls',()=>{
 const dom=fixture(),events=[];
 const data=createViewerComponentData({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[
  {localId:1,sourceStableId:'wall',ifcClass:'IfcWall'},{localId:2,sourceStableId:'pipe',ifcClass:'IfcPipeSegment'}]},
  relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[{localId:100,sourceStableId:'building',ifcClass:'IfcBuilding',name:'楼栋',children:[
   {localId:101,sourceStableId:'floor',ifcClass:'IfcBuildingStorey',name:'F3',children:[{localId:1,sourceStableId:'wall',ifcClass:'IfcWall',children:[]}]},
  ]}]}});
 const panels=createComponentPanels({...dom,data,canViewTree:true,canViewModel:true,onFloorFilterChange:event=>events.push(event)});
 const floor=dom.get('component-floor-filter'),mode=dom.get('component-browse-mode');
 floor.value=data.floorOptions[0].id;floor.fire('change');
 assert.equal(events.length,1);assert.equal(events[0].floorId,floor.value);assert.equal(events[0].data,data);
 mode.value='spatial';mode.fire('change');assert.equal(events.length,1,'tree layout must not reset the scene floor');
 floor.value='';floor.fire('change');assert.equal(events[1].floorId,'');
 floor.value=data.floorOptions[0].id;floor.fire('change');
 panels.setData(null,{canViewTree:false,canViewModel:false});assert.equal(events.at(-1).floorId,'');assert.equal(events.at(-1).data,null);
 const count=events.length;floor.fire('change');assert.equal(events.length,count,'detached controls must not restore an old revision mask');
 panels.dispose();
});

test('a federation system dropdown keeps its source-scoped option identity', () => {
  const dom = fixture();
  const member = key => ({key, request: {allowedActions: ['VIEW_COMPONENT_LIST']}, geometryIds: [16],
    componentIndex: {schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID',
      components: [{localId: 16, sourceStableId: 'pipe', ifcClass: 'IfcPipeSegment'}]},
    engineeringClassification: {byLocalId: new Map([[16, {systemIds: [7]}]]), systemsById: new Map([[7, {systemName: '给水'}]])}});
  const data = createFederatedComponentData({members: [member('A'), member('B')],
    model: {toRuntimeId: key => key === 'A' ? 101 : 201}});
  const panels = createComponentPanels({...dom, data, canViewTree: true});
  const system = dom.get('component-system-filter');
  system.value = data.systemOptions[1].id;
  system.fire('change');
  assert.equal(panels.getBrowseFilters().systemId, data.systemOptions[1].id);
  assert.equal(dom.get('component-tree-list').children.length, 1);
  assert.match(dom.get('component-tree-list').children[0].textContent, /B/);
  panels.dispose();
});

test('a joint filter reports semantic matches and clears only its scene mask', () => {
  const dom = fixture(), mask = createViewerFloorFilter();
  const ids = {'A': [101, 102], 'B': [201], 'C': [301]};
  const member = key => {
    const localIds = ids[key].map((_, i) => i+1);
    return {key, request: {allowedActions: ['VIEW_COMPONENT_LIST']}, geometryIds: localIds,
      componentIndex: {schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID',
        components: localIds.map(localId => ({localId, sourceStableId: 'pipe', ifcClass: 'IfcPipeSegment'}))},
      relations: {schemaVersion: 'bim-lw-relations/1', relations: [], spatialTree: [
        {localId: 1000, ifcClass: 'IfcBuilding', sourceStableId: 'shared-building', children: [
          {localId: 1001, ifcClass: 'IfcBuildingStorey', name: 'B1', sourceStableId: 'shared-floor', children: [
            {localId: 1, sourceStableId: 'pipe', ifcClass: 'IfcPipeSegment', children: []}]}]}]},
      ...(key === 'C' ? {} : {engineeringClassification: {byLocalId: new Map([[1, {systemIds: [7]}]]),
        systemsById: new Map([[7, {systemName: '给水'}]])}})};
  };
  const geometryIds = Object.values(ids).flat();
  const data = createFederatedComponentData({members: ['A','B','C'].map(member),
    model: {toRuntimeId: (key, id) => ids[key][id-1]}});
  const panels = createComponentPanels({...dom, data, canViewTree: true, canViewModel: true,
    onFloorFilterChange: filters => mask.setFilter({...filters, geometryIds})});
  const change = (id, value) => { const select = dom.get(id); select.value = value; select.fire('change'); };
  const system = data.systemOptions[0].id;
  change('component-source-filter', 'A');
  change('component-floor-filter', data.floorOptions[0].id);
  change('component-system-filter', system);
  assert.match(dom.get('component-tree-status').textContent, /符合筛选 1 个构件/);
  assert.deepEqual(mask.hiddenIds(), [201, 301]);
  assert.deepEqual(mask.composeHidden([102]), [102, 201, 301]);
  panels.select(data.resolveLocalId(201));
  assert.equal(panels.getBrowseFilters().systemId, system, 'picking outside the filter must not clear it');
  dom.get('component-clear-filters').click();
  assert.deepEqual(mask.composeHidden([102]), [102], 'clearing must preserve the manual hide');
  assert.equal(panels.getBrowseFilters().systemId, '');
  assert.equal(data.getBrowseView({sourceKey: 'C', systemId: 'unassigned'}).componentCount, 0,
    'a source with no system evidence is not an explicitly unassigned system');
  panels.dispose();
});
