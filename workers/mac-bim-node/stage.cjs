'use strict';

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const {execFile} = require('node:child_process');
const {performance} = require('node:perf_hooks');

const MiB = 1024 * 1024;
const GiB = 1024 * MiB;
const IFC = {
  ref: 'zhuoyu-ifc-worker@sha256:8817f4ca8ee30f47f99bdd02627c79581732302355f0cc0043eb6a0599d49b91',
  leaf: 'sha256:8817f4ca8ee30f47f99bdd02627c79581732302355f0cc0043eb6a0599d49b91',
  build: 'git-c54f6574be04fa3c5bc37e444af1d77b5849b8cf'
};
const FRAGMENTS = {
  ref: 'sha256:5e9490827eb520a85d0f9c5fd005d58dbd6ddf5944834ce80f73c3ac46c12032',
  leaf: 'sha256:5e9490827eb520a85d0f9c5fd005d58dbd6ddf5944834ce80f73c3ac46c12032'
};
const hex64 = /^[0-9a-f]{64}$/;
const EVIDENCE_FILES = ['component-index.json','manifest.json','model-metadata.json','quality-report.json'];
const PACKAGE_FILES = [...EVIDENCE_FILES, 'model.frag','preview.png','properties.json','relations.json','thumbnail.png'];

class StageError extends Error {
  constructor(code, exitCode = 75) {
    super('MAC_IFC_' + code);
    this.exitCode = exitCode;
  }
}
function requireValue(ok, code, exitCode = 75) {
  if (!ok) throw new StageError(code, exitCode);
}
function boundedInt(value, low, high) {
  return Number.isSafeInteger(value) && value >= low && value <= high;
}
function namesEqual(names, expected) {
  return names.length === expected.length && expected.every(name => names.includes(name));
}

function validateFields(p) {
  const keys = ['stage','attemptRoot','source','output','sourceSize','sourceSha256','memoryMiB','cpuCount',
    'timeoutSeconds','scopeHash','markerHash','modelId','daemonId','socketIdentity'];
  requireValue(p && typeof p === 'object' && !Array.isArray(p), 'PLAN', 66);
  const optionalEvidence = p.stage !== 'candidate' && p.evidence == null;
  requireValue(keys.every(key => Object.hasOwn(p,key)) &&
    Object.keys(p).every(key => keys.includes(key) || key === 'evidence') &&
    ['evidence','candidate','probe'].includes(p.stage) &&
    [p.sourceSha256,p.scopeHash,p.socketIdentity].every(s => typeof s === 'string' && hex64.test(s)) &&
    typeof p.markerHash === 'string' && /^sha256:[a-f0-9]{64}$/.test(p.markerHash) &&
    (optionalEvidence || (p.stage === 'candidate' && typeof p.evidence === 'string')) &&
    typeof p.modelId === 'string' && /^model-[1-9]\d{0,18}-revision-[1-9]\d{0,18}$/.test(p.modelId) &&
    typeof p.daemonId === 'string' && /^[A-Za-z0-9][A-Za-z0-9:._-]{7,127}$/.test(p.daemonId) &&
    boundedInt(p.sourceSize,1,p.stage === 'probe' ? 4*GiB : GiB) &&
    boundedInt(p.memoryMiB,256,10240) && boundedInt(p.cpuCount,1,8) &&
    boundedInt(p.timeoutSeconds,1,14400), 'PLAN', 66);
}

