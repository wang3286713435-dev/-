import test from 'node:test';
import assert from 'node:assert/strict';

test('validity uses server time, rounds remaining minutes up and formats days/hours/minutes down to zero at expiry',async()=>{
 const {presentAccessValidity}=await import('../src/viewer-access-validity.mjs');
 const metadata={expiresAtUnix:1125,serverNowUnix:1000};
 assert.deepEqual(presentAccessValidity(metadata,0),{minutes:3,days:0,hours:0,remainingMinutes:3,expired:false,text:'凭据剩余有效期：0天0小时3分钟',nextDelayMs:5000});
 assert.equal(presentAccessValidity(metadata,5000).minutes,2);assert.equal(presentAccessValidity(metadata,124999).minutes,1);
 assert.deepEqual(presentAccessValidity(metadata,125000),{minutes:0,days:0,hours:0,remainingMinutes:0,expired:true,text:'凭据已过期（0天0小时0分钟）',nextDelayMs:null});
 assert.equal(presentAccessValidity({expiresAtUnix:1000+86400,serverNowUnix:1000},0).text,'凭据剩余有效期：1天0小时0分钟');
 assert.equal(presentAccessValidity({expiresAtUnix:1000+3900,serverNowUnix:1000},0).text,'凭据剩余有效期：0天1小时5分钟');
 assert.equal(presentAccessValidity({expiresAtUnix:1000+14*86400-3660,serverNowUnix:1000},0).text,'凭据剩余有效期：13天22小时59分钟');
 assert.equal(presentAccessValidity(null,0),null);assert.equal(presentAccessValidity({expiresAtUnix:'1125',serverNowUnix:1000},0),null);
});

test('countdown is server-calibrated, catches up on foreground and removes timers/listeners on disposal',async()=>{
 const {createAccessValidityController}=await import('../src/viewer-access-validity.mjs');
 assert.equal(typeof createAccessValidityController,'function');
 let clock=999999000000,id=0;const timers=new Map(),listeners=new Map(),element={hidden:true,textContent:''};
 const document={visibilityState:'visible',addEventListener:(name,fn)=>listeners.set(name,fn),removeEventListener:(name,fn)=>{assert.equal(listeners.get(name),fn);listeners.delete(name);}};
 const controller=createAccessValidityController({element,metadata:{expiresAtUnix:1125,serverNowUnix:1000},document,
  now:()=>clock,setTimer:(fn,ms)=>{timers.set(++id,{fn,ms});return id;},clearTimer:key=>timers.delete(key)});
 assert.equal(element.textContent,'凭据剩余有效期：0天0小时3分钟');assert.equal(element.hidden,false);assert.equal([...timers.values()][0].ms,5000);
 clock+=65000;listeners.get('visibilitychange')();assert.equal(element.textContent,'凭据剩余有效期：0天0小时1分钟');assert.equal(timers.size,1);
 controller.dispose();assert.equal(timers.size,0);assert.equal(listeners.size,0);controller.dispose();
});

test('only non-secret deadline metadata is read and the shared settings expose one optional timer line',async()=>{
 const {readAccessValidityMetadata}=await import('../src/viewer-access-validity.mjs');
 assert.equal(typeof readAccessValidityMetadata,'function');
 const keys=[],values={'zhuoyu-viewer-access-expires-at':'2000','zhuoyu-viewer-server-now':'1000'};
 const document={querySelector:selector=>{const key=selector.match(/name="([^"]+)"/)[1];keys.push(key);return values[key]?{content:values[key]}:null;}};
 assert.deepEqual(readAccessValidityMetadata(document),{expiresAtUnix:2000,serverNowUnix:1000});assert.equal(keys.length,2);
 delete values['zhuoyu-viewer-server-now'];assert.equal(readAccessValidityMetadata(document),null);
 const {renderViewerShell}=await import('../src/viewer-shell.mjs');const root={innerHTML:'',querySelector:()=>({})};renderViewerShell(root);
 assert.match(root.innerHTML,/<p id="viewer-access-validity"[^>]*role="timer"[^>]*hidden/);
});
