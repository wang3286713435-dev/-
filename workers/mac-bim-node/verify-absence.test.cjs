'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const {verifyAbsence} = require('./verify-absence.cjs');
const idA='a'.repeat(64);
const idB='b'.repeat(64);
const plan=Object.freeze({
  socket:'/private/tmp/synthetic-docker.sock',socketIdentity:'1'.repeat(64),
  daemonId:'synthetic-engine',scopeHash:'2'.repeat(64),markerHash:'sha256:'+'3'.repeat(64),
  ids:Object.freeze([idA,idB])
});

function simulatedEngine(overrides = {}) {
  const reads = [];
  const io = {
    socketHash:() => plan.socketIdentity,
    async get(socket, requestPath) {
      assert.equal(socket,plan.socket);
      reads.push(requestPath);
      if (requestPath === '/v1.49/info') {
        return {status:200,body:{ID:plan.daemonId,OSType:'linux',Architecture:'aarch64'}};
      }
      const url = new URL(requestPath,'http://localhost');
      if (url.pathname === '/v1.49/containers/json') {
        assert.equal(url.searchParams.get('all'),'1');
        return {status:200,body:[]};
      }
      const id=url.pathname.split('/').at(-2);
      assert(plan.ids.includes(id));
      return {status:404,body:{message:'No such container: '+id}};
    },
    ...overrides
  };
  return {io,reads};
}

test('observes both complete IDs and each label separately between fresh daemon checks', async () => {
  const {io,reads} = simulatedEngine();
  await verifyAbsence(plan,io);
  assert.equal(reads[0],'/v1.49/info');
  assert.equal(reads.at(-1),reads[0]);
  for (const id of plan.ids) assert(reads.includes('/v1.49/containers/'+id+'/json'));
  const filters = reads.filter(endpoint => endpoint.includes('?')).map(endpoint =>
    Object.keys(JSON.parse(new URL(endpoint,'http://localhost').searchParams.get('filters')).label));
  assert.deepEqual(filters,[['com.zhuoyu.bim-lw.scope-hash='+plan.scopeHash],
    ['com.zhuoyu.bim-lw.cleanup-marker-hash='+plan.markerHash]]);
});

for (const status of [200,401,403,500]) {
  test('requires an authoritative missing-container response, received '+status, async () => {
    const {io}=simulatedEngine();
    const next=io.get;
    io.get=(sock,endpoint,expected) => endpoint.endsWith('/'+idB+'/json')
      ? {status,body:{message:'No such container: '+idB}} : next(sock,endpoint,expected);
    await assert.rejects(verifyAbsence(plan,io),/ABSENCE_UNCONFIRMED/);
  });
}

test('rejects an unrelated 404 from a routed or unavailable endpoint', async () => {
  const {io}=simulatedEngine();
  const next=io.get;
  io.get=(sock,endpoint,expected) => endpoint.endsWith('/'+idA+'/json')
    ? {status:404,body:{message:'page not found'}} : next(sock,endpoint,expected);
  await assert.rejects(verifyAbsence(plan,io),/ABSENCE_UNCONFIRMED/);
});

for (const label of ['scope-hash','cleanup-marker-hash']) {
  test('a stopped container matching only '+label+' keeps the attempt for recovery', async () => {
    const {io}=simulatedEngine();
    const next=io.get;
    io.get=(sock,endpoint,expected) => endpoint.includes(label)
      ? {status:200,body:[{Id:'9'.repeat(64),State:'exited'}]} : next(sock,endpoint,expected);
    await assert.rejects(verifyAbsence(plan,io),/ABSENCE_UNCONFIRMED/);
  });
}

test('verifies socket and daemon again after container enumeration', async () => {
  const engine=simulatedEngine();
  let info=0;
  await assert.rejects(verifyAbsence(plan,{...engine.io,get:(sock,endpoint,expected) => {
    if (endpoint.endsWith('/info') && ++info === 2) return {status:200,body:{ID:'restarted-engine',OSType:'linux',Architecture:'arm64'}};
    return engine.io.get(sock,endpoint,expected);
  }}),/ABSENCE_UNCONFIRMED/);
  const socket=simulatedEngine();
  let changed=false;
  await assert.rejects(verifyAbsence(plan,{socketHash:()=>changed ? '4'.repeat(64):plan.socketIdentity,
    get:(sock,endpoint,expected) => {
      if (endpoint.includes('cleanup-marker-hash')) changed=true;
      return socket.io.get(sock,endpoint,expected);
    }}),/ABSENCE_UNCONFIRMED/);
});

test('only pre-materialization can verify scope without a recorded marker or container IDs', async () => {
  const {io,reads}=simulatedEngine();
  await verifyAbsence({...plan,markerHash:null,ids:[]},io);
  assert.equal(reads.length,3);
  assert(reads[1].includes('scope-hash'));
  assert(!reads.some(endpoint=>endpoint.includes('cleanup-marker-hash')));
  await assert.rejects(verifyAbsence({...plan,markerHash:null},io),/ABSENCE_UNCONFIRMED/);
});

test('never reuses an earlier absence result', async () => {
  const {io}=simulatedEngine();
  await verifyAbsence(plan,io);
  io.get=async()=>({status:500,body:{}});
  await assert.rejects(verifyAbsence(plan,io),/ABSENCE_UNCONFIRMED/);
});

test('CLI reaches only the supplied local socket with GETs and emits one success receipt', async t => {
  const fs = require('node:fs');
  const path = require('node:path');
  const os = require('node:os');
  const http = require('node:http');
  const {spawn} = require('node:child_process');
  const {socketHash} = require('./stage.cjs');
  if (process.platform !== 'darwin' || process.arch !== 'arm64') return t.skip('Mac deployment entrypoint');
  const dir=fs.mkdtempSync(path.join(fs.realpathSync(os.tmpdir()),'ifca-'));
  const sock=path.join(dir,'engine.sock');
  const {io,reads}=simulatedEngine();
  const server=http.createServer(async(req,res)=>{
    assert.equal(req.method,'GET');
    const {status,body}=await io.get(plan.socket,req.url);
    res.writeHead(status,{'Content-Type':'application/json'}).end(JSON.stringify(body));
  });
  await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(sock,resolve);});
  t.after(async()=>{
    await new Promise(resolve=>server.close(resolve));
    fs.rmSync(dir,{recursive:true,force:true});
  });
  const child=spawn(process.execPath,[require.resolve('./verify-absence.cjs')],{stdio:['pipe','pipe','pipe']});
  const done=new Promise((resolve,reject)=>{child.once('error',reject);child.once('close',resolve);});
  let stdout='', stderr='';
  child.stdout.on('data',chunk=>{stdout+=chunk;});
  child.stderr.on('data',chunk=>{stderr+=chunk;});
  child.stdin.end(JSON.stringify({...plan,socket:sock,socketIdentity:socketHash(sock)}));
  assert.equal(await done,0);
  assert.equal(stdout,'ABSENT\n');
  assert.equal(stderr,'');
  assert.equal(reads.length,6);
});
