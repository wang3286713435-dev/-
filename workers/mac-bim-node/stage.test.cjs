'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');

const {inspectPlan} = require('./stage.cjs');

function fixture(t) {
  const root = fs.mkdtempSync(path.join(fs.realpathSync(os.tmpdir()), 'mac-ifc-stage-'));
  t.after(() => fs.rmSync(root, {recursive: true, force: true}));
  for (const sub of ['input','output','output/evidence']) {
    fs.mkdirSync(path.join(root, sub), {mode: 0o700});
  }
  fs.writeFileSync(path.join(root,'.bim-lw-cleanup'), 'a'.repeat(64), {mode:0o400});
  const source = path.join(root, 'input/source.ifc');
  fs.writeFileSync(source, 'sample IFC', {mode: 0o400});
  return {
    stage: 'evidence', attemptRoot: root, source, output: path.join(root,'output/evidence'),
    markerHash: 'sha256:' + crypto.createHash('sha256').update('a'.repeat(64)).digest('hex'),
    modelId: 'model-842-revision-3456', sourceSize: 10,
    sourceSha256: crypto.createHash('sha256').update('sample IFC').digest('hex'),
    memoryMiB: 2048, cpuCount: 2, timeoutSeconds: 600,
    scopeHash: '3'.repeat(64), daemonId: 'test-engine', socketIdentity: '5'.repeat(64)
  };
}

test('checks the source hash and limits an evidence job to its attempt', async t => {
  const plan = fixture(t);
  const layout = await inspectPlan(plan, () => {});
  assert.equal(layout.source, plan.source);
  await assert.rejects(inspectPlan({...plan, sourceSha256: '2'.repeat(64)}, () => {}), /MAC_IFC_SOURCE/);
  await assert.rejects(inspectPlan({...plan, output: plan.attemptRoot}, () => {}), /MAC_IFC_PATH/);
});

test('rejects a marker from another claim', async t => {
  const p = fixture(t);
  await assert.rejects(inspectPlan({...p, markerHash:'sha256:'+'a'.repeat(64)}, () => {}), /MAC_IFC_MARKER/);
});

test('selects the complete compact properties encoding only for the candidate producer', t => {
  const {recipe} = require('./stage.cjs');
  const plan = fixture(t);
  const args = recipe({...plan, stage:'candidate'}).cmd;
  assert.equal(args.filter(arg => arg === '--properties-encoding').length, 1);
  assert.equal(args[args.indexOf('--properties-encoding') + 1], 'compact');
  for (const stage of ['evidence','probe']) {
    assert(!recipe({...plan, stage}).cmd.includes('--properties-encoding'));
  }
});

test('pins the physical arm64 converter and includes only attempt-scoped mounts', t => {
  const p = fixture(t);
  const {recipe,createArgs} = require('./stage.cjs');
  const spec = recipe(p);
  const args = createArgs(p,spec,'owned-stage',{'x.scope':p.scopeHash});
  assert.equal(spec.image.ref,'zhuoyu-ifc-worker@sha256:c0905b8867e4ceee024063351479493454f6fe9bb35fc4ae8bb35a5259550ab2');
  assert.match(spec.image.leaf,/^sha256:aa70fb/);
  assert.equal(args.filter(a => a.startsWith('--mount=')).length,2);
  assert(args.includes('--memory=2048m') && args.includes('--cpus=2') && args.includes('--network=none'));
  assert(args.some(a => a.includes(p.source) && a.endsWith('readonly')));
  assert(args.includes('--env=HTTPS_PROXY='));
});

test('removes only a proven owned CID when the lease closes after create', async t => {
  const p = fixture(t);
  const {runStage} = require('./stage.cjs');
  const cid = '7'.repeat(64);
  let container, removed = false;
  const events = [];
  const io = {
    assertLease() { if (container) { const error = Error('revoked'); error.exitCode = 77; throw error; } },
    ensureEngine:async () => {},
    command:async args => {
      if (args[0] === 'image') return JSON.stringify([{Os:'linux', Architecture:'arm64', Descriptor:{digest:require('./stage.cjs').recipe(p).image.leaf}}]);
      if (args[1] === 'create') {
        const labels = {};
        for (let i=0;i<args.length;i++) if (args[i] === '--label') {
          const [key,value] = args[i+1].split('='); labels[key]=value;
        }
        container={Id:cid,Name:'/'+args.find(a=>a.startsWith('--name=')).slice(7),
          Config:{Labels:labels},State:{Running:false,Status:'created'}};
        return cid;
      }
      if (args[1] === 'inspect') { assert.equal(args.at(-1),cid); return JSON.stringify([container]); }
      if (args[1] === 'rm') { assert.equal(args.at(-1),cid); removed = true; return cid; }
      if (args[1] === 'ls') { assert(removed); return ''; }
      assert.fail('unexpected command '+args.slice(0,2).join(' '));
    },
    note: state => events.push(state),
    clean: () => events.push('clean')
  };
  await assert.rejects(runStage(p,io), /revoked/);
  assert(removed);
  assert.equal(events.at(-1),'clean');
});

