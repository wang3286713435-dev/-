import test from 'node:test';
import assert from 'node:assert/strict';
import {resolveViewerStyle} from '../src/viewer-colors.mjs';
import {createViewerReviewPanel} from '../src/viewer-review-panel.mjs';

class Element {
 constructor(tag,document){this.tagName=tag.toUpperCase();this.ownerDocument=document;this.children=[];this.parentNode=null;this.listeners=new Map();this.attributes=new Map();this.dataset={};this.style={};this.hidden=false;this.disabled=false;this.value='';this._text='';this.captured=new Set();this.classList={add:(...names)=>this.className=[this.className,...names].filter(Boolean).join(' ')};}
 append(...nodes){for(const node of nodes){node.remove();node.parentNode=this;this.children.push(node);}}
 insertBefore(node,before){if(!before){this.append(node);return;}node.remove();node.parentNode=this;this.children.splice(this.children.indexOf(before),0,node);}
 replaceChildren(...nodes){for(const child of this.children)child.parentNode=null;this.children=[];this._text='';this.append(...nodes);}
 remove(){if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(node=>node!==this);this.parentNode=null;}
 set textContent(value){this.replaceChildren();this._text=String(value);}get textContent(){return this._text+this.children.map(node=>node.textContent).join('');}
 setAttribute(key,value){this.attributes.set(key,String(value));}getAttribute(key){return this.attributes.get(key)??null;}removeAttribute(key){this.attributes.delete(key);}
 addEventListener(type,fn){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(fn);}removeEventListener(type,fn){this.listeners.get(type)?.delete(fn);}
 fire(type,values={}){const event={type,target:this,currentTarget:this,button:0,pointerId:1,isPrimary:true,clientX:100,clientY:100,preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.stopped=true;},...values};if(type==='click'&&this.disabled)return event;for(const fn of [...this.listeners.get(type)??[]])fn(event);return event;}
 showModal(){this.open=true;}close(){this.open=false;}focus(){this.ownerDocument.activeElement=this;}
 setPointerCapture(id){this.captured.add(id);}releasePointerCapture(id){this.captured.delete(id);}hasPointerCapture(id){return this.captured.has(id);}
 getBoundingClientRect(){return {left:0,top:0,width:400,height:300};}
 contains(other){return this===other||this.children.some(node=>node.contains(other));}
 querySelector(selector){return descendants(this).find(node=>selector.startsWith('#')?node.id===selector.slice(1):node.tagName.toLowerCase()===selector.toLowerCase())??null;}
}
const descendants=node=>node.children.flatMap(child=>[child,...descendants(child)]);
const flush=()=>new Promise(setImmediate);
/** Contract-only DTO, not an SDK model or an assertion of real-model acceptance. */
function viewpoint(){return {schemaVersion:'bim-viewer-viewpoint/1',binding:{projectId:'503',sources:[{modelId:'fixture-model',revisionId:'fixture-revision',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:null}]},camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),visibility:{models:[{modelId:'fixture-model',revisionId:'fixture-revision',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]};}
function record(){return {id:'record-fixture',kind:'viewpoint',name:'测试视点',binding:viewpoint().binding,payload:viewpoint(),projectId:'503',bindingDigest:'a'.repeat(64),version:1,createdBy:'1001',updatedBy:'1001',createdAt:'2026-11-16T01:00:00Z',updatedAt:'2026-11-16T01:00:00Z',deletedAt:null,imageAvailable:false};}
function annotationRecord(){const value=record(),snapshot=viewpoint();snapshot.camera.position=[9,8,7];return {...value,id:'annotation-fixture',kind:'annotation',name:'测试截图批注',imageAvailable:true,payload:{schemaVersion:'bim-viewer-annotation/1',viewpoint:snapshot,viewpointId:'original-viewpoint-fixture',description:'原始截图说明',marks:[]}};}
function fixture(overrides={},fullRecord=record(),options={},timing={}){
 const made=[],createdUrls=[],revokedUrls=[],restores=[],calls=[];
 let frameSequence=0;const scheduledFrames=new Set();
 const document={activeElement:null,visibilityState:'visible',createElement(tag){const node=new Element(tag,document);made.push(node);return node;},createElementNS(_ns,tag){return this.createElement(tag);},createTextNode(text){const node=this.createElement('span');node.textContent=text;return node;},defaultView:{confirm:()=>true,requestAnimationFrame(callback){const id=++frameSequence;scheduledFrames.add(id);queueMicrotask(()=>{if(scheduledFrames.delete(id))callback(0);});return id;},cancelAnimationFrame:id=>scheduledFrames.delete(id),URL:{createObjectURL(blob){const url=`blob:fixture-${createdUrls.length}`;createdUrls.push({url,blob});return url;},revokeObjectURL(url){revokedUrls.push(url);}}}};
 document.body=document.createElement('body');const container=document.createElement('main'),toolbar=document.createElement('nav');container.append(toolbar);document.body.append(container);
 Object.assign(document.defaultView,timing);
 const full=fullRecord,{binding:_binding,payload:_payload,...summary}=full;
 let resolveGet;
 const store={authorize:async()=>({projectId:'503',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}}),list:async()=>[summary],
  get(id,binding,options){calls.push({method:'get',id,binding,options});return new Promise(resolve=>resolveGet=resolve);},...overrides};
 const panel=createViewerReviewPanel({container,toolbar,document,store,getSnapshot:viewpoint,getBinding:()=>viewpoint().binding,restoreSnapshot:async value=>restores.push(value),captureImage:async()=>new Blob(['PNG fixture'],{type:'image/png'}),...options});
 return {panel,document,body:document.body,container,toolbar,made,createdUrls,revokedUrls,restores,calls,full,
  find:label=>descendants(container).find(node=>node.getAttribute('aria-label')===label),
  button:text=>descendants(container).find(node=>node.tagName==='BUTTON'&&node.textContent===text),
  resolveGet:(value=full)=>resolveGet(value),
 };
}
async function pendingGet(){const f=fixture();f.panel.open();await flush();f.button('打开视点').fire('click');await flush();assert.equal(f.calls.at(-1).method,'get');return f;}

