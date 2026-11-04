import test from 'node:test';
import assert from 'node:assert/strict';
import {freezeDirectoryDeleteReview, executeReviewedDirectoryDelete} from './trigger-effects.mjs';

test('no authorization means no transaction or mutation', async () => {
  let called=false;
  await assert.rejects(executeReviewedDirectoryDelete({}, {transaction(){called=true;}}), /TRIGGER_EFFECT_EXECUTION_NOT_AUTHORIZED/);
  assert.equal(called,false);
});

const directory={id:'9007199254740993',project_id:'7',parent_id:null,legacy_alias_digest:'a'.repeat(64),row_version:'4',display_name:'目录'};
const input=()=>({schemaDigest:'1'.repeat(64),triggerInventoryDigest:'2'.repeat(64),columnNames:Object.keys(directory),
  before:{directory:{...directory},tombstones:[],children:[],workspaces:[],incomingRefs:[],unexpectedEffects:[]}});
test('review binds full before-image and source pins without granting execution',()=>{
  const source=input(),review=freezeDirectoryDeleteReview(source); source.before.directory.display_name='changed';
  assert.equal(review.before.directory.display_name,'目录');
  assert.equal(review.executionAuthorized,false);
  assert.match(review.reviewDigest,/^[a-f0-9]{64}$/);
  assert.ok(Object.isFrozen(review.before.directory));
  assert.throws(()=>freezeDirectoryDeleteReview({...input(),before:{...input().before,children:[{id:'99'}]}}),/NON_LEAF/);
  assert.throws(()=>freezeDirectoryDeleteReview({...input(),before:{...input().before,workspaces:[{id:'8'}]}}),/WORKSPACE/);
});

import {createOwnedTriggerFixture} from './owned-trigger-fixture.mjs';
test('owned transaction removes only newly inserted exact tombstone and keeps full receipt',async()=>{
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review);
  const receipt=await executeReviewedDirectoryDelete(review,f.port,f.authorization);
  assert.equal(receipt.outcome,'COMMITTED');assert.equal(receipt.productionExecutionAuthorized,false);
  assert.equal(receipt.receiptDurability,'MEMORY_ONLY');
  assert.equal(receipt.before.directory.id,directory.id);assert.equal(receipt.createdTombstones[0].original_directory_id,directory.id);
  assert.deepEqual(receipt.retainedPreexisting,[]);assert.deepEqual(f.state.tombstones,[]);assert.equal(f.state.directory,null);
  assert.equal(f.receipts.length,1);assert.equal(f.receipts[0].outcome,'PREPARED');
});

test('existing natural-key collisions retain complete row including NULL or different original id',async()=>{
  for(const original of [directory.id,null,'19']){
    const seed=input();seed.before.tombstones=[{id:'6',project_id:'7',alias_digest:directory.legacy_alias_digest,original_directory_id:original,
      tombstoned_at:'2020-01-01 00:00:00',created_at:'2019-01-01 00:00:00'}];
    const review=freezeDirectoryDeleteReview(seed),f=createOwnedTriggerFixture(review);
    const receipt=await executeReviewedDirectoryDelete(review,f.port,f.authorization);
    assert.deepEqual(receipt.retainedPreexisting,seed.before.tombstones);
    assert.deepEqual(f.state.tombstones,seed.before.tombstones);assert.equal(f.mutations,1);
    assert.equal(receipt.projectResetComplete,false);assert.deepEqual(receipt.createdTombstones,[]);
  }
});

test('incoming FK, non-leaf, workspace and unknown effects each block without authorizing dependent changes',()=>{
  for(const [field,code] of [['incomingRefs','INCOMING_REFERENCE'],['children','NON_LEAF'],['workspaces','WORKSPACE_PRESENT'],['unexpectedEffects','UNKNOWN_EFFECT']]){
    const seed=input();seed.before[field]=[{table:'dependent',id:'2'}];
    assert.throws(()=>freezeDirectoryDeleteReview(seed),new RegExp(code));
  }
});

test('complete before-image drift fails before directory mutation and acknowledges only simulated rollback',async()=>{
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review,{hook(phase,s){if(phase==='before')s.directory.display_name='changed';}});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),e=>{
    assert.match(e.message,/BEFORE_CHANGED/);assert.equal(e.effectReceipt.outcome,'ROLLED_BACK');return true;
  });assert.equal(f.mutations,0);assert.deepEqual(f.state,review.before);assert.equal(f.receipts.length,0);
});

test('wrong new tombstone identity or missing expected trigger effect rolls back directory deletion',async()=>{
  for(const mutate of [s=>s.tombstones[0].original_directory_id='18',s=>s.tombstones[0].project_id='9',s=>s.tombstones=[]]){
    const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review,{hook(p,s){if(p==='deleted')mutate(s);}});
    await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization));
    assert.deepEqual(f.state,review.before);assert.equal(f.receipts.length,0);
  }
});

test('unknown effects, newly introduced references or workspace changes after delete roll back',async()=>{
  for(const field of ['unexpectedEffects','incomingRefs','children','workspaces']){
    const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review,{hook(p,s){if(p==='deleted')s[field].push({id:'8'});}});
    await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization));assert.deepEqual(f.state,review.before);
  }
});

