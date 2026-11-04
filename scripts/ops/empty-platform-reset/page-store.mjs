import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';

const hash=value=>createHash('sha256').update(value).digest('hex');
const bytes=value=>Buffer.from(JSON.stringify(value)+'\n');
const fail=code=>{throw new Error(code);};
const zero='0'.repeat(64);
const digest=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value);
function parse(data){try{return JSON.parse(data);}catch{fail('PAGE_STORE_INVALID_JSON');}}
const defaults={maxRowBytes:1024*1024,maxPageBytes:8*1024*1024,maxTotalBytes:256*1024*1024,maxPages:1000000,
  maxRowsPerPage:10000,maxStreams:512,maxIndexLineBytes:16384,maxSealBytes:1024*1024,reserveBytes:64*1024*1024};
function budget(input={}){
  if(!input||Object.keys(input).some(key=>!(key in defaults)))fail('PAGE_STORE_INVALID_LIMITS');
  const limits={...defaults,...input};
  if(Object.values(limits).some(value=>!Number.isSafeInteger(value)||value<1))fail('PAGE_STORE_INVALID_LIMITS');
  // Caller budgets may grow total storage, but never unbound a single allocation.
  if(limits.maxPageBytes>64*1024*1024||limits.maxRowBytes>8*1024*1024||limits.maxIndexLineBytes>65536
    ||limits.maxSealBytes>4*1024*1024||limits.maxStreams>4096||limits.maxRowsPerPage>100000)fail('PAGE_STORE_INVALID_LIMITS');
  return limits;
}
function disk(directory,needed,limits){
  const stat=fs.statfsSync(directory,{bigint:true});
  if(stat.bavail*stat.bsize<BigInt(needed)+BigInt(limits.reserveBytes))fail('PAGE_STORE_DISK_RESERVE');
}
function bindingHash(binding){
  if(!binding||Object.getPrototypeOf(binding)!==Object.prototype||!Object.keys(binding).length
    ||Object.keys(binding).length>64||Object.keys(binding).some(key=>key.length>128)
    ||Object.values(binding).some(value=>typeof value!=='string'||value.length>4096)||bytes(binding).length>16384)fail('PAGE_STORE_INVALID_BINDING');
  return hash(bytes(binding));
}
function stringBytes(value,remaining){
  let size=2;if(value.length+size>remaining)fail('PAGE_STORE_BUDGET');
  for(let i=0;i<value.length;i++){
    const c=value.charCodeAt(i);
    if(c===34||c===92)size+=2;
    else if(c===8||c===9||c===10||c===12||c===13)size+=2;
    else if(c<32)size+=6;
    else if(c<128)size++;
    else if(c<2048)size+=2;
    else if(c>=0xd800&&c<=0xdbff&&i+1<value.length&&value.charCodeAt(i+1)>=0xdc00&&value.charCodeAt(i+1)<=0xdfff){size+=4;i++;}
    else if(c>=0xd800&&c<=0xdfff)size+=6;
    else size+=3;
    if(size>remaining)fail('PAGE_STORE_BUDGET');
  }return size;
}
function validate(page,limits){
  if(!page||Object.keys(page).sort().join(',')!=='complete,cursor,nextCursor,rows,stream'||!Array.isArray(page.rows)
    ||page.rows.length>limits.maxRowsPerPage)fail('PAGE_STORE_BUDGET');
  if(typeof page.stream!=='string'||page.stream.length>128||!/^[A-Za-z0-9_:-]{1,128}$/.test(page.stream)
    ||typeof page.complete!=='boolean')fail('PAGE_STORE_INVALID_PAGE');
  for(const cursor of [page.cursor,page.nextCursor])if(cursor!==null&&(!Array.isArray(cursor)||!cursor.length||cursor.length>64
    ||cursor.some(value=>typeof value!=='string'||value.length>4096)||bytes(cursor).length>8192))fail('PAGE_STORE_INVALID_CURSOR');
  let rowBytes=0;
  for(const row of page.rows){
    if(!Array.isArray(row))fail('PAGE_STORE_INVALID_ROW');if(row.length>4096)fail('PAGE_STORE_BUDGET');
    let size=3; // brackets plus the row's newline/comma contribution
    for(let i=0;i<row.length;i++){
      const value=row[i];if(value!==null&&typeof value!=='string')fail('PAGE_STORE_INVALID_ROW');
      if(i)size++;size+=value===null?4:stringBytes(value,limits.maxRowBytes-size);
      if(size>limits.maxRowBytes)fail('PAGE_STORE_BUDGET');
    }
    if(size>limits.maxRowBytes)fail('PAGE_STORE_BUDGET');rowBytes+=size;
    if(rowBytes>limits.maxPageBytes)fail('PAGE_STORE_BUDGET');
  }
  if(bytes(page).length>limits.maxPageBytes)fail('PAGE_STORE_BUDGET');
}
function writeNew(file,body){const fd=fs.openSync(file,'wx',0o600);try{fs.writeFileSync(fd,body);fs.fsyncSync(fd);}finally{fs.closeSync(fd);}}
function syncDirectory(directory){const fd=fs.openSync(directory,'r');try{fs.fsyncSync(fd);}finally{fs.closeSync(fd);}}
function directoryGuard(directory){
  if(typeof directory!=='string'||!path.isAbsolute(directory)||path.resolve(directory)!==directory||fs.realpathSync(directory)!==directory)fail('PAGE_STORE_UNSAFE_PATH');
  const initial=fs.lstatSync(directory);
  const check=()=>{const stat=fs.lstatSync(directory);
    if(!stat.isDirectory()||stat.uid!==process.getuid()||(stat.mode&0o777)!==0o700||stat.dev!==initial.dev||stat.ino!==initial.ino
      ||fs.realpathSync(directory)!==directory)fail('PAGE_STORE_UNSAFE_PATH');};check();return check;
}
function openPrivate(file,limit){
  const before=fs.lstatSync(file);
  if(!before.isFile()||before.uid!==process.getuid()||before.nlink!==1||(before.mode&0o777)!==0o600)fail('PAGE_STORE_UNSAFE_PATH');
  if(before.size>limit)fail('PAGE_STORE_BUDGET');
  const fd=fs.openSync(file,fs.constants.O_RDONLY|fs.constants.O_NOFOLLOW|fs.constants.O_NONBLOCK);
  const after=fs.fstatSync(fd);
  if(after.dev!==before.dev||after.ino!==before.ino||after.size!==before.size||after.nlink!==1){fs.closeSync(fd);fail('PAGE_STORE_UNSAFE_PATH');}
  return {fd,stat:after};
}
function readPrivate(file,limit,check){
  check();const {fd,stat}=openPrivate(file,limit);
  try{const data=Buffer.alloc(stat.size);let offset=0;
    while(offset<data.length){const n=fs.readSync(fd,data,offset,data.length-offset,offset);if(!n)fail('PAGE_STORE_FILE_CHANGED');offset+=n;}
    const after=fs.fstatSync(fd);if(after.size!==stat.size||after.mtimeMs!==stat.mtimeMs||after.ctimeMs!==stat.ctimeMs)fail('PAGE_STORE_FILE_CHANGED');
    check();return data;
  }finally{fs.closeSync(fd);}
}
function track(streams,page){
  if(!page||typeof page.stream!=='string'||!/^[A-Za-z0-9_:-]{1,128}$/.test(page.stream)
    ||!Array.isArray(page.rows)||typeof page.complete!=='boolean')fail('PAGE_STORE_INVALID_PAGE');
  const old=streams.get(page.stream);
  if(old?.complete||JSON.stringify(page.cursor)!==JSON.stringify(old?.nextCursor??null))fail('PAGE_STORE_CURSOR_MISMATCH');
  if(page.complete?page.nextCursor!==null:page.nextCursor==null||JSON.stringify(page.nextCursor)===JSON.stringify(page.cursor))fail('PAGE_STORE_CURSOR_MISMATCH');
  streams.set(page.stream,{stream:page.stream,cursor:structuredClone(page.cursor),nextCursor:structuredClone(page.nextCursor),complete:page.complete,
    rowCount:(old?.rowCount??0)+page.rows.length,pageCount:(old?.pageCount??0)+1});
}
const summary=streams=>[...streams.values()].sort((a,b)=>a.stream<b.stream?-1:a.stream>b.stream?1:0);
function complete(streams){if(!streams.size||[...streams.values()].some(value=>!value.complete))fail('PAGE_STORE_UNFINISHED_STREAM');}