test('disposing the panel aborts a pending record read and prevents late viewpoint restoration',async()=>{
 const f=await pendingGet(),signal=f.calls.at(-1).options.signal;f.panel.dispose();assert.equal(signal.aborted,true);
 f.resolveGet();await flush();assert.equal(f.restores.length,0);
 assert.equal(f.made.reduce((total,node)=>total+[...node.listeners.values()].reduce((n,set)=>n+set.size,0),0),0);
});

test('calling close while a record read is pending prevents a late restore',async()=>{
 const f=await pendingGet(),signal=f.calls.at(-1).options.signal;
 try{f.panel.close();f.resolveGet();await flush();assert.deepEqual({restores:f.restores.length,aborted:signal.aborted},{restores:0,aborted:true});}
 finally{f.panel.dispose();}
});

test('the header close button cancels a pending read just like the close API',async()=>{
 const f=await pendingGet(),signal=f.calls.at(-1).options.signal;
 try{f.button('关闭').fire('click');f.resolveGet();await flush();assert.deepEqual({restores:f.restores.length,aborted:signal.aborted},{restores:0,aborted:true});}
 finally{f.panel.dispose();}
});

test('the panel transport preserves a draft abort signal instead of replacing it with the panel lifetime', {concurrency:false},async()=>{
 const NativeController=globalThis.AbortController,controllers=[];let f,resolveCreate,capturedOptions,createdRecord;
 globalThis.AbortController=class ObservedController extends NativeController{constructor(){super();controllers.push(this);}};
 try{
  f=fixture({create(input,options){capturedOptions=options;createdRecord={...record(),kind:'annotation',name:input.name,binding:input.binding,payload:input.payload};return new Promise(resolve=>resolveCreate=resolve);},update(){throw new Error('Unexpected follow-up update');},attachImage(){throw new Error('Unexpected follow-up PNG upload');}});
  f.panel.open();await flush();f.button('截图批注').fire('click');await flush();
  const draftController=controllers.at(-1);assert(draftController);assert(controllers.length>=2);
  f.find('保存批注').fire('click');assert(capturedOptions?.signal);
  draftController.abort();const transportWasAborted=capturedOptions.signal.aborted;
  resolveCreate(createdRecord);await flush();assert.equal(transportWasAborted,true);
 }finally{f?.panel.dispose();globalThis.AbortController=NativeController;}
});

test('a closed and settled panel can reopen with a fresh request scope and restore the new read',async()=>{
 const f=await pendingGet(),firstSignal=f.calls.at(-1).options.signal;
 try{
  f.panel.close();f.resolveGet();await flush();assert.equal(firstSignal.aborted,true);assert.equal(f.restores.length,0);
  f.panel.open();await flush();f.button('打开视点').fire('click');await flush();
  const secondSignal=f.calls.at(-1).options.signal;assert.equal(f.calls.filter(call=>call.method==='get').length,2);assert.notStrictEqual(secondSignal,firstSignal);assert.equal(secondSignal.aborted,false);
  f.resolveGet();await flush();assert.equal(f.restores.length,1);assert.equal(secondSignal.aborted,false);
 }finally{f.panel.dispose();}
});