function canonical(p) {
  requireValue(typeof p === 'string' && p.length <= 4096 && path.isAbsolute(p) &&
    !/[\x00-\x1f,]/.test(p) && path.normalize(p) === p && fs.realpathSync(p) === p, 'PATH', 66);
  return p;
}
function privateDirectory(dir, rootDevice) {
  const st = fs.lstatSync(canonical(dir));
  requireValue(st.isDirectory() && st.uid === process.getuid() && (st.mode & 0o077) === 0 &&
    (rootDevice === undefined || st.dev === rootDevice), 'PATH', 66);
  return st;
}
function stableFile(file, maxSize, device, sealed) {
  const st = fs.lstatSync(canonical(file), {bigint:true});
  requireValue(st.isFile() && st.nlink === 1n && st.dev === BigInt(device) && st.size > 0n &&
    st.size <= BigInt(maxSize) && (!sealed || (st.uid === BigInt(process.getuid()) && (st.mode & 0o222n) === 0n)),
    'SOURCE', 66);
  return st;
}
function fileKey(st) {
  return [st.dev, st.ino, st.size, st.mtimeNs, st.ctimeNs].join(':');
}
function verifyFiles(dir, names, perFile, total, dev) {
  requireValue(namesEqual(fs.readdirSync(dir),names), 'FILES', 66);
  let size = 0;
  for (const name of names) size += Number(stableFile(path.join(dir,name), perFile, dev,false).size);
  requireValue(size <= total,'FILE_SIZE',66);
}

async function inspectPlan(p, assertLease) {
  validateFields(p);
  scratchMiB(p); // Reject insufficient scratch before reading a large source or contacting Docker.
  const root = canonical(p.attemptRoot);
  const dev = privateDirectory(root).dev;
  const marker = path.join(root,'.bim-lw-cleanup');
  const markerSt = stableFile(marker,64,dev,true);
  const nonce = fs.readFileSync(marker);
  requireValue((markerSt.mode & 0o777n) === 0o400n && markerSt.size === 64n &&
    /^[a-f0-9]{64}$/.test(nonce.toString('ascii')) &&
    'sha256:' + crypto.createHash('sha256').update(nonce).digest('hex') === p.markerHash,'MARKER',66);
  privateDirectory(path.join(root,'input'),dev);
  privateDirectory(path.join(root,'output'),dev);
  requireValue(path.dirname(p.output) === path.join(root,'output'), 'PATH', 66);
  privateDirectory(p.output,dev);
  const sealed = p.stage === 'probe';
  const source = path.join(root,sealed ? 'input/sealed-probe/model.frag' : 'input/source.ifc');
  requireValue(p.source === source, 'PATH', 66);
  if (sealed) privateDirectory(path.dirname(source),dev);
  const before = stableFile(source,p.sourceSize,dev,true);
  requireValue(Number(before.size) === p.sourceSize, 'SOURCE', 66);
  requireValue(namesEqual(fs.readdirSync(p.output),sealed ? ['probe-result'] : []), 'OUTPUT', 66);
  if (sealed) {
    const dest = path.join(p.output,'probe-result');
    privateDirectory(dest,dev);
    requireValue(fs.readdirSync(dest).length === 0, 'OUTPUT', 66);
  }
  if (p.stage === 'candidate') {
    const {dir: parent, base} = path.parse(p.evidence);
    requireValue(base === 'ifcopenshell' && path.dirname(parent) === path.join(root,'output') &&
      parent !== p.output, 'PATH', 66);
    privateDirectory(parent,dev);
    canonical(p.evidence);
    requireValue(fs.lstatSync(p.evidence).isDirectory() && fs.statSync(p.evidence).dev === dev, 'PATH',66);
    verifyFiles(p.evidence, EVIDENCE_FILES,64*MiB,192*MiB,dev);
  }
  const hash = crypto.createHash('sha256');
  const stream = fs.createReadStream(source, {flags: fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW, highWaterMark:MiB});
  for await (const chunk of stream) {
    assertLease();
    hash.update(chunk);
  }
  const key = fileKey(before);
  requireValue(fileKey(stableFile(source,p.sourceSize,dev,true)) === key && hash.digest('hex') === p.sourceSha256,
    'SOURCE', 66);
  return {source, dev, key};
}