test('gives no clean receipt after an uncertain create', async t => {
  let clean=false;
  const p=fixture(t);
  const {runStage,recipe}=require('./stage.cjs');
  const io={assertLease() {}, ensureEngine:async()=>{}, note() {}, clean(){clean=true;},
    command:async args=>{
      if(args[0]==='image') return JSON.stringify([{Os:'linux',Architecture:'arm64',Descriptor:{digest:recipe(p).image.leaf}}]);
      throw Error('create reply lost');
    }};
  await assert.rejects(runStage(p,io), /create reply lost/);
  assert.equal(clean,false);
});

test('does not renew a timed-out subscription and closes on EOF', async t => {
  const {PassThrough}=require('node:stream');
  const {authorityPipe}=require('./stage.cjs');
  const p=fixture(t);
  let now=100;
  const input=new PassThrough();
  const pipe=authorityPipe(input,()=>now);
  t.after(()=>pipe.close());
  input.write(JSON.stringify(p)+'\n');
  assert.deepEqual(await pipe.first,p);
  now=3040; input.write('1\n');
  pipe.assertLease();
  now=6050; input.write('1\n');
  assert.throws(pipe.assertLease,/MAC_IFC_LEASE/);
  input.end();
  const nextInput=new PassThrough();
  const next=authorityPipe(nextInput,()=>now);
  t.after(()=>next.close());
  nextInput.end(JSON.stringify(p)+'\n');
  await next.first;
  await new Promise(resolve=>setImmediate(resolve));
  assert.throws(next.assertLease,/MAC_IFC_LEASE/);
});

for (const heartbeatFirst of [false,true]) {
  test('reports the stage deadline with an active lease when ' +
       (heartbeatFirst ? 'the heartbeat arrives first' : 'the worker polls first'), async t => {
    const {PassThrough} = require('node:stream');
    const {authorityPipe} = require('./stage.cjs');
    let now = 0;
    const input = new PassThrough();
    const pipe = authorityPipe(input, () => now);
    t.after(() => pipe.close());
    input.write(JSON.stringify({...fixture(t), timeoutSeconds: 2}) + '\n');
    await pipe.first;
    now = 1999;
    input.write('1\n');
    pipe.assertLease();
    now = 2000;
    const timeout = {message: 'MAC_IFC_TIMEOUT', exitCode: 75};
    if (!heartbeatFirst) assert.throws(pipe.assertLease, timeout);
    input.write('1\n');
    assert.throws(pipe.assertLease, timeout);
    // A healthy parent sending more pulses must neither renew the stage nor become classified as disconnected.
    for (now = 2500; now <= 5500; now += 500) {
      input.write('1\n');
      assert.throws(pipe.assertLease, timeout);
    }
    input.end();
    await new Promise(resolve => setImmediate(resolve));
    assert.throws(pipe.assertLease, {message: 'MAC_IFC_LEASE', exitCode: 77});
  });
}

test('a late pulse cannot restore a lost lease even when the stage deadline also elapsed', async t => {
  const {PassThrough} = require('node:stream');
  const {authorityPipe} = require('./stage.cjs');
  let now = 0;
  const input = new PassThrough();
  const pipe = authorityPipe(input, () => now);
  t.after(() => pipe.close());
  input.write(JSON.stringify({...fixture(t), timeoutSeconds: 4}) + '\n');
  await pipe.first;
  now = 4100;
  input.write('1\n');
  assert.throws(pipe.assertLease, {message: 'MAC_IFC_LEASE', exitCode: 77});
});

