import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {createOwnedTriggerMysqlFixture} from './owned-trigger-mysql-fixture.mjs';
import {executeReviewedDirectoryDelete,preparedReceiptDigest} from './trigger-effects.mjs';
const enabled=process.env.OWNED_V82_MYSQL_TEST==='1';
const records=[];
const evidence=process.env.OWNED_V82_EVIDENCE;
if(enabled&&(!evidence||!evidence.startsWith('/Users/vc/.zhuoyu-delivery/acceptance/')))throw new Error('OWNED_EVIDENCE_PATH_REQUIRED');
async function owned(options,run){
  const fixture=await createOwnedTriggerMysqlFixture(options);const record={schema:fixture.schema,identity:fixture.identity,sourceHashes:fixture.sourceHashes};records.push(record);
  try{await run(fixture,record);record.pass=true;}catch(e){record.pass=false;record.errorCode=e.message;throw e;}
  finally{if(evidence){fs.mkdirSync(evidence,{recursive:true,mode:0o700});fs.writeFileSync(evidence+'/v82-sql-receipt.json',JSON.stringify({records},null,2)+'\n',{mode:0o600});}
    record.cleanup=await fixture.close();assert.equal(record.cleanup.dropped,true);assert.deepEqual(record.cleanup.otherConnections,[]);
    if(evidence){fs.mkdirSync(evidence,{recursive:true,mode:0o700});fs.writeFileSync(evidence+'/v82-sql-receipt.json',JSON.stringify({scope:'OWNED_V82_PROFILE_NOT_FULL_SCHEMA',records},null,2)+'\n',{mode:0o600});}}
}
test('real V82 insert, exact cleanup, SQL receipt digest, and competing row lock', {skip:!enabled},async()=>owned({},async(f,r)=>{
  const review=await f.review();
  f.setOptions({afterLock:async()=>{const peer=await f.openPeer();const started=Date.now();
    await assert.rejects(peer.query("UPDATE data_nas_directory_records SET display_name='blocked competitor' WHERE id=1;"),/1205/);
    r.lockWaitMs=Date.now()-started;assert.ok(r.lockWaitMs>=800);await peer.close();}});
  r.receipt=await executeReviewedDirectoryDelete(review,f.port,f.authorization);const actual=await f.readback();
  assert.deepEqual(actual.directoryRows,[]);assert.deepEqual(actual.tombstones,[]);assert.equal(actual.receipts.length,1);
  assert.equal(actual.receipts[0].digest,r.receipt.preparedReceiptDigest);
  assert.equal(preparedReceiptDigest(actual.receipts[0].body),actual.receipts[0].digest);
  assert.equal(actual.receipts[0].body.outcome,'PREPARED');assert.equal(actual.receipts[0].body.observations.length,3);
  assert.equal(r.receipt.outcome,'COMMITTED');r.readback=actual;
}));

test('existing NULL original-id natural-key collision remains unchanged and audited', {skip:!enabled},async()=>owned({existingOriginal:null},async(f,r)=>{
  const review=await f.review();r.receipt=await executeReviewedDirectoryDelete(review,f.port,f.authorization);r.readback=await f.readback();
  assert.equal(r.receipt.retainedPreexisting.length,1);assert.equal(r.receipt.retainedPreexisting[0].original_directory_id,null);
  assert.deepEqual(r.readback.tombstones,review.before.tombstones);assert.deepEqual(r.readback.directoryRows,[]);
  assert.equal(r.receipt.projectResetComplete,false);
}));
test('unknown additional SQL trigger effect rolls back directory, new tombstone and extra write', {skip:!enabled},async()=>owned({unknownTrigger:true},async(f,r)=>{
  const review=await f.review();await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),e=>{
    assert.match(e.message,/UNKNOWN_EFFECT/);assert.equal(e.effectReceipt.outcome,'ROLLED_BACK');r.failedReceipt=e.effectReceipt;return true;});
  r.readback=await f.readback();assert.deepEqual(r.readback.directoryRows,[['1']]);assert.deepEqual(r.readback.effects,[]);
  assert.deepEqual(r.readback.tombstones,[]);assert.deepEqual(r.readback.receipts,[]);
}));
test('receipt insert and business deletion roll back together on failure before COMMIT', {skip:!enabled},async()=>owned({},async(f,r)=>{
  const review=await f.review();f.setOptions({failAfterReceipt:true});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),e=>{
    assert.match(e.message,/FIXTURE_FAILURE_AFTER_SQL_RECEIPT/);assert.equal(e.effectReceipt.outcome,'ROLLED_BACK');r.failedReceipt=e.effectReceipt;return true;});
  r.readback=await f.readback();assert.deepEqual(r.readback.directoryRows,[['1']]);assert.deepEqual(r.readback.tombstones,[]);assert.deepEqual(r.readback.receipts,[]);
}));
test('lost COMMIT acknowledgment is reconciled by actual operationId and stored digest without rewrite', {skip:!enabled},async()=>owned({},async(f,r)=>{
  const review=await f.review();f.setOptions({loseCommitAck:true});
  await assert.rejects(executeReviewedDirectoryDelete(review,f.port,f.authorization),e=>{
    assert.equal(e.effectReceipt.outcome,'OUTCOME_UNKNOWN');r.unknownReceipt=e.effectReceipt;return true;});
  r.readback=await f.readback();assert.deepEqual(r.readback.directoryRows,[]);assert.deepEqual(r.readback.tombstones,[]);assert.equal(r.readback.receipts.length,1);
  const stored=r.readback.receipts[0];assert.equal(stored.body.operationId,r.unknownReceipt.operationId);
  assert.equal(stored.digest,r.unknownReceipt.preparedReceiptDigest);assert.equal(preparedReceiptDigest(stored.body),stored.digest);
}));
test('workspace effect is real but profile blocks it; owned transaction rollback restores exact workspace', {skip:!enabled},async()=>owned({workspace:true},async(f,r)=>{
  await assert.rejects(f.review(),/WORKSPACE_PRESENT/);
  await f.queryOwned('START TRANSACTION;DELETE FROM data_nas_directory_records WHERE id=1;');
  r.observedWorkspace=await f.queryOwned('SELECT directory_projection_state,directory_projection_completed_at,row_version FROM data_project_storage_workspaces;');
  assert.deepEqual(r.observedWorkspace,[['STALE','NULL','1']]);
  await f.queryOwned('ROLLBACK;');
  assert.deepEqual(await f.queryOwned('SELECT directory_projection_state,row_version FROM data_project_storage_workspaces;'),[['READY','0']]);
  assert.deepEqual((await f.readback()).directoryRows,[['1']]);
}));
test('V98 source snapshot cannot be nulled to bypass incoming reference and V97 version trigger remains active', {skip:!enabled},async()=>owned({},async(f,r)=>{
  await f.queryOwned('INSERT INTO data_collaboration_file_task_items(id,project_id,source_directory_id) VALUES(10,7,1);');
  await assert.rejects(f.review(),/INCOMING_REFERENCE/);
  const peer=await f.openPeer();await assert.rejects(peer.query('UPDATE data_collaboration_file_task_items SET source_directory_id=NULL WHERE id=10;'),/1644/);await peer.close();
  assert.deepEqual(await f.queryOwned('SELECT source_directory_id FROM data_collaboration_file_task_items WHERE id=10;'),[['1']]);
  await f.queryOwned("UPDATE data_nas_directory_records SET display_name='owned changed' WHERE id=1;");
  r.version=await f.queryOwned('SELECT row_version FROM data_nas_directory_records WHERE id=1;');assert.deepEqual(r.version,[['1']]);
}));