function recipe(p) {
  const source = (dest) => ({path:p.source,dest,readOnly:true,directory:false});
  const output = (dest) => ({path:p.output,dest,readOnly:false,directory:true});
  const nodeHeap = '--env=NODE_OPTIONS=--max-old-space-size=' + Math.min(6144, Math.floor(p.memoryMiB * 0.75));
  if (p.stage === 'evidence') {
    return {
      image:IFC,
      mounts:[source('/attempt/input/source.ifc'),output('/attempt/evidence')],
      extra:['--entrypoint=/usr/local/bin/zhuoyu-ifc-evidence','--env=PYTHONUNBUFFERED=1','--env=PYTHONDONTWRITEBYTECODE=1','--env=BIM_LW_GEOM_THREADS='+p.cpuCount],
      cmd:['--attempt-root','/attempt','--source','input/source.ifc','--output','evidence/ifcopenshell','--worker-build-id',IFC.build],
      dir:'ifcopenshell', names:EVIDENCE_FILES, maxFile:64*MiB, maxTotal:192*MiB
    };
  }
  if (p.stage === 'candidate') {
    return {
      image:FRAGMENTS,
      mounts:[source('/input/source.ifc'),{path:p.evidence,dest:'/evidence',readOnly:true,directory:true},output('/output')],
      extra:[nodeHeap],
      cmd:['/app/dist/src/candidate-bootstrap.js','--input','/input/source.ifc','--evidence','/evidence',
        '--output','/output/candidate-package','--worker-build-id',FRAGMENTS.leaf,'--ifc-image-digest',IFC.leaf,
        '--model-id',p.modelId,'--properties-encoding','compact'],
      dir:'candidate-package', names:PACKAGE_FILES, maxFile:GiB, maxTotal:GiB+MiB
    };
  }
  return {
    image:FRAGMENTS, mounts:[source('/input/model.frag'),output('/output')], extra:[nodeHeap],
    cmd:['/app/dist/src/fragments-probe-cli.js','--input-root','/input','--input','/input/model.frag',
      '--output-root','/output','--output','/output/probe-result/result.json','--expected-sha256',p.sourceSha256,
      '--expected-size',String(p.sourceSize),'--worker-build-id',FRAGMENTS.leaf],
    dir:'probe-result', names:['result.json'], maxFile:128*MiB, maxTotal:128*MiB
  };
}

function pidBudget(p) {
  return p.memoryMiB <= 512 && p.cpuCount === 1 ? 32 : (p.cpuCount > 4 ? 128 : 64);
}

function scratchMiB(p) {
  const standard = Math.min(512,Math.max(16,Math.floor(p.memoryMiB/16)));
  if (p.stage !== 'evidence') return standard;
  // The Python evidence worker snapshots the whole IFC in /tmp. Preserve its ordinary 16 MiB
  // of temporary space and leave at least three quarters of the cgroup memory to the converter.
  const needed = Math.ceil(p.sourceSize/MiB)+16;
  requireValue(needed <= Math.floor(p.memoryMiB/4), 'SNAPSHOT_BUDGET');
  return Math.max(standard,needed);
}

function createArgs(p,spec,name,labels) {
  const mem = p.memoryMiB + 'm';
  // Evidence uses the same container for its private source copy and its four output files.
  const fileLimit = p.stage === 'evidence' ? Math.max(spec.maxFile,p.sourceSize) : spec.maxFile;
  const args = ['container','create','--pull=never','--platform=linux/arm64','--name='+name,
    '--read-only','--network=none','--user=65532:65532','--ipc=none','--cap-drop=ALL',
    '--security-opt=no-new-privileges','--restart=no','--log-driver=none','--cpus='+p.cpuCount,
    '--memory='+mem,'--memory-swap='+mem,'--pids-limit='+pidBudget(p),'--tmpfs=/tmp:rw,noexec,nosuid,nodev,size='+
    scratchMiB(p)+'m,mode=1777','--ulimit=nofile=1024:1024',
    '--ulimit=fsize='+fileLimit+':'+fileLimit,'--env=HOME=/tmp','--env=TMPDIR=/tmp'];
  for (const k of ['HTTP_PROXY','HTTPS_PROXY','FTP_PROXY','ALL_PROXY','NO_PROXY']) {
    args.push('--env='+k+'=','--env='+k.toLowerCase()+'=');
  }
  for (const [key,value] of Object.entries(labels)) args.push('--label',key+'='+value);
  for (const m of spec.mounts) {
    args.push('--mount=type=bind,src='+m.path+',dst='+m.dest+
      (m.directory ? ',bind-recursive=disabled' : '')+(m.readOnly ? ',readonly' : ''));
  }
  return [...args,...spec.extra,spec.image.ref,...spec.cmd];
}