function simulateEngine(p, failure) {
  const {recipe} = require('./stage.cjs');
  const spec = recipe(p);
  const id = 'a'.repeat(64);
  const events = [];
  let c;
  let started = false;
  function revoke() {
    if (failure === 'running-lease' && started) throw Error('attempt lease revoked');
  }
  const io = {
    assertLease:revoke, clean:()=>events.push('clean'), note:()=>{},
    async ensureEngine() { if (failure === 'engine-changed' && c) throw Error('daemon changed'); },
    async command(args) {
      if (args[0] === 'image') {
        return JSON.stringify([{Os:'linux',Architecture:'arm64',Descriptor:{digest:spec.image.leaf}}]);
      }
      const operation=args[1];
      events.push(operation);
      if (operation === 'create') {
        const labels={};
        for (let i=0;i<args.length;i++) if (args[i] === '--label') {
          const [k,v]=args[i+1].split('='); labels[k]=v;
        }
        if (failure === 'foreign-container') labels['com.zhuoyu.bim-lw.mac-execution']='different-owner';
        c={Id:id,Name:'/'+args.find(a=>a.startsWith('--name=')).slice(7),
          State:{Running:false,Status:'created'},Config:{Labels:labels,User:'65532:65532',Image:spec.image.ref},
          ImageManifestDescriptor:{digest:spec.image.leaf},
          HostConfig:{NetworkMode:'none',ReadonlyRootfs:true,Privileged:false,IpcMode:'none',CapDrop:['ALL'],
            SecurityOpt:['no-new-privileges'],Memory:p.memoryMiB*1024*1024,MemorySwap:p.memoryMiB*1024*1024,
            PidsLimit:64,NanoCpus:p.cpuCount*1e9,LogConfig:{Type:'none'},RestartPolicy:{Name:'no'}},
          Mounts:spec.mounts.map(m=>({Source:m.path,Type:'bind',Destination:m.dest,RW:!m.readOnly}))};
        return id;
      }
      if (operation === 'ls') { assert.equal(args.at(-1),'id='+id); assert.equal(c,null); return ''; }
      assert.equal(args.at(-1),id);
      switch(operation) {
        case 'inspect': return JSON.stringify([c]);
        case 'start': started=true; c.State={Status:'running',Running:true}; return id;
        case 'stop': assert(c.State.Running); c.State={Status:'exited',Running:false}; return id;
        case 'rm': assert(!c.State.Running); c=null; return id;
        default: assert.fail('unexpected operation '+operation);
      }
    }
  };
  return {events,io};
}

for (const scenario of ['running-lease','engine-changed','foreign-container']) {
  test('stops at the correct ownership boundary on '+scenario, async t => {
    const {runStage}=require('./stage.cjs');
    const p=fixture(t);
    const {events,io}=simulateEngine(p,scenario);
    await assert.rejects(runStage(p,io));
    const changes=events.filter(step=>['create','start','stop','rm','clean'].includes(step));
    assert.deepEqual(changes, scenario==='running-lease' ? ['create','start','stop','rm','clean'] : ['create']);
  });
}

test('B2 evidence can snapshot its complete IFC without raising the four evidence file limits', t => {
  const {recipe,createArgs}=require('./stage.cjs');
  const p={...fixture(t),sourceSize:94990140,memoryMiB:6144};
  const spec=recipe(p);
  const args=createArgs(p,spec,'own',{});
  assert(args.includes('--ulimit=fsize=94990140:94990140'));
  assert(args.includes('--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=384m,mode=1777'));
  assert.equal(spec.maxFile,64*1024**2);
  assert.equal(spec.maxTotal,192*1024**2);
  assert.deepEqual(spec.names,['component-index.json','manifest.json','model-metadata.json','quality-report.json']);
});

test('near-1-GiB input uses size-aware tmpfs or fails with a retryable budget result before Docker', async t => {
  const {recipe,createArgs,runStage}=require('./stage.cjs');
  const p={...fixture(t),sourceSize:1024**3-1,memoryMiB:6144};
  const args=createArgs(p,recipe(p),'own',{});
  assert(args.includes('--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=1040m,mode=1777'));
  assert(args.includes('--ulimit=fsize=1073741823:1073741823'));
  // A 4096 MiB container allows at most 1024 MiB to the scratch filesystem.
  // The raw source alone would fill that entire budget.
  let touched=false,clean=false;
  await assert.rejects(runStage({...p,memoryMiB:4096},{
    assertLease(){}, ensureEngine(){touched=true;}, command(){touched=true;}, note(){}, clean(){clean=true;}
  }), e=>e.message==='MAC_IFC_SNAPSHOT_BUDGET' && e.exitCode===75);
  assert.equal(touched,false);
  assert.equal(clean,true);
});

test('snapshot allocation stays inside the configured memory budget at its exact boundary', t => {
  const {recipe,createArgs}=require('./stage.cjs');
  const p={...fixture(t),sourceSize:(128-16)*1024**2,memoryMiB:512};
  assert(createArgs(p,recipe(p),'own',{}).includes('--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=128m,mode=1777'));
  const overflow={...p,sourceSize:p.sourceSize+1};
  assert.throws(()=>createArgs(overflow,recipe(overflow),'own',{}),e=>e.message==='MAC_IFC_SNAPSHOT_BUDGET' && e.exitCode===75);
});

test('candidate and sealed probe keep the original resource limits', t => {
  const {recipe,createArgs}=require('./stage.cjs');
  for (const [stage,fileLimit] of [['candidate',1024**3],['probe',128*1024**2]]) {
    const p={...fixture(t),stage,sourceSize:94990140,memoryMiB:6144};
    const args=createArgs(p,recipe(p),'own',{});
    assert(args.includes('--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=384m,mode=1777'));
    assert(args.includes('--ulimit=fsize='+fileLimit+':'+fileLimit));
    assert(args.includes('--env=NODE_OPTIONS=--max-old-space-size=3072'));
    assert(args.includes('--memory=6144m') && args.includes('--memory-swap=6144m'));
  }
});
