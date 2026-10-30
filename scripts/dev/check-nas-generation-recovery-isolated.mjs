import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {randomBytes,createHash} from 'node:crypto';
import {execFileSync,spawn,spawnSync} from 'node:child_process';
import {setTimeout as sleep} from 'node:timers/promises';

process.umask(0o077);
const repo=path.resolve(import.meta.dirname,'../..');
const run=`nas-generation-${Date.now()}-${randomBytes(3).toString('hex')}`;
const root=`/Users/vc/.zhuoyu-delivery/acceptance/${run}`;
fs.mkdirSync(root,{recursive:true,mode:0o700});
const cp=(bin,args,options={})=>execFileSync(bin,args,{encoding:'utf8',timeout:30000,stdio:['pipe','pipe','pipe'],...options});
const hash=x=>createHash('sha256').update(x).digest('hex');
const save=(name,value)=>fs.writeFileSync(`${root}/${name}.json`,JSON.stringify(value,null,2)+'\n',{mode:0o600});
const owned=[];
const before=()=>{
  const pid=cp('lsof',['-nP','-tiTCP:8080','-sTCP:LISTEN']).trim();
  assert(/^\d+$/.test(pid));
  return {pid,commandSha256:hash(cp('ps',['-ww','-p',pid,'-o','command=']))};
};
let formalBefore;
try {
  assert(!process.env.DOCKER_HOST);
  assert(cp('docker',['context','inspect','--format','{{.Endpoints.docker.Host}}']).trim().startsWith('unix://'));
  formalBefore=before();
  const results=[];
  for (const [version,image] of [
    ['8.4','sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6'],
    ['8.0.39','sha256:ccb8f749bb5e59f9f8f03bf7282c7ef27a93a1814a24f0a8a926fb4e19b7fb97'],
  ]) {
    assert.equal(cp('docker',['image','inspect','--format','{{.Id}}',image]).trim(),image);
    const name=`${run}-${version.replaceAll('.','-')}`;
    cp('docker',['run','--detach','--pull=never','--name',name,'--label',`com.zhuoyu.isolated-run=${run}`,
      '--publish','127.0.0.1::3306','--env','MYSQL_ALLOW_EMPTY_PASSWORD=yes',image,'--performance-schema=OFF','--skip-log-bin']);
    owned.push(name);
    let ready=false;
    for(let i=0;i<90;i++) {
      const check=spawnSync('docker',['exec',name,'mysqladmin','--host=127.0.0.1','ping','-uroot'],{stdio:'ignore'});
      if(check.status===0){ready=true;break;}
      await sleep(1000);
    }
    assert(ready,'Owned MySQL did not start');
    const port=Number(cp('docker',['port',name,'3306/tcp']).trim().split(':').at(-1));
    assert(port>10240&&port!==3306&&port!==18184);
    const log=fs.openSync(`${root}/${version}-maven.log`,'wx',0o600);
    const child=spawn(`${repo}/backend/mvnw`,['-o','-pl','delivery-app','-am',
      '-Dtest=StorageAutopilotGenerationMysqlIntegrationTest,StorageAutopilotCandidateQueryTest',
      '-Dsurefire.failIfNoSpecifiedTests=false','test'],{cwd:`${repo}/backend`,stdio:['ignore',log,log],env:{...process.env,
        NAS_GENERATION_MYSQL_URL:`jdbc:mysql://127.0.0.1:${port}/mysql?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC`,
        NAS_GENERATION_EVIDENCE_DIR:root}});
    const exit=await new Promise((resolve,reject)=>{child.once('error',reject);child.once('exit',resolve)});
    fs.closeSync(log);assert.equal(exit,0,`MySQL ${version} test failure: inspect private log`);
    const evidence=fs.readdirSync(root).find(f=>f.startsWith(`mysql-${version}.`)||f===`mysql-${version}-generation-cases.json`);
    assert(evidence,'Real SQL evidence missing');
    const cases=JSON.parse(fs.readFileSync(`${root}/${evidence}`));assert.equal(cases.passedCases.length,31);
    assert.equal(cp('docker',['exec',name,'mysql','-uroot','-N','-e',"SELECT COUNT(*) FROM information_schema.schemata WHERE LEFT(schema_name,15)='nas_generation_' "]).trim(),'0');
    results.push({version,passedCases:cases.passedCases.length,scope:cases.scope});
    console.log(`PASS MySQL ${version}: ${cases.passedCases.length} real-SQL generation cases`);
  }
  assert.deepEqual(before(),formalBefore);
  save('result',{status:'PASS',results,formalBefore,formalAfter:before(),released:false,bytePublicationTest:false});
} catch(error) {
  save('failure',{message:error.message,released:false});process.exitCode=1;
  console.error(`FAIL_CLOSED: ${error.message}`);
} finally {
  let removed=true;
  for(const name of owned){
    try {assert.equal(cp('docker',['inspect','--format','{{index .Config.Labels "com.zhuoyu.isolated-run"}}',name]).trim(),run);
      cp('docker',['rm','--force','--volumes',name]);}catch{removed=false;process.exitCode=1;}
  }
  let formalAfter;
  if(formalBefore){
    try{formalAfter=before();assert.deepEqual(formalAfter,formalBefore);}
    catch{process.exitCode=1;formalAfter={verificationFailed:true};}
  }
  save('cleanup',{ownedContainersRemoved:removed,formalBefore,formalAfter,formalTouched:false});
  console.log(`Evidence: ${root}`);
}