test('annotation locate-model reads the latest record and restores only its embedded immutable viewpoint',async()=>{
 const f=fixture({readImage(){throw new Error('Locating a model must not read the screenshot');}},annotationRecord());
 try{
  f.panel.open();await flush();const locate=f.button('定位模型');assert(locate,'annotation summary must expose a locate-model action');
  locate.fire('click');await flush();assert.equal(f.calls.length,1);assert.equal(f.calls[0].method,'get');assert.equal(f.calls[0].id,'annotation-fixture');assert.deepEqual(f.calls[0].binding,viewpoint().binding);assert.equal(f.restores.length,0);
  const latest=structuredClone(f.full);latest.version=2;latest.payload.description='另一成员已编辑的最新说明';f.resolveGet(latest);await flush();
  assert.equal(f.restores.length,1);assert.deepEqual(f.restores[0],latest.payload.viewpoint);assert.equal(f.restores[0].schemaVersion,'bim-viewer-viewpoint/1');assert.equal(Object.hasOwn(f.restores[0],'description'),false);assert.equal(f.createdUrls.length,0);
 }finally{f.panel.dispose();}
});

test('closing or disposing during annotation locate-model cannot trigger a late model restore',async()=>{
 for(const action of ['close','dispose']){
  const f=fixture({},annotationRecord());
  try{
   f.panel.open();await flush();const locate=f.button('定位模型');assert(locate,'annotation summary must expose a locate-model action');locate.fire('click');await flush();
   assert.equal(f.calls.at(-1).method,'get');const signal=f.calls.at(-1).options.signal;f.panel[action]();f.resolveGet();await flush();assert.equal(signal.aborted,true);assert.equal(f.restores.length,0);
  }finally{f.panel.dispose();}
 }
});

test('a fresh GET reporting deletion prevents both annotation location and ordinary viewpoint restoration',async()=>{
 for(const full of [record(),annotationRecord()]){
  const f=fixture({},full);
  try{
   f.panel.open();await flush();f.button(full.kind==='annotation'?'定位模型':'打开视点').fire('click');await flush();
   const deleted=structuredClone(full);deleted.version=2;deleted.deletedAt='2026-11-16T01:00:01Z';deleted.updatedAt=deleted.deletedAt;f.resolveGet(deleted);await flush();
   assert.equal(f.calls.filter(call=>call.method==='get').length,1);assert.equal(f.restores.length,0);assert(descendants(f.container).some(node=>node.getAttribute('role')==='status'&&/删除/.test(node.textContent)));
  }finally{f.panel.dispose();}
 }
});

test('unavailable team access disables the toolbar and makes no team calls until explicitly authorized',async()=>{
 const requests=[],f=fixture({authorize:async()=>{requests.push('authorize');return {capabilities:{read:true,create:true}};},list:async()=>{requests.push('list');return [];}},record(),{allowed:false});
 try{
  const trigger=descendants(f.toolbar).find(node=>node.id==='review-toggle');assert.equal(trigger.disabled,true);assert.match(trigger.title,/登录并获得项目授权/);
  f.panel.open();trigger.fire('click');await flush();assert.deepEqual(requests,[]);
  f.panel.setAllowed(true);f.panel.open();await flush();assert.deepEqual(requests,['authorize','list']);assert.equal(trigger.disabled,false);
  f.panel.setAllowed(false);assert.equal(trigger.disabled,true);assert.equal(descendants(f.container).find(node=>node.className==='viewer-review-panel').hidden,true);
 }finally{f.panel.dispose();}
});

test('the viewpoint button invites login without team requests and distinguishes a signed-in permission denial',async()=>{
 const attempts=[];let loginOpens=0;
 const f=fixture({authorize:async()=>{attempts.push('authorize');throw Object.assign(new Error('Session expired'),{status:401});},list:async()=>{attempts.push('list');return [];}},record(),{allowed:false,onLoginRequired:()=>loginOpens++});
 try{
  const trigger=descendants(f.toolbar).find(node=>node.id==='review-toggle');
  const panel=descendants(f.container).find(node=>node.className==='viewer-review-panel');
  assert.equal(trigger.disabled,false);assert.match(trigger.title,/账号面板/);
  f.panel.open();trigger.fire('click');await flush();
  assert.equal(loginOpens,1);assert.deepEqual(attempts,[]);assert.equal(panel.hidden,true);

  f.panel.setAllowed(false,{reason:'当前账号没有此模型的项目权限',loginRequired:false});
  assert.equal(trigger.disabled,true);assert.match(trigger.title,/没有此模型的项目权限/);
  trigger.fire('click');await flush();assert.equal(loginOpens,1);assert.deepEqual(attempts,[]);

  f.panel.setAllowed(true);trigger.fire('click');await flush();
  assert.deepEqual(attempts,['authorize']);assert.equal(panel.hidden,true);
  assert.equal(trigger.disabled,false);trigger.fire('click');await flush();
  assert.equal(loginOpens,2);assert.deepEqual(attempts,['authorize']);
 }finally{f.panel.dispose();}
});

