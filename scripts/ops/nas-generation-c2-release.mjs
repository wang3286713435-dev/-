import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import net from 'node:net';
import {createHash,randomUUID} from 'node:crypto';
import {execFileSync,spawn,spawnSync} from 'node:child_process';
import {createGzip,createGunzip} from 'node:zlib';
import {pipeline} from 'node:stream/promises';
import {setTimeout as sleep} from 'node:timers/promises';
import {pathToFileURL} from 'node:url';

export const drained=(oldAlive,listeners,oldHealthReachable)=>!oldAlive&&listeners.length===0&&!oldHealthReachable;

export function assertApproval(value) {
  assert(value&&value.humanApproved===true,'Exact human C2 approval is required');
  assert.equal(value.batch,'NAS_GENERATION_C2_20261031');
  assert(typeof value.humanSource==='string'&&value.humanSource.trim());
  assert.equal(value.jarSha256,'68f3e8227492385e38981587b43d50136c2d766c8fde67208597b8f4b98c7913');
  assert.equal(value.projectId,512);assert.equal(value.flyway,109);
  assert.deepEqual([...value.fileIds].sort((a,b)=>a-b),[103588,103589,103590]);
  for(const [field,max]of [['nasReadLimitBytes',2147483648],['minioReadLimitBytes',3221225472],['publicRangeLimitBytes',3145728]])
    assert(Number.isSafeInteger(value[field])&&value[field]>0&&value[field]<=max);
  assert.equal(value.cosBytes,0);
}

export function assertCutoverApproval(value) {
  assert.equal(value?.admissionControl,'TASK_TABLE_READ_LOCK_V1',
    'Explicit task-admission barrier approval is required');
  assert.equal(value?.processActions,'C2_RELEASE_AND_APPLICATION_ROLLBACK',
    'Explicit C2 process transition and rollback approval is required');
}

export function assertKnownCommand(command,jar) {
  const args=command.trim().split(/\s+/);const index=args.indexOf('-jar');
  assert(index>=0&&args[index+1]===jar,'Unknown process: refusing to accept or stop it');
}
export function assertApplicationRollback(current,before) {
  assert.equal(current.bimCounts,before.bimCounts);
  assert.equal(current.historySha256,before.historySha256);
  for(const key of ['nodeState','bimControlSha256','auxiliarySha256'])
    if(before[key]!==undefined)assert.equal(current[key],before[key]);
}

export function assertIdleWindow(window) {
  assert.equal(window.scans,'','Wait for NAS scan to end naturally');
  assert.equal(window.queue,'','Active objectification must finish');
  assert.equal(window.pausedAutopilotJobs,0,'Do not revive historical paused jobs');
  assert.equal(window.cohortMigrations,0,'C3 has an inflight writer');
  assert.equal(window.autopilot,'PAUSED','Use the existing authenticated pause action before switching');
}

export async function runReleaseSequence(dependencies) {
  await dependencies.validateBackup();
  const barrier=await dependencies.acquireBarrier();
  const guard=async()=>{
    await barrier.assertHeld();
    assertIdleWindow(await dependencies.windowState());
  };
  let stopRequested=false;
  try {
    await guard();
    await dependencies.verifyPrevious();
    await dependencies.recordStage('OLD_STOP_REQUESTED');
    await guard();
    stopRequested=true;
    await dependencies.stopPrevious(guard);
    await dependencies.recordStage('CANDIDATE_START_REQUESTED');
    await guard();
    await dependencies.startCandidate(guard);
    await guard();
    await dependencies.verifyCandidate();
    await dependencies.recordStage('CANDIDATE_VERIFIED');
  } catch(error) {
    if(stopRequested){
      await guard();
      await dependencies.rollback(guard);
      await dependencies.recordStage('APPLICATION_ROLLED_BACK');
    }
    throw error;
  } finally {
    await barrier.close();
  }
}

export function assertRollbackReceipt(dependencies,receipt) {
  assert(receipt&&['OLD_STOP_REQUESTED','CANDIDATE_START_REQUESTED',
    'CANDIDATE_VERIFIED','APPLICATION_ROLLED_BACK'].includes(receipt.stage),
  'No matching cutover stage: refusing standalone rollback');
  assert.deepEqual(receipt.candidate,dependencies.candidate,'Rollback candidate differs');
  assert.deepEqual(receipt.previous,dependencies.previous,'Rollback previous service differs');
  const now=dependencies.now?.()??Date.now();
  assert(/^[0-9a-f-]{36}$/i.test(receipt.runId??''),'Invalid cutover run identity');
  assert(Number.isSafeInteger(receipt.openedAt)&&Number.isSafeInteger(receipt.expiresAt)
    &&receipt.openedAt<=now&&receipt.expiresAt-receipt.openedAt===1800000,
  'Invalid cutover receipt lifetime');
  assert(now<receipt.expiresAt,'Cutover receipt expired: new operational rollback approval required');
}