test('preexisting collision modified in any full-image field is rejected and never removed',async()=>{
  const seed=input();seed.before.tombstones=[{id:'6',project_id:'7',alias_digest:directory.legacy_alias_digest,original_directory_id:null,tombstoned_at:'old',created_at:'old'}];
  const review=freezeDirectoryDeleteReview(seed),f=createOwnedTriggerFixture(review,{hook(p,s){if(p==='deleted')s.tombstones[0].created_at='different';}});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),/EXISTING_TOMBSTONE_CHANGED/);
  assert.deepEqual(f.state,review.before);assert.equal(f.mutations,1);
});

test('COMMIT acknowledgment unknown keeps reconciliation receipt without claiming rollback or retrying',async()=>{
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review,{commitAckUnknown:true});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),e=>{
    assert.equal(e.effectReceipt.outcome,'OUTCOME_UNKNOWN');assert.equal(e.effectReceipt.operationId,f.authorization.operationId);
    assert.equal(e.effectReceipt.createdTombstones.length,1);return true;
  });assert.equal(f.state.directory,null);assert.equal(f.receipts.length,1);assert.equal(f.mutations,2);
});

test('null alias has no new tombstone; unknown tombstone appearing during receipt append rolls back',async()=>{
  const seed=input();seed.before.directory.legacy_alias_digest=null;
  const review=freezeDirectoryDeleteReview(seed),ok=createOwnedTriggerFixture(review);
  const receipt=await executeReviewedDirectoryDelete(review,ok.port,ok.authorization);assert.deepEqual(receipt.createdTombstones,[]);
  const bad=createOwnedTriggerFixture(review,{hook(p,s){if(p==='receipt')s.unexpectedEffects.push({table:'unknown'});}});
  await assert.rejects(executeReviewedDirectoryDelete(review,bad.port,bad.authorization),/UNKNOWN_EFFECT/);assert.deepEqual(bad.state,review.before);
});

test('production, altered review, incomplete row, unsafe numeric ID are blocked',async()=>{
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review);
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,{...f.authorization,scope:'PRODUCTION'}),/NOT_AUTHORIZED/);
  await assert.rejects(executeReviewedDirectoryDelete({...review,reviewDigest:'0'.repeat(64)},f.port,f.authorization),/REVIEW_CHANGED/);
  for(const change of [s=>delete s.before.directory.row_version,s=>s.before.directory.id=9007199254740993,s=>s.before.directory.id='0']){
    const seed=input();change(seed);assert.throws(()=>freezeDirectoryDeleteReview(seed));
  }assert.equal(f.mutations,0);
});

test('schema/trigger pin drift blocks before mutation; missing receipt acknowledgment rolls back',async()=>{
  for(const field of ['schemaDigest','triggerInventoryDigest']){
    const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review),transaction=f.port.transaction;
    f.port.transaction=work=>transaction(tx=>{const old=tx.lockAndObserve;tx.lockAndObserve=async(...args)=>({...await old(...args),[field]:'f'.repeat(64)});return work(tx);});
    await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),/SOURCE_DRIFT/);assert.equal(f.mutations,0);
  }
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review),transaction=f.port.transaction;
  f.port.transaction=work=>transaction(tx=>{tx.appendEffectReceipt=async()=>({stored:false,durability:'MEMORY_ONLY'});return work(tx);});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),/RECEIPT_NOT_STORED/);
  assert.deepEqual(f.state,review.before);
});

test('wrong affected count and post-cleanup mutation force full rollback',async()=>{
  for(const method of ['deleteDirectoryExact','deleteTombstoneExact']){
    const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review),transaction=f.port.transaction;
    f.port.transaction=work=>transaction(tx=>{const old=tx[method];tx[method]=async(...args)=>{await old(...args);return 2;};return work(tx);});
    await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),/DELETE_COUNT/);assert.deepEqual(f.state,review.before);
  }
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review,{hook(p,s){if(p==='cleaned')s.directory={...directory};}});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),/AFTER_MISMATCH/);assert.deepEqual(f.state,review.before);
});

test('stored PREPARED digest is distinct from returned COMMITTED outcome and verified',async()=>{
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review);
  const receipt=await executeReviewedDirectoryDelete(review,f.port,f.authorization);
  assert.match(receipt.preparedReceiptDigest,/^[a-f0-9]{64}$/);
  assert.equal(f.receipts[0].outcome,'PREPARED');assert.equal(f.receipts[0].observations.length,3);
  assert.equal(receipt.observations.length,4);assert.equal(receipt.storedReceiptObservationCount,3);
});

test('incorrect prepared receipt digest acknowledgment rejects and rolls back',async()=>{
  const review=freezeDirectoryDeleteReview(input()),f=createOwnedTriggerFixture(review),transaction=f.port.transaction;
  f.port.transaction=work=>transaction(tx=>{const old=tx.appendEffectReceipt;tx.appendEffectReceipt=async(...args)=>({...await old(...args),preparedReceiptDigest:'0'.repeat(64)});return work(tx);});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),/RECEIPT_NOT_STORED/);
  assert.deepEqual(f.state,review.before);assert.deepEqual(f.receipts,[]);
});
