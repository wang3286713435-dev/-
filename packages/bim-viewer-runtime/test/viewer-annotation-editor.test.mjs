import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {resolveViewerStyle} from '../src/viewer-colors.mjs';

const url=new URL('../src/viewer-annotation-editor.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
function payload(){return {schemaVersion:'bim-viewer-annotation/1',viewpoint:{schemaVersion:'bim-viewer-viewpoint/1',binding:{projectId:'503',sources:[{modelId:'m',revisionId:'r',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:1}]},camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),visibility:{models:[{modelId:'m',revisionId:'r',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]},description:'原说明',marks:[{id:'mark-original',type:'circle',color:'#FF5500',strokeWidth:.003,center:[.5,.5],radius:[.1,.1]}]};}

test('normalized vector edits retain stable ids and undo only editable marks and prose',()=>{
 assert.equal(typeof api.createAnnotationEditModel,'function');
 const input=payload(),model=api.createAnnotationEditModel(input),original=model.getState().payload.viewpoint;
 model.addMark({id:'text-A',type:'text',color:'#112233',position:[.2,.3],text:'初始文字',fontSize:.03});
 model.updateSelectedText('净高 2.500 m');model.setDescription('复查结果');
 let state=model.getState();assert.equal(state.selectedId,'text-A');assert.equal(state.payload.marks[1].id,'text-A');assert.equal(state.payload.marks[1].text,'净高 2.500 m');
 assert.strictEqual(state.payload.viewpoint,original);assert.equal(state.payload.description,'复查结果');assert.equal(state.dirty,true);
 model.deleteSelected();assert.equal(model.getState().payload.marks.length,1);model.undo();assert.equal(model.getState().payload.marks.length,2);
 model.clear();assert.equal(model.getState().payload.marks.length,0);model.undo();assert.equal(model.getState().payload.marks.length,2);
 input.marks[0].center[0]=0;assert.equal(model.getState().payload.marks[0].center[0],.5);
 assert.throws(()=>model.addMark({id:'bad',type:'arrow',color:'#112233',strokeWidth:.003,start:[0,0],end:[0,0]}));
});

class Element {
 constructor(tag,document){this.tagName=tag.toUpperCase();this.ownerDocument=document;this.children=[];this.parentNode=null;this.listeners=new Map();this.attributes=new Map();this.dataset={};this.style={};this.hidden=false;this.disabled=false;this.value='';this._text='';this.open=false;this.captured=new Set();this.classList={add:(...names)=>this.className=[this.className,...names].filter(Boolean).join(' ')};}
 append(...nodes){for(const node of nodes){node.remove();node.parentNode=this;this.children.push(node);}}
 replaceChildren(...nodes){for(const child of this.children)child.parentNode=null;this.children=[];this._text='';this.append(...nodes);}
 remove(){if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(n=>n!==this);this.parentNode=null;}
 set textContent(value){this.replaceChildren();this._text=String(value);}get textContent(){return this._text+this.children.map(n=>n.textContent).join('');}
 setAttribute(key,value){this.attributes.set(key,String(value));}getAttribute(key){return this.attributes.get(key)??null;}
 removeAttribute(key){this.attributes.delete(key);}
 addEventListener(type,fn){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(fn);}removeEventListener(type,fn){this.listeners.get(type)?.delete(fn);}
 fire(type,values={}){const event={type,target:this,currentTarget:this,button:0,pointerId:1,isPrimary:true,clientX:100,clientY:100,preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.stopped=true;},...values};for(const fn of [...this.listeners.get(type)??[]])fn(event);return event;}
 showModal(){this.open=true;}close(){this.open=false;}focus(){this.ownerDocument.activeElement=this;}
 setPointerCapture(id){this.captured.add(id);}releasePointerCapture(id){this.captured.delete(id);}hasPointerCapture(id){return this.captured.has(id);}
 getBoundingClientRect(){return {left:0,top:0,width:400,height:300};}
 contains(other){return this===other||this.children.some(n=>n.contains(other));}
}
function dom(){
 const made=[],created=[],revoked=[];
 const document={activeElement:null,createElement(tag){const el=new Element(tag,document);made.push(el);return el;},createElementNS(_ns,tag){return this.createElement(tag);},defaultView:{URL:{createObjectURL(blob){const value=`blob:test-${created.length}`;created.push({value,blob});return value;},revokeObjectURL(value){revoked.push(value);}}}};
 const container=document.createElement('main');
 const walk=node=>node.children.flatMap(child=>[child,...walk(child)]);
 return {document,container,made,created,revoked,find:label=>walk(container).find(el=>el.getAttribute('aria-label')===label),all:()=>walk(container)};
}
const flush=()=>new Promise(setImmediate);

test('editor keeps a failed save open, saves the original PNG once and releases every Blob URL and listener',async()=>{
 assert.equal(typeof api.createViewerAnnotationEditor,'function');
 const f=dom(),image=new Blob(['png bytes'],{type:'image/png'}),saved=[];let fail=true,closed=0;
 const editor=api.createViewerAnnotationEditor({...f,onSave:async value=>{if(fail)throw new Error('保存失败');saved.push(value);},onClose:()=>closed++});
 editor.open({image,payload:payload(),name:'检查截图'});assert.equal(f.created.length,1);assert.equal(editor.getState().open,true);
 f.find('保存批注').fire('click');await flush();
 assert.equal(editor.getState().open,true);assert.match(editor.getState().error,/保存失败/);assert.equal(f.revoked.length,0);
 fail=false;f.find('保存批注').fire('click');await flush();
 assert.equal(saved[0].image,image);assert.equal(editor.getState().open,false);assert.equal(closed,1);assert.deepEqual(f.revoked,['blob:test-0']);
 editor.open({image,payload:payload(),name:'编辑原批注',record:{id:'annotation-A'}});f.find('保存批注').fire('click');await flush();
 assert.equal(Object.hasOwn(saved[1],'image'),false);assert.equal(f.revoked.length,2);
 editor.open({image,payload:payload(),name:'待关闭'});editor.dispose();editor.dispose();
 assert.equal(f.revoked.length,3);assert.equal(f.container.children.length,0);
 assert.equal(f.made.reduce((count,el)=>count+[...el.listeners.values()].reduce((n,set)=>n+set.size,0),0),0);
});

test('touch drawing creates normalized circles and consumes model-rotation gestures without saving cancelled strokes',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}});
 editor.open({image:new Blob(['PNG'],{type:'image/png'}),payload:payload(),name:'圈选'});
 const choose=f.find('绘制圆圈');assert(choose,'circle tool must be reachable');choose.fire('click');
 const canvas=f.find('截图标记画布');
 const down=canvas.fire('pointerdown',{clientX:20,clientY:30,pointerType:'touch'});
 canvas.fire('pointermove',{clientX:100,clientY:90,pointerType:'touch'});canvas.fire('pointerup',{clientX:100,clientY:90,pointerType:'touch'});
 const marks=editor.getState().payload.marks;assert.equal(marks.length,2);assert.equal(marks[1].type,'circle');
 assert(Math.abs(marks[1].center[0]-.15)<1e-12);assert(Math.abs(marks[1].radius[1]-.1)<1e-12);
 assert.equal(down.defaultPrevented,true);assert.equal(down.stopped,true);assert.equal(canvas.captured.size,0);
 canvas.fire('pointerdown');canvas.fire('pointermove',{clientX:300});canvas.fire('pointercancel');
 assert.equal(editor.getState().payload.marks.length,2);
 editor.dispose();
});