export async function runRollbackSequence(dependencies,receipt) {
  assertRollbackReceipt(dependencies,receipt);
  const barrier=await dependencies.acquireBarrier();
  const guard=async()=>{
    await barrier.assertHeld();
    assertRollbackReceipt(dependencies,receipt);
    assertIdleWindow(await dependencies.windowState());
  };
  try {
    await guard();
    await dependencies.rollback(guard);
    await dependencies.recordStage('APPLICATION_ROLLED_BACK');
  } finally {
    await barrier.close();
  }
}

export function admissionOwnershipQuery(connectionId) {
  assert(Number.isSafeInteger(connectionId)&&connectionId>0);
  return `SELECT COUNT(DISTINCT locks.OBJECT_NAME)
    FROM performance_schema.metadata_locks locks
    JOIN performance_schema.threads owner ON owner.THREAD_ID=locks.OWNER_THREAD_ID
    WHERE owner.PROCESSLIST_ID=${connectionId}
      AND locks.OBJECT_TYPE='TABLE' AND locks.OBJECT_SCHEMA='delivery_platform'
      AND locks.OBJECT_NAME IN('data_asset_scan_tasks','data_objectification_jobs','data_object_migration_tasks')
      AND locks.LOCK_TYPE='SHARED_READ_ONLY' AND locks.LOCK_DURATION='EXPLICIT'
      AND locks.LOCK_STATUS='GRANTED';`;
}