function uniqueDescription(text) {
  const rows = JSON.parse(text);
  requireValue(Array.isArray(rows) && rows.length === 1, 'INSPECT');
  return rows[0];
}

function checkOwned(c, id, name, labels) {
  requireValue(c.Id === id && c.Name === '/'+name &&
    Object.entries(labels).every(([k,v]) => c.Config?.Labels?.[k] === v), 'OWNERSHIP');
}
function checkSandbox(c,p,spec) {
  const h = c.HostConfig;
  requireValue(c.State.Status === 'created' && c.Config.Image === spec.image.ref &&
    c.ImageManifestDescriptor?.digest === spec.image.leaf && c.Config.User === '65532:65532' &&
    h.NetworkMode === 'none' && h.ReadonlyRootfs && !h.Privileged && h.IpcMode === 'none' &&
    namesEqual(h.CapDrop || [],['ALL']) && !(h.CapAdd?.length) && !(h.Devices?.length) &&
    h.SecurityOpt?.some(s => s === 'no-new-privileges' || s === 'no-new-privileges:true') &&
    h.Memory === p.memoryMiB*MiB && h.MemorySwap === h.Memory && h.PidsLimit === pidBudget(p) &&
    h.NanoCpus === p.cpuCount*1e9 && h.LogConfig?.Type === 'none' && h.RestartPolicy?.Name === 'no',
    'SANDBOX');
  requireValue(c.Mounts.length === spec.mounts.length && spec.mounts.every(m => c.Mounts.some(v =>
    v.Source === m.path && v.Type === 'bind' && v.Destination === m.dest && v.RW === !m.readOnly)), 'MOUNTS');
}

