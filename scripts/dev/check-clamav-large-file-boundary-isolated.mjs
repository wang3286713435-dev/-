import assert from 'node:assert/strict';
import fs from 'node:fs';
import net from 'node:net';
import {createHash,randomBytes} from 'node:crypto';
import {execFileSync,spawnSync} from 'node:child_process';
import {setTimeout as sleep} from 'node:timers/promises';
import {scanSyntheticStream} from './clamav-boundary-protocol.mjs';

process.umask(0o077);
const MiB=1024*1024;
const image='sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7';
const run=`clamav-boundary-${Date.now()}-${randomBytes(3).toString('hex')}`;
const root=`/Users/vc/.zhuoyu-delivery/acceptance/${run}`;
const privateDir=`${root}/private`,evidence=`${root}/evidence`;
for(const dir of [privateDir,evidence])fs.mkdirSync(dir,{recursive:true,mode:0o700});
const hash=data=>createHash('sha256').update(data).digest('hex');
const cp=(bin,args)=>execFileSync(bin,args,{encoding:'utf8',timeout:60000,maxBuffer:4*MiB,stdio:['ignore','pipe','pipe']});
const save=(name,value)=>fs.writeFileSync(`${evidence}/${name}.json`,JSON.stringify(value,null,2)+'\n',{mode:0o600});
const own=new Set(),results=[];
let before,formalScannerBefore;
const listener=port=>spawnSync('lsof',['-nP',`-tiTCP:${port}`,'-sTCP:LISTEN'],{encoding:'utf8'}).stdout.trim();
async function formal() {
  const pid=listener(8080);assert.equal(pid,'72572','Formal baseline drift; do not continue');
  const commandSha256=hash(cp('ps',['-ww','-p',pid,'-o','command=']));
  assert.equal(commandSha256,'783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341');
  const response=await fetch('http://127.0.0.1:8080/actuator/health',{signal:AbortSignal.timeout(15000)});
  assert.equal(response.status,200);assert.equal((await response.json()).status,'UP');
  return {pid,commandSha256,health:'UP'};
}
function scannerIdentity() {
  return JSON.parse(cp('docker',['inspect','--format',
    '{"id":{{json .Id}},"startedAt":{{json .State.StartedAt}},"image":{{json .Image}},"running":{{json .State.Running}}}',
    'zhuoyu-datahub-clamav']));
}
function command(port,value) {
  return new Promise((resolve,reject)=>{
    const socket=net.createConnection({host:'127.0.0.1',port});let response='';
    socket.setTimeout(2000,()=>socket.destroy(Error('owned scanner command timeout')));
    socket.on('error',reject);socket.on('connect',()=>socket.write(`z${value}\0`));
    socket.on('data',part=>{response+=part.toString();if(response.includes('\0')){socket.destroy();resolve(response.split('\0')[0]);}});
    socket.on('close',()=>{if(!response.includes('\0'))reject(Error('incomplete command response'));});
  });
}
function remove(name) {
  assert(own.has(name));
  assert.equal(cp('docker',['inspect','--format','{{index .Config.Labels "com.zhuoyu.isolated-run"}}',name]).trim(),run);
  cp('docker',['rm','--force','--volumes',name]);own.delete(name);
}
const eicar=Buffer.from('X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*');
const canary=Buffer.from('NAS_ISOLATED_BOUNDARY_CANARY_20261031_ONLY');
const canarySignature=`Nas-Isolated-Tail-Canary:0:*:${canary.toString('hex')}\n`;
const databaseSetup='mkdir /tmp/isolated-db; for f in /official-signatures/*.cvd /official-signatures/*.cld; do if [ -f "$f" ]; then ln -s "$f" "/tmp/isolated-db/$(basename "$f")"; fi; done; ln -s /isolation-signatures/tail.ndb /tmp/isolated-db/tail.ndb; exec /usr/sbin/clamd --config-file=/etc/clamd-isolated.conf';
const configs=[
  {id:'transport-100-file-100',stream:100,file:100,alert:false,cases:[
    {id:'small-eicar',size:68,tail:eicar,expect:/Eicar.*FOUND$/i},
    {id:'small-custom-canary',size:MiB,tail:canary,expect:/Nas-Isolated-Tail-Canary.*FOUND$/i},
    {id:'exact-100m-benign',size:100*MiB,expect:/^stream: OK$/i},
    {id:'above-100m-transport',size:100*MiB+1,expect:/INSTREAM size limit exceeded.*ERROR$/i}]},
  {id:'transport-200-file-100-alert-off',stream:200,file:100,alert:false,cases:[
    {id:'above-100m-tail-canary-observation',size:101*MiB,tail:canary}]},
  {id:'transport-200-file-100-alert-on',stream:200,file:100,alert:true,cases:[
    {id:'above-100m-explicit-limit',size:101*MiB,tail:canary,expect:/Heuristics\.Limits\.Exceeded.*FOUND$/i}]},
  {id:'transport-200-file-200-alert-on',stream:200,file:200,alert:true,cases:[
    {id:'above-100m-benign',size:101*MiB,expect:/^stream: OK$/i},
    {id:'above-100m-tail-custom-canary',size:101*MiB,tail:canary,expect:/Nas-Isolated-Tail-Canary.*FOUND$/i}]}
];
try {
  assert(!process.env.DOCKER_HOST,'No Docker endpoint override allowed');
  assert(cp('docker',['context','inspect','--format','{{.Endpoints.docker.Host}}']).trim().startsWith('unix://'));
  before=await formal();formalScannerBefore=scannerIdentity();assert(formalScannerBefore.running);
  save('before',{at:new Date().toISOString(),formal:before,formalScanner:formalScannerBefore});
  for(const file of ['check-clamav-large-file-boundary-isolated.mjs','clamav-boundary-protocol.mjs'])
    fs.copyFileSync(new URL(file,import.meta.url),`${evidence}/executed-${file}`);
  fs.mkdirSync(`${privateDir}/signatures`,{mode:0o700});
  fs.writeFileSync(`${privateDir}/signatures/tail.ndb`,canarySignature,{mode:0o600});
  fs.writeFileSync(`${evidence}/tail.ndb`,canarySignature,{mode:0o600});
  for(const config of configs) {
    const name=`${run}-${config.id}`;
    const text=`Foreground yes\nTCPSocket 3310\nTCPAddr 0.0.0.0\nDatabaseDirectory /tmp/isolated-db\nTemporaryDirectory /tmp\nStreamMaxLength ${config.stream}M\nMaxFileSize ${config.file}M\nMaxScanSize 400M\nAlertExceedsMax ${config.alert?'yes':'no'}\nMaxThreads 1\nMaxQueue 2\nConcurrentDatabaseReload no\nSelfCheck 0\nReadTimeout 60\n`;
    const configPath=`${privateDir}/${config.id}.conf`;
    fs.writeFileSync(configPath,text,{mode:0o600});
    fs.writeFileSync(`${evidence}/${config.id}.conf`,text,{mode:0o600});
    cp('docker',['run','--detach','--pull=never','--name',name,'--label',`com.zhuoyu.isolated-run=${run}`,
      '--memory=2g','--cpus=1','--publish','127.0.0.1::3310',
      '--mount','type=volume,src=zhuoyu-datahub-clamav-db,dst=/official-signatures,readonly',
      '--mount',`type=bind,src=${privateDir}/signatures,dst=/isolation-signatures,readonly`,
      '--mount',`type=bind,src=${configPath},dst=/etc/clamd-isolated.conf,readonly`,
      '--entrypoint','/bin/sh',image,'-ec',databaseSetup]);own.add(name);
    const port=Number(cp('docker',['port',name,'3310/tcp']).trim().split(':').at(-1));
    assert(port!==3310&&port!==8080&&port!==18184);
    let ready=false;
    for(let attempt=0;attempt<180;attempt++) {
      try {ready=(await command(port,'PING'))==='PONG';} catch {}
      if(ready)break;
      assert.equal(cp('docker',['inspect','--format','{{.State.Running}}',name]).trim(),'true','owned scanner exited');
      await sleep(1000);
    }
    assert(ready,'owned scanner startup timed out');
    const identity=JSON.parse(cp('docker',['inspect','--format',
      '{"image":{{json .Image}},"args":{{json .Args}},"mounts":{{json .Mounts}},"ports":{{json .NetworkSettings.Ports}}}',name]));
    assert.equal(identity.image,image);
    assert(identity.mounts.every(mount=>mount.RW===false));
    assert.equal(identity.ports['3310/tcp'][0].HostIp,'127.0.0.1');
    const version=await command(port,'VERSION');
    save(`${config.id}-identity`,{configSha256:hash(text),canarySignatureSha256:hash(canarySignature),version,identity});
    for(const sample of config.cases) {
      const result=await scanSyntheticStream(port,sample.size,sample.tail);
      const row={config:config.id,sample:sample.id,...result,expectedPattern:sample.expect?.source??null,
        expectedMatched:sample.expect?sample.expect.test(result.response):null};
      results.push(row);save('results',results);
      console.log(`${config.id}/${sample.id}: ${result.response} (${result.elapsedMs}ms)`);
      if(sample.expect)assert(row.expectedMatched,'Scanner response differs from the declared boundary check');
    }
    fs.writeFileSync(`${evidence}/${config.id}.log`,cp('docker',['logs',name]),{mode:0o600});
    remove(name);
  }
  save('outcome',{status:'BOUNDARY_EXPERIMENT_PASS',completedAt:new Date().toISOString(),cases:results.length,
    limits:'Synthetic byte-stream boundaries only; not arbitrary formats, archives, NAS publication or formal release.'});
} catch(error) {
  process.exitCode=1;save('outcome',{status:'FAILED',message:String(error.message),cases:results.length});
  console.error(error.message);
} finally {
  let cleaned=true;
  for(const name of [...own]) {
    try {fs.writeFileSync(`${evidence}/${name}-failure.log`,cp('docker',['logs',name]),{mode:0o600});remove(name);}
    catch(error) {cleaned=false;console.error(`Owned cleanup failed: ${error.message}`);}
  }
  try {
    const after=await formal(),formalScannerAfter=scannerIdentity();
    if(before)assert.deepEqual(after,before);
    if(formalScannerBefore)assert.deepEqual(formalScannerAfter,formalScannerBefore);
    save('after',{at:new Date().toISOString(),formal:after,formalScanner:formalScannerAfter});
  } catch(error) {cleaned=false;save('formal-check-failure',{message:error.message});}
  fs.rmSync(privateDir,{recursive:true,force:true});
  save('cleanup',{ownedContainersRemoved:own.size===0,privateDirectoryRemoved:!fs.existsSync(privateDir),formalChecksPassed:cleaned});
  if(!cleaned)process.exitCode=1;
  const members=fs.readdirSync(evidence).sort().map(name=>{
    const content=fs.readFileSync(`${evidence}/${name}`);fs.chmodSync(`${evidence}/${name}`,0o400);
    return {name,bytes:content.length,sha256:hash(content)};
  });
  save('manifest',{run,image,members});fs.chmodSync(`${evidence}/manifest.json`,0o400);
  console.log(`Evidence: ${evidence}`);
}
