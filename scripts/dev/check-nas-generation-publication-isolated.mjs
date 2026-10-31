import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import net from 'node:net';
import {createHash,randomBytes,randomUUID} from 'node:crypto';
import {execFileSync,spawn,spawnSync} from 'node:child_process';
import {setTimeout as sleep} from 'node:timers/promises';
import {assertPartialRead} from './nas-small-read-assertions.mjs';

process.umask(0o077);
const repo=path.resolve(import.meta.dirname,'../..');
const [jar,expectedSha,scenario='positive']=process.argv.slice(2);
assert(['positive','malware','scanner-unavailable','source-replaced-after-scan',
  'scanner-file-limit','scanner-stream-limit'].includes(scenario));
const maintenance=process.argv[5]==='--maintenance';
assert(!process.argv[5]||maintenance,'Unknown isolated publication option');
const hash=bytes=>createHash('sha256').update(bytes).digest('hex');
assert(jar&&path.isAbsolute(jar)&&/^[0-9a-f]{64}$/.test(expectedSha||''));
assert.equal(hash(fs.readFileSync(jar)),expectedSha);
assert(!process.env.DOCKER_HOST);
const run=`nas-publication-${Date.now()}-${randomBytes(3).toString('hex')}`;
const root=`/Users/vc/.zhuoyu-delivery/acceptance/${run}`;
const priv=`${root}/private`,sourceRoot=`${priv}/nas`,objects=`${priv}/objects`;
for(const dir of [priv,sourceRoot,objects,`${root}/evidence`])fs.mkdirSync(dir,{recursive:true,mode:0o700});
const cp=(bin,args,options={})=>execFileSync(bin,args,{encoding:'utf8',timeout:60000,maxBuffer:8*1024*1024,stdio:['pipe','pipe','pipe'],...options});
const save=(name,value)=>fs.writeFileSync(`${root}/evidence/${name}.json`,JSON.stringify(value,null,2)+'\n',{mode:0o600});
const harnessBytes=fs.readFileSync(import.meta.filename),harnessSha256=hash(harnessBytes);
const assertionBytes=fs.readFileSync(new URL('./nas-small-read-assertions.mjs',import.meta.url));
const assertionModuleSha256=hash(assertionBytes);
fs.writeFileSync(`${root}/evidence/executed-harness.mjs`,harnessBytes,{flag:'wx',mode:0o400});
fs.writeFileSync(`${root}/evidence/nas-small-read-assertions.mjs`,assertionBytes,{flag:'wx',mode:0o400});
save('harness-identity',{sha256:harnessSha256,assertionModuleSha256,bytes:harnessBytes.length,capturedAt:new Date().toISOString(),scenario});
const secrets=[];
const secret=()=>{const s=randomBytes(24).toString('hex');secrets.push(s);return s};
const password=secret(),dbPassword=secret(),access=secret(),minioSecret=secret();
const dbContainer=`${run}-mysql`,storeContainer=`${run}-minio`,avContainer=`${run}-clamav`;
const containers=[];
const db='generation_isolated',bucket='generation-isolated';
const base='http://127.0.0.1:18184';
let app,scanGate,scanGateName,scanGateReleased=false,sourceReplacement,formalBefore,bearer,employee,openApiSha256;
const results=[];
const escaped=x=>x==null?'NULL':typeof x==='number'?String(x):"'"+String(x).replaceAll('\\','\\\\').replaceAll("'","''")+"'";
const sql=text=>cp('docker',['exec','-i','-e','MYSQL_PWD',dbContainer,'mysql','-uroot','-N','--raw','--default-character-set=utf8mb4'],
  {env:{...process.env,MYSQL_PWD:dbPassword},input:`USE ${db};\n${text}`}).trim();
const insert=(table,row)=>sql(`INSERT INTO ${table}(${Object.keys(row).join(',')}) VALUES(${Object.values(row).map(escaped).join(',')});`);
const listeners=port=>spawnSync('lsof',['-nP',`-tiTCP:${port}`,'-sTCP:LISTEN'],{encoding:'utf8'}).stdout.trim();
async function formal(){const pid=listeners(8080);assert(/^\d+$/.test(pid));const r=await fetch('http://127.0.0.1:8080/actuator/health',{signal:AbortSignal.timeout(15000)});assert.equal(r.status,200);assert.equal((await r.json()).status,'UP');return{pid,commandSha256:hash(cp('ps',['-ww','-p',pid,'-o','command=']))}}
const own=(name,args)=>{cp('docker',['run','--detach','--pull=never','--name',name,'--label',`com.zhuoyu.isolated-run=${run}`,...args],
  {env:{...process.env,MYSQL_ROOT_PASSWORD:dbPassword,MINIO_ROOT_USER:access,MINIO_ROOT_PASSWORD:minioSecret}});containers.push(name)};
