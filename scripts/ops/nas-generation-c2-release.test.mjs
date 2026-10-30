import assert from 'node:assert/strict';
import test from 'node:test';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {EventEmitter} from 'node:events';
import {PassThrough} from 'node:stream';
import {assertApproval,drained,assertKnownCommand,assertApplicationRollback,streamHash} from './nas-generation-c2-release.mjs';
import * as operations from './nas-generation-c2-release.mjs';

test('C2 application operations reject absent, C1 or oversized authorization',()=>{
  const approved={batch:'NAS_GENERATION_C2_20261031',humanApproved:true,humanSource:'trusted-human-reply',
    jarSha256:'68f3e8227492385e38981587b43d50136c2d766c8fde67208597b8f4b98c7913',
    projectId:512,fileIds:[103588,103589,103590],flyway:109,nasReadLimitBytes:2147483648,minioReadLimitBytes:3221225472,publicRangeLimitBytes:3145728,cosBytes:0};
  assert.doesNotThrow(()=>assertApproval(approved));
  for(const value of [undefined,{...approved,batch:'C1'},{...approved,humanApproved:false},
    {...approved,fileIds:[103588,103589,103590,1]},{...approved,nasReadLimitBytes:99999999999}])
    assert.throws(()=>assertApproval(value));
});

test('old PID, listener and health must all disappear before bootstrap',()=>{
  assert.equal(drained(false,[],false),true);
  assert.equal(drained(true,[],false),false);
  assert.equal(drained(false,[123],false),false);
  assert.equal(drained(false,[],true),false);
});

test('unknown or prefix-matching JARs cannot be killed or accepted',()=>{
  assert.doesNotThrow(()=>assertKnownCommand('java -jar /safe/c2.jar --config=x','/safe/c2.jar'));
  assert.throws(()=>assertKnownCommand('java -jar /safe/c2.jar.old','/safe/c2.jar'));
  assert.throws(()=>assertKnownCommand('java --text=/safe/c2.jar','/safe/c2.jar'));
});

test('application rollback preserves successful content changes and rejects BIM drift',()=>{
  const before={bimCounts:'4/11/4/4/0',historySha256:'same',domain:'old'};
  assert.doesNotThrow(()=>assertApplicationRollback({...before,domain:'new-successful-C3'},before));
  assert.throws(()=>assertApplicationRollback({...before,bimCounts:'5/11/4/4/0'},before));
  assert.throws(()=>assertApplicationRollback({...before,historySha256:'different'},before));
});

test('database backup hashes are streamed without whole-file reads',async()=>{
  const directory=fs.mkdtempSync(path.join(os.tmpdir(),'c2-release-hash-'));
  const file=path.join(directory,'fixture');fs.writeFileSync(file,'abc');
  const original=fs.readFileSync;fs.readFileSync=()=>{throw new Error('whole-file backup read forbidden');};
  try{assert.equal(await streamHash(file),'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');}
  finally{fs.readFileSync=original;fs.rmSync(directory,{recursive:true});}
});

test('node, policy and gateway fingerprints cannot drift during rollback',()=>{
  const before={bimCounts:'4/11/4/4/0',historySha256:'same',nodeState:'PAUSED',bimControlSha256:'control',auxiliarySha256:'gateway'};
  for(const key of ['nodeState','bimControlSha256','auxiliarySha256'])
    assert.throws(()=>assertApplicationRollback({...before,[key]:'changed'},before));
});

test('real rollback CLI exits before manifest or process access without approval',()=>{
  const directory=fs.mkdtempSync(path.join(os.tmpdir(),'c2-release-cli-'));
  fs.mkdirSync(path.join(directory,'scripts'));
  const script=path.join(directory,'scripts','release.mjs');
  fs.copyFileSync(fileURLToPath(new URL('./nas-generation-c2-release.mjs',import.meta.url)),script);
  try{
    const result=spawnSync(process.execPath,[script,'rollback'],{encoding:'utf8'});
    assert.equal(result.status,1);assert.match(result.stderr,/Exact human C2 approval is required/);
    assert.doesNotMatch(result.stderr,/preparation-manifest|launchctl/);
  }finally{fs.rmSync(directory,{recursive:true});}
});