export async function acquireAdmissionBarrier({spawnProcess=spawn,
  verifyOwnership=async id=>sql(admissionOwnershipQuery(id))==='3',
  keepAliveMs=5000,timeoutMs=15000}={}) {
  const child=spawnProcess('docker',['exec','-i','delivery-mysql','sh','-c',
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --skip-reconnect --unbuffered --batch --raw --skip-column-names -uroot delivery_platform'],
  {stdio:['pipe','pipe','pipe']});
  const pending=new Map();
  let buffer='',held=false,closed=false,failure,heartbeat;
  const fail=error=>{
    failure??=error;
    held=false;
    clearInterval(heartbeat);
    for(const [marker,entry]of pending){clearTimeout(entry.timer);entry.reject(failure);pending.delete(marker);}
  };
  child.once('error',fail);
  child.stdin.on('error',fail);
  const exited=new Promise(resolve=>child.once('exit',(code,signal)=>{
    if(!closed)fail(new Error(`Admission barrier connection exited (${code??signal})`));
    resolve();
  }));
  child.stderr.on('data',()=>{});
  child.stdout.on('data',bytes=>{
    buffer+=bytes.toString();
    let end;
    while((end=buffer.indexOf('\n'))>=0){
      const line=buffer.slice(0,end).trim();buffer=buffer.slice(end+1);
      const [marker,value]=line.split('\t');const entry=pending.get(marker);
      if(entry){clearTimeout(entry.timer);pending.delete(marker);entry.resolve(value);}
    }
    if(buffer.length>8192)fail(new Error('Admission barrier protocol response exceeded limit'));
  });
  const request=(sql,marker)=>new Promise((resolve,reject)=>{
    if(failure||closed){reject(failure??new Error('Admission barrier is not held'));return;}
    const timer=setTimeout(()=>fail(new Error('Admission barrier challenge timed out')),timeoutMs);
    pending.set(marker,{resolve,reject,timer});
    child.stdin.write(sql+'\n');
  });
  const challenge=async()=>{
    assert(held&&!closed&&!failure,'Admission barrier is not held');
    const marker='C2_CHECK_'+randomUUID().replaceAll('-','');
    await request(`SELECT '${marker}';`,marker);
    assert(held&&!closed&&!failure,'Admission barrier is not held');
    assert(await verifyOwnership(connectionId),'Task admission locks are not owned');
  };
  const acquired='C2_LOCK_'+randomUUID().replaceAll('-','');
  let connectionId;
  try{
    connectionId=Number(await request(
      'SET SESSION lock_wait_timeout=5; SET SESSION innodb_lock_wait_timeout=5; SET SESSION wait_timeout=120; SET autocommit=0; '
      +'LOCK TABLES delivery_platform.data_asset_scan_tasks READ, '
      +'delivery_platform.data_objectification_jobs READ, '
      +'delivery_platform.data_object_migration_tasks READ; '
      +`SELECT '${acquired}', CONNECTION_ID();`,acquired));
    assert(Number.isSafeInteger(connectionId)&&connectionId>0,'Invalid admission barrier connection');
    held=true;
    assert(await verifyOwnership(connectionId),'Task admission locks are not owned');
    heartbeat=setInterval(()=>challenge().catch(fail),keepAliveMs);
    heartbeat.unref();
  }catch(error){closed=true;child.stdin.destroy();child.kill();throw error;}
  return{
    connectionId,
    assertHeld:challenge,
    close:async()=>{
      if(closed)return;
      clearInterval(heartbeat);
      try{
        if(held&&!failure){
          const released='C2_UNLOCK_'+randomUUID().replaceAll('-','');
          await request(`COMMIT; UNLOCK TABLES; SELECT '${released}';`,released);
        }
      }finally{
        held=false;closed=true;child.stdin.end();
        const deadline=setTimeout(()=>child.kill(),2000);
        await exited;clearTimeout(deadline);
      }
      if(failure)throw failure;
    },
  };
}

const cp=(bin,args,options={})=>execFileSync(bin,args,{encoding:'utf8',timeout:30000,stdio:['pipe','pipe','pipe'],...options});
const hash=value=>createHash('sha256').update(value).digest('hex');
const hashFile=file=>hash(fs.readFileSync(file));
export async function streamHash(file) {
  const digest=createHash('sha256');
  for await(const chunk of fs.createReadStream(file))digest.update(chunk);
  return digest.digest('hex');
}
const root=path.resolve(import.meta.dirname,'..');
const save=(name,value)=>fs.writeFileSync(`${root}/evidence/${name}.json`,JSON.stringify(value,null,2)+'\n',{mode:0o600});
const read=name=>JSON.parse(fs.readFileSync(`${root}/${name}.json`));
const plist=file=>JSON.parse(cp('plutil',['-convert','json','-o','-',file]));
const sql=query=>cp('docker',['exec','-i','delivery-mysql','sh','-c',
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N --raw delivery_platform'],
  {input:'SET SESSION TRANSACTION READ ONLY;SET SESSION MAX_EXECUTION_TIME=5000;\n'+query}).trim();
const listeners=(port=8080)=>[...new Set(spawnSync('lsof',['-nP',`-tiTCP:${port}`,'-sTCP:LISTEN'],{encoding:'utf8'}).stdout.trim().split(/\s+/).filter(Boolean).map(Number))];
const command=pid=>cp('ps',['-ww','-p',String(pid),'-o','command=']);
const auxiliary=()=>[18443,18444].flatMap(port=>listeners(port).sort((a,b)=>a-b)
  .map(pid=>({port,pid,commandSha256:hash(command(pid))})));
const alive=pid=>spawnSync('kill',['-0',String(pid)],{stdio:'ignore'}).status===0;
const domain=()=>`gui/${process.getuid()}`;
function managed(label){const r=spawnSync('launchctl',['print',`${domain()}/${label}`],{encoding:'utf8'});return r.status===0?Number(r.stdout.match(/^\s*pid = (\d+)/m)?.[1]||0):0;}
const loaded=label=>spawnSync('launchctl',['print',`${domain()}/${label}`],{stdio:'ignore'}).status===0;
async function health(timeout=15000){const r=await fetch('http://127.0.0.1:8080/actuator/health',{signal:AbortSignal.timeout(timeout)});assert.equal(r.status,200);assert.equal((await r.json()).status,'UP');}
function identity(service){
  assert.equal(hashFile(service.jar),service.jarSha256);const pid=managed(service.label);
  assert(pid>0);assert.deepEqual(listeners(),[pid]);assertKnownCommand(command(pid),service.jar);
  const actual=plist(`/Users/vc/Library/LaunchAgents/${service.label}.plist`);
  assert.equal(hash(JSON.stringify(actual.ProgramArguments)),hash(JSON.stringify(command(pid).trim().split(/\s+/))),'Actual/plist arguments differ');
  return{pid,label:service.label,jar:service.jar,jarSha256:service.jarSha256};
}
function stable(){return{
  flyway:sql('SELECT CONCAT_WS(":",MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history;'),
  historySha256:hash(sql('SELECT * FROM flyway_schema_history ORDER BY installed_rank;')),
  bimCounts:sql('SELECT CONCAT_WS("/",(SELECT COUNT(*) FROM visualization_bim_lw_jobs),(SELECT COUNT(*) FROM visualization_bim_lw_attempts),(SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets),(SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers),(SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings WHERE state="ACTIVE"));'),
  nodeState:sql('SELECT status FROM visualization_bim_worker_nodes WHERE id=2;'),
  bimControlSha256:hash(sql('SELECT * FROM visualization_bim_worker_nodes ORDER BY id;')+sql('SELECT * FROM visualization_bim_lw_global_automation_policy ORDER BY singleton_id;')+sql('SELECT * FROM visualization_bim_lw_project_automation_policies ORDER BY project_id;')),
  auxiliarySha256:hash(JSON.stringify(auxiliary()))};}
function configGate(m){
  for(const file of m.protectedFiles){assert.equal(hashFile(file.path),file.sha256);assert.equal(fs.statSync(file.path).mode&0o777,file.mode);}
  assert.equal(fs.statSync(m.replayDirectory).mode&0o777,0o700);
  assert.equal(fs.realpathSync(m.replayDirectory),m.replayDirectory);
  assert.equal(hash(JSON.stringify(plist(m.candidate.plist).EnvironmentVariables)),
    hash(JSON.stringify(plist(m.previous.backupPlist).EnvironmentVariables)),'Environment fingerprint changed');
}
function trustedMount(m){
  const output=cp('/usr/bin/jshell',['--feedback','silent'],{input:
    'var s=java.nio.file.Files.getFileStore(java.nio.file.Path.of("/Volumes/zyzn/卓羽智能项目"));\n'
    +'System.out.println("MOUNT="+s.type()+":"+java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((s.name()+"\\n"+s.type()).getBytes(java.nio.charset.StandardCharsets.UTF_8))));\n/exit\n'});
  assert(output.includes(`MOUNT=smbfs:${m.nasStoreDigest}`),'NAS mount identity changed');
}
async function clamPing(){await new Promise((resolve,reject)=>{
  const socket=net.createConnection({host:'127.0.0.1',port:3310});
  socket.setTimeout(5000,()=>socket.destroy(new Error('ClamAV timeout')));
  socket.on('error',reject);socket.on('connect',()=>socket.write('zPING\0'));
  socket.once('data',bytes=>{socket.destroy();bytes.toString().startsWith('PONG')?resolve():reject(new Error('ClamAV not ready'));});
});}
function windowState(){return{
  scans:sql("SELECT id FROM data_asset_scan_tasks WHERE deleted=0 AND status IN('PENDING','RUNNING') LIMIT 1;"),
  queue:sql("SELECT id FROM data_objectification_jobs WHERE deleted=0 AND job_status IN('QUEUED','RUNNING','PAUSING') LIMIT 1;"),
  pausedAutopilotJobs:Number(sql("SELECT COUNT(*) FROM data_objectification_jobs WHERE deleted=0 AND autopilot_managed=1 AND job_status='PAUSED';")),
  cohortMigrations:Number(sql("SELECT COUNT(*) FROM data_object_migration_tasks WHERE deleted=0 AND project_id=512 AND file_id IN(103588,103589,103590) AND migration_status IN('PENDING','RUNNING');")),
  autopilot:sql('SELECT autopilot_status FROM data_objectification_autopilot WHERE id=1;')};}
async function check(m,strict=false){
  const current=identity(m.previous);await health();assert.equal(current.pid,m.previous.pid);
  const state=stable();assertApplicationRollback(state,m.baseline);assert.equal(state.flyway,'109:0:106');
  assert.equal(hashFile(m.previous.livePlist),m.previous.plistSha256);
  assert.equal(hashFile(m.candidate.jar),m.candidate.jarSha256);configGate(m);trustedMount(m);await clamPing();
  const window=windowState();
  if(strict)assertIdleWindow(window);
  save('preflight',{status:strict?'PASS_AUTHORIZED_IDLE_WINDOW':'PREPARED_NO_SWITCH',at:new Date().toISOString(),current,state,window,approvalPresent:fs.existsSync(`${root}/approval.json`),formalWrites:0});
  return window;
}
async function backup(){
  const output=`${root}/backup/delivery_platform_v109_before_c2.sql.gz`;assert(!fs.existsSync(output));
  const disk=fs.statfsSync(root,{bigint:true});assert(disk.bavail*disk.bsize>11n*1024n**3n,'Insufficient safe backup space');
  const error=fs.openSync(`${root}/evidence/database-backup.stderr.log`,'wx',0o600);
  const child=spawn('docker',['exec','delivery-mysql','sh','-c',
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --quick --skip-lock-tables --no-tablespaces --routines --events --triggers --set-gtid-purged=OFF --hex-blob delivery_platform'],{stdio:['ignore','pipe',error]});
  const done=new Promise((resolve,reject)=>{child.once('error',reject);child.once('exit',resolve);});
  try{await pipeline(child.stdout,createGzip({level:1}),fs.createWriteStream(output,{flags:'wx',mode:0o600}));assert.equal(await done,0);}finally{fs.closeSync(error);}
  let tail=Buffer.alloc(0);for await(const chunk of fs.createReadStream(output).pipe(createGunzip()))tail=Buffer.concat([tail,chunk]).subarray(-4096);
  assert(tail.toString().includes('-- Dump completed on '));
  save('database-backup',{status:'COMPLETE_GZIP_VERIFIED',path:output,bytes:fs.statSync(output).size,sha256:await streamHash(output),fullRestoreRehearsal:false});
}
async function drain(service,guard,expectedPid){
  const pid=managed(service.label);if(pid)assertKnownCommand(command(pid),service.jar);
  await guard();
  if(expectedPid!==undefined)assert.equal(pid,expectedPid,'Old PID changed');
  assert.equal(managed(service.label),pid,'Managed PID changed before stop');
  try{cp('launchctl',['bootout',`${domain()}/${service.label}`]);}catch(error){if(loaded(service.label))throw error;}
  for(let n=0;n<180;n++){
    let reachable=true;if((!pid||!alive(pid))&&listeners().length===0){try{await health(2000);}catch{reachable=false;}}
    if(drained(pid?alive(pid):false,listeners(),reachable))return;await sleep(1000);
  }throw new Error('PID/listener/health did not drain; refusing bootstrap');
}
async function start(service,sourcePlist,guard){
  await guard();
  assert.equal(listeners().length,0);assert(!loaded(service.label));
  const live=`/Users/vc/Library/LaunchAgents/${service.label}.plist`;
  if(fs.existsSync(live))assert.equal(hashFile(live),hashFile(sourcePlist));else{fs.copyFileSync(sourcePlist,live,fs.constants.COPYFILE_EXCL);fs.chmodSync(live,0o600);}
  await guard();cp('launchctl',['enable',`${domain()}/${service.label}`]);
  await guard();cp('launchctl',['bootstrap',domain(),live]);
  for(let n=0;n<300;n++){try{const value=identity(service);await health();return value;}catch{}await sleep(1000);}
  throw new Error('Managed PID/listener/JAR/health not consistent');
}
async function rollback(m,guard){
  await guard();
  configGate(m);assert.equal(hashFile(m.previous.backupPlist),m.previous.plistSha256);
  if(!loaded(m.candidate.label)&&managed(m.previous.label)){
    const restored=identity(m.previous);await health();assertApplicationRollback(stable(),m.baseline);
    const autopilot=windowState().autopilot;
    save('rollback',{status:'APPLICATION_ALREADY_RESTORED',restored,databaseRollback:false,domainRollback:false,autopilot,authenticatedResumeRequired:autopilot!=='RUNNING'});return;
  }
  for(const pid of listeners())assertKnownCommand(command(pid),m.candidate.jar);
  await drain(m.candidate,guard);await guard();cp('launchctl',['disable',`${domain()}/${m.candidate.label}`]);
  const restored=await start(m.previous,m.previous.backupPlist,guard);assertApplicationRollback(stable(),m.baseline);
  save('rollback',{status:'APPLICATION_ROLLED_BACK',at:new Date().toISOString(),restored,databaseRollback:false,domainRollback:false,
    autopilot:windowState().autopilot,authenticatedResumeRequired:windowState().autopilot!=='RUNNING'});
}
async function post(m){
  const current=identity(m.candidate);configGate(m);const state=stable();assertApplicationRollback(state,m.baseline);assert.equal(state.flyway,'109:0:106');
  const checks=[];for(let n=0;n<5;n++){const start=Date.now();await health();checks.push(Date.now()-start);}
  const r=await fetch('http://127.0.0.1:8080/v3/api-docs',{signal:AbortSignal.timeout(30000)});assert.equal(r.status,200);const text=await r.text();JSON.parse(text);
  fs.writeFileSync(`${root}/evidence/post-openapi.json`,text,{mode:0o600});
  save('post',{status:'APPLICATION_SWITCHED_PENDING_AUTHENTICATED_RESUME_AND_C3_ACCEPTANCE',current,state,healthMilliseconds:checks,
    openApiSha256:hash(text),autopilot:windowState().autopilot,formalC3Accepted:false,staticChanged:false});
}
function transitionDependencies(m,existingReceipt){
  const pins=service=>({label:service.label,jar:service.jar,jarSha256:service.jarSha256});
  const candidate=pins(m.candidate),previous=pins(m.previous);
  let context=existingReceipt;
  return{
    candidate,previous,
    validateBackup:async()=>{
      const db=read('evidence/database-backup');assert.equal(db.status,'COMPLETE_GZIP_VERIFIED');
      assert.equal(await streamHash(db.path),db.sha256);
    },
    acquireBarrier:async()=>{
      const barrier=await acquireAdmissionBarrier();
      save('admission-barrier',{status:'HELD',at:new Date().toISOString(),connectionId:barrier.connectionId});
      return{...barrier,close:async()=>{
        await barrier.close();
        save('admission-barrier',{status:'RELEASED',at:new Date().toISOString(),connectionId:barrier.connectionId});
      }};
    },
    windowState:()=>{
      if(context)assertRollbackReceipt({candidate,previous},context);
      return windowState();
    },
    verifyPrevious:()=>check(m,true),
    recordStage:async stage=>{
      if(!context){const openedAt=Date.now();context={runId:randomUUID(),openedAt,expiresAt:openedAt+1800000,candidate,previous};}
      context={...context,stage,at:new Date().toISOString()};
      const bytes=JSON.stringify(context,null,2)+'\n';
      const unique=`${root}/evidence/transition-${context.runId}-${randomUUID()}-${stage}.json`;
      fs.writeFileSync(unique,bytes,{flag:'wx',mode:0o600});
      const temporary=`${root}/evidence/.release-stage-${randomUUID()}.json`;
      fs.writeFileSync(temporary,bytes,{flag:'wx',mode:0o600});
      fs.renameSync(temporary,`${root}/evidence/release-stage.json`);
    },
    stopPrevious:guard=>drain(m.previous,guard,m.previous.pid),
    startCandidate:guard=>start(m.candidate,m.candidate.plist,guard),
    verifyCandidate:()=>post(m),
    rollback:guard=>rollback(m,guard),
  };
}
async function main(){
  process.umask(0o077);const mode=process.argv[2];assert(['check','backup','release','post','rollback','close-cutover'].includes(mode));
  if(mode!=='check'){
    let approval;try{approval=read('approval');}catch{}assertApproval(approval);
    if(['release','rollback','close-cutover'].includes(mode))assertCutoverApproval(approval);
  }
  const m=read('preparation-manifest');
  if(mode==='check')await check(m);
  else if(mode==='backup'){await check(m);await backup();}
  else if(mode==='rollback'){
    const receipt=read('evidence/release-stage');
    await runRollbackSequence(transitionDependencies(m,receipt),receipt);
  }
  else if(mode==='close-cutover'){
    const receipt=read('evidence/release-stage'),dependencies=transitionDependencies(m,receipt);
    assertRollbackReceipt(dependencies,receipt);
    assert.equal(receipt.stage,'CANDIDATE_VERIFIED','Only a verified cutover may be closed to normal operations');
    identity(m.candidate);await health();configGate(m);assertApplicationRollback(stable(),m.baseline);
    await dependencies.recordStage('CLOSED_TO_OPERATIONS');
  }
  else if(mode==='post')await post(m);
  else{
    await check(m,true);
    await runReleaseSequence(transitionDependencies(m));
  }
}
if(process.argv[1]&&import.meta.url===pathToFileURL(fs.realpathSync(process.argv[1])).href)
  main().catch(error=>{console.error(error.message);process.exitCode=1;});
