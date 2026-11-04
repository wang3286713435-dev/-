import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {readReviewedV109Profile,createOwnedV109TriggerFixture} from './owned-v109-trigger-fixture.mjs';
const enabled=process.env.OWNED_V82_MYSQL_TEST==='1'&&process.env.OWNED_V109_SQL_WINDOW==='ROOT_EXCLUSIVE_CONFIRMED';
const profileDirectory=process.env.V109_TRIGGER_PROFILE_DIR;
if(enabled&&!profileDirectory)throw new Error('PRIVATE_PROFILE_EVIDENCE_REQUIRED');
test('fresh sixteen bodies and metadata match the independently reviewed private receipt',{skip:!profileDirectory},()=>{
  const profile=readReviewedV109Profile();assert.equal(profile.rows.length,16);
});
test('default missing private evidence fails explicit profile load; paired tampering cannot pass fixed rows digest',{skip:!profileDirectory},()=>{
  assert.throws(()=>readReviewedV109Profile({directory:null}),/PRIVATE_PROFILE_EVIDENCE_REQUIRED/);
  const temp=fs.mkdtempSync(path.join(os.tmpdir(),'owned-v109-profile-'));
  try{
    const receipt=JSON.parse(fs.readFileSync(path.join(profileDirectory,'trigger-profile-fresh-20261105-0535-receipt.json')));
    const review=JSON.parse(fs.readFileSync(path.join(profileDirectory,'v109-trigger-profile-reviewed-20261105.json')));
    const row=receipt.results.triggers.rows[0];row[7]+='20';
    review.triggers.find(t=>t.name===row[1]).bodySha256=createHash('sha256').update(Buffer.from(row[7],'hex')).digest('hex');
    fs.writeFileSync(path.join(temp,'trigger-profile-fresh-20261105-0535-receipt.json'),JSON.stringify(receipt),{mode:0o600});
    fs.writeFileSync(path.join(temp,'v109-trigger-profile-reviewed-20261105.json'),JSON.stringify(review),{mode:0o600});
    assert.throws(()=>readReviewedV109Profile({directory:temp}),/PROFILE_ROWS_DIGEST_CHANGED/);
  }finally{fs.rmSync(temp,{recursive:true,force:true});}
});
test('owned V109 sixteen-trigger scenarios, exact SET order and workspace-first cleanup', {skip:!enabled},async()=>{
  const f=await createOwnedV109TriggerFixture(),q=sql=>f.queryOwned(sql),checks=[];
  const evidence=process.env.OWNED_V82_EVIDENCE;
  const record={scope:'REDUCED_V109_TRIGGER_SCENARIOS_NOT_195_TABLE_RESTORE',profile:f.profile,schema:f.schema,checks,
    gaps:['Not all combinations of OLD/NEW NULL values and storage modes','Not all formal incoming FK edges','No restore of 195 formal tables','Not a production reset executor']};
  const ws=async(state='READY',mode='LEGACY_HYBRID',deleted=0)=>q(`DELETE FROM data_project_storage_workspaces;
    INSERT INTO data_project_storage_workspaces VALUES(1,7,'owned-namespace',NULL,'${mode}',${deleted},'${state}','2026-01-01',0);`);
  const expectWorkspace=async(label,state,completed,version)=>{const actual=await q("SELECT directory_projection_state,IF(directory_projection_completed_at IS NULL,'NULL','KEPT'),row_version FROM data_project_storage_workspaces;");
    assert.deepEqual(actual,[[state,completed,String(version)]]);checks.push({label,actual});};
  const reject=async(label,sql)=>{const p=await f.openPeer();try{await assert.rejects(p.query(sql),/1644/);checks.push({label,mysqlError:1644});}finally{await p.close();}};
  try{
    // All three event kinds for file/mapping/directory; observe SQL left-to-right SET semantics.
    await ws();await q("INSERT INTO data_file_resources(id,project_id,original_name) VALUES(10,7,'a');");
    await expectWorkspace('file INSERT state-first retains completion','STALE','KEPT',1);
    await ws();await q("UPDATE data_file_resources SET original_name='b' WHERE id=10;");
    await expectWorkspace('file UPDATE completion-first clears completion','STALE','NULL',1);
    await ws();await q('DELETE FROM data_file_resources WHERE id=10;');
    await expectWorkspace('file DELETE state-first retains completion','STALE','KEPT',1);
    await ws();await q("INSERT INTO data_asset_project_path_mappings VALUES(10,7,'owned/a',1,0);");
    await expectWorkspace('mapping INSERT state-first','STALE','KEPT',1);
    await ws();await q("UPDATE data_asset_project_path_mappings SET nas_path='owned/b' WHERE id=10;");
    await expectWorkspace('mapping UPDATE state-first','STALE','KEPT',1);
    await ws();await q('DELETE FROM data_asset_project_path_mappings WHERE id=10;');
    await expectWorkspace('mapping DELETE state-first','STALE','KEPT',1);
    await ws();await q("INSERT INTO data_nas_directory_records(id,project_id,display_name) VALUES(10,7,'a');");
    await expectWorkspace('directory INSERT completion-first','STALE','NULL',1);
    await ws();await q("UPDATE data_nas_directory_records SET display_name='b' WHERE id=10;");
    await expectWorkspace('directory UPDATE completion-first','STALE','NULL',1);
    assert.deepEqual(await q('SELECT row_version FROM data_nas_directory_records WHERE id=10;'),[['1']]);
    await ws();await q('DELETE FROM data_nas_directory_records WHERE id=10;');
    await expectWorkspace('directory DELETE completion-first','STALE','NULL',1);
    // Guard branches: RUNNING stays RUNNING for directory, but becomes STALE for file/mapping.
    await ws('RUNNING');await q("INSERT INTO data_nas_directory_records(id,project_id) VALUES(11,7);");
    await expectWorkspace('directory RUNNING branch','RUNNING','KEPT',1);
    await ws('FALLBACK');await q('INSERT INTO data_file_resources(id,project_id) VALUES(11,7);');
    await expectWorkspace('file FALLBACK branch','FALLBACK','KEPT',1);
    await ws('READY','OBJECT_PRIMARY');await q("UPDATE data_file_resources SET original_name='guarded' WHERE id=11;");
    await expectWorkspace('non-legacy workspace excluded','READY','KEPT',0);
    await ws('READY','LEGACY_HYBRID',1);await q("UPDATE data_nas_directory_records SET display_name='guarded' WHERE id=11;");
    await expectWorkspace('deleted workspace excluded','READY','KEPT',0);
    // Identity/namespace/snapshot update guards and V97 counters stay installed.
    await ws();await reject('namespace immutable',"UPDATE data_project_storage_workspaces SET namespace_key='foreign' WHERE id=1;");
    await q("UPDATE data_project_storage_workspaces SET storage_mode='OBJECT_PRIMARY' WHERE id=1;");
    await expectWorkspace('workspace BEFORE UPDATE dirty sentinel','STALE','NULL',0);
    await q("UPDATE data_nas_directory_records SET directory_identity_digest=REPEAT('b',64) WHERE id=1;");
    await reject('directory identity source immutable',"UPDATE data_nas_directory_records SET legacy_identity_source='LEGACY_PATH' WHERE id=1;");
    await reject('directory digest immutable',"UPDATE data_nas_directory_records SET directory_identity_digest=REPEAT('c',64) WHERE id=1;");
    await reject('directory alias immutable',"UPDATE data_nas_directory_records SET legacy_alias_digest=REPEAT('d',64) WHERE id=1;");
    await q("INSERT INTO data_nas_quarantine_records VALUES(1,0,'QUARANTINED');UPDATE data_nas_quarantine_records SET status='RESTORED' WHERE id=1;");
    assert.deepEqual(await q('SELECT row_version FROM data_nas_quarantine_records WHERE id=1;'),[['1']]);checks.push({label:'V97 quarantine version increment',actual:'1'});
    await q('INSERT INTO data_collaboration_file_task_items(id,project_id,source_directory_id) VALUES(10,7,1);');
    await reject('V98 cannot NULL source snapshot','UPDATE data_collaboration_file_task_items SET source_directory_id=NULL WHERE id=10;');
    await q('DELETE FROM data_collaboration_file_task_items WHERE id=10;');
    // UPDATE retirement/reactivation and DELETE INSERT IGNORE natural-key collision.
    await q("UPDATE data_nas_directory_records SET status='RETIRED' WHERE id=1;");
    assert.deepEqual(await q('SELECT project_id,original_directory_id FROM data_legacy_directory_identity_tombstones;'),[['7','1']]);
    await q("UPDATE data_nas_directory_records SET status='ACTIVE' WHERE id=1;");
    assert.deepEqual(await q('SELECT id FROM data_legacy_directory_identity_tombstones;'),[]);checks.push({label:'alias UPDATE retirement/reactivation',actual:'insert then exact removal'});
    await q("INSERT INTO data_legacy_directory_identity_tombstones(project_id,alias_digest,original_directory_id) VALUES(7,REPEAT('a',64),NULL);");
    const before=await q('SELECT id,project_id,alias_digest,original_directory_id,tombstoned_at,created_at FROM data_legacy_directory_identity_tombstones;');
    await q('DELETE FROM data_nas_directory_records WHERE id=1;');
    assert.deepEqual(await q('SELECT id,project_id,alias_digest,original_directory_id,tombstoned_at,created_at FROM data_legacy_directory_identity_tombstones;'),before);
    checks.push({label:'alias DELETE preserves full existing NULL-original row',before});
    await q("INSERT INTO data_nas_directory_records(id,project_id,legacy_alias_digest) VALUES(20,7,REPEAT('e',64));");
    // Workspace first removes the destination of every file/mapping/directory DELETE projection effect.
    await q("INSERT INTO data_asset_project_path_mappings VALUES(20,7,'owned/final',1,0);");await ws();
    await q('START TRANSACTION;DELETE FROM data_project_storage_workspaces;DELETE FROM data_file_resources;DELETE FROM data_asset_project_path_mappings;DELETE FROM data_nas_directory_records;');
    assert.deepEqual(await q('SELECT id FROM data_project_storage_workspaces;'),[]);
    assert.deepEqual(await q("SELECT project_id,original_directory_id FROM data_legacy_directory_identity_tombstones WHERE alias_digest=REPEAT('e',64);"),[['7','20']]);
    await q('ROLLBACK;');checks.push({label:'workspace-first DELETE with remaining exact new tombstone',transaction:'rolled back'});
    record.pass=true;
  }catch(e){record.pass=false;record.failureCode=e.message;throw e;}
  finally{try{fs.mkdirSync(evidence,{recursive:true,mode:0o700});fs.writeFileSync(evidence+'/v109-profile-receipt.json',JSON.stringify(record,null,2),{mode:0o600});}
    finally{record.cleanup=await f.close();fs.writeFileSync(evidence+'/v109-profile-receipt.json',JSON.stringify(record,null,2),{mode:0o600});}}
});