test('public range approval cannot omit or exceed its three MiB budget',()=>{
  const approved={batch:'NAS_GENERATION_C2_20261031',humanApproved:true,humanSource:'trusted-human-reply',
    jarSha256:'68f3e8227492385e38981587b43d50136c2d766c8fde67208597b8f4b98c7913',
    projectId:512,fileIds:[103588,103589,103590],flyway:109,nasReadLimitBytes:2147483648,minioReadLimitBytes:3221225472,cosBytes:0};
  assert.throws(()=>assertApproval(approved));
  assert.throws(()=>assertApproval({...approved,publicRangeLimitBytes:3145729}));
});

test('a patrol admitted during the backup hash prevents every process side effect',async()=>{
  const calls=[];
  let scans='';
  const idle={scans:'',queue:'',pausedAutopilotJobs:0,cohortMigrations:0,autopilot:'PAUSED'};
  const dependencies={
    validateBackup:async()=>{calls.push('hash');scans='new-patrol';},
    acquireBarrier:async()=>{
      calls.push('lock');
      return{assertHeld:async()=>calls.push('challenge'),close:async()=>calls.push('unlock')};
    },
    windowState:async()=>({...idle,scans}),
    verifyPrevious:async()=>{},
    recordStage:async stage=>calls.push(stage),
    stopPrevious:async()=>calls.push('stop-old'),
    startCandidate:async()=>calls.push('start-new'),
    verifyCandidate:async()=>calls.push('post'),
    rollback:async()=>calls.push('rollback'),
  };
  await assert.rejects(()=>operations.runReleaseSequence(dependencies),/Wait for NAS scan/);
  assert.deepEqual(calls,['hash','lock','challenge','unlock']);
});

test('rollback requires a matching side-effect stage and refuses active work under the barrier',async()=>{
  const calls=[];
  const candidate={jarSha256:'c2',label:'candidate'};
  const previous={jarSha256:'a',label:'previous'};
  const now=1000000;
  const receipt={stage:'CANDIDATE_VERIFIED',candidate,previous,
    runId:'00000000-0000-4000-8000-000000000001',openedAt:now-1000,expiresAt:now-1000+1800000};
  const dependencies={
    candidate,previous,now:()=>now,
    acquireBarrier:async()=>{calls.push('lock');return{
      assertHeld:async()=>calls.push('challenge'),close:async()=>calls.push('unlock'),
    };},
    windowState:async()=>({scans:'',queue:'active-job',pausedAutopilotJobs:0,cohortMigrations:0,autopilot:'PAUSED'}),
    rollback:async()=>calls.push('stop-and-restore'),
    recordStage:async stage=>calls.push(stage),
  };
  await assert.rejects(()=>operations.runRollbackSequence(dependencies,{...receipt,stage:'BACKUP_CHECKED'}),/No matching cutover stage/);
  assert.deepEqual(calls,[]);
  await assert.rejects(()=>operations.runRollbackSequence(dependencies,{...receipt,candidate:{...candidate,jarSha256:'foreign'}}),/Rollback candidate differs/);
  assert.deepEqual(calls,[]);
  await assert.rejects(()=>operations.runRollbackSequence(dependencies,receipt),/Active objectification/);
  assert.deepEqual(calls,['lock','challenge','unlock']);
});

test('a lost admission barrier after old stop cannot start a JVM or blindly roll back',async()=>{
  const calls=[];let held=true;
  const dependencies={
    validateBackup:async()=>{},
    acquireBarrier:async()=>({
      assertHeld:async()=>assert(held,'Admission barrier lost'),
      close:async()=>calls.push('close'),
    }),
    windowState:async()=>({scans:'',queue:'',pausedAutopilotJobs:0,cohortMigrations:0,autopilot:'PAUSED'}),
    verifyPrevious:async()=>{},
    recordStage:async stage=>calls.push(stage),
    stopPrevious:async()=>{calls.push('stop-old');held=false;},
    startCandidate:async()=>calls.push('start-new'),
    verifyCandidate:async()=>calls.push('post'),
    rollback:async()=>calls.push('rollback'),
  };
  await assert.rejects(()=>operations.runReleaseSequence(dependencies),/Admission barrier lost/);
  assert.deepEqual(calls,['OLD_STOP_REQUESTED','stop-old','CANDIDATE_START_REQUESTED','close']);
});

