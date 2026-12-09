import test from 'node:test';
import assert from 'node:assert/strict';
import * as refreshModule from '../src/viewer-fragments-refresh.mjs';

test('a burst of camera changes retains one in-flight refresh and one latest-view refresh',async()=>{
  let release,calls=0,view=0;const views=[],gate=new Promise(resolve=>{release=resolve;});
  const refresh=refreshModule.createViewerFragmentsRefresh({fragments:{settings:{maxUpdateRate:100},async update(){calls++;views.push(view);await gate;}}});
  const first=refresh.update();await Promise.resolve();
  const burst=Array.from({length:200},(_,index)=>{view=index+1;return refresh.update();});release();
  await Promise.all([first,...burst]);assert.equal(calls,2,'stale camera views must not queue hundreds of worker updates');
  assert.deepEqual(views,[0,200],'the trailing operation reads the latest camera rather than the first skipped view');
});

test('force opens a bounded public zero-throttle window and restores the original SDK rate', async () => {
  assert.equal(typeof refreshModule.createViewerFragmentsRefresh, 'function');
  const calls = [];
  const fragments = { settings: { maxUpdateRate: 100 }, async update(force) {
    calls.push({ force, rate: this.settings.maxUpdateRate });
    if (this.settings.maxUpdateRate > 0) return; // SDK returns early inside its 100ms window.
    calls.push('settled');
  } };
  const refresh = refreshModule.createViewerFragmentsRefresh({ fragments });
  assert.equal(await refresh.force(), true);
  assert.deepEqual(calls, [{ force: true, rate: 0 }, 'settled']);
  assert.equal(fragments.settings.maxUpdateRate, 100);
  fragments.settings.maxUpdateRate = 75;
  await refresh.force();
  assert.equal(fragments.settings.maxUpdateRate, 75);
});

test('multiple force calls serialize and ordinary control updates cannot enter an active force window', async () => {
  const calls = [];
  const finishes = [];
  const fragments = { settings: { maxUpdateRate: 100 }, update(force) {
    calls.push({ force, rate: this.settings.maxUpdateRate });
    return force ? new Promise((resolve) => finishes.push(resolve)) : Promise.resolve();
  } };
  const refresh = refreshModule.createViewerFragmentsRefresh({ fragments });
  const first = refresh.force();
  const second = refresh.force();
  await Promise.resolve();
  assert.equal(calls.length, 1);
  assert.equal(await refresh.update(), false);
  assert.equal(calls.length, 1);
  finishes.shift()();
  assert.equal(await first, true);
  await Promise.resolve();
  assert.equal(calls.length, 2);
  assert.equal(fragments.settings.maxUpdateRate, 0);
  finishes.shift()();
  assert.equal(await second, true);
  assert.equal(fragments.settings.maxUpdateRate, 100);
  assert.equal(await refresh.update(), true);
  assert.deepEqual(calls, [{ force: true, rate: 0 }, { force: true, rate: 0 }, { force: undefined, rate: 100 }]);
});

test('dispose cancels queued and future updates without entering the SDK or changing its settings', async () => {
  let calls = 0;
  const fragments = { settings: { maxUpdateRate: 100 }, async update() { calls += 1; } };
  const refresh = refreshModule.createViewerFragmentsRefresh({ fragments });
  const queued = refresh.force();
  refresh.dispose();
  assert.equal(await queued, false);
  assert.equal(await refresh.force(), false);
  assert.equal(await refresh.update(), false);
  assert.equal(calls, 0);
  assert.equal(fragments.settings.maxUpdateRate, 100);
  refresh.dispose();
});

test('an in-flight SDK failure still restores its setting after dispose while queued force calls are cancelled', async () => {
  let rejectActive;
  let calls = 0;
  const fragments = { settings: { maxUpdateRate: 100 }, update() {
    calls += 1;
    return new Promise((_resolve, reject) => { rejectActive = reject; });
  } };
  const refresh = refreshModule.createViewerFragmentsRefresh({ fragments });
  const active = refresh.force();
  const queued = refresh.force();
  await Promise.resolve();
  assert.equal(fragments.settings.maxUpdateRate, 0);
  refresh.dispose();
  const rejected = assert.rejects(active, /synthetic-sdk-error/);
  rejectActive(new Error('synthetic-sdk-error'));
  await rejected;
  assert.equal(await queued, false);
  assert.equal(fragments.settings.maxUpdateRate, 100);
  assert.equal(calls, 1);
});

test('a settled view owns the FIFO until every captured source has finished', async () => {
  const calls = [], first = {isBusy:false}, second = {isBusy:true};
  const fragments = {models:{list:new Map([['S',first],['A',second]])},settings:{maxUpdateRate:100}, async update(force) {
    calls.push([force,this.settings.maxUpdateRate]);
  }};
  const refresh = refreshModule.createViewerFragmentsRefresh({fragments});
  try {
    const settled = refresh.forceSettled();
    const following = refresh.force();
    assert.equal(await refresh.update(),false);
    await new Promise(resolve=>setImmediate(resolve));
    assert.deepEqual(calls,[[false,0]]);
    second.isBusy=false;
    assert.equal(await settled,true);
    assert.equal(await following,true);
    assert.deepEqual(calls,[[false,0],[true,0]]);
    assert.equal(fragments.settings.maxUpdateRate,100);
  } finally {
    refresh.dispose();
  }
});

test('settlement timeout refuses the call but does not release an unresolved SDK submission', async () => {
  const calls = [];
  const sdk = Promise.withResolvers();
  const fragments = {models:{list:new Map([['S',{isBusy:false}]])},settings:{maxUpdateRate:100}, update(force) {
    calls.push(force);
    return force ? Promise.resolve() : sdk.promise;
  }};
  const refresh = refreshModule.createViewerFragmentsRefresh({fragments});
  try {
    const settled = refresh.forceSettled({timeoutMs:25});
    const next = refresh.force();
    await assert.rejects(settled,/模型画面仍在更新/);
    assert.deepEqual(calls,[false]);
    sdk.resolve();
    assert.equal(await next,true);
    assert.deepEqual(calls,[false,true]);
    assert.equal(fragments.settings.maxUpdateRate,100);
  } finally {
    sdk.resolve();
    refresh.dispose();
  }
});

test('disposing during source settlement returns false and cancels queued SDK work', async () => {
  const source = {isBusy:true}, calls = [];
  const fragments = {models:{list:new Map([['S',source]])},settings:{maxUpdateRate:100}, async update(force) {
    calls.push(force);
  }};
  const refresh = refreshModule.createViewerFragmentsRefresh({fragments});
  const settling = refresh.forceSettled();
  const queued = refresh.force();
  await new Promise(resolve=>setImmediate(resolve));
  refresh.dispose();
  assert.equal(await settling,false);
  assert.equal(await queued,false);
  assert.deepEqual(calls,[false]);
  assert.equal(fragments.settings.maxUpdateRate,100);
});

test('a missing native finish can retry the same ordinary refresh once before starting a later force',async()=>{
 const source={isBusy:true},calls=[];
 const fragments={settings:{maxUpdateRate:100},models:{list:new Map([['source',source]])},async update(force){
  calls.push(force);if(calls.length===2)source.isBusy=false;
 }};
 const refresh=refreshModule.createViewerFragmentsRefresh({fragments});
 const stable=refresh.forceSettled(),later=refresh.force();
 assert.equal(await stable,true);assert.equal(await later,true);
 assert.deepEqual(calls,[false,false,true]);
});
