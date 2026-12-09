import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerFederationPanel } from '../src/viewer-federation-panel.mjs';
import { describeViewerLoadError, viewerHttpReadFailure } from '../src/viewer-load-recovery.mjs';

class Element {
  constructor(tag, document) { this.tagName=tag; this.ownerDocument=document; this.children=[]; this.dataset={}; this.attributes=new Map(); this.listeners=new Map(); }
  append(...nodes) { for (const node of nodes) { node.parentNode=this; this.children.push(node); } }
  insertBefore(node, anchor) { const index=this.children.indexOf(anchor); assert(index>=0); node.parentNode=this; this.children.splice(index,0,node); }
  remove() { if (this.parentNode) this.parentNode.children.splice(this.parentNode.children.indexOf(this),1); this.parentNode=null; }
  setAttribute(name,value) { this.attributes.set(name,String(value)); }
  addEventListener(name,callback) { if(!this.listeners.has(name)) this.listeners.set(name,new Set()); this.listeners.get(name).add(callback); }
  removeEventListener(name,callback) { this.listeners.get(name)?.delete(callback); }
}

function panelHarness(callbacks={}) {
  const document={createElement:tag=>new Element(tag,document)},root=new Element('main',document);
  const toolbarNode=new Element('nav',document),stage=new Element('div',document),overview=new Element('button',document); overview.id='fit';
  toolbarNode.append(overview); root.append(toolbarNode,stage);
  root.querySelector=selector=>selector==='#fit'?overview:selector==='.stage-wrap'?stage:null;
  let registration,unregistered=0;
  const toolbar={registerPanel(options){registration=options; return()=>{unregistered++;};}};
  const panel=createViewerFederationPanel({root,toolbar,...callbacks});
  return {panel,registration,stage,toolbarNode,overview,get unregistered(){return unregistered;}};
}

test('federation panel mounts before the sole overview button without a legacy reset anchor',()=>{
  const h=panelHarness();
  assert.deepEqual(h.toolbarNode.children.map(node=>node.id),['federation-toggle','fit']);
  assert.equal(h.stage.children[0],h.registration.panel);
  assert.equal(h.registration.trigger,h.toolbarNode.children[0]);
  h.panel.setMembers([{key:'m',name:'机电',fileName:'m.ifc',status:'ready',visible:true}]);
  h.panel.dispose(); h.panel.dispose();
  assert.equal(h.unregistered,1); assert.deepEqual(h.toolbarNode.children,[h.overview]); assert.equal(h.stage.children.length,0);
});

test('recovering optional systems keeps loaded geometry visible and uses its own retry callback',async()=>{
  const calls=[];
  const ready={key:'m',name:'机电',fileName:'m.ifc',status:'ready',visible:true};
  const systemMembershipError=describeViewerLoadError(viewerHttpReadFailure(503),{scope:'system'});
  const h=panelHarness({
    onRetry:key=>calls.push(['geometry',key]),
    onRetrySystem:key=>{calls.push(['systems',key]);h.panel.setMembers([ready]);},
  });
  try {
    h.panel.setMembers([{...ready,systemMembershipError}]);
    const [,status,list]=h.registration.panel.children;
    const [row]=list.children;
    const [label,retry]=row.children;
    const [checkbox]=label.children;
    assert.equal(row.dataset.status,'ready');
    assert.equal(checkbox.checked,true);
    assert.equal(checkbox.disabled,false);
    assert.match(status.textContent,/1\/1 个专业已加载 · 1 个显示/);
    assert.equal(retry.hidden,false);
    assert.equal(retry.textContent,'重试系统');
    for(const click of retry.listeners.get('click'))click();
    await Promise.resolve();
    assert.deepEqual(calls,[['systems','m']]);
    assert.equal(checkbox.checked,true);
    assert.equal(checkbox.disabled,false);
    assert.equal(retry.hidden,true);
  } finally { h.panel.dispose(); }
});

test('an active explosion cannot reveal an unprepared hidden discipline until it returns to zero',()=>{
 const h=panelHarness();
 const members=[{key:'shown',name:'S',status:'ready',visible:true},{key:'hidden',name:'A',status:'ready',visible:false}];
 try {
  h.panel.setMembers(members,{revealPaused:true});
  const [,,list,all,hint]=h.registration.panel.children;
  const [shown,hidden]=list.children.map(row=>row.children[0].children[0]);
  assert.equal(shown.disabled,false);assert.equal(hidden.disabled,true);assert.equal(all.disabled,true);
  assert.match(hint.textContent,/归零后/);
  h.panel.setMembers(members,{revealPaused:false});
  assert.equal(hidden.disabled,false);assert.equal(all.disabled,false);
 }finally{h.panel.dispose();}
});
