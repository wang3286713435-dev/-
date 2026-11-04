#!/usr/bin/env python3
"""Run a complete packaged DataHub application against disposable local fixtures.

Only creates its own labelled Docker containers, 127.0.0.1 dynamic ports, and private
local directories. Credentials never appear in argv or the public manifest. SIGTERM
closes only this runner's child JVM and labelled container IDs. No production inputs.
"""
import argparse
import hashlib
import hmac
from datetime import datetime,timezone
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import urllib.request
import urllib.error
import uuid
import zipfile

ROOT=Path(__file__).resolve().parents[2]
JAVA=Path('/Users/vc/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home/bin/java')

def digest(path):
    h=hashlib.sha256()
    with open(path,'rb') as stream:
        for block in iter(lambda:stream.read(1024*1024),b''):h.update(block)
    return h.hexdigest()

def private(path,text):
    fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
    with os.fdopen(fd,'w') as output:output.write(text)

def run(args,stdin=None,check=True,timeout=60):
    result=subprocess.run(args,input=stdin,text=True,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=timeout)
    if check and result.returncode:raise RuntimeError('Command failed: '+args[0]+' '+args[1]+' (details retained privately)')
    return result

def http(port,path,method='GET',body=None,token=None,headers=None):
    hdr={'Content-Type':'application/json',**(headers or {})}
    if token:hdr['Authorization']='Bearer '+token
    data=None if body is None else json.dumps(body).encode()
    request=urllib.request.Request('http://127.0.0.1:'+str(port)+path,data=data,headers=hdr,method=method)
    try:
        with urllib.request.urlopen(request,timeout=15) as response:return response.status,json.load(response)
    except urllib.error.HTTPError as failure:
        raw=failure.read()
        try:payload=json.loads(raw)
        except ValueError:payload={'message':raw.decode(errors='replace')[:500]}
        return failure.code,payload

def live_process_group(group):
    rows=run(['/bin/ps','-axo','pid=,pgid=,stat='],timeout=5).stdout.splitlines()
    members=[]
    for row in rows:
        fields=row.split()
        if len(fields)!=3 or int(fields[1])!=group or fields[2].startswith('Z'):continue
        pid=int(fields[0])
        try:
            if os.getsid(pid)==group:members.append(pid)
        except ProcessLookupError:pass
    return members

def stop_owned_process_group(process,grace_seconds=25):
    # Only use for a Popen constructed by this runner with start_new_session=True.
    # Group/session IDs remain owned while any member lives, even if the JVM already exited.
    group=process.pid;receipt={'group':group,'signals':[],'remainingPids':[],'complete':False}
    for sig,timeout in ((signal.SIGTERM,grace_seconds),(signal.SIGKILL,5)):
        process.poll()
        members=live_process_group(group)
        if not members:receipt['complete']=True;return receipt
        try:os.killpg(group,sig)
        except ProcessLookupError:continue
        receipt['signals'].append({'signal':sig.name,'livePids':members})
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            process.poll()
            if not live_process_group(group):receipt['complete']=True;return receipt
            time.sleep(0.05)
    receipt['remainingPids']=live_process_group(group)
    receipt['complete']=not receipt['remainingPids']
    return receipt

