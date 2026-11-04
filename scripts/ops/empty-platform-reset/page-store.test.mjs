import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {spawnSync} from 'node:child_process';
import {createPageStore,openSealedPageStore} from './page-store.mjs';

const binding={serverUuid:'owned-fixture',schemaDigest:'a'.repeat(64)};
function fixture(t){const root=fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(),'reset-page-store-')));t.after(()=>fs.rmSync(root,{recursive:true,force:true}));return path.join(root,'pages');}
test('sealed pages round-trip with explicit source binding and no whole-table array',async t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  store.appendPage({stream:'files',cursor:null,nextCursor:['1'],complete:false,rows:[['1','中文\nvalue',null]]});
  store.appendPage({stream:'files',cursor:['1'],nextCursor:null,complete:true,rows:[['2','next','']]});
  const receipt=store.seal();assert.equal(receipt.totalRows,2);assert.equal(receipt.totalPages,2);
  const reader=openSealedPageStore({directory,expectedSealDigest:receipt.sealDigest,expectedBinding:binding});
  const rows=[];for await(const page of reader.pages())rows.push(...page.rows);
  assert.deepEqual(rows,[['1','中文\nvalue',null],['2','next','']]);
  assert.equal(fs.statSync(directory).mode&0o777,0o700);
});
test('unfinished or discontinuous pagination cannot produce a usable seal',t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  store.appendPage({stream:'files',cursor:null,nextCursor:['1'],complete:false,rows:[['1']]});
  assert.throws(()=>store.seal(),/PAGE_STORE_UNFINISHED_STREAM/);
  const other=createPageStore({directory:fixture(t),binding});
  other.appendPage({stream:'files',cursor:null,nextCursor:['1'],complete:false,rows:[['1']]});
  assert.throws(()=>other.appendPage({stream:'files',cursor:['wrong'],nextCursor:null,complete:true,rows:[['2']]}),/PAGE_STORE_CURSOR_MISMATCH/);
  assert.throws(()=>other.seal(),/PAGE_STORE_FAILED/);
});
test('row, page, total and disk reserve budgets stop writes before sealing',t=>{
  const page={stream:'files',cursor:null,nextCursor:null,complete:true,rows:[['x'.repeat(100)]]};
  for(const limits of [{maxRowBytes:32},{maxPageBytes:64},{maxTotalBytes:64}]){
    const store=createPageStore({directory:fixture(t),binding,limits});
    assert.throws(()=>store.appendPage(page),/PAGE_STORE_BUDGET/);assert.throws(()=>store.seal(),/PAGE_STORE_FAILED/);
  }
  assert.throws(()=>createPageStore({directory:fixture(t),binding,limits:{reserveBytes:Number.MAX_SAFE_INTEGER}}),/PAGE_STORE_DISK_RESERVE/);
});
test('a byte-identical symlink page is rejected instead of following another path',async t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  store.appendPage({stream:'files',cursor:null,nextCursor:null,complete:true,rows:[['1']]});const receipt=store.seal();
  const page=path.join(directory,'000000000000.json'),saved=path.join(path.dirname(directory),'saved-page');
  fs.renameSync(page,saved);fs.symlinkSync(saved,page);
  const reader=openSealedPageStore({directory,expectedSealDigest:receipt.sealDigest,expectedBinding:binding});
  await assert.rejects(async()=>{for await(const ignored of reader.pages()){}},/PAGE_STORE_UNSAFE_PATH/);
});
test('whole-store verification rejects changed pages and truncated index without a success receipt',async t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  store.appendPage({stream:'files',cursor:null,nextCursor:null,complete:true,rows:[['1']]});const receipt=store.seal();
  const reader=openSealedPageStore({directory,expectedSealDigest:receipt.sealDigest,expectedBinding:binding});
  assert.equal((await reader.verify()).verified,true);
  const file=path.join(directory,'000000000000.json'),original=fs.readFileSync(file);
  fs.writeFileSync(file,original.toString().replace('"1"','"2"'));
  await assert.rejects(()=>reader.verify(),/PAGE_STORE_PAGE_MISMATCH/);
  fs.writeFileSync(file,original);fs.appendFileSync(path.join(directory,'index.jsonl'),'{');
  await assert.rejects(()=>reader.verify(),/PAGE_STORE_TRUNCATED_INDEX/);
});
test('an open reader rechecks its pinned seal on every traversal',async t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  store.appendPage({stream:'files',cursor:null,nextCursor:null,complete:true,rows:[]});const receipt=store.seal();
  const reader=openSealedPageStore({directory,expectedSealDigest:receipt.sealDigest,expectedBinding:binding});
  fs.appendFileSync(path.join(directory,'seal.json'),' ');
  await assert.rejects(()=>reader.verify(),/PAGE_STORE_SEAL_MISMATCH/);
});
test('matching bytes do not make an unsupported seal format valid',t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  store.appendPage({stream:'files',cursor:null,nextCursor:null,complete:true,rows:[]});store.seal();
  const sealFile=path.join(directory,'seal.json'),seal=JSON.parse(fs.readFileSync(sealFile));seal.format='OTHER_FORMAT';
  const data=Buffer.from(JSON.stringify(seal)+'\n');fs.writeFileSync(sealFile,data);
  assert.throws(()=>openSealedPageStore({directory,expectedSealDigest:createHash('sha256').update(data).digest('hex'),expectedBinding:binding}),/PAGE_STORE_INVALID_SEAL/);
});
test('bounded heap traversal handles a store larger than the small test heap',async t=>{
  const directory=fixture(t),store=createPageStore({directory,binding});
  const pageCount=256,rowsPerPage=512;let cursor=null;
  for(let i=0;i<pageCount;i++){
    const nextCursor=i===pageCount-1?null:[String((i+1)*rowsPerPage)];
    store.appendPage({stream:'events',cursor,nextCursor,complete:nextCursor===null,
      rows:Array.from({length:rowsPerPage},(_,j)=>[String(i*rowsPerPage+j),'x'.repeat(256)])});cursor=nextCursor;
  }
  const receipt=store.seal();assert.ok(receipt.totalBytes>32*1024*1024);
  const verified=await openSealedPageStore({directory,expectedSealDigest:receipt.sealDigest,expectedBinding:binding}).verify();
  assert.equal(verified.totalRows,pageCount*rowsPerPage);assert.equal(verified.totalPages,pageCount);
});
test('repeated large field references reject before JSON expansion in a small heap',t=>{
  const directory=fixture(t);
  const code=`import {createPageStore} from ${JSON.stringify(new URL('./page-store.mjs',import.meta.url).href)};
    const store=createPageStore({directory:process.argv[1],binding:{source:'owned-test'}});
    try {store.appendPage({stream:'events',cursor:null,nextCursor:null,complete:true,rows:[Array(4096).fill('x'.repeat(1024*1024))]});process.exitCode=2;}
    catch(error){process.exitCode=error.message==='PAGE_STORE_BUDGET'?0:3;}`;
  const result=spawnSync(process.execPath,['--max-old-space-size=32','--input-type=module','-e',code,directory],{encoding:'utf8',timeout:10000,maxBuffer:65536});
  assert.equal(result.status,0,`Expected bounded rejection, exit=${result.status}, signal=${result.signal}`);
});
