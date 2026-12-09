import test from 'node:test';
import assert from 'node:assert/strict';
import { buildGhostOpacityPlan } from '../src/viewer-ghost-isolation.mjs';

test('ghost isolation uses the opaque display default while fading every background material', () => {
  const plan = buildGhostOpacityPlan({ geometryIds: [1,2,3], targetIds: [1],
    sourceOpacityGroups: [{opacity: 1, localIds: [1,2]}, {opacity: .02, localIds: [3]}] });
  assert.deepEqual(plan.groups, [{opacity: .06, localIds: [2,3]}, {opacity: 1, localIds: [1]}]);
});
test('mixed backgrounds fade uniformly and closing restores the user opaque display rather than raw source alpha', () => {
  const source={ geometryIds:[1,2], sourceOpacityGroups:[{opacity:1,localIds:[1]}], skippedMixedIds:[2],
    sourceMinimumOpacityGroups:[{opacity:.01,localIds:[2]}] };
  assert.deepEqual(buildGhostOpacityPlan({...source,targetIds:[1]}).groups,[{opacity:.06,localIds:[2]},{opacity:1,localIds:[1]}]);
  assert.deepEqual(buildGhostOpacityPlan({...source,targetIds:null}).resetIds,[]);
  assert.throws(()=>buildGhostOpacityPlan({...source,targetIds:[3]}),/target/);
});
test('queued ghost updates use the latest target and closing does not change RGB or visibility', async () => {
  const {createGhostIsolationController}=await import('../src/viewer-ghost-isolation.mjs');
  const calls=[];const model={setOpacity:async(ids,a)=>calls.push([ids,a]),resetOpacity:async()=>assert.fail('no mixed materials')};
  const ghost=createGhostIsolationController({getModel:()=>model,geometryIds:[1,2],sourceOpacityGroups:[{opacity:1,localIds:[1,2]}]});
  const p=ghost.setTarget([1]); const q=ghost.setTarget([2]); await Promise.all([p,q]);
  assert.deepEqual(calls,[[[1],.06],[[2],1]]);
  await ghost.setTarget(null); assert.deepEqual(calls.at(-1),[[1,2],1]);
  ghost.dispose(); assert.equal(await ghost.apply(),false);
});