/** Local evidence only. A sealed store never grants permission to mutate its source. */
export function createPageStore({directory,binding,limits:input}){
  const limits=budget(input),bindingDigest=bindingHash(binding);disk(path.dirname(directory),limits.maxSealBytes,limits);
  if(!path.isAbsolute(directory)||path.resolve(directory)!==directory||fs.realpathSync(path.dirname(directory))!==path.dirname(directory))fail('PAGE_STORE_UNSAFE_PATH');
  fs.mkdirSync(directory,{mode:0o700});writeNew(path.join(directory,'index.jsonl'),Buffer.alloc(0));
  const check=directoryGuard(directory),indexIdentity=fs.statSync(path.join(directory,'index.jsonl'));
  const streams=new Map();let previous=zero,totalPages=0,totalRows=0,totalBytes=0,sealed=false,failed=false;
  const guard=action=>{if(failed)fail('PAGE_STORE_FAILED');if(sealed)fail('PAGE_STORE_ALREADY_SEALED');
    try{check();return action();}catch(error){failed=true;throw error;}};
  return {
    appendPage(page){return guard(()=>{
      validate(page,limits);track(streams,page);
      if(totalPages>=limits.maxPages||streams.size>limits.maxStreams)fail('PAGE_STORE_BUDGET');
      const body=bytes(page),filename=String(totalPages).padStart(12,'0')+'.json';
      const descriptor={sequence:totalPages,filename,digest:hash(body),bytes:body.length,rows:page.rows.length,previous};
      const record={...descriptor,hash:hash(bytes(descriptor))},line=bytes(record);
      if(line.length>limits.maxIndexLineBytes||totalBytes+body.length+line.length>limits.maxTotalBytes)fail('PAGE_STORE_BUDGET');
      disk(directory,body.length+line.length+limits.maxSealBytes,limits);
      writeNew(path.join(directory,filename),body);
      const indexPath=path.join(directory,'index.jsonl'),seen=fs.lstatSync(indexPath);
      if(!seen.isFile()||seen.ino!==indexIdentity.ino||seen.dev!==indexIdentity.dev||seen.nlink!==1||(seen.mode&0o777)!==0o600)fail('PAGE_STORE_UNSAFE_PATH');
      const fd=fs.openSync(indexPath,fs.constants.O_WRONLY|fs.constants.O_APPEND|fs.constants.O_NOFOLLOW);
      try{const actual=fs.fstatSync(fd);if(actual.ino!==indexIdentity.ino||actual.dev!==indexIdentity.dev||actual.nlink!==1)fail('PAGE_STORE_UNSAFE_PATH');
        fs.writeFileSync(fd,line);fs.fsyncSync(fd);}finally{fs.closeSync(fd);}check();
      previous=record.hash;totalPages++;totalRows+=page.rows.length;totalBytes+=body.length+line.length;
    });},
    seal(){return guard(()=>{
      complete(streams);
      const body=bytes({format:'RESET_PAGE_STORE_V1',bindingDigest,indexHash:previous,totalPages,totalRows,totalBytes,streams:summary(streams)});
      if(body.length>limits.maxSealBytes||totalBytes+body.length>limits.maxTotalBytes)fail('PAGE_STORE_BUDGET');disk(directory,body.length,limits);
      writeNew(path.join(directory,'seal.json'),body);syncDirectory(directory);sealed=true;
      return {sealDigest:hash(body),bindingDigest,totalPages,totalRows,totalBytes,executionAuthorized:false};
    });},
  };
}

