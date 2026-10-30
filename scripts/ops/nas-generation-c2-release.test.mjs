import assert from 'node:assert/strict';
import test from 'node:test';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {assertApproval,drained,assertKnownCommand,assertApplicationRollback,streamHash} from './nas-generation-c2-release.mjs';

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