function fakeMysqlTransport() {
  let locked=false;
  const statements=[];
  const child=new EventEmitter();
  child.stdin=new PassThrough();child.stdout=new PassThrough();child.stderr=new PassThrough();
  child.kill=()=>{locked=false;child.emit('exit',1,null);};
  child.stdin.on('data',bytes=>{
    const sql=bytes.toString();statements.push(sql);
    if(sql.includes('LOCK TABLES delivery_platform.'))locked=true;
    if(sql.includes('UNLOCK TABLES'))locked=false;
    const marker=sql.match(/SELECT '([^']+)'/)[1];
    queueMicrotask(()=>child.stdout.write(marker+'\t42\n'));
  });
  child.stdin.on('finish',()=>queueMicrotask(()=>child.emit('exit',0,null)));
  return{child,statements,isLocked:()=>locked,
    verifyOwnership:async()=>locked,
    admit:()=>{assert(!locked,'Task admission is locked');},
    spawnProcess:(bin,args)=>{
      assert.equal(bin,'docker');
      assert(args.at(-1).includes('--skip-reconnect'));
      assert(args.at(-1).includes('--unbuffered'));
      return child;
    }};
}

test('the admission barrier owns one non-reconnecting session until verified unlock',async()=>{
  const fixture=fakeMysqlTransport();
  const barrier=await operations.acquireAdmissionBarrier({spawnProcess:fixture.spawnProcess,verifyOwnership:fixture.verifyOwnership,keepAliveMs:60000,timeoutMs:1000});
  assert.equal(fixture.isLocked(),true);
  assert.equal(barrier.connectionId,42);
  assert.throws(()=>fixture.admit(),/Task admission is locked/);
  await barrier.assertHeld();
  assert.match(fixture.statements[0],/data_asset_scan_tasks READ/);
  assert.match(fixture.statements[0],/data_objectification_jobs READ/);
  assert.match(fixture.statements[0],/data_object_migration_tasks READ/);
  await barrier.close();
  assert.equal(fixture.isLocked(),false);
  assert.doesNotThrow(()=>fixture.admit());
  assert(fixture.statements.every(sql=>!(/\b(?:UPDATE|DELETE|INSERT|KILL)\b/.test(sql))));
  await assert.rejects(()=>barrier.assertHeld(),/not held/);
});

test('old grants cannot authorize the new task-admission maintenance barrier',()=>{
  assert.throws(()=>operations.assertCutoverApproval({}),/Explicit task-admission barrier approval/);
  assert.doesNotThrow(()=>operations.assertCutoverApproval({
    admissionControl:'TASK_TABLE_READ_LOCK_V1',
    processActions:'C2_RELEASE_AND_APPLICATION_ROLLBACK',
  }));
});

