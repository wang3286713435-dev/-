import test from 'node:test';
import assert from 'node:assert/strict';
import { renderViewerShell } from '../src/viewer-shell.mjs';

function markup() {
  const nodes=new Map();
  const root={innerHTML:'',querySelector(selector){if(!nodes.has(selector))nodes.set(selector,{});return nodes.get(selector);}};
  renderViewerShell(root,{title:'测试模型'});return root.innerHTML;
}

test('one toolbar includes a standalone roaming action and one overview while component-only commands stay in the selected-component surface',()=>{
  const html=markup(),toolbar=html.match(/<div id="viewer-toolbar"[^>]*>([\s\S]*?)<\/div>/)?.[1];
  assert(toolbar,'global tools must be directly available in a dedicated toolbar');
  assert.deepEqual([...toolbar.matchAll(/<button id="([^"]+)"/g)].map(match=>match[1]),[
    'component-tree-toggle','sections-toggle','fit','roam-toggle','explode-toggle','fullscreen','tools-toggle',
  ]);
  assert.match(toolbar, /<button id="fit"[^>]*aria-label="全览"[^>]*title="全览"[\s\S]*?<span class="viewer-toolbar__label">全览<\/span>/);
  assert(!toolbar.includes('id="reset"'),'overview replaces the duplicate reset/fit controls');
  for(const id of ['hide','isolate','dimensions','ghost-isolate'])assert(!new RegExp(`id="${id}"`).test(html),'duplicate component command '+id+' must be removed');
  const ids=[...html.matchAll(/\bid="([^"]+)"/g)].map(match=>match[1]);assert.equal(new Set(ids).size,ids.length);
  for(const id of ['section-menu','close-sections','section-x','section-y','section-z','section-box','section-line',
    'explode-panel','close-explode','explode','explode-value','explode-hint','extra-tools','close-tools','colors-toggle','restore',
    'component-details-drag-handle','component-details-summary-meta','component-mobile-actions'])assert(ids.includes(id),'required live control '+id);
  const header=html.match(/<header class="model-header">([\s\S]*?)<\/header>/)?.[1];
  assert(header.includes('id="component-count"')&&header.includes('id="geometry-size"')&&header.includes('id="revision-label"'));
  assert(!header.includes('id="fullscreen"'),'fullscreen belongs to the toolbar');
  assert.match(html,/<button id="component-details-drag-handle"[^>]*aria-label="展开构件详情"[^>]*aria-expanded="false"[^>]*aria-controls="component-details-content"/);
});
