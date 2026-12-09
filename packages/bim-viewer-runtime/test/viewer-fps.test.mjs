import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerFps} from '../src/viewer-fps.mjs';

function harness(){
 let time=0,tick,removed=false,cleared=false;
 const element={dataset:{},setAttribute(){},textContent:'',remove(){removed=true;}};
 const document={hidden:false,handlers:new Map(),createElement:()=>element,
  addEventListener(type,callback){this.handlers.set(type,callback);},removeEventListener(type){this.handlers.delete(type);}};
 const children=[];const fps=createViewerFps({container:{ownerDocument:document,append:node=>children.push(node)},document,now:()=>time,
  setInterval(callback,delay){assert.equal(delay,500);tick=callback;return 17;},clearInterval(id){assert.equal(id,17);cleared=true;}});
 return {fps,element,document,children,setTime:value=>{time=value;},tick:()=>tick(),removed:()=>removed,cleared:()=>cleared};
}

test('FPS measures completed model draws without creating a rendering loop',()=>{
 const h=harness();assert.equal(h.children.length,1);
 for(const timestamp of [0,50,100,150])h.fps.recordFrame(timestamp);
 h.setTime(150);h.tick();assert.equal(h.fps.getState().fps,20);assert.equal(h.element.textContent,'FPS 20');
 assert.equal(h.fps.getState().sampleCount,4);assert.equal(h.element.dataset.state,'active');
});

test('idle periods do not display a stale frame rate or contaminate the next movement',()=>{
 const h=harness();assert.equal(h.element.textContent,'FPS — · 静止');
 h.fps.recordFrame(0);h.fps.recordFrame(50);h.setTime(50);h.tick();assert.equal(h.element.textContent,'FPS 20');
 h.setTime(1300);h.tick();assert.equal(h.element.textContent,'FPS — · 静止');assert.equal(h.fps.getState().fps,null);
 h.fps.recordFrame(1300);h.fps.recordFrame(1400);h.setTime(1400);h.tick();assert.equal(h.element.textContent,'FPS 10');
});

test('rolling draw samples are bounded and invalid or duplicate timestamps cannot inflate FPS',()=>{
 const h=harness();for(let timestamp=0;timestamp<=300;timestamp++)h.fps.recordFrame(timestamp);
 h.setTime(300);assert.equal(h.fps.getState().sampleCount,240);assert.equal(h.fps.getState().fps,1000);
 assert.equal(h.fps.recordFrame(300),false);assert.equal(h.fps.recordFrame(NaN),false);assert.equal(h.fps.recordFrame(10),false);
 h.fps.recordFrame(1310);h.setTime(1310);assert.equal(h.fps.getState().sampleCount,1,'expired samples leave the rolling window');
});

test('background and final disposal clear samples, timers and event ownership',()=>{
 const h=harness();h.fps.recordFrame(0);h.fps.recordFrame(20);h.setTime(20);h.tick();
 h.document.hidden=true;h.document.handlers.get('visibilitychange')();assert.equal(h.element.textContent,'FPS — · 后台');
 assert.equal(h.fps.recordFrame(30),false);assert.equal(h.fps.getState().sampleCount,0);assert(h.cleared());
 h.document.hidden=false;h.document.handlers.get('visibilitychange')();assert.equal(h.element.textContent,'FPS — · 静止');
 h.fps.recordFrame(100);h.fps.recordFrame(200);h.setTime(200);h.tick();assert.equal(h.element.textContent,'FPS 10');
 h.fps.dispose();const before=h.element.textContent;h.setTime(9000);h.tick();assert.equal(h.element.textContent,before);
 assert(h.removed());assert.equal(h.document.handlers.size,0);assert.equal(h.fps.getState().status,'disposed');assert.equal(h.fps.recordFrame(9000),false);
});

test('a real wall-clock stall lowers displayed FPS instead of preserving a former draw burst',()=>{
 const h=harness();for(const timestamp of [0,50,100,150])h.fps.recordFrame(timestamp);
 h.setTime(150);h.tick();assert.equal(h.element.textContent,'FPS 20');
 h.setTime(500);h.tick();assert.equal(h.element.textContent,'FPS 6');
});

test('the corner readout reports actual metres per second, zero on stop, and clears outside roaming',()=>{
 const h=harness();h.fps.setMovementSpeed(2);h.tick();assert.match(h.element.textContent,/速度 2\.0 m\/s/);
 h.fps.setMovementSpeed(0);assert.match(h.element.textContent,/速度 0\.0 m\/s/);
 h.fps.setMovementSpeed(null);assert(!h.element.textContent.includes('m/s'));assert.throws(()=>h.fps.setMovementSpeed(-1),/speed/);
 assert.equal(h.fps.getState().sampleCount,0,'a speed display must never invent model draws');
});

test('looking around while stationary does not rewrite the corner display every rendered frame',()=>{
 const h=harness();let writes=0,value=h.element.textContent;Object.defineProperty(h.element,'textContent',{get:()=>value,set:next=>{writes++;value=next;}});
 h.fps.setMovementSpeed(0);for(let i=0;i<120;i++)h.fps.setMovementSpeed(0);assert.equal(writes,1);
});