async function runStage(p, io) {
  let submitted = false;
  let id;
  const token = crypto.randomBytes(16).toString('hex');
  const name = 'zy-mac-ifc-'+token;
  const labels = {
    'com.zhuoyu.bim-lw.scope-hash':p.scopeHash,
    'com.zhuoyu.bim-lw.cleanup-marker-hash':p.markerHash,
    'com.zhuoyu.bim-lw.mac-stage':p.stage,
    'com.zhuoyu.bim-lw.mac-execution':token
  };
  async function ownedContainer() {
    const c = uniqueDescription(await io.command(['container','inspect',id]));
    checkOwned(c,id,name,labels);
    return c;
  }
  try {
    const loc = await inspectPlan(p,io.assertLease);
    const spec = recipe(p);
    io.assertLease();
    await io.ensureEngine();
    const image = uniqueDescription(await io.command(['image','inspect','--platform=linux/arm64',spec.image.ref]));
    requireValue(image.Os === 'linux' && image.Architecture === 'arm64' && image.Descriptor?.digest === spec.image.leaf, 'IMAGE');
    const create = createArgs(p,spec,name,labels);
    io.note('PREPARED', name, null);
    await io.ensureEngine();
    io.assertLease();
    submitted = true;
    id = (await io.command(create)).trim();
    requireValue(hex64.test(id), 'UNKNOWN_CREATE');
    io.note('CREATED', name, id);
    io.assertLease();
    const c = await ownedContainer();
    checkSandbox(c,p,spec);
    requireValue(fileKey(stableFile(p.source,p.sourceSize,loc.dev,true)) === loc.key,'SOURCE',66);
    io.note('STARTING', name, id);
    await io.ensureEngine();
    io.assertLease();
    await io.command(['container','start',id]);
    while (true) {
      io.assertLease();
      const live = await ownedContainer();
      if (live.State.Status === 'exited') {
        requireValue(!live.State.OOMKilled,'MEMORY');
        const code = live.State.ExitCode;
        requireValue(code === 0,'CONVERTER_EXIT',code === 2 ? 66 : 75);
        break;
      }
      requireValue(live.State.Status === 'running','STATE');
      await new Promise(resolve => setTimeout(resolve,450));
    }
    io.assertLease();
    requireValue(fileKey(stableFile(p.source,p.sourceSize,loc.dev,true)) === loc.key,'SOURCE',66);
    requireValue(namesEqual(fs.readdirSync(p.output),[spec.dir]), 'OUTPUT', 66);
    const resultDir = canonical(path.join(p.output,spec.dir));
    requireValue(fs.lstatSync(resultDir).isDirectory() && fs.statSync(resultDir).dev === loc.dev,'OUTPUT',66);
    verifyFiles(resultDir,spec.names,spec.maxFile,spec.maxTotal,loc.dev);
  } finally {
    if (!submitted) {
      io.clean();
    } else if (typeof id === 'string' && hex64.test(id)) {
      // A changed daemon, incomplete create reply or foreign label leaves the launch fence open.
      await io.ensureEngine();
      const c = await ownedContainer();
      if (c.State.Running) {
        await io.ensureEngine();
        await io.command(['container','stop','--time=1',id]);
      }
      await io.ensureEngine();
      const stopped = await ownedContainer();
      requireValue(!stopped.State.Running,'CLEANUP');
      await io.command(['container','rm',id]);
      await io.ensureEngine();
      requireValue((await io.command(['container','ls','-a','--no-trunc','-q','--filter','id='+id])).trim() === '', 'CLEANUP');
      io.note('REMOVED', name, id);
      io.clean();
    }
  }
}

function socketHash(socket) {
  const st = fs.lstatSync(socket,{bigint:true});
  requireValue(st.isSocket() && fs.realpathSync(socket) === socket, 'SOCKET');
  return crypto.createHash('sha256').update('MAC_DOCKER_SOCKET_V1\n'+
    ['dev','ino','uid','gid','mode','ctimeNs'].map(k=>String(st[k])).join('|')+'\n').digest('hex');
}

function storedNote(dir,p,state,name,id) {
  const temp = path.join(dir,'receipt-'+crypto.randomBytes(8).toString('hex'));
  const fd = fs.openSync(temp, 'wx', 0o600);
  try {
    fs.writeFileSync(fd,JSON.stringify({state,stage:p.stage,scopeHash:p.scopeHash,markerHash:p.markerHash,
      socketIdentity:p.socketIdentity,daemonId:p.daemonId,name,id,at:new Date().toISOString()})+'\n');
    fs.fsyncSync(fd);
  } finally { fs.closeSync(fd); }
  fs.renameSync(temp,path.join(dir,'receipt.json'));
  const directory = fs.openSync(dir,'r');
  try { fs.fsyncSync(directory); } finally { fs.closeSync(directory); }
}

function localDocker(executable,socket,control,p,lease,clean) {
  const binary = fs.realpathSync(executable);
  requireValue(path.isAbsolute(executable) && path.isAbsolute(socket) &&
    fs.statSync(binary).isFile() && (fs.statSync(binary).mode & 0o022) === 0, 'CLI');
  function command(args) {
    requireValue(socketHash(socket) === p.socketIdentity,'SOCKET');
    return new Promise((resolve,reject) => {
      execFile(binary,['--config',path.join(control,'docker-config'),'--host','unix://'+socket,...args],
        {env:{PATH:'/usr/bin:/bin',LANG:'C',LC_ALL:'C'},encoding:'utf8',timeout:3000,
          maxBuffer:256*1024,killSignal:'SIGKILL'},(err,out) => {
          if (err) reject(new StageError('ENGINE_IO'));
          else resolve(out);
        });
    });
  }
  async function ensureEngine() {
    const id = await command(['info','--format','{{.ID}}']);
    requireValue(id.trim() === p.daemonId && socketHash(socket) === p.socketIdentity, 'ENGINE_CHANGED');
  }
  return {command,ensureEngine,assertLease:lease,clean,note:(state,name,id) => storedNote(control,p,state,name,id)};
}