test('one authorized list load is preferred over separate panel authorize and list calls',async()=>{
 let loads=0;const full=record(),{binding:_binding,payload:_payload,...summary}=full;
 const f=fixture({authorize(){throw new Error('Duplicate panel authorization is forbidden');},list(){throw new Error('Duplicate list load is forbidden');},async load(binding,options){loads++;assert.deepEqual(binding,viewpoint().binding);assert.equal(options.limit,5);assert(options.signal);return {authorization:{capabilities:{read:true,create:true}},records:[summary]};}});
 try{f.panel.open();await flush();assert.equal(loads,1);assert(f.button('打开视点'));f.button('打开视点').fire('click');await flush();assert.equal(f.calls.at(-1).method,'get');f.resolveGet();await flush();assert.equal(f.restores.length,1);}
 finally{f.panel.dispose();}
});

test('revoking access aborts an in-flight record read, removes old rows and prevents any late restore',async()=>{
 const f=await pendingGet();try{
  const signal=f.calls.at(-1).options.signal;f.panel.setAllowed(false);assert.equal(signal.aborted,true);assert.equal(f.button('打开视点'),undefined);
  f.resolveGet();await flush();assert.equal(f.restores.length,0);assert.equal(descendants(f.toolbar).find(node=>node.id==='review-toggle').disabled,true);
  f.panel.setAllowed(true);await flush();assert.equal(f.calls.length,1,'Granting access alone must not fetch old records');
 }finally{f.panel.dispose();}
});

test('account A logout clears panel and editor prose before account B creates another annotation in the same page',async()=>{
 const f=fixture();try{
  f.panel.open();await flush();f.find('视点或批注名称').value='A的私有视点名称';f.button('截图批注').fire('click');await flush();
  f.find('批注名称').value='A的私有批注名称';f.find('批注说明').value='A的私有说明';f.find('批注说明').fire('change');
  f.find('添加文字').fire('click');f.find('标记文字').value='A的私有标记文字';const canvas=f.find('截图标记画布');canvas.fire('pointerdown',{clientX:80,clientY:60});canvas.fire('pointerup',{clientX:80,clientY:60});
  f.panel.setAllowed(false);assert.equal(f.find('视点或批注名称').value,'');assert.equal(f.find('批注名称').value,'');assert.equal(f.find('批注说明').value,'');assert.equal(f.find('标记文字').value,'文字标注');
  assert.equal(descendants(f.container).some(node=>typeof node.value==='string'&&node.value.includes('A的私有')),false);
  f.panel.setAllowed(true);f.panel.open();await flush();f.button('截图批注').fire('click');await flush();
  assert.equal(f.find('批注名称').value,'截图批注');assert.equal(f.find('批注说明').value,'');f.find('添加文字').fire('click');canvas.fire('pointerdown',{clientX:80,clientY:60});canvas.fire('pointerup',{clientX:80,clientY:60});
  const labels=descendants(f.container).filter(node=>node.tagName==='TSPAN');assert.equal(labels.length,1);assert.equal(labels[0].textContent,'文字标注');
 }finally{f.panel.dispose();}
});