test('freehand drawing keeps an ordered normalized path and rejects a stationary tap',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}});
 editor.open({image:new Blob(['PNG'],{type:'image/png'}),payload:payload(),name:'画笔'});f.find('绘制画笔').fire('click');
 const canvas=f.find('截图标记画布');canvas.fire('pointerdown',{clientX:0,clientY:0});canvas.fire('pointermove',{clientX:100,clientY:150});canvas.fire('pointerup',{clientX:400,clientY:300});
 const path=editor.getState().payload.marks.at(-1);assert.equal(path.type,'freehand');assert.deepEqual(path.points,[[0,0],[.25,.5],[1,1]]);
 canvas.fire('pointerdown');canvas.fire('pointerup');assert.equal(editor.getState().payload.marks.length,2);editor.dispose();
});

test('arrow drawing preserves its directed endpoints and renders an arrow head',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}});
 editor.open({image:new Blob(['PNG'],{type:'image/png'}),payload:payload(),name:'箭头'});f.find('绘制箭头').fire('click');
 const canvas=f.find('截图标记画布');canvas.fire('pointerdown',{clientX:40,clientY:60});canvas.fire('pointerup',{clientX:320,clientY:240});
 const arrow=editor.getState().payload.marks.at(-1);assert.equal(arrow.type,'arrow');assert.deepEqual(arrow.start,[.1,.2]);assert.deepEqual(arrow.end,[.8,.8]);
 assert(f.all().some(el=>el.tagName==='PATH'&&el.getAttribute('data-arrow-head')==='true'));
 editor.dispose();
});