// The pipe carries a bounded plan once, then single-byte renewal lines from the original Java attempt.
function authorityPipe(input, clock = () => performance.now()) {
  let plan, wake, rejectPlan, pending = '', lost = false;
  let lastPulse = clock();
  let deadline = Infinity;
  const first = new Promise((resolve,reject) => { wake=resolve; rejectPlan=reject; });
  function lose() {
    lost=true;
    if (!plan) rejectPlan(new StageError('LEASE',77));
  }
  const timer = setTimeout(lose,3000);
  function assertSubscription(now) {
    requireValue(!lost && now-lastPulse < 3000,'LEASE',77);
  }
  function assertLease() {
    const now = clock();
    assertSubscription(now);
    requireValue(now < deadline,'TIMEOUT');
  }
  function data(chunk) {
    try {
      pending += chunk;
      let end;
      while ((end=pending.indexOf('\n')) >= 0) {
        requireValue(end <= 16384,'FRAME',66);
        const line=pending.slice(0,end);
        pending=pending.slice(end+1);
        if (!plan) {
          const parsed=JSON.parse(line);
          validateFields(parsed);
          plan=parsed;
          lastPulse=clock();
          deadline=lastPulse+plan.timeoutSeconds*1000;
          clearTimeout(timer);
          wake(plan);
        } else {
          // A valid pulse renews the subscription only. The stage keeps its original deadline.
          const now = clock();
          assertSubscription(now);
          requireValue(line === '1','LEASE',77);
          lastPulse=now;
        }
      }
      requireValue(pending.length <= (plan ? 1 : 16384),'FRAME',66);
    } catch (error) {
      lost=true;
      if (!plan) rejectPlan(error);
    }
  }
  input.setEncoding('utf8');
  input.on('data',data);
  input.on('end',lose);
  input.on('error',lose);
  return {first,assertLease,lose,close() {
    clearTimeout(timer);
    input.removeListener('data',data);
    input.removeListener('end',lose);
    input.removeListener('error',lose);
    input.pause();
  }};
}

async function main() {
  const pipe=authorityPipe(process.stdin);
  let insideLifecycle = false;
  let clean = false;
  process.on('SIGTERM',pipe.lose);
  process.on('SIGINT',pipe.lose);
  try {
    const p = await pipe.first;
    requireValue(process.platform === 'darwin' && process.arch === 'arm64','HOST');
    requireValue(process.argv.length === 4, 'CLI');
    pipe.assertLease();
    privateDirectory(p.attemptRoot);
    const control = fs.mkdtempSync(path.join(p.attemptRoot,'.mac-ifc-'+p.stage+'-'));
    fs.mkdirSync(path.join(control,'docker-config'),{mode:0o700});
    const io=localDocker(process.argv[2],process.argv[3],control,p,pipe.assertLease,()=>{clean=true;});
    insideLifecycle = true;
    await runStage(p,io);
    pipe.assertLease();
  } catch (reason) {
    const code = reason instanceof StageError ? reason : new StageError('FAILED');
    process.stderr.write(code.message+'\n');
    process.exitCode = code.exitCode;
  } finally {
    if (!insideLifecycle || clean) process.stdout.write('CLEAN\n');
    pipe.close();
    process.removeListener('SIGTERM',pipe.lose);
    process.removeListener('SIGINT',pipe.lose);
  }
}
module.exports = {inspectPlan,recipe,createArgs,runStage,socketHash,authorityPipe};
if (require.main === module) void main();