test('saved viewpoint opens show immediate read and restore phases and forward cancellation to local restore',async()=>{
 const phases=[],f=fixture({},record(),{restoreSnapshot:(_snapshot,options)=>new Promise(resolve=>phases.push({options,resolve}))});
 let tick=0;const measures=[];f.document.defaultView.performance={now:()=>++tick,clearMeasures:name=>measures.push(['clear',name]),measure:(name,options)=>measures.push(['measure',name,options])};
 try{
  f.panel.open();await flush();const panel=descendants(f.container).find(node=>node.className==='viewer-review-panel'),status=descendants(panel).find(node=>node.getAttribute('role')==='status');
  f.button('打开视点').fire('click');assert.equal(status.textContent,'正在加载视点…');assert.equal(panel.getAttribute('aria-busy'),'true');assert.equal(f.button('打开视点').disabled,true);await flush();assert.equal(status.textContent,'正在读取视点…');
  f.resolveGet();await flush();assert.equal(status.textContent,'正在恢复模型视点…');assert.equal(phases.length,1);assert.equal(phases[0].options.signal.aborted,false);const hud=descendants(f.body).find(node=>node.className==='viewer-review-loading');assert.equal(hud.hidden,false);
  f.panel.setAllowed(false);assert.equal(phases[0].options.signal.aborted,true);assert.equal(hud.hidden,true);phases[0].resolve(true);await flush();assert.equal(panel.hidden,true);assert.equal(status.textContent,'登录并获得项目授权后使用');
  assert.deepEqual(measures.filter(row=>row[0]==='measure').map(row=>row[1]),['viewer.review.feedback.paint','viewer.review.record.get','viewer.review.restore.total']);assert.equal(measures.some(row=>JSON.stringify(row).includes('record-fixture')),false);
 }finally{f.panel.dispose();}
});

test('saved viewpoint feedback paints twice outside the panel before any binding lookup or latest GET',async()=>{
 const frames=new Map();let sequence=0,bindings=0;const f=fixture({},record(),{getBinding:()=>{bindings++;return viewpoint().binding;}},{requestAnimationFrame(callback){const id=++sequence;frames.set(id,callback);return id;},cancelAnimationFrame:id=>frames.delete(id)});
 const frame=()=>{const[id,callback]=frames.entries().next().value;frames.delete(id);callback(0);};
 try{
  f.panel.open();await flush();assert.equal(bindings,1);f.button('打开视点').fire('click');const hud=descendants(f.body).find(node=>node.className==='viewer-review-loading'),panel=descendants(f.container).find(node=>node.className==='viewer-review-panel');
  assert(hud,'Independent viewpoint loading HUD must appear immediately on click');assert.equal(hud.hidden,false);assert.match(hud.textContent,/正在加载视点/);assert.equal(hud.parentNode,f.body);assert.equal(panel.contains(hud),false);assert.equal(f.calls.length,0);assert.equal(bindings,1);
  f.container.inert=true;frame();await flush();assert.equal(f.calls.length,0);assert.equal(bindings,1);frame();await flush();assert.equal(f.calls.length,1);assert.equal(bindings,2);assert.equal(hud.hidden,false);
  f.resolveGet();await flush();assert.equal(f.restores.length,1);assert.equal(hud.hidden,true);
 }finally{f.panel.dispose();}
});

test('close, logout revocation and dispose during the paint yield never fetch or leave a late spinner',async()=>{
 for(const action of ['close','revoke','dispose']){
  const frames=new Map();let sequence=0;const f=fixture({},record(),{},{requestAnimationFrame(callback){const id=++sequence;frames.set(id,callback);return id;},cancelAnimationFrame:id=>frames.delete(id)});
  try{
   f.panel.open();await flush();f.button('打开视点').fire('click');const hud=descendants(f.body).find(node=>node.className==='viewer-review-loading'),late=[...frames.values()];assert.equal(hud.hidden,false);
   if(action==='revoke')f.panel.setAllowed(false);else f.panel[action]();await flush();assert.equal(hud.hidden,true);assert.equal(f.calls.length,0);assert.equal(frames.size,0);
   for(const callback of late)callback(0);await flush();assert.equal(hud.hidden,true);assert.equal(f.calls.length,0);assert.equal(frames.size,0);
  }finally{f.panel.dispose();}
 }
});

test('a failed latest viewpoint read dismisses independent feedback and reports failure instead of completion',async()=>{
 let rejectGet;const f=fixture({get:()=>new Promise((_resolve,reject)=>rejectGet=reject)});
 try{
  f.panel.open();await flush();f.button('打开视点').fire('click');await flush();const hud=descendants(f.body).find(node=>node.className==='viewer-review-loading');assert.equal(hud.hidden,false);assert.equal(typeof rejectGet,'function');
  rejectGet(new Error('共享服务暂不可用'));await flush();assert.equal(hud.hidden,true);assert.equal(f.restores.length,0);const panel=descendants(f.container).find(node=>node.className==='viewer-review-panel'),status=descendants(panel).find(node=>node.getAttribute('role')==='status');assert.equal(status.textContent,'共享服务暂不可用');assert.equal(panel.getAttribute('aria-busy'),'false');
 }finally{f.panel.dispose();}
});