def s3_request(endpoint,bucket,access,secret,method,query='',payload=b''):
    # Fixture-only SigV4 against the exact newly allocated loopback MinIO endpoint.
    if not endpoint.startswith('http://127.0.0.1:'):raise RuntimeError('Non-loopback S3 fixture refused')
    host=endpoint.removeprefix('http://');path='/'+bucket
    now=datetime.now(timezone.utc);stamp=now.strftime('%Y%m%dT%H%M%SZ');day=now.strftime('%Y%m%d')
    payload_hash=hashlib.sha256(payload).hexdigest()
    names='host;x-amz-content-sha256;x-amz-date'
    canonical_headers='host:'+host+'\nx-amz-content-sha256:'+payload_hash+'\nx-amz-date:'+stamp+'\n'
    canonical='\n'.join([method,path,query,canonical_headers,names,payload_hash])
    scope=day+'/us-east-1/s3/aws4_request'
    signing='AWS4-HMAC-SHA256\n'+stamp+'\n'+scope+'\n'+hashlib.sha256(canonical.encode()).hexdigest()
    def mac(key,value):return hmac.new(key,value.encode(),hashlib.sha256).digest()
    key=mac(mac(mac(mac(('AWS4'+secret).encode(),day),'us-east-1'),'s3'),'aws4_request')
    authorization='AWS4-HMAC-SHA256 Credential='+access+'/'+scope+', SignedHeaders='+names+', Signature='+hmac.new(key,signing.encode(),hashlib.sha256).hexdigest()
    request=urllib.request.Request(endpoint+path+('?' + query if query else ''),data=payload if method=='PUT' else None,method=method,
        headers={'Authorization':authorization,'x-amz-content-sha256':payload_hash,'x-amz-date':stamp,'Content-Type':'application/xml'})
    with urllib.request.urlopen(request,timeout=15) as response:return response.status,response.read()

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,required=True)
    parser.add_argument('--office-executable',type=Path,required=True)
    parser.add_argument('--evidence',type=Path,required=True)
    parser.add_argument('--hold-seconds',type=int,default=0)
    parser.add_argument('--persistent-maintenance',action='store_true')
    parser.add_argument('--exercise-http',action='store_true')
    parser.add_argument('--exercise-office',action='store_true')
    parser.add_argument('--exercise-membership',action='store_true')
    args=parser.parse_args()
    if not args.jar.is_file() or not 0<=args.hold_seconds<=900:parser.error('invalid jar or bounded hold')
    if args.exercise_membership and not args.exercise_office:parser.error('Membership checks reuse the real Office collaboration session fixture')
    if args.exercise_office and not args.exercise_http:parser.error('Office requires the HTTP lifecycle fixture')
    if args.persistent_maintenance and args.exercise_http:parser.error('HTTP lifecycle uses the new-instance default gate; persistent mode is bootstrap-only')
    evidence=args.evidence.resolve();evidence.mkdir(parents=True,exist_ok=False,mode=0o700)
    token=uuid.uuid4().hex;containers=[];app=None;app_log=None
    temporary=Path(tempfile.mkdtemp(prefix='datahub-bootstrap-',dir='/private/tmp')).resolve()
    manifest={'fixtureId':token,'sourceCommit':run(['git','-C',str(ROOT),'rev-parse','HEAD']).stdout.strip(),
        'backendTree':run(['git','-C',str(ROOT),'rev-parse','HEAD:backend']).stdout.strip(),
        'sourceJar':str(args.jar.resolve()),'privateRoot':str(temporary),'containers':[], 'steps':[], 'findings':[], 'outcome':'STARTING'}
    def record():
        (evidence/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
    def step(name,**values):
        manifest['steps'].append({'step':name,'time':time.time(),**values});record();print(name,flush=True)
    def stop_signal(signum,frame):raise KeyboardInterrupt('fixture stop requested')
    signal.signal(signal.SIGTERM,stop_signal);signal.signal(signal.SIGINT,stop_signal)
    record()
    try:
        for name in ['home','authority','state','office','intake','java-tmp']:(temporary/name).mkdir(mode=0o700)
        private(temporary/'empty-minio.env','')
        frozen=temporary/'application.jar';shutil.copyfile(args.jar,frozen)
        manifest['jarSha256']=digest(frozen)
        if manifest['jarSha256']!=digest(args.jar):raise RuntimeError('Source jar changed during freeze')
        dbpass=secrets.token_hex(24);rootpass=secrets.token_hex(24);miniouser='fixture'+token[:12];miniopass=secrets.token_hex(24)
        private(temporary/'mysql.env','MYSQL_ROOT_PASSWORD='+rootpass+'\nMYSQL_DATABASE=bootstrap_fixture\nMYSQL_USER=fixture\nMYSQL_PASSWORD='+dbpass+'\n')
        private(temporary/'minio.env','MINIO_ROOT_USER='+miniouser+'\nMINIO_ROOT_PASSWORD='+miniopass+'\n')
        private(temporary/'mysql-client.cnf','[client]\nuser=fixture\npassword='+dbpass+'\n')
        for service,image,port,args_tail in [
            ('mysql','mysql:8.0.39',3306,['--character-set-server=utf8mb4','--collation-server=utf8mb4_unicode_ci','--innodb-buffer-pool-size=67108864','--max-connections=40','--skip-log-bin']),
            ('minio','minio/minio:RELEASE.2025-04-22T22-12-26Z',9000,['server','/data','--console-address',':9001'])]:
            cmd=['docker','run','--pull=never','-d','--name','datahub-bootstrap-'+service+'-'+token[:12],
                '--label','datahub.bootstrap.fixture='+token,'--env-file',str(temporary/(service+'.env')),
                '-p','127.0.0.1::'+str(port),'--tmpfs',('/var/lib/mysql:rw,nosuid,size=1073741824' if service=='mysql' else '/data:rw,nosuid,size=268435456'),image,*args_tail]
            cid=run(cmd,timeout=90).stdout.strip();containers.append(cid)
            binding=json.loads(run(['docker','inspect','--format','{{json .NetworkSettings.Ports}}',cid]).stdout)[str(port)+'/tcp'][0]
            if binding['HostIp']!='127.0.0.1':raise RuntimeError('Non-loopback fixture refused')
            manifest['containers'].append({'service':service,'id':cid,'port':int(binding['HostPort']),'image':image});record()
        mysql=manifest['containers'][0];minio=manifest['containers'][1]
        run(['docker','cp',str(temporary/'mysql-client.cnf'),mysql['id']+':/tmp/bootstrap-client.cnf'])
        def sql(query,check=True):return run(['docker','exec','-i',mysql['id'],'mysql','--defaults-file=/tmp/bootstrap-client.cnf','--batch','--skip-column-names','bootstrap_fixture'],query,check,30)
        deadline=time.monotonic()+100
        while True:
            if sql('SELECT 1;',False).returncode==0:break
            if time.monotonic()>deadline:raise RuntimeError('Fresh MySQL did not become ready')
            time.sleep(1)
        step('FIXTURES_READY',mysqlVersion=sql('SELECT VERSION();').stdout.strip(),mysqlPort=mysql['port'],minioPort=minio['port'])
        endpoint=f"http://127.0.0.1:{minio['port']}";bucket='bootstrap-'+token[:12]
        s3_request(endpoint,bucket,miniouser,miniopass,'PUT')
        s3_request(endpoint,bucket,miniouser,miniopass,'PUT','versioning=',b'<VersioningConfiguration xmlns="http://s3.amazonaws.com/doc/2006-03-01/"><Status>Enabled</Status></VersioningConfiguration>')
        version_status,version_body=s3_request(endpoint,bucket,miniouser,miniopass,'GET','versioning=')
        (evidence/'bucket-versioning.xml').write_bytes(version_body)
        if version_status!=200 or b'<Status>Enabled</Status>' not in version_body:raise RuntimeError('Fixture bucket versioning not verified')
        step('BUCKET_VERSIONING_ENABLED')

        python=Path(shutil.which('python3')).resolve()
        inventory=(ROOT/'scripts/ops/native/nas-project-inventory.py').resolve()
        metadata=(ROOT/'scripts/ops/native/nas-project-metadata.py').resolve()
        source_helper=(ROOT/'scripts/ops/native/nas-objectification-pinned-read.py').resolve()
        probe=temporary/'StoreProbe.java'
        private(probe,'class StoreProbe { public static void main(String[] a) throws Exception { var s=java.nio.file.Files.getFileStore(java.nio.file.Path.of(a[0]));System.out.println(s.name());System.out.println(s.type()); } }')
        store_probe=run([str(JAVA),'-Duser.home='+str(temporary/'home'),'-Djava.io.tmpdir='+str(temporary/'java-tmp'),str(probe),str(temporary/'authority')])
        store_name,store_type=store_probe.stdout.strip().splitlines()
        properties={
            'server.address':'127.0.0.1','server.port':0,
            'spring.datasource.url':f"jdbc:mysql://127.0.0.1:{mysql['port']}/bootstrap_fixture?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8",
            'spring.datasource.username':'fixture','spring.datasource.password':dbpass,
            'spring.task.scheduling.enabled':False,
            'delivery.storage.minio.enabled':True,'delivery.storage.minio.endpoint':f"http://127.0.0.1:{minio['port']}",
            'delivery.storage.minio.access-key':miniouser,'delivery.storage.minio.secret-key':miniopass,
            'delivery.storage.minio.default-bucket':'bootstrap-'+token[:12],
            'delivery.storage.s3-compatible.enabled':False,
            'delivery.security.jwt.secret':secrets.token_hex(48),
            'delivery.authorization.simple-project-membership':True,
            'delivery.file-maintenance.enabled':args.persistent_maintenance,'delivery.file-maintenance.state-directory':str(temporary/'state'),
            'delivery.file-maintenance.build-sha256':manifest['jarSha256'],
            'delivery.nas.initialization.enabled':True,'delivery.nas.initialization.worker.enabled':True,
            'delivery.nas.initialization.worker.source-refresh.enabled':True,'delivery.nas.initialization.sync.enabled':True,
            'delivery.nas.initialization.authority-root':str(temporary/'authority'),
            'delivery.nas.initialization.expected-store-name':store_name,'delivery.nas.initialization.expected-store-type':store_type,
            'delivery.nas.initialization.inventory.helper':str(inventory),'delivery.nas.initialization.inventory.helper-sha256':digest(inventory),
            'delivery.nas.initialization.metadata.helper':str(metadata),'delivery.nas.initialization.metadata.helper-sha256':digest(metadata),
            'delivery.nas.initialization.inventory.python':str(python),'delivery.nas.initialization.inventory.python-sha256':digest(python),
            'delivery.nas.initialization.worker.temporary-directory':str(temporary/'intake'),
            'delivery.storage.objectification.safety.source-reader':str(source_helper),
            'delivery.storage.objectification.safety.source-reader-sha256':digest(source_helper),
            'delivery.storage.objectification.safety.python-executable':str(python),
            'delivery.storage.objectification.safety.python-executable-sha256':digest(python),
            'delivery.storage.objectification.safety.allow-local-test-filesystem':True,
            'delivery.storage.governance.secure-source-reader':str(source_helper),
            'delivery.storage.governance.secure-source-reader-sha256':digest(source_helper),
            'delivery.storage.governance.python-executable':str(python),
            'delivery.storage.governance.python-executable-sha256':digest(python),
            'delivery.storage.nas-intake.scanner.qualified':False,'delivery.storage.nas-intake.scanner.host':'127.0.0.1','delivery.storage.nas-intake.scanner.port':9,
            'delivery.mobile.upload.enabled':False,'delivery.mobile.upload.clamav.port':9,
            'delivery.nas.initialization.worker.poll-ms':1500,'delivery.nas.initialization.sync.poll-ms':3000,
            'delivery.collaboration.public-base-url':'http://127.0.0.1:18580',
            'delivery.cors.allowed-origins':'http://127.0.0.1:18580',
            'delivery.collaboration.viewer-cookie-secure':False,'delivery.collaboration.asset-share-enabled':True,
            'delivery.office-preview.enabled':True,'delivery.office-preview.executable':str(args.office_executable.resolve()),
            'delivery.office-preview.work-root':str(temporary/'office'),'delivery.file-task.worker-enabled':True,
            'delivery.asset.job-worker.enabled':False,'delivery.asset.nas-scan-patrol.enabled':False,
            'delivery.asset.nas-auto-mount.enabled':False,'delivery.storage.objectification.queue-worker.enabled':False,
            'delivery.storage.nas-copy-cleanup.enabled':False,'delivery.file-upload.cleanup.enabled':False,
            'delivery.file-delivery.enabled':False,'delivery.file-delivery.worker-enabled':False,'delivery.directory.projection.enabled':False,
            'delivery.collaboration.model-upload-cleanup.enabled':False,'delivery.collaboration.messaging.notifications.enabled':False,
            'delivery.notification.data-steward.initial-delay-ms':3600000,
            'delivery.hermes-agent-gateway.enabled':False,'delivery.feishu.bitable.enabled':False,
            'delivery.bim-lw.activation.worker':False,'delivery.bim-lw.activation.retry':False,
            'delivery.bim-lw.automation.discovery-enabled':False,'delivery.bim-lw.remote-gateway.enabled':False,
            'delivery.bim-lw.viewer.enabled':False,'delivery.bim-lw.submission.enabled':False,
            'delivery.bim-lw.maintenance.stale-binding.enabled':False,'delivery.bim-lw.maintenance.node-activation.enabled':False,
            'delivery.bim-lw.maintenance.succeeded-binding.enabled':False,'delivery.bim-lw.maintenance.legacy-ifc-mime.enabled':False,
            'management.endpoints.web.exposure.include':'health,info',
        }
        config=temporary/'application.yml';private(config,'\n'.join(key+': '+json.dumps(value) for key,value in properties.items())+'\n')
        # This is the sole credential-bearing config; only the redacted configuration is retained.
        public={key:('[REDACTED_SECRET]' if any(part in key for part in ['password','secret','access-key']) else value) for key,value in properties.items()}
        (evidence/'configuration-redacted.json').write_text(json.dumps(public,indent=2))
        app_log=open(evidence/'application.log','w');os.chmod(evidence/'application.log',0o600)
        app=subprocess.Popen([str(JAVA),'-Xmx768m','-Duser.home='+str(temporary/'home'),'-Djava.io.tmpdir='+str(temporary/'java-tmp'),
            '-Ddelivery.local-minio-env-file='+str(temporary/'empty-minio.env'),'-jar',str(frozen),
            '--spring.config.location=classpath:/application.yml,file:'+str(config)],cwd=temporary,
            env={'PATH':'/usr/bin:/bin:/usr/sbin:/sbin','LANG':'en_US.UTF-8'},stdout=app_log,stderr=subprocess.STDOUT,start_new_session=True)
        manifest['javaPid']=app.pid;manifest['javaProcessGroup']=app.pid;record()
        deadline=time.monotonic()+180;port=None
        while time.monotonic()<deadline:
            if app.poll() is not None:raise RuntimeError('Packaged application exited during bootstrap; inspect private application.log')
            text=(evidence/'application.log').read_text()
            match=re.search(r'Tomcat started on port (\d+)',text)
            if match:port=int(match.group(1));break
            time.sleep(1)
        if not port:raise RuntimeError('Packaged application bootstrap timed out')
        manifest['httpPort']=port;record()
        health=http(port,'/api/core/system/health');(evidence/'health.json').write_text(json.dumps(health,indent=2))
        migrations=sql("SELECT version,description,success FROM flyway_schema_history WHERE version IN ('117','118') ORDER BY installed_rank;").stdout
        (evidence/'migrations.txt').write_text(migrations)
        if not all(version+'\t' in migrations and any(line.startswith(version+'\t') and line.endswith('\t1') for line in migrations.splitlines()) for version in ('117','118')):raise RuntimeError('Required real migrations missing or failed')
        if health[0]!=200:raise RuntimeError('Packaged application health endpoint failed')
        step('BOOTSTRAP_READY',httpPort=port,healthStatus=health[0])
        # Randomize the known migration-created admin only inside this newly-created database.
        adminpass=secrets.token_hex(20)
        changed=sql("UPDATE core_users SET password_hash='{noop}"+adminpass+"', status='ACTIVE', deleted=0 WHERE id=1 AND username='admin'; SELECT ROW_COUNT();").stdout.strip()
        if changed!='1':raise RuntimeError('Isolated migrated admin identity not found')
        status,login=http(port,'/api/core/auth/login','POST',{'username':'admin','password':adminpass})
        data=login.get('data') or {};access=data.get('accessToken')
        if status==200 and access:
            if args.persistent_maintenance:
                state_status,state=http(port,'/api/data-steward/file-maintenance',token=access)
                (evidence/'maintenance-initial.json').write_text(json.dumps(state,ensure_ascii=False,indent=2))
                mode=(state.get('data') or {}).get('work',{}).get('mode')
                step('AUTHENTICATED_STATUS',status=state_status,mode=mode)
                if state_status!=200 or mode!='QUIESCENT':raise RuntimeError('Persistent gate did not start closed and quiescent')
            else:
                projects_status,projects=http(port,'/api/data-steward/assets/projects',token=access)
                (evidence/'initial-projects.json').write_text(json.dumps(projects,ensure_ascii=False,indent=2))
                if projects_status!=200:raise RuntimeError('Default-mode authorized project read failed')
                step('DEFAULT_GATE_AUTHENTICATED',status=projects_status)
            private(temporary/'session.json',json.dumps({'httpPort':port,'accessToken':access}))
            if args.exercise_http:
                def api(name,path,method='GET',body=None,headers=None):
                    status,payload=http(port,path,method,body,access,headers)
                    (evidence/(name+'.json')).write_text(json.dumps({'status':status,'body':payload},ensure_ascii=False,indent=2))
                    if status!=200 or payload.get('code')!='OK':raise RuntimeError(name+' failed: '+str(status)+' '+str(payload.get('code')))
                    return payload.get('data')
                samples=sql("SELECT id,code FROM core_projects WHERE deleted=0 ORDER BY id;").stdout.strip().splitlines()
                for sample in samples:
                    identity,code=sample.split('\t')
                    if not code.startswith('SAMPLE-'):raise RuntimeError('Unexpected non-sample project in new fixture')
                    api('archive-sample-'+identity,'/api/data-steward/assets/projects/'+identity+':archive','POST',{'confirmed':True,'confirmText':code})
                zero=api('zero-active-projects','/api/data-steward/assets/projects')
                if zero!=[]:raise RuntimeError('Authorized project list is not empty after isolated sample archival')
                (evidence/'project-counts-before.txt').write_text(sql("SELECT COUNT(*) AS physical_total, SUM(deleted=0 AND status='ACTIVE') AS active FROM core_projects;").stdout)
                project_dir=temporary/'authority'/'fixture-project';project_dir.mkdir(mode=0o700)
                documents=project_dir/'documents';documents.mkdir(mode=0o700)
                private(documents/'current.txt','isolated DataHub bootstrap content\n')
                expected_files={'current.txt'}
                if args.exercise_office:
                    with zipfile.ZipFile(documents/'preview.docx','w',compression=zipfile.ZIP_DEFLATED) as docx:
                        docx.writestr('[Content_Types].xml','<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>')
                        docx.writestr('_rels/.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>')
                        docx.writestr('word/document.xml','<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Isolated full application Office preview.</w:t></w:r></w:p><w:sectPr/></w:body></w:document>')
                    os.chmod(documents/'preview.docx',0o600);expected_files.add('preview.docx')
                discovery=api('discovery','/api/data-steward/nas-initialization/discoveries','POST')
                candidates=[item for item in discovery['projects'] if item['name']=='fixture-project']
                if len(candidates)!=1:raise RuntimeError('Local fixture project was not uniquely discovered')
                candidate=candidates[0]['candidateHandle'];base='/api/data-steward/nas-initialization/candidates/'+candidate
                preflight=api('preflight',base+':preflight','POST')
                request={'expectedCandidateRowVersion':preflight['candidateRowVersion'],'expectedRootRowVersion':preflight.get('rootRowVersion') or 0,
                    'mode':'INITIALIZE','createProject':True,'projectManagerUserId':1,'creationKind':'EXISTING_FOLDER',
                    'projectAttributes':{'projectName':'Isolated HTTP Project','projectProgressPercent':25,'budgetAmount':10000,'currencyCode':'CNY','contractClientName':'Fixture Client'}}
                key='fixture-'+token
                created=api('project-initialize',base+':initialize','POST',request,{'Idempotency-Key':key})
                repeated=api('project-initialize-repeated',base+':initialize','POST',request,{'Idempotency-Key':key})
                if created['projectHandle']!=repeated['projectHandle'] or created['runHandle']!=repeated['runHandle']:raise RuntimeError('Duplicate initialization created different identity')
                progress_path='/api/data-steward/nas-initialization/projects/'+created['projectHandle']+'/runs/'+created['runHandle']
                deadline=time.monotonic()+150;latest=created
                while time.monotonic()<deadline:
                    latest=api('project-progress',progress_path)
                    if latest['status'] in ['COMPLETED','COMPLETED_WITH_ISSUES','FAILED','CANCELLED']:break
                    time.sleep(2)
                if latest['status']!='COMPLETED' or latest['progress']['verified']!=len(expected_files):raise RuntimeError('Single-file Worker did not complete: '+latest['status'])
                project_id=int(latest['projectNavigationPath'].rstrip('/').split('/')[-1])
                tree=api('project-file-tree','/api/data-steward/catalog/directory-children?projectId='+str(project_id))
                files=api('project-files','/api/data-steward/catalog/files?projectId='+str(project_id))
                if files['total']!=len(expected_files) or {item['fileName'] for item in files['items']}!=expected_files:raise RuntimeError('Exact synthetic business file tree not visible')
                (evidence/'metadata-document.json').write_bytes((project_dir/'项目属性.json').read_bytes())
                (evidence/'metadata-state.txt').write_text(sql('SELECT state FROM data_nas_project_metadata_intents WHERE project_id='+str(project_id)+';').stdout)
                (evidence/'project-counts-after.txt').write_text(sql('SELECT COUNT(*) FROM core_projects WHERE deleted=0 AND status=\'ACTIVE\';').stdout)
                if tree['files']['total']!=0:raise RuntimeError('Verified project metadata incorrectly appears in root overlay')
                step('HTTP_PROJECT_WORKER_PASS',projectId=project_id,verified=latest['progress']['verified'],verifiedBytes=latest['progress']['verifiedBytes'])
                if args.exercise_office:
                    jar=CookieJar();browser=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
                    origin='http://127.0.0.1:18580'
                    def browser_json(path,method='GET',body=None,csrf=None):
                        headers={'Content-Type':'application/json','Origin':origin}
                        if csrf:headers['X-CSRF-Token']=csrf
                        request=urllib.request.Request('http://127.0.0.1:'+str(port)+path,
                            data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
                        try:
                            with browser.open(request,timeout=20) as response:return response.status,json.load(response)
                        except urllib.error.HTTPError as error:
                            raw=error.read()
                            try:payload=json.loads(raw)
                            except ValueError:payload={'code':'NON_JSON_ERROR','message':raw.decode(errors='replace')[:300]}
                            (evidence/'last-browser-error.json').write_text(json.dumps({'status':error.code,'path':path.split('?')[0],'body':payload},ensure_ascii=False,indent=2))
                            return error.code,payload
                    code,session=browser_json('/api/collaboration/auth/password-login','POST',{'loginName':'admin','password':adminpass})
                    if code!=200 or session.get('code')!='OK':raise RuntimeError('Real collaboration cookie login failed: '+str(code))
                    if not any(cookie.name=='ZHUOYU_COLLAB_LOBBY' for cookie in jar):raise RuntimeError('Collaboration HttpOnly session cookie missing')
                    def csrf():
                        code,token_response=browser_json('/api/collaboration/auth/csrf:bootstrap','POST')
                        if code!=200:raise RuntimeError('Real CSRF bootstrap failed')
                        return token_response['data']['csrfToken']
                    code,entered=browser_json('/api/collaboration/projects/'+str(project_id)+':enter','POST',csrf=csrf())
                    (evidence/'collaboration-enter.json').write_text(json.dumps({'status':code,'body':entered},ensure_ascii=False,indent=2))
                    if code!=200:raise RuntimeError('Real collaboration project entry failed')
                    files_base='/api/collaboration/projects/'+str(project_id)+'/files-v2'
                    code,root_page=browser_json(files_base+'/root')
                    (evidence/'collaboration-root.json').write_text(json.dumps({'status':code,'body':root_page},ensure_ascii=False,indent=2))
                    if code!=200:raise RuntimeError('Real collaboration root failed')
                    root_items=root_page['data']['items']
                    if any(item['name']=='项目属性.json' for item in root_items):raise RuntimeError('System metadata leaked into collaboration tree')
                    directory=next(item for item in root_items if item['name']=='documents')
                    directory_id=directory['access']['identity']['directoryId']
                    code,page=browser_json(files_base+'/directories/'+directory_id+'/entries')
                    (evidence/'collaboration-entries.json').write_text(json.dumps({'status':code,'body':page},ensure_ascii=False,indent=2))
                    if code!=200 or {item['name'] for item in page['data']['items']}!=expected_files:raise RuntimeError('Collaboration business tree mismatch')
                    office=next(item for item in page['data']['items'] if item['name']=='preview.docx')
                    identity=office['access']['identity'];file_id=identity['fileId'];revision_id=identity['revisionId']
                    preview_path=files_base+'/files/'+file_id+'/revisions/'+revision_id+'/preview-tickets'
                    history=[];deadline=time.monotonic()+120;ticket=None
                    while time.monotonic()<deadline:
                        code,preview=browser_json(preview_path,'POST',csrf=csrf())
                        history.append({'status':code,'code':preview.get('code'),'data':preview.get('data') if code!=200 else {'revisionId':preview['data']['revisionId'],'contentPath':'[REDACTED_TICKET_PATH]'}})
                        (evidence/'office-preview-history.json').write_text(json.dumps(history,ensure_ascii=False,indent=2))
                        if code==200:ticket=preview['data'];break
                        if code!=202:raise RuntimeError('Office preparation failed: '+str(code)+' '+str(preview.get('code')))
                        time.sleep(2)
                    if ticket is None or not any(item['status']==202 for item in history):raise RuntimeError('Office pending-to-ready transition not observed')
                    if ticket['revisionId']!=revision_id or not ticket['contentPath'].startswith('/api/collaboration/'):raise RuntimeError('Unexpected fixed revision ticket')
                    request=urllib.request.Request('http://127.0.0.1:'+str(port)+ticket['contentPath'])
                    with browser.open(request,timeout=20) as response:
                        pdf=response.read(5*1024*1024);content_type=response.headers.get('Content-Type');pdf_status=response.status
                    if pdf_status!=200 or not pdf.startswith(b'%PDF-') or content_type!='application/pdf':raise RuntimeError('Authenticated fixed revision PDF read failed')
                    (evidence/'office-preview.pdf').write_bytes(pdf)
                    step('HTTP_OFFICE_PREVIEW_PASS',revisionId=revision_id,pdfStatus=pdf_status,pdfBytes=len(pdf),pdfSha256=hashlib.sha256(pdf).hexdigest())
                    if args.exercise_membership:
                        employee_password=secrets.token_hex(20)
                        employee=api('employee-created','/api/core/users','POST',{'username':'fixture.employee','phoneNumber':'13000000001','displayName':'Isolated Employee','departmentName':'Fixture','password':employee_password})
                        employee_id=employee['userId']
                        membership=[]
                        def employee_probe(label,allowed):
                            code,result=http(port,'/api/core/auth/login','POST',{'username':'fixture.employee','password':employee_password})
                            if code!=200:raise RuntimeError('Real employee DataHub login failed')
                            employee_access=result['data']['accessToken']
                            read_code,read=http(port,'/api/data-steward/assets/files?projectId='+str(project_id),token=employee_access)
                            (evidence/('employee-'+label+'-datahub.json')).write_text(json.dumps({'status':read_code,'body':read},ensure_ascii=False,indent=2))
                            if read_code!=(200 if allowed else 403):raise RuntimeError(label+' employee DataHub access mismatch: '+str(read_code))
                            catalog_code,catalog=http(port,'/api/data-steward/catalog/files?projectId='+str(project_id),token=employee_access)
                            (evidence/('employee-'+label+'-catalog.json')).write_text(json.dumps({'status':catalog_code,'body':catalog},ensure_ascii=False,indent=2))
                            if catalog_code!=200 or catalog['data']['total']!=(len(expected_files) if allowed else 0):raise RuntimeError('Employee catalog collection leaks or omits scoped files')
                            jar.clear()
                            code,session=browser_json('/api/collaboration/auth/password-login','POST',{'loginName':'fixture.employee','password':employee_password})
                            if code!=200:raise RuntimeError('Real employee collaboration login failed')
                            enter_code,result=browser_json('/api/collaboration/projects/'+str(project_id)+':enter','POST',csrf=csrf())
                            enter_error=result.get('code')
                            if allowed and enter_code!=200:raise RuntimeError(label+' joined employee collaboration entry failed: '+str(enter_code))
                            if not allowed and enter_code!=403:
                                raise RuntimeError(label+' expected central collaboration 403: '+str(enter_code)+' '+str(enter_error))
                            root_code,result=browser_json(files_base+'/root')
                            (evidence/('employee-'+label+'-collaboration-root.json')).write_text(json.dumps({'status':root_code,'body':result},ensure_ascii=False,indent=2))
                            if (allowed and root_code!=200) or (not allowed and root_code not in (401,403)):raise RuntimeError('Employee collaboration file visibility mismatch')
                            membership.append({'phase':label,'dataHubRead':read_code,'collaborationEnter':enter_code,'collaborationEnterCode':enter_error,'collaborationRoot':root_code})
                            (evidence/'employee-membership.json').write_text(json.dumps(membership,indent=2))
                        employee_probe('not-joined',False)
                        api('employee-joined','/api/core/users/'+str(employee_id)+'/project-roles','PUT',{'assignments':[{'projectId':project_id,'roleCode':'DELIVERY_MEMBER'}],'confirmed':True})
                        employee_probe('joined',True)
                        api('employee-removed','/api/core/users/'+str(employee_id)+'/project-roles','PUT',{'assignments':[],'confirmed':True})
                        employee_probe('removed',False)
                        step('HTTP_EMPLOYEE_MEMBERSHIP_PASS',employeeId=employee_id)
                    # Simulate an external edit only in this fixture, after the healthy import/preview evidence.
                    metadata_path=project_dir/'项目属性.json'
                    before=metadata_path.read_bytes();metadata_path.write_bytes(before+b'\n')
                    changed=api('external-metadata-edit-visible','/api/data-steward/catalog/directory-children?projectId='+str(project_id))
                    if not any(item['fileName']=='项目属性.json' for item in changed['files']['items']):raise RuntimeError('External metadata edit was silently hidden')
                    if metadata_path.read_bytes()!=before+b'\n':raise RuntimeError('Read-only metadata proof rewrote the externally changed fixture')
                    step('EXTERNAL_METADATA_EDIT_VISIBLE')
        else:
            (evidence/'login-failure-redacted.json').write_text(json.dumps({'status':status,'code':login.get('code'),'message':login.get('message')},ensure_ascii=False))
            step('LOGIN_NOT_COVERED',status=status)
            if args.exercise_http or args.persistent_maintenance:raise RuntimeError('Required real fixture login failed')
        manifest['outcome']='BOOTSTRAP_PASS_WITH_FINDINGS' if manifest['findings'] else 'BOOTSTRAP_PASS';record()
        until=time.monotonic()+args.hold_seconds
        while time.monotonic()<until and not (evidence/'finish').exists():
            if app.poll() is not None:raise RuntimeError('Application exited during bounded observation')
            time.sleep(1)
    except BaseException as failure:
        manifest['outcome']='FAIL';manifest['failure']=str(failure);record();print('BOOTSTRAP_FAILED '+str(failure),flush=True)
    finally:
        # Capture task outcomes while this run's own database still exists, including failed async work.
        if 'sql' in locals():
            diagnostics={
                'file-task-state.txt':'SELECT task_type,state,lease_epoch,progress_current,progress_total,failure_code,failure_message FROM data_collaboration_file_tasks;',
                'office-artifact-state.txt':'SELECT id,preview_status,office_error_code,office_engine_profile,office_source_revision_id,office_source_checksum,office_lease_epoch,size_bytes FROM data_preview_artifacts;',
                'office-object-intent-state.txt':'SELECT artifact_id,lease_epoch,state,size_bytes FROM data_office_preview_object_intents;',
                'office-source-pins.txt':'SELECT id,file_id,status,checksum,size_bytes FROM data_file_revisions;'
            }
            for filename,query in diagnostics.items():
                try:
                    result=sql(query,False);(evidence/filename).write_text(result.stdout+result.stderr)
                except Exception as diagnostic_error:
                    (evidence/filename).write_text('Diagnostic unavailable: '+type(diagnostic_error).__name__)
        process_cleanup={'complete':True,'signals':[]}
        if app is not None:
            try:process_cleanup=stop_owned_process_group(app)
            except Exception as cleanup_error:
                process_cleanup={'complete':False,'error':type(cleanup_error).__name__}
            manifest['javaExitCode']=app.poll()
        manifest['processCleanup']=process_cleanup
        if app_log:app_log.close()
        cleanup=[]
        for cid in reversed(containers):
            label=run(['docker','inspect','--format','{{index .Config.Labels "datahub.bootstrap.fixture"}}',cid],check=False).stdout.strip()
            if label!=token:cleanup.append({'id':cid,'removed':False,'reason':'ownership-label-mismatch'});continue
            run(['docker','stop','-t','10',cid],check=False,timeout=25)
            removed=run(['docker','rm',cid],check=False).returncode==0
            cleanup.append({'id':cid,'removed':removed})
        manifest['cleanup']=cleanup
        if process_cleanup['complete'] and temporary.name.startswith('datahub-bootstrap-') and temporary.parent==Path('/private/tmp'):
            shutil.rmtree(temporary);manifest['privateRootRemoved']=True
        if not process_cleanup['complete']:
            manifest['outcome']='FAIL';manifest['failure']='Owned process cleanup incomplete; private directory retained'
        record()
    return 0 if manifest['outcome']=='BOOTSTRAP_PASS' else 1
if __name__=='__main__':sys.exit(main())
