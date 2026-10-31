import assert from 'node:assert/strict';
import net from 'node:net';
import test from 'node:test';
import {createHash} from 'node:crypto';
import {scanSyntheticStream} from './clamav-boundary-protocol.mjs';

test('captures an early NUL-terminated stream-limit reply without reporting a completed stream', async () => {
  const server=net.createServer(socket=>socket.once('data',()=>socket.end('INSTREAM size limit exceeded. ERROR\0')));
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try {
    const result=await scanSyntheticStream(server.address().port,100*1024*1024+1);
    assert.equal(result.response,'INSTREAM size limit exceeded. ERROR');
    assert.equal(result.streamCompleted,false);
    assert(result.bytesQueued<result.requestedBytes);
  } finally {await new Promise(resolve=>server.close(resolve));}
});

test('streams the exact synthetic body and parses a fragmented response', async () => {
  const chunks=[];
  const server=net.createServer(socket=>{
    let input=Buffer.alloc(0),commandRead=false;
    socket.on('data',part=>{
      input=Buffer.concat([input,part]);
      if(!commandRead) {
        if(input.length<10)return;
        assert.equal(input.subarray(0,10).toString(),'zINSTREAM\0');
        input=input.subarray(10);commandRead=true;
      }
      while(input.length>=4) {
        const length=input.readUInt32BE();
        if(input.length<4+length)return;
        if(!length) {socket.write('stream: ');setTimeout(()=>socket.end('OK\0'),5);return;}
        chunks.push(input.subarray(4,4+length));input=input.subarray(4+length);
      }
    });
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try {
    const expected=Buffer.alloc(65539,0xa5);expected.write('tail',expected.length-4);
    const result=await scanSyntheticStream(server.address().port,expected.length,Buffer.from('tail'));
    assert.deepEqual(Buffer.concat(chunks),expected);
    assert.equal(result.response,'stream: OK');assert.equal(result.streamCompleted,true);
    assert.equal(result.bytesQueued,expected.length);
    assert.equal(result.queuedBodySha256,createHash('sha256').update(expected).digest('hex'));
  } finally {await new Promise(resolve=>server.close(resolve));}
});

test('rejects OK without the required response terminator', async () => {
  const server=net.createServer(socket=>socket.once('data',()=>socket.end('stream: OK')));
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try {await assert.rejects(scanSyntheticStream(server.address().port,1),/before complete response/);}
  finally {await new Promise(resolve=>server.close(resolve));}
});