export function openSealedPageStore({directory,expectedSealDigest,expectedBinding,limits:input}){
  const limits=budget(input),check=directoryGuard(directory);
  const body=readPrivate(path.join(directory,'seal.json'),limits.maxSealBytes,check);
  if(hash(body)!==expectedSealDigest)fail('PAGE_STORE_SEAL_MISMATCH');
  const seal=parse(body);
  if(!seal||seal.format!=='RESET_PAGE_STORE_V1'||!digest(seal.bindingDigest)||!digest(seal.indexHash)
    ||!Array.isArray(seal.streams)||seal.streams.length>limits.maxStreams
    ||[seal.totalPages,seal.totalRows,seal.totalBytes].some(value=>!Number.isSafeInteger(value)||value<0))fail('PAGE_STORE_INVALID_SEAL');
  if(seal.bindingDigest!==bindingHash(expectedBinding))fail('PAGE_STORE_BINDING_MISMATCH');
  if(seal.totalPages>limits.maxPages||seal.totalBytes+body.length>limits.maxTotalBytes)fail('PAGE_STORE_BUDGET');
  const checkSeal=()=>{if(hash(readPrivate(path.join(directory,'seal.json'),limits.maxSealBytes,check))!==expectedSealDigest)fail('PAGE_STORE_SEAL_MISMATCH');};
  const reader={async *pages(){
    checkSeal();
    let previous=zero,totalPages=0,totalRows=0,totalBytes=0;const streams=new Map();
    for await(const line of lines(path.join(directory,'index.jsonl'),limits,check)){
      const record=parse(line);if(!record||typeof record!=='object')fail('PAGE_STORE_INDEX_MISMATCH');
      const {hash:recordHash,...descriptor}=record;
      if(recordHash!==hash(bytes(descriptor))||record.previous!==previous||record.sequence!==totalPages)fail('PAGE_STORE_INDEX_MISMATCH');
      if(record.filename!==String(totalPages).padStart(12,'0')+'.json')fail('PAGE_STORE_INDEX_MISMATCH');
      if(record.bytes>limits.maxPageBytes||totalPages>=limits.maxPages)fail('PAGE_STORE_BUDGET');
      const data=readPrivate(path.join(directory,record.filename),limits.maxPageBytes,check);
      if(data.length!==record.bytes||hash(data)!==record.digest)fail('PAGE_STORE_PAGE_MISMATCH');
      const page=parse(data);validate(page,limits);track(streams,page);
      if(page.rows.length!==record.rows)fail('PAGE_STORE_INDEX_MISMATCH');
      previous=recordHash;totalPages++;totalRows+=page.rows.length;totalBytes+=data.length+Buffer.byteLength(line)+1;
      if(streams.size>limits.maxStreams||totalBytes+body.length>limits.maxTotalBytes)fail('PAGE_STORE_BUDGET');
      yield page;
    }
    complete(streams);
    if(previous!==seal.indexHash||totalPages!==seal.totalPages||totalRows!==seal.totalRows||totalBytes!==seal.totalBytes
      ||JSON.stringify(summary(streams))!==JSON.stringify(seal.streams))fail('PAGE_STORE_INCOMPLETE');
    checkSeal();
  },async verify(){
    for await(const page of reader.pages()){void page;}
    return {verified:true,sealDigest:expectedSealDigest,bindingDigest:seal.bindingDigest,totalRows:seal.totalRows,
      totalPages:seal.totalPages,totalBytes:seal.totalBytes,streams:structuredClone(seal.streams),executionAuthorized:false};
  }};return reader;
}

async function* lines(file,limits,check){
  check();const {fd,stat}=openPrivate(file,limits.maxTotalBytes);let pending=Buffer.alloc(0),position=0;
  try{while(position<stat.size){
    check();const part=Buffer.alloc(Math.min(32768,stat.size-position)),n=fs.readSync(fd,part,0,part.length,position);
    if(!n)fail('PAGE_STORE_FILE_CHANGED');position+=n;pending=Buffer.concat([pending,part.subarray(0,n)]);let offset;
    while((offset=pending.indexOf(10))>=0){if(offset+1>limits.maxIndexLineBytes)fail('PAGE_STORE_BUDGET');yield pending.subarray(0,offset).toString('utf8');pending=pending.subarray(offset+1);}
    if(pending.length>=limits.maxIndexLineBytes)fail('PAGE_STORE_BUDGET');}
    if(pending.length)fail('PAGE_STORE_TRUNCATED_INDEX');
    const after=fs.fstatSync(fd);if(after.size!==stat.size||after.mtimeMs!==stat.mtimeMs||after.ctimeMs!==stat.ctimeMs)fail('PAGE_STORE_FILE_CHANGED');check();
  }finally{fs.closeSync(fd);}
}