const port=(name,target)=>Number(cp('docker',['port',name,target]).trim().split(':').at(-1));
async function wait(check,label,max=150){for(let n=0;n<max;n++){try{if(await check())return}catch(e){if(e.fatal)throw e}await sleep(1000)}throw Error(`${label} timed out`)}
const ping=target=>new Promise(resolve=>{const s=net.createConnection({host:'127.0.0.1',port:target});let done=false;const finish=v=>{if(!done){done=true;s.destroy();resolve(v)}};s.setTimeout(2000,()=>finish(false));s.on('error',()=>finish(false));s.on('connect',()=>s.write('zPING\0'));s.on('data',b=>finish(b.toString().startsWith('PONG')));s.on('close',()=>finish(false))});
async function freePort(){return new Promise((resolve,reject)=>{const s=net.createServer();s.once('error',reject);s.listen(0,'127.0.0.1',()=>{const p=s.address().port;s.close(e=>e?reject(e):resolve(p))})})}
const mc=args=>cp('docker',['run','--rm','--pull=never','--network',`container:${storeContainer}`,'--env','MC_HOST_isolated',
  '--mount',`type=bind,src=${objects},dst=/fixtures,readonly`,'--entrypoint','mc','minio/mc:RELEASE.2025-04-16T18-13-26Z',...args],
  {env:{...process.env,MC_HOST_isolated:`http://${access}:${minioSecret}@127.0.0.1:9000`}});