test('text marks stay inert and can be reopened and edited without changing the mark identity',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}}),image=new Blob(['PNG'],{type:'image/png'});
 editor.open({image,payload:payload(),name:'文字'});f.find('添加文字').fire('click');
 const input=f.find('标记文字');assert(input);input.value='<img onerror=alert(1)>';input.fire('change');
 const canvas=f.find('截图标记画布');canvas.fire('pointerdown',{clientX:80,clientY:60});canvas.fire('pointerup',{clientX:80,clientY:60});
 const saved=editor.getState().payload,text=saved.marks.at(-1);assert.equal(text.type,'text');assert.equal(text.text,'<img onerror=alert(1)>');
 assert.equal(f.all().filter(el=>el.tagName==='IMG').length,1);assert(f.all().some(el=>el.tagName==='TSPAN'&&el.textContent===text.text));
 editor.close();editor.open({image,payload:saved,name:'重开文字',record:{id:'annotation-A'}});
 f.find('已有标记').fire('click',{target:f.find('选择标记 2')});const field=f.find('标记文字');field.value='净高 2.500 m';field.fire('change');
 assert.equal(editor.getState().payload.marks[1].text,'净高 2.500 m');assert.equal(editor.getState().payload.marks[1].id,text.id);editor.dispose();
});

test('closing a private editor clears account A form fields and account B starts a new text mark from the public default',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}}),image=new Blob(['PNG'],{type:'image/png'});
 try{
  const first=payload();first.description='A的私有说明';first.marks.push({id:'private-text-A',type:'text',color:'#112233',position:[.2,.3],text:'A的私有标记文字',fontSize:.03});
  editor.open({image,payload:first,name:'A的私有名称',record:{id:'annotation-A'}});
  f.find('已有标记').fire('click',{target:f.find('选择标记 2')});assert.equal(f.find('标记文字').value,'A的私有标记文字');
  editor.close();assert.equal(f.find('批注名称').value,'');assert.equal(f.find('批注说明').value,'');assert.equal(f.find('标记文字').value,'文字标注');
  assert.equal(f.all().some(node=>typeof node.value==='string'&&node.value.includes('A的私有')),false);
  const second=payload();second.description='';second.marks=[];editor.open({image,payload:second,name:'B新建批注'});
  assert.equal(f.find('批注名称').value,'B新建批注');assert.equal(f.find('批注说明').value,'');f.find('添加文字').fire('click');
  const canvas=f.find('截图标记画布');canvas.fire('pointerdown',{clientX:80,clientY:60});canvas.fire('pointerup',{clientX:80,clientY:60});
  assert.equal(editor.getState().payload.marks[0].text,'文字标注');assert.equal(JSON.stringify(editor.getState()).includes('A的私有'),false);
 }finally{editor.dispose();}
});

