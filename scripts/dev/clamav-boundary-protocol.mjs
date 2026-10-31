import assert from 'node:assert/strict';
import net from 'node:net';
import {createHash} from 'node:crypto';

// Synthetic data only: callers cannot supply a filesystem path or remote host.
export function scanSyntheticStream(port,sizeBytes,tail=Buffer.alloc(0)) {
  assert(Number.isInteger(port)&&port>0&&port<65536);
  assert(Number.isSafeInteger(sizeBytes)&&sizeBytes>0&&sizeBytes<=201*1024*1024);
  assert(Buffer.isBuffer(tail)&&tail.length<=sizeBytes);
  return new Promise((resolve,reject)=>{
    const started=performance.now(),socket=net.createConnection({host:'127.0.0.1',port});
    let settled=false,response=Buffer.alloc(0),bytesQueued=0,streamCompleted=false;
    const digest=createHash('sha256');
    const deadline=setTimeout(()=>finish(Error('isolated scan deadline exceeded')),180000);
    const finish=(error)=>{
      if(settled)return;
      settled=true;clearTimeout(deadline);socket.destroy();
      if(error)reject(error);
      else resolve({requestedBytes:sizeBytes,bytesQueued,streamCompleted,
        queuedBodySha256:digest.digest('hex'),response:response.subarray(0,response.indexOf(0)).toString('utf8'),
        elapsedMs:Math.round(performance.now()-started)});
    };
    socket.on('error',finish);
    socket.on('close',()=>{if(!settled)finish(Error('scan socket closed before complete response'));});
    socket.on('data',part=>{
      response=Buffer.concat([response,part]);
      if(response.length>4096)return finish(Error('oversized scanner response'));
      if(response.includes(0))finish();
    });
    const write=bytes=>new Promise((yes,no)=>socket.write(bytes,error=>error?no(error):yes()));
    socket.once('connect',async()=>{
      try {
        await write(Buffer.from('zINSTREAM\0'));
        while(!settled&&bytesQueued<sizeBytes) {
          const offset=bytesQueued,length=Math.min(64*1024,sizeBytes-offset),body=Buffer.alloc(length,0xa5);
          const tailStart=sizeBytes-tail.length,overlap=Math.max(offset,tailStart);
          if(overlap<offset+length)tail.copy(body,overlap-offset,overlap-tailStart);
          const frame=Buffer.alloc(4+length);frame.writeUInt32BE(length);body.copy(frame,4);
          digest.update(body);bytesQueued+=length;await write(frame);
        }
        if(!settled) {streamCompleted=true;await write(Buffer.alloc(4));}
      } catch(error) {if(!settled)finish(error);}
    });
  });
}