test('cutover and post-failure application rollback remain inside the same admission barrier',async()=>{
  const fixture=fakeMysqlTransport();const calls=[];
  const dependencies={
    validateBackup:async()=>calls.push('hash'),
    acquireBarrier:()=>operations.acquireAdmissionBarrier({spawnProcess:fixture.spawnProcess,verifyOwnership:fixture.verifyOwnership,keepAliveMs:60000,timeoutMs:1000}),
    windowState:async()=>{
      assert.equal(fixture.isLocked(),true);
      assert.throws(()=>fixture.admit(),/Task admission is locked/);
      return{scans:'',queue:'',pausedAutopilotJobs:0,cohortMigrations:0,autopilot:'PAUSED'};
    },
    verifyPrevious:async()=>{},
    recordStage:async stage=>calls.push(stage),
    stopPrevious:async guard=>{await guard();calls.push('stop-old');},
    startCandidate:async guard=>{await guard();calls.push('start-new');},
    verifyCandidate:async()=>{assert.equal(fixture.isLocked(),true);throw new Error('smoke failed');},
    rollback:async guard=>{await guard();calls.push('restore-old');},
  };
  await assert.rejects(()=>operations.runReleaseSequence(dependencies),/smoke failed/);
  assert.deepEqual(calls,['hash','OLD_STOP_REQUESTED','stop-old','CANDIDATE_START_REQUESTED','start-new','restore-old','APPLICATION_ROLLED_BACK']);
  assert.equal(fixture.isLocked(),false);
});

test('a live SQL connection without all owned read locks is not a barrier',async()=>{
  const fixture=fakeMysqlTransport();let barrier;
  try{
    await assert.rejects(async()=>{
      barrier=await operations.acquireAdmissionBarrier({spawnProcess:fixture.spawnProcess,verifyOwnership:async()=>false,keepAliveMs:60000,timeoutMs:1000});
    },/Task admission locks are not owned/);
  }finally{await barrier?.close();}
});

test('same-JAR old PID drift after hashing aborts before a cutover stage or rollback',async()=>{
  const calls=[];
  await assert.rejects(()=>operations.runReleaseSequence({
    validateBackup:async()=>calls.push('hash'),
    acquireBarrier:async()=>({assertHeld:async()=>{},close:async()=>calls.push('unlock')}),
    windowState:async()=>({scans:'',queue:'',pausedAutopilotJobs:0,cohortMigrations:0,autopilot:'PAUSED'}),
    verifyPrevious:async()=>{throw new Error('Old PID changed');},
    recordStage:async stage=>calls.push(stage),
    stopPrevious:async()=>calls.push('stop'),
    startCandidate:async()=>calls.push('start'),
    verifyCandidate:async()=>{},rollback:async()=>calls.push('rollback'),
  }),/Old PID changed/);
  assert.deepEqual(calls,['hash','unlock']);
});

test('expired or operationally closed cutover receipts cannot authorize later rollback',async()=>{
  const now=2000000,candidate={jarSha256:'c2'},previous={jarSha256:'a'};let acquired=0;
  const dependencies={candidate,previous,now:()=>now,
    acquireBarrier:async()=>{acquired++;throw new Error('must not acquire');}};
  const receipt={candidate,previous,stage:'CANDIDATE_VERIFIED',
    runId:'00000000-0000-4000-8000-000000000001',openedAt:now-1800001,expiresAt:now-1};
  await assert.rejects(()=>operations.runRollbackSequence(dependencies,receipt),/Cutover receipt expired/);
  await assert.rejects(()=>operations.runRollbackSequence(dependencies,{...receipt,stage:'CLOSED_TO_OPERATIONS',openedAt:now-1000,expiresAt:now+1799000}),/No matching cutover stage/);
  assert.equal(acquired,0);
});

test('a rollback receipt expiring while acquiring admission cannot stop an application',async()=>{
  let now=2000000;const calls=[],candidate={jarSha256:'c2'},previous={jarSha256:'a'};
  const receipt={candidate,previous,stage:'CANDIDATE_VERIFIED',
    runId:'00000000-0000-4000-8000-000000000001',openedAt:now-1000,expiresAt:now+1799000};
  await assert.rejects(()=>operations.runRollbackSequence({
    candidate,previous,now:()=>now,
    acquireBarrier:async()=>{now=receipt.expiresAt+1;return{assertHeld:async()=>{},close:async()=>calls.push('unlock')};},
    windowState:async()=>({scans:'',queue:'',pausedAutopilotJobs:0,cohortMigrations:0,autopilot:'PAUSED'}),
    rollback:async()=>calls.push('stop-and-restore'),recordStage:async()=>{},
  },receipt),/Cutover receipt expired/);
  assert.deepEqual(calls,['unlock']);
});