test('editor exposes reversible clear, delete-selected and prose undo commands',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}});
 editor.open({image:new Blob(['PNG'],{type:'image/png'}),payload:payload(),name:'编辑'});
 const undo=f.find('撤销修改'),remove=f.find('删除选中标记'),clear=f.find('清空标记');assert(undo&&remove&&clear);assert.equal(undo.disabled,true);assert.equal(remove.disabled,true);
 f.find('已有标记').fire('click',{target:f.find('选择标记 1')});remove.fire('click');assert.equal(editor.getState().payload.marks.length,0);
 undo.fire('click');assert.equal(editor.getState().payload.marks.length,1);clear.fire('click');assert.equal(editor.getState().payload.marks.length,0);undo.fire('click');
 const description=f.find('批注说明');description.value='新说明';description.fire('change');assert.equal(editor.getState().payload.description,'新说明');undo.fire('click');
 assert.equal(editor.getState().payload.description,'原说明');assert.equal(description.value,'原说明');editor.dispose();
});

test('moving a vector mark clamps its full geometry to the screenshot and preserves its identity',()=>{
 assert.equal(typeof api.translateAnnotationMark,'function');
 const original=payload().marks[0],moved=api.translateAnnotationMark(original,[1,-1]);
 assert.equal(moved.id,original.id);assert.deepEqual(moved.center,[.9,.1]);assert.deepEqual(original.center,[.5,.5]);
 const arrow={id:'a',type:'arrow',color:'#001122',strokeWidth:.003,start:[.2,.2],end:[.4,.8]};
 const next=api.translateAnnotationMark(arrow,[.1,.1]);assert.deepEqual(next.start,[.30000000000000004,.30000000000000004]);assert.deepEqual(next.end,[.5,.9]);
 assert.throws(()=>api.translateAnnotationMark(original,[NaN,0]));
});

test('existing SVG marks move by touch without repeated layout reads and cancelled drags keep the original geometry',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}});
 editor.open({image:new Blob(['PNG'],{type:'image/png'}),payload:payload(),name:'移动'});
 const canvas=f.find('截图标记画布'),rect=canvas.getBoundingClientRect.bind(canvas);let reads=0;canvas.getBoundingClientRect=()=>{reads++;return rect();};
 let target=f.all().find(el=>el.getAttribute('data-mark-id')==='mark-original');
 canvas.fire('pointerdown',{target,clientX:200,clientY:150,pointerType:'touch'});canvas.fire('pointermove',{clientX:240,clientY:180,pointerType:'touch'});canvas.fire('pointerup',{clientX:240,clientY:180,pointerType:'touch'});
 assert.deepEqual(editor.getState().payload.marks[0].center,[.6,.6]);assert.equal(reads,1);assert.equal(editor.getState().payload.marks[0].id,'mark-original');
 target=f.all().find(el=>el.getAttribute('data-mark-id')==='mark-original');canvas.fire('pointerdown',{target,clientX:240,clientY:180});canvas.fire('pointermove',{clientX:300,clientY:200});canvas.fire('pointercancel');
 assert.deepEqual(editor.getState().payload.marks[0].center,[.6,.6]);assert.equal(canvas.captured.size,0);editor.dispose();
});

test('a late failed save from a closed editor cannot overwrite a newly opened draft',async()=>{
 const f=dom(),image=new Blob(['PNG'],{type:'image/png'});let rejectSave;
 const editor=api.createViewerAnnotationEditor({...f,onSave:()=>new Promise((_resolve,reject)=>rejectSave=reject)});
 editor.open({image,payload:payload(),name:'旧批注'});f.find('保存批注').fire('click');assert.equal(editor.getState().busy,true);
 editor.close();editor.open({image,payload:payload(),name:'新批注'});rejectSave(new Error('旧保存失败'));await flush();
 assert.equal(editor.getState().name,'新批注');assert.equal(editor.getState().error,'');assert.equal(editor.getState().busy,false);editor.dispose();
});

test('the original screenshot and normalized SVG share one undistorted fitted image rectangle',()=>{
 const f=dom(),editor=api.createViewerAnnotationEditor({...f,onSave:async()=>{}});
 editor.open({image:new Blob(['PNG'],{type:'image/png'}),payload:payload(),name:'比例'});
 const image=f.all().find(el=>el.tagName==='IMG');image.naturalWidth=2000;image.naturalHeight=1000;image.fire('load');
 assert.equal(image.parentNode.style.width,'400px');assert.equal(image.parentNode.style.height,'200px');
 assert.equal(f.find('截图标记画布').getAttribute('viewBox'),'0 0 2000 1000');editor.dispose();
});
