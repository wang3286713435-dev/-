import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerToolbar } from '../src/viewer-toolbar.mjs';

class Element {
  constructor(tag,document){this.tagName=tag.toUpperCase();this.ownerDocument=document;this.children=[];this.parentNode=null;this.listeners=new Map();this.attributes=new Map();this.hidden=false;this.disabled=false;this.style={setProperty(key,value){this[key]=value;}};}
  append(...children){for(const child of children){child.parentNode=this;this.children.push(child);}}
  contains(node){return node===this||this.children.some(child=>child.contains(node));}
  setAttribute(name,value){this.attributes.set(name,String(value));}
  getAttribute(name){return this.attributes.get(name)??null;}
  addEventListener(type,callback){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(callback);}
  removeEventListener(type,callback){this.listeners.get(type)?.delete(callback);}
  fire(type,values={}){const event={type,target:this,preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.propagationStopped=true;},...values};for(const listener of this.listeners.get(type)??[])listener(event);return event;}
  querySelectorAll(){return this.children.flatMap(child=>[child,...child.querySelectorAll()]).filter(child=>['BUTTON','INPUT','SELECT','TEXTAREA','A'].includes(child.tagName)||child.getAttribute('tabindex')!==null);}
  focus(options){this.ownerDocument.activeElement=this;this.focusOptions=options;}
  getBoundingClientRect(){return this.rect??{left:0,top:0,width:320,height:200,right:320,bottom:200};}
}
function fixture(){
  const document=new Element('document');document.ownerDocument=document;document.defaultView=new Element('window',document);
  const root=new Element('div',document);root.rect={left:0,top:0,width:1280,height:900,right:1280,bottom:900};document.append(root);document.activeElement=root;
  const nodes=new Map(),make=(id,tag='button')=>{const element=new Element(tag,document);element.id=id;nodes.set(id,element);root.append(element);return element;};
  for(const [name,trigger,panel,close]of [['sections','sections-toggle','section-menu','close-sections'],['explode','explode-toggle','explode-panel','close-explode'],['settings','tools-toggle','extra-tools','close-tools']]){
    const button=make(trigger);button.setAttribute('aria-expanded','false');button.setAttribute('aria-pressed','false');button.rect={left:100,top:40,width:44,height:44,right:144,bottom:84};
    const surface=make(panel,'aside');surface.hidden=true;const closeButton=make(close);surface.append(closeButton);make('content-'+name,'input');surface.append(nodes.get('content-'+name));
  }
  make('component-tree-toggle');root.querySelector=selector=>nodes.get(selector.replace(/^#/,''))??null;
  return {document,root,nodes,get:id=>nodes.get(id)};
}

test('opening a global panel first notifies the host, then exposes one panel and its active trigger',()=>{
  const f=fixture(),calls=[];
  const toolbar=createViewerToolbar({...f,onOpen:name=>calls.push([name,f.get('section-menu').hidden])});
  toolbar.open('sections');
  assert.deepEqual(calls,[['sections',true]],'the host can close conflicting UI before this panel is displayed');
  assert.equal(f.get('section-menu').hidden,false);assert.equal(f.get('explode-panel').hidden,true);assert.equal(f.get('extra-tools').hidden,true);
  assert.equal(f.get('sections-toggle').getAttribute('aria-expanded'),'true');assert.equal(f.get('sections-toggle').getAttribute('aria-pressed'),'true');
  assert.equal(f.document.activeElement,f.get('close-sections'));assert.deepEqual(f.get('close-sections').focusOptions,{preventScroll:true});
  toolbar.dispose();
});

test('global panels are exclusive and closing restores the real trigger without duplicate close notifications',()=>{
  const f=fixture(),calls=[],toolbar=createViewerToolbar({...f,onOpen:name=>calls.push('open:'+name),onClose:name=>calls.push('close:'+name)});
  toolbar.open('sections');toolbar.open('explode');
  assert.equal(f.get('section-menu').hidden,true);assert.equal(f.get('sections-toggle').getAttribute('aria-expanded'),'false');
  assert.equal(f.get('explode-panel').hidden,false);assert.deepEqual(calls,['open:sections','close:sections','open:explode']);
  assert.equal(toolbar.closeAll({restoreFocus:true}),true);assert.equal(f.document.activeElement,f.get('explode-toggle'));
  assert.equal(f.get('explode-toggle').getAttribute('aria-pressed'),'false');assert.equal(toolbar.closeAll(),false);
  assert.deepEqual(calls,['open:sections','close:sections','open:explode','close:explode']);toolbar.dispose();
});

test('native trigger and close actions, Escape and outside pointer presses close only the global presentation',()=>{
  const f=fixture(),toolbar=createViewerToolbar(f);
  f.get('sections-toggle').fire('click');assert.equal(f.get('section-menu').hidden,false);
  const inside=f.document.fire('pointerdown',{target:f.get('content-sections')});assert.equal(f.get('section-menu').hidden,false);assert.notEqual(inside.defaultPrevented,true);
  const escape=f.document.fire('keydown',{key:'Escape',target:f.get('content-sections')});
  assert.equal(f.get('section-menu').hidden,true);assert.equal(f.document.activeElement,f.get('sections-toggle'));assert.equal(escape.defaultPrevented,true);
  f.get('explode-toggle').fire('click');f.get('close-explode').fire('click');assert.equal(f.get('explode-panel').hidden,true);assert.equal(f.document.activeElement,f.get('explode-toggle'));
  f.get('tools-toggle').fire('click');assert.equal(f.get('extra-tools').hidden,false);
  const outside=f.document.fire('pointerdown',{target:f.root});assert.equal(f.get('extra-tools').hidden,true);assert.notEqual(outside.defaultPrevented,true);
  f.get('tools-toggle').fire('click');f.get('tools-toggle').fire('click');assert.equal(f.get('extra-tools').hidden,true);toolbar.dispose();
});

test('a late federation panel joins the same exclusive toolbar and can release its listeners',()=>{
 const f=fixture(),toolbar=createViewerToolbar(f);
 const trigger=new Element('button',f.document),panel=new Element('aside',f.document),close=new Element('button',f.document);panel.append(close);f.root.append(trigger,panel);
 const unregister=toolbar.registerPanel({name:'federation',trigger,panel,close});
 trigger.fire('click');assert.equal(panel.hidden,false);assert.equal(trigger.getAttribute('aria-expanded'),'true');
 f.get('sections-toggle').fire('click');assert.equal(panel.hidden,true);
 trigger.fire('click');unregister();assert.equal(panel.hidden,true);trigger.fire('click');assert.equal(panel.hidden,true);
 assert.throws(()=>toolbar.open('federation'),/Unknown/);toolbar.dispose();
});
