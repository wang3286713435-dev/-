import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';

const source=readFileSync(new URL('../src/main.js',import.meta.url),'utf8');
const menu=source.slice(source.indexOf('async function syncSelectionMenu()'),source.indexOf('function syncToolOverlay()'));
const notification=source.slice(source.indexOf('onDetailsChange({open,mobile})'),source.indexOf('onOpenPanel()',source.indexOf('onDetailsChange({open,mobile})'))).trim().replace(/,$/,'');

test('closing roaming or mobile details fences an older asynchronous menu anchor read',async()=>{
 for(const mobile of [true,false]){
  const shown=[];let resolveBounds,closed=0;
  const pending=new Promise(resolve=>{resolveBounds=resolve;});
  const context=vm.createContext({selectionAnchorGeneration:0,selectedComponent:{stableId:'source:pipe'},model:{},viewerDisposed:false,
   root:{dataset:{}},roamControls:{isActive:()=>true},currentToolTarget:()=>({key:'source:pipe'}),readToolBounds:()=>pending,
   toolAnchors:new Map(),anchorFor:()=>[0,0,0],componentPanels:{refreshLayout(){}},renderLoop:{request(){}},emitViewerState(){},
   toolOverlay:{setSelection:value=>shown.push(value),closeMenu:()=>closed++}});
  vm.runInContext(menu+'\nthis.readMenu=syncSelectionMenu;this.notify=({'+notification+'}).onDetailsChange;',context);
  const work=context.readMenu();context.notify({open:false,mobile});resolveBounds({min:[0,0,0],max:[1,1,1]});await work;
  assert.equal(closed,1);assert.equal(shown.length,0,'a delayed bounds result must not leave a popup after the sheet closed');
 }
});
