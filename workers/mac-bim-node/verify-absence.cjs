'use strict';

const path = require('node:path');
const http = require('node:http');
const {performance} = require('node:perf_hooks');
const {socketHash} = require('./stage.cjs');

const API = '/v1.49';
const MAX_BODY = 256 * 1024;
const MAX_PLAN = 16 * 1024;
const SHA = /^[a-f0-9]{64}$/;
const FIELDS = ['socket','socketIdentity','daemonId','scopeHash','markerHash','ids'];

function check(ok) {
  if (!ok) throw new Error('MAC_IFC_ABSENCE_UNCONFIRMED');
}
function validPlan(p) {
  check(p && Object.getPrototypeOf(p) === Object.prototype &&
    Object.keys(p).length === FIELDS.length && FIELDS.every(key => Object.hasOwn(p,key)));
  check(typeof p.socket === 'string' && p.socket.length <= 4096 && path.isAbsolute(p.socket) &&
    path.normalize(p.socket) === p.socket && !/[\x00-\x1f]/.test(p.socket));
  check([p.scopeHash,p.socketIdentity].every(value => typeof value === 'string' && SHA.test(value)) &&
    typeof p.daemonId === 'string' && /^[A-Za-z0-9][A-Za-z0-9:._-]{7,127}$/.test(p.daemonId));
  check(Array.isArray(p.ids) && p.ids.length <= 64 && p.ids.every(id => typeof id === 'string' && SHA.test(id)) &&
    new Set(p.ids).size === p.ids.length);
  check((p.markerHash === null && p.ids.length === 0) ||
    (typeof p.markerHash === 'string' && /^sha256:[a-f0-9]{64}$/.test(p.markerHash)));
}

async function verifyAbsence(plan, io = {socketHash,get:readJson}) {
  validPlan(plan);
  const p = {...plan, ids:[...plan.ids]};
  const deadline = performance.now()+12000;
  async function checkedGet(endpoint, expectedStatus) {
    check(io.socketHash(p.socket) === p.socketIdentity);
    const remaining = Math.floor(deadline-performance.now());
    check(remaining > 0);
    const response = await io.get(p.socket,endpoint,expectedStatus,Math.min(1800,remaining));
    check(io.socketHash(p.socket) === p.socketIdentity && performance.now() < deadline &&
      response.status === expectedStatus);
    return response.body;
  }
  async function checkDaemon() {
    const d = await checkedGet(API+'/info',200);
    check(d && d.ID === p.daemonId && d.OSType === 'linux' && ['aarch64','arm64'].includes(d.Architecture));
  }
  await checkDaemon();
  for (const id of p.ids) {
    const error = await checkedGet(API+'/containers/'+id+'/json',404);
    check(error && error.message === 'No such container: '+id);
  }
  const labels = ['com.zhuoyu.bim-lw.scope-hash='+p.scopeHash];
  if (p.markerHash !== null) labels.push('com.zhuoyu.bim-lw.cleanup-marker-hash='+p.markerHash);
  for (const label of labels) {
    const filters=encodeURIComponent(JSON.stringify({label:{[label]:true}}));
    const rows=await checkedGet(API+'/containers/json?all=1&filters='+filters,200);
    check(Array.isArray(rows) && rows.length === 0);
  }
  await checkDaemon();
}

function readJson(socket,endpoint,status,timeoutMs) {
  return new Promise((resolve,reject) => {
    const request = http.get({socketPath:socket,path:endpoint,agent:false,maxHeaderSize:16384,
      headers:{Accept:'application/json','Accept-Encoding':'identity','Cache-Control':'no-store',Connection:'close'}},
    response => {
      const chunks=[];
      let bytes=0;
      const length=response.headers['content-length'];
      const encoding=response.headers['content-encoding'];
      const type=(response.headers['content-type'] || '').split(';')[0].trim();
      if (response.statusCode !== status || type !== 'application/json' ||
        (encoding && encoding !== 'identity') || (length !== undefined &&
        (!/^\d{1,7}$/.test(length) || Number(length) > MAX_BODY))) {
        request.destroy(new Error('RESPONSE'));
        return;
      }
      response.on('data',chunk => {
        bytes+=chunk.length;
        if (bytes > MAX_BODY) request.destroy(new Error('BOUND'));
        else chunks.push(chunk);
      });
      response.on('end',() => {
        try {
          check(response.complete && bytes > 0 && (length === undefined || bytes === Number(length)));
          const body=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(Buffer.concat(chunks,bytes)));
          resolve({status:response.statusCode,body});
        } catch (error) { reject(error); }
      });
      response.on('aborted',() => reject(new Error('ABORT')));
      response.on('error',reject);
    });
    const timer=setTimeout(() => request.destroy(new Error('TIMEOUT')),timeoutMs);
    request.on('error',reject);
    request.on('close',() => clearTimeout(timer));
  });
}

async function main() {
  check(process.argv.length === 2 && process.platform === 'darwin' && process.arch === 'arm64');
  const chunks=[];
  let bytes=0;
  const timer=setTimeout(() => process.stdin.destroy(new Error('INPUT_TIMEOUT')),2000);
  try {
    for await (const chunk of process.stdin) {
      bytes+=chunk.length;
      check(bytes <= MAX_PLAN);
      chunks.push(chunk);
    }
  } finally { clearTimeout(timer); }
  const plan=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(Buffer.concat(chunks,bytes)));
  await verifyAbsence(plan);
  process.stdout.write('ABSENT\n');
}

module.exports = {verifyAbsence};
if (require.main === module) main().catch(() => {
  process.stderr.write('MAC_IFC_ABSENCE_UNCONFIRMED\n');
  process.exitCode=75;
});