let bodyBytes=0;
const readEvidence=[];
async function request(route,body,token=bearer,headers={}){
  const r=await fetch(base+route,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:`Bearer ${token}`}:{ }),...headers},
    body:body===undefined?undefined:JSON.stringify(body),signal:AbortSignal.timeout(90000)});
  const text=await r.text();let payload;try{payload=JSON.parse(text)}catch{payload={}}
  return {status:r.status,payload,text};
}
function pass(name){results.push({name,status:'PASS'});console.log(`PASS ${name}`)}
async function releaseScanGate(){
  if(!scanGate||scanGate.exitCode!==null||scanGateReleased)return;
  scanGateReleased=true;
  scanGate.stdin.end(`DO RELEASE_LOCK(${escaped(scanGateName)});\nquit;\n`);
  await Promise.race([new Promise(resolve=>scanGate.once('exit',resolve)),sleep(5000)]);
  if(scanGate.exitCode===null)scanGate.kill('SIGTERM');
}
function digestRows(){return hash(sql("SELECT * FROM data_object_migration_tasks WHERE file_id=800001 AND id IN(800001,800002) ORDER BY id;"))}
async function scan(){
  const created=await request('/api/data-steward/assets/nas-scans',{rootCode:'ISOLATED_GENERATION',rootPath:sourceRoot,
    projectId:505,projectCode:'GENERATION',recursive:true,extensions:['.pdf'],skipLowValueDirectories:false});
  assert.equal(created.status,200,created.text);
  const result=await request(`/api/data-steward/assets/nas-scans/${created.payload.data.id}:run`,{});
  assert.equal(result.status,200,result.text);assert.equal(result.payload.data.status,'SUCCEEDED');
  return created.payload.data.id;
}
async function download(revision,namespace,expected){
  const handle='lrh_'+hash(`${namespace}:R:${revision}`);
  return downloadFrom(`/api/data-steward/file-delivery/projects/505/files/800001/revisions/${handle}/download-decisions`,
    `fixed-${revision}`,expected);
}
async function downloadFrom(route,label,expected){
  assert(/^(fixed-[0-9]+|current)$/.test(label));
  const decision=await request(route,{},employee,{'Idempotency-Key':randomUUID()});
  assert.equal(decision.status,200,decision.text);
  const url=decision.payload.data.downloadUrl;assert(url.startsWith('/api/'));
  const response=await fetch(base+url,{signal:AbortSignal.timeout(15000)});
  const bytes=Buffer.from(await response.arrayBuffer());bodyBytes+=bytes.length;
  const offset=17,length=16;assert(expected.length>=offset+length);
  const range=await fetch(base+url,{headers:{Range:`bytes=${offset}-${offset+length-1}`},signal:AbortSignal.timeout(15000)});
  const partial=Buffer.from(await range.arrayBuffer());bodyBytes+=partial.length;
  for(const [suffix,content] of [['expected',expected],['actual',bytes],
    ['range-expected',expected.subarray(offset,offset+length)],['range-actual',partial]]){
    fs.writeFileSync(`${root}/evidence/read-${label}-${suffix}.bin`,content,{flag:'wx',mode:0o600});
  }
  const headers=r=>Object.fromEntries(['content-type','content-length','content-range','accept-ranges','cache-control']
    .map(name=>[name,r.headers.get(name)]));
  const evidence={label,decisionRoute:route,downloadUrlSha256:hash(url),
    full:{status:response.status,headers:headers(response),bytes:bytes.length,sha256:hash(bytes),expectedSha256:hash(expected)},
    range:{status:range.status,headers:headers(range),offset,length,bytes:partial.length,
      sha256:hash(partial),expectedSha256:hash(expected.subarray(offset,offset+length))}};
  save(`read-${label}`,evidence);readEvidence.push(evidence);
  assert.equal(response.status,200);assert.equal(response.headers.get('content-length'),String(expected.length));
  assert.deepEqual(bytes,expected);
  assertPartialRead(range.status,range.headers,partial,expected,offset,length);
  return url;
}
try{
  assert.equal(listeners(18184),'','Candidate port must be free');formalBefore=await formal();
  assert(cp('docker',['context','inspect','--format','{{.Endpoints.docker.Host}}']).trim().startsWith('unix://'));
  const lanIp=cp('ipconfig',['getifaddr','en0']).trim();
  assert(/^(192\.168\.|10\.|172\.(1[6-9]|2[0-9]|3[01])\.)/.test(lanIp),'Owned MinIO needs a private LAN interface');
  own(dbContainer,['--env','MYSQL_ROOT_PASSWORD','--env',`MYSQL_DATABASE=${db}`,'--publish','127.0.0.1::3306','mysql:8.4','--performance-schema=OFF','--skip-log-bin']);
  await wait(()=>{const r=spawnSync('docker',['exec','-e','MYSQL_PWD',dbContainer,'mysql','-uroot','-N','-e',`SELECT 1 FROM information_schema.schemata WHERE schema_name='${db}'`],
    {env:{...process.env,MYSQL_PWD:dbPassword},encoding:'utf8'});return r.status===0&&r.stdout.trim()==='1'},'owned authenticated MySQL');
  sql(`ALTER DATABASE ${db} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;`);
  own(storeContainer,['--env','MINIO_ROOT_USER','--env','MINIO_ROOT_PASSWORD','--publish',`${lanIp}::9000`,'minio/minio:RELEASE.2025-04-22T22-12-26Z','server','/data']);
  await wait(async()=>(await fetch(`http://${lanIp}:${port(storeContainer,'9000/tcp')}/minio/health/ready`)).ok,'owned MinIO');
  mc(['mb',`isolated/${bucket}`]);
  const streamMax=scenario==='scanner-stream-limit'?'32':'100M';
  const fileMax=scenario==='scanner-file-limit'?'32':'100M';
  fs.writeFileSync(`${priv}/clamd.conf`,
    `Foreground yes\nTCPSocket 3310\nTCPAddr 0.0.0.0\nDatabaseDirectory /var/lib/clamav\nTemporaryDirectory /tmp\nStreamMaxLength ${streamMax}\nMaxScanSize 400M\nMaxFileSize ${fileMax}\nAlertExceedsMax yes\nReadTimeout 60\n`,{mode:0o600});
  const avPort=await freePort();
  own(avContainer,['--publish',`127.0.0.1:${avPort}:3310`,'--mount','type=volume,src=zhuoyu-datahub-clamav-db,dst=/var/lib/clamav,readonly',
    '--mount',`type=bind,src=${priv}/clamd.conf,dst=/etc/clamd-isolated.conf,readonly`,'--entrypoint','/usr/sbin/clamd',
    'sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7','--config-file=/etc/clamd-isolated.conf']);
  await wait(()=>ping(avPort),'owned ClamAV');
  for(const file of ['nas-pinned-read.py','nas-objectification-pinned-read.py']){fs.copyFileSync(`${repo}/scripts/ops/native/${file}`,`${priv}/${file}`);fs.chmodSync(`${priv}/${file}`,0o400)}
  const viewerKey=randomBytes(32).toString('base64');secrets.push(viewerKey);
  const config={
    'server.port':18184,'server.address':'127.0.0.1','spring.datasource.url':`jdbc:mysql://127.0.0.1:${port(dbContainer,'3306/tcp')}/${db}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8`,
    'spring.datasource.username':'root','spring.datasource.password':dbPassword,'spring.flyway.enabled':true,'spring.flyway.clean-disabled':true,
    'spring.task.scheduling.enabled':false,'delivery.security.jwt.secret':secret(),'delivery.asset.job-worker.enabled':false,
    'delivery.asset.worker.enabled':false,'delivery.asset.nas-scan-patrol.enabled':false,'delivery.asset.nas-auto-mount.enabled':false,
    'delivery.storage.objectification.queue-worker.enabled':true,'delivery.storage.objectification.autopilot.enabled':false,
    'delivery.storage.objectification.integrity-sweep.enabled':false,'delivery.notification.data-steward.enabled':false,
    'delivery.storage.objectification.minimum-free-bytes':1,'delivery.storage.objectification.minimum-free-ratio':0.000001,
    'delivery.storage.minio.enabled':true,'delivery.storage.minio.endpoint':`http://${lanIp}:${port(storeContainer,'9000/tcp')}`,
    'delivery.storage.minio.access-key':access,'delivery.storage.minio.secret-key':minioSecret,'delivery.storage.minio.default-bucket':bucket,
    'delivery.mobile.enabled':false,'delivery.mobile.upload.enabled':false,'delivery.mobile.upload.scanner-mode':'CLAMAV',
    'delivery.mobile.upload.clamav.host':'127.0.0.1','delivery.mobile.upload.clamav.port':avPort,'delivery.mobile.upload.temporary-directory':`${priv}/scan-temp`,
    'delivery.storage.objectification.safety.source-reader':`${priv}/nas-objectification-pinned-read.py`,
    'delivery.storage.objectification.safety.source-reader-sha256':hash(fs.readFileSync(`${priv}/nas-objectification-pinned-read.py`)),
    'delivery.storage.objectification.safety.python-executable':fs.realpathSync('/usr/bin/python3'),
    'delivery.storage.objectification.safety.python-executable-sha256':hash(fs.readFileSync(fs.realpathSync('/usr/bin/python3'))),
    'delivery.storage.objectification.safety.allow-local-test-filesystem':true,
    'delivery.bim-lw.worker.enabled':false,'delivery.bim-lw.retry.enabled':false,'delivery.bim-lw.activation.worker.enabled':false,
    'delivery.bim-lw.activation.retry.enabled':false,'delivery.bim-lw.remote-gateway.enabled':false,'delivery.bim-lw.submission.enabled':false,
    'delivery.bim-lw.automation.discovery.enabled':false,'delivery.bim-lw.viewer.enabled':true,'delivery.bim-lw.viewer.origin':'http://127.0.0.1:15174',
    'delivery.bim-lw.public-viewer.enabled':true,'delivery.bim-lw.public-viewer.base-url':'https://collab.zhuoyusmart.top',
    'delivery.bim-lw.public-viewer.token-key':viewerKey,
    'delivery.collaboration.messaging.enabled':false,'delivery.visualization.blender.enabled':false,'delivery.remote-download.enabled':false,
    'delivery.feishu.bitable.enabled':false,'delivery.file-delivery.enabled':true,'delivery.file-delivery.worker-enabled':false,'delivery.file-delivery.cos.enabled':false,
    ...(maintenance?{'delivery.file-maintenance.enabled':true,'delivery.file-maintenance.state-directory':`${priv}/maintenance`,
      'delivery.file-maintenance.build-sha256':expectedSha}:{}),
  };
  fs.writeFileSync(`${priv}/candidate.properties`,Object.entries(config).map(([k,v])=>`${k}=${v}`).join('\n')+'\n',{mode:0o600});
  fs.writeFileSync(`${priv}/empty.env`,'',{mode:0o600});
  const env=Object.fromEntries(Object.entries(process.env).filter(([k])=>!/^(DELIVERY_|SPRING_|SERVER_)/.test(k)&&!['JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','CLASSPATH'].includes(k)));
  const log=fs.openSync(`${root}/evidence/backend.log`,'wx',0o600);
  app=spawn('java',[`-Ddelivery.local-minio-env-file=${priv}/empty.env`,'-jar',jar,`--spring.config.additional-location=file:${priv}/candidate.properties`],
    {cwd:priv,env,stdio:['ignore',log,log]});
  await wait(async()=>{if(app.exitCode!==null)throw Object.assign(Error('Candidate stopped before health'),{fatal:true});return(await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(3000)})).ok},'candidate');
  assert.equal(sql("SELECT CONCAT_WS(':',MAX(CAST(version AS UNSIGNED)),SUM(success=0),COUNT(*)) FROM flyway_schema_history"),'109:0:106');
  const api=await(await fetch(base+'/v3/api-docs',{signal:AbortSignal.timeout(30000)})).json();openApiSha256=hash(JSON.stringify(api));
  fs.writeFileSync(`${root}/evidence/runtime-openapi.json`,JSON.stringify(api),{flag:'wx',mode:0o600});
  fs.writeFileSync(`${root}/evidence/generated-contract-check.log`,cp('pnpm',['--dir','packages/platform-contracts','check:generated'],
    {cwd:repo,env:{...process.env,PLATFORM_OPENAPI_URL:base+'/v3/api-docs'}}),{mode:0o600});
  const bcrypt=cp('htpasswd',['-inBC','10','fixture'],{input:password+'\n'}).trim().split(':').slice(1).join(':');
  sql(`UPDATE core_users SET username='generation-admin',password_hash=${escaped('{bcrypt}'+bcrypt)},status='ACTIVE',account_type='COMPANY' WHERE id=1;
    INSERT INTO core_user_system_roles(user_id,system_role_id,created_by) SELECT 1,id,1 FROM core_system_roles WHERE code='SUPER_ADMIN'
      AND NOT EXISTS(SELECT 1 FROM core_user_system_roles x WHERE x.user_id=1 AND x.system_role_id=core_system_roles.id AND x.deleted=0);`);
  insert('core_projects',{id:505,code:'GENERATION',name:'Isolated generation',industry_type:'BUILDING'});
  insert('core_projects',{id:506,code:'GENERATION-OTHER',name:'Other isolated',industry_type:'BUILDING'});
  sql("INSERT INTO core_user_project_roles(user_id,project_id,role_id,created_by) SELECT 1,505,id,1 FROM core_roles WHERE code='PROJECT_ADMIN';");
  insert('core_users',{id:700,username:'generation-reader',password_hash:'{bcrypt}'+bcrypt,display_name:'Isolated reader',status:'ACTIVE',account_type:'COMPANY'});
  sql("INSERT INTO core_user_project_roles(user_id,project_id,role_id,created_by) SELECT 700,505,id,1 FROM core_roles WHERE code='PROJECT_ADMIN';");
  insert('data_asset_project_path_mappings',{id:800000,project_id:505,provider_code:'NAS',nas_path:sourceRoot,enabled:1,created_by:1});
  insert('data_nas_directory_records',{id:800000,project_id:505,relative_path:'',display_name:'Isolated root',root_node:1,directory_mode:'LEGACY_NAS',created_by:1});
  const namespace=randomBytes(16).toString('hex');
  insert('data_project_storage_workspaces',{project_id:505,namespace_key:namespace,storage_mode:'LEGACY_HYBRID',workspace_status:'LEGACY_COMPATIBLE',root_directory_id:800000,storage_provider:'MINIO',created_by:1});
  bearer=(await request('/api/core/auth/login',{username:'generation-admin',password},null)).payload.data?.accessToken;
  employee=(await request('/api/core/auth/login',{username:'generation-reader',password},null)).payload.data?.accessToken;
  assert(bearer&&employee);
  const maintenanceCommand=async()=>{
    const status=await request('/api/data-steward/file-maintenance');assert.equal(status.status,200,status.text);
    return {runId:status.payload.data.runId,buildSha256:status.payload.data.buildSha256,
      expectedVersion:status.payload.data.work.rowVersion};
  };
  if(maintenance){
    const status=await request('/api/data-steward/file-maintenance');
    assert.equal(status.status,200,status.text);assert.equal(status.payload.data.work.mode,'QUIESCENT');
    const currentUser=await request('/api/core/users/me');assert.equal(currentUser.status,200,currentUser.text);
    assert.equal((await request('/api/data-steward/file-maintenance',undefined,employee)).status,403);
    const scansBefore=sql('SELECT COUNT(*) FROM data_asset_scan_tasks');
    const denied=await request('/api/data-steward/assets/nas-scans',{rootCode:'ISOLATED_GENERATION',rootPath:sourceRoot,projectId:505,recursive:true});
    assert.equal(denied.status,503,denied.text);assert.equal(denied.payload.code,'PLATFORM_FILE_MAINTENANCE');
    assert.equal(sql('SELECT COUNT(*) FROM data_asset_scan_tasks'),scansBefore);
    const opened=await request('/api/data-steward/file-maintenance:resume',await maintenanceCommand());
    assert.equal(opened.status,200,opened.text);assert.equal(opened.payload.data.work.mode,'OPEN');
    assert.equal(sql("SELECT COUNT(*) FROM core_audit_logs WHERE action_code='file.maintenance.intent'"),'1');
    pass('controlled cold start rejects scans before rows or source reads; only audited SUPER_ADMIN resume opens work');
  }
  const old=Buffer.from('%PDF-1.4\nIsolated historical generation\n%%EOF\n');
  const fresh=scenario==='malware'
    ? Buffer.from('%PDF-1.4\nX5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*\n%%EOF\n')
    : Buffer.from('%PDF-1.4\nIsolated new generation with changed business bytes\n%%EOF\n');
  fs.writeFileSync(`${objects}/old.pdf`,old,{mode:0o600});mc(['cp','/fixtures/old.pdf',`isolated/${bucket}/历史/old.pdf`]);
  const file=`${sourceRoot}/current.pdf`;fs.writeFileSync(file,fresh,{mode:0o600});const mtime=Math.trunc(fs.statSync(file).mtimeMs);
  const uuid=randomUUID(),key='历史/old.pdf',sourceDigest=hash(file);
  insert('data_file_resources',{id:800001,project_id:505,asset_uuid:uuid,original_name:'current.pdf',file_kind:'DRAWING',mime_type:'application/pdf',size_bytes:old.length,
    checksum:hash(old),storage_uri:`nas://${file}`,storage_provider:'NAS',storage_key:file,logical_directory_id:800000,logical_path:'current.pdf',process_status:'PROCESSED',source_state:'SOURCE_ACTIVE',created_by:1});
  insert('data_storage_objects',{id:800001,provider:'MINIO',bucket,object_key:key,etag:createHash('md5').update(old).digest('hex'),checksum:hash(old),content_type:'application/pdf',size_bytes:old.length,
    source_provider:'NAS',source_path_digest:sourceDigest,storage_state:'OBJECT_STORED',migration_status:'COMPLETED',last_verified_at:'2026-01-01 00:00:13'});
  insert('data_file_object_versions',{id:800001,file_id:800001,storage_object_id:800001,active:1,storage_state:'OBJECT_STORED',migration_status:'COMPLETED',checksum:hash(old),content_type:'application/pdf',size_bytes:old.length,last_verified_at:'2026-01-01 00:00:13'});
  insert('data_file_revisions',{id:800001,project_id:505,file_id:800001,revision_no:1,version_label:'V1',source_upload_session_id:run,original_name:'current.pdf',mime_type:'application/pdf',size_bytes:old.length,checksum:hash(old),status:'READY',uploaded_by:1});
  sql('UPDATE data_file_resources SET current_revision_id=800001 WHERE id=800001');
  insert('data_file_revision_objects',{project_id:505,file_id:800001,revision_id:800001,object_version_id:800001,binding_type:'OBJECTIFICATION_PROVEN',current_read:1});
  insert('data_file_source_bindings',{id:800001,file_id:800001,asset_uuid:uuid,project_id:505,mapping_id:800000,source_locator:file,source_path_digest:sourceDigest,size_bytes:old.length,
    source_mtime_millis:mtime-120000,checksum:hash(old),source_state:'SOURCE_ACTIVE',authority_mode:'NAS_SOURCE',content_state:'IN_SYNC',stable_observation_count:2,
    objectified_size_bytes:old.length,objectified_source_mtime_millis:mtime-120000,objectified_checksum:hash(old),row_version:1});
  insert('data_object_migration_tasks',{id:800001,project_id:505,file_id:800001,migration_status:'FAILED',completed_at:'2026-01-01 00:00:10'});
  insert('data_object_migration_tasks',{id:800002,project_id:505,file_id:800001,migration_status:'COMPLETED',target_object_id:800001,source_path_digest:sourceDigest,
    started_at:'2026-01-01 00:00:11',completed_at:'2026-01-01 00:00:12',last_verified_at:'2026-01-01 00:00:13'});
  const history=digestRows();
  const scans=[await scan(),await scan()];
  assert.equal(sql('SELECT content_state FROM data_file_source_bindings WHERE id=800001'),'CONTENT_CHANGE_READY');
  const status=await request('/api/data-steward/storage-objectification-autopilot/status');assert.equal(status.status,200,status.text);
  assert.equal(status.payload.data.eligibleCandidateCount,1,'Old FAILED history must not hide the new stable generation');
  pass('two real isolated NAS scans produce one eligible generation despite preserved FAILED history');
  if(scenario==='scanner-unavailable')cp('docker',['stop',avContainer]);
  if(scenario==='source-replaced-after-scan'){
    scanGateName=`${run}-scan-gate`;
    sql(`DELIMITER //\nCREATE TRIGGER fixture_scanned_content_gate BEFORE INSERT ON core_audit_logs FOR EACH ROW
      BEGIN IF NEW.action_code='storage.objectification.content-safety.verified' THEN
        SET @fixture_scan_gate=GET_LOCK(${escaped(scanGateName)},60);
        DO RELEASE_LOCK(${escaped(scanGateName)});
      END IF; END//\nDELIMITER ;`);
    scanGate=spawn('docker',['exec','-i','-e','MYSQL_PWD',dbContainer,'mysql','--unbuffered','-uroot','-N',db],
      {env:{...process.env,MYSQL_PWD:dbPassword},stdio:['pipe','pipe','pipe']});
    let output='';scanGate.stdout.on('data',bytes=>{output+=bytes.toString()});
    scanGate.stderr.on('data',()=>{});
    scanGate.stdin.write(`SELECT GET_LOCK(${escaped(scanGateName)},5);\n`);
    await wait(()=>output.trim()==='1','owned scan gate');
  }
  const started=await request('/api/data-steward/storage-objectification-autopilot:start',{confirmed:true});assert.equal(started.status,200,started.text);
  const ticks=await Promise.all(Array.from({length:10},()=>request('/api/data-steward/storage-objectification-autopilot:tick',{confirmed:true})));
  assert(ticks.every(r=>r.status===200));
  const scheduled=await request('/api/data-steward/storage-objectification-autopilot/status');
  save('scheduled-status',scheduled.payload);
  assert.equal(sql('SELECT COUNT(*) FROM data_objectification_jobs WHERE deleted=0'),'1',
    `Expected one queued job: ${JSON.stringify(scheduled.payload)}`);
  if(scenario==='source-replaced-after-scan'){
    await wait(()=>sql("SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE DB='generation_isolated' AND STATE='User lock'")==='1','completed-scan audit gate');
    sourceReplacement={gateObservedAt:new Date().toISOString(),gateWaiterCount:1,
      barrier:'BEFORE INSERT content-safety.verified after prepare returned',
      verifiedAuditRowsBeforeRelease:Number(sql("SELECT COUNT(*) FROM core_audit_logs WHERE action_code='storage.objectification.content-safety.verified'"))};
    const before=fs.statSync(file);const replacement=Buffer.from(fresh);replacement[20]^=1;
    fs.writeFileSync(file+'.replacement',replacement,{mode:0o600});
    fs.utimesSync(file+'.replacement',before.atimeMs/1000,before.mtimeMs/1000);
    fs.renameSync(file+'.replacement',file);const after=fs.statSync(file);
    assert.equal(after.size,before.size);assert.equal(Math.trunc(after.mtimeMs),Math.trunc(before.mtimeMs));assert.notEqual(after.ino,before.ino);
    Object.assign(sourceReplacement,{replacedAt:new Date().toISOString(),sameSize:true,sameMtimeMillis:true,differentInode:true,
      scannedChecksum:hash(fresh),replacementChecksum:hash(replacement),barrierReleasedAt:new Date().toISOString()});
    save('source-replacement',sourceReplacement);
    await releaseScanGate();
  }
  if(scenario!=='positive'){
    const coverageLimited=['scanner-file-limit','scanner-stream-limit'].includes(scenario);
    const expectedCode=coverageLimited?'STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED':
      scenario==='malware'?'STORAGE_CONTENT_SAFETY_REJECTED':scenario==='scanner-unavailable'?'STORAGE_CONTENT_SCANNER_UNAVAILABLE':'STORAGE_CONTENT_SOURCE_CHANGED';
    await wait(()=>sql('SELECT COALESCE(failure_code,\'\') FROM data_objectification_job_items WHERE file_id=800001')===expectedCode,'content-safety rejection');
    const observed=JSON.parse(sql("SELECT JSON_OBJECT('failureCode',failure_code,'itemStatus',item_status,'retryDisposition',retry_disposition) FROM data_objectification_job_items WHERE file_id=800001 ORDER BY id DESC LIMIT 1"));
    assert.equal(observed.failureCode,expectedCode);
    if(coverageLimited)assert.equal(observed.retryDisposition,'GOVERNANCE_REQUIRED');
    if(sourceReplacement){
      const audit=JSON.parse(sql("SELECT JSON_OBJECT('action',action_code,'checksum',JSON_UNQUOTE(JSON_EXTRACT(details_json,'$.checksum')),'observedAt',JSON_UNQUOTE(JSON_EXTRACT(details_json,'$.observedAt')),'createdAt',created_at) FROM core_audit_logs WHERE action_code='storage.objectification.content-safety.verified' ORDER BY id DESC LIMIT 1"));
      assert.equal(audit.checksum,hash(fresh));
      assert(Date.parse(audit.observedAt)<=Date.parse(sourceReplacement.gateObservedAt));
      Object.assign(sourceReplacement,{failureObservedAt:new Date().toISOString(),observedFailureCode:observed.failureCode,verifiedAudit:audit});
      save('source-replacement',sourceReplacement);
    }
    assert.equal(sql('SELECT current_revision_id FROM data_file_resources WHERE id=800001'),'800001');
    assert.equal(sql('SELECT COUNT(*) FROM data_file_revisions WHERE file_id=800001'),'1');
    assert.equal(sql('SELECT COUNT(*) FROM data_storage_objects'),'1');
    assert.equal(digestRows(),history);
    const objectCount=mc(['ls','--recursive','--json',`isolated/${bucket}`]).trim().split('\n').filter(Boolean).length;
    save('rejection-state',{scenario,expectedCode,observed,harnessSha256,physicalObjectCount:objectCount,currentRevision:800001,revisionCount:1,storageObjectCount:1});
    assert.equal(objectCount,1);
    await download(800001,namespace,old);
    assert.equal(fs.readdirSync(`${priv}/scan-temp`).length,0,'No scan replay may remain after a rejected attempt');
    pass(`${scenario} blocks publication and object upload; old revision and migration history unchanged`);
    save('result',{status:'PASS',scenario,jarSha256:expectedSha,openApiSha256,harnessSha256,groups:results,bodyBytes,formalBefore,formalAfter:await formal(),formalWrites:0,released:false});
  }else{
  await wait(()=>{
    const failure=sql("SELECT COALESCE(failure_code,'') FROM data_objectification_job_items WHERE file_id=800001 AND item_status='FAILED'");
    if(failure)throw Object.assign(Error(`Publication rejected: ${failure}`),{fatal:true});
    return sql('SELECT current_revision_id FROM data_file_resources WHERE id=800001')!=='800001';
  },'new immutable revision');
  await wait(()=>sql("SELECT COUNT(*) FROM data_objectification_jobs WHERE deleted=0 AND job_status IN('QUEUED','RUNNING')")==='0','queue completion');
  const revision=Number(sql('SELECT current_revision_id FROM data_file_resources WHERE id=800001'));
  assert.equal(sql('SELECT COUNT(*) FROM data_objectification_jobs WHERE deleted=0'),'1');
  assert.equal(sql('SELECT COUNT(*) FROM data_file_revisions WHERE file_id=800001'),'2');
  assert.equal(digestRows(),history);
  assert.equal(sql("SELECT COUNT(*) FROM core_audit_logs WHERE project_id=505 AND target_id='800001' AND action_code='storage.objectification.content-safety.verified'"),'1');
  pass('one real ClamAV-verified queue publication under ten concurrent ticks; historical failures retained');
  await download(800001,namespace,old);const latestUrl=await download(revision,namespace,fresh);
  pass('fixed V1 and fixed new revision return exact full bytes and exact Range slice/Content-Range');
  assert.equal(Number(sql('SELECT current_revision_id FROM data_file_resources WHERE id=800001')),revision);
  await downloadFrom('/api/data-steward/file-delivery/projects/505/files/800001/download-decisions','current',fresh);
  save('current-pointer',{fileId:800001,currentRevision:revision,expectedChecksum:hash(fresh),
    oldRevision:800001,oldChecksum:hash(old)});
  pass('separate current-version entry returns the current pointer bytes, not the historical fixed revision');
  await scan();await scan();await request('/api/data-steward/storage-objectification-autopilot:tick',{confirmed:true});
  assert.equal(sql('SELECT COUNT(*) FROM data_objectification_jobs WHERE deleted=0'),'1');
  assert.equal(sql('SELECT COUNT(*) FROM data_file_revisions WHERE file_id=800001'),'2');assert.equal(digestRows(),history);
  pass('repeat NAS scans and tick preserve version/object idempotency');
  const wrong=await request(`/api/data-steward/file-delivery/projects/506/files/800001/revisions/lrh_${hash(`${namespace}:R:${revision}`)}/download-decisions`,{},employee,{'Idempotency-Key':randomUUID()});
  assert([403,404].includes(wrong.status));
  sql('UPDATE core_user_project_roles SET deleted=1 WHERE user_id=700 AND project_id=505');
  const withdrawn=await request(`/api/data-steward/file-delivery/projects/505/files/800001/revisions/lrh_${hash(`${namespace}:R:${revision}`)}/download-decisions`,{},employee,{'Idempotency-Key':randomUUID()});
  assert([403,404].includes(withdrawn.status));
  const revoked=await fetch(base+latestUrl,{signal:AbortSignal.timeout(15000)});assert([401,403,404].includes(revoked.status));
  pass('cross-project and revoked employee access fail closed including an existing ticket');
  if(maintenance){
    const drained=await request('/api/data-steward/file-maintenance:drain',await maintenanceCommand());
    assert.equal(drained.status,200,drained.text);
    await wait(async()=>{const s=await request('/api/data-steward/file-maintenance');
      return s.payload.data?.work.mode==='QUIESCENT'&&s.payload.data.work.activeWork===0},'all admitted file work completed');
    const before=sql('SELECT COUNT(*) FROM data_asset_scan_tasks');
    const denied=await request('/api/data-steward/assets/nas-scans',{rootCode:'ISOLATED_GENERATION',rootPath:sourceRoot,projectId:505,recursive:true});
    assert.equal(denied.status,503);assert.equal(sql('SELECT COUNT(*) FROM data_asset_scan_tasks'),before);
    const command=await maintenanceCommand();
    const stale=await request('/api/data-steward/file-maintenance:resume',{...command,buildSha256:'0'.repeat(64)});
    assert.equal(stale.status,409,stale.text);
    const reopened=await request('/api/data-steward/file-maintenance:resume',command);
    assert.equal(reopened.status,200,reopened.text);assert.equal(reopened.payload.data.work.mode,'OPEN');
    pass('real queue and publication drain to zero; stale build cannot resume; authenticated exact generation resumes');
  }
  assert(bodyBytes<50000000);assert.deepEqual(await formal(),formalBefore);
  save('result',{status:'PASS',jarSha256:expectedSha,openApiSha256,harnessSha256,groups:results,scans,oldRevision:800001,newRevision:revision,bodyBytes,
    assertionModuleSha256,readEvidence,
    formalBefore,formalAfter:await formal(),formalWrites:0,released:false,maintenanceEnabled:maintenance,
    scope:'ISOLATED_FULL_PUBLICATION_AND_FIXED_READS'});
  }
}catch(error){save('failure',{message:secrets.reduce((s,k)=>s.replaceAll(k,'[REDACTED_SECRET]'),error.message),groups:results,released:false});console.error('ISOLATED_PUBLICATION_FAIL: '+error.message);process.exitCode=1}
finally{
  await releaseScanGate();
  if(app&&app.exitCode===null){app.kill('SIGTERM');await Promise.race([new Promise(r=>app.once('exit',r)),sleep(15000)]);if(app.exitCode===null){app.kill('SIGKILL');await new Promise(r=>app.once('exit',r))}}
  let cleaned=true;
  for(const name of containers.reverse()){try{assert.equal(cp('docker',['inspect','--format','{{index .Config.Labels "com.zhuoyu.isolated-run"}}',name]).trim(),run);cp('docker',['rm','--force','--volumes',name])}catch{cleaned=false;process.exitCode=1}}
  fs.rmSync(priv,{recursive:true,force:true});
  let formalAfter;try{formalAfter=await formal();if(formalBefore)assert.deepEqual(formalAfter,formalBefore)}catch{process.exitCode=1}
  save('cleanup',{ownedResourcesRemoved:cleaned,privateFixturesRemoved:!fs.existsSync(priv),port18184Released:listeners(18184)==='',formalBefore,formalAfter,formalWrites:0});
  console.log(`Evidence: ${root}`);
}
