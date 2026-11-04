#!/usr/bin/env python3
"""Fresh private MySQL-only authorization acceptance; stops its exact container in finally."""
import argparse,json,os,secrets,shutil,subprocess,time
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--evidence',type=Path,required=True);p.add_argument('--java-home',type=Path,required=True);a=p.parse_args()
started=time.time();repo=Path(__file__).resolve().parents[2];e=a.evidence.resolve();e.mkdir(parents=True,exist_ok=False)
private=e/'private';private.mkdir(mode=0o700);password=secrets.token_hex(24)
for name,contents in [('mysql.env','MYSQL_ROOT_PASSWORD='+password+'\n'),('credentials.json',json.dumps({'password':password}))]:
    with (private/name).open('x') as f:os.chmod(private/name,0o600);f.write(contents)
docker=shutil.which('docker') or '/Users/vc/.docker/bin/docker';owner='simple-permissions-mysql-20261105';cid=None
try:
    subprocess.run([docker,'image','inspect','mysql:8.0.39'],check=True,stdout=subprocess.DEVNULL)
    cid=subprocess.check_output([docker,'run','-d','--name',owner+'-'+secrets.token_hex(4),'--label','com.zhuoyu.owner='+owner,
        '--memory=768m','--tmpfs','/var/lib/mysql:rw,size=512m','-p','127.0.0.1::3306','--env-file',str(private/'mysql.env'),'mysql:8.0.39'],text=True).strip()
    actual=json.loads(subprocess.check_output([docker,'inspect',cid]))[0]
    (e/'fixture.json').write_text(json.dumps({'owner':owner,'id':cid,'image':actual['Image'],'ports':actual['NetworkSettings']['Ports']},indent=2))
    for attempt in range(60):
        if subprocess.run([docker,'exec',cid,'sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin -uroot ping --silent'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0:break
        time.sleep(1)
    else:raise RuntimeError('Owned MySQL not ready')
    env=dict(os.environ,JAVA_HOME=str(a.java_home.resolve()),SIMPLE_PERMISSIONS_FIXTURE=str(e))
    with (e/'verification.log').open('w') as log:
        result=subprocess.run([str(repo/'backend/mvnw'),'-o','-f',str(repo/'backend/pom.xml'),'-pl','delivery-app','-am',
            '-Dtest=SimplePermissionsMysqlHttpIntegrationTest,AssetApplicationServiceProjectCapabilityTest,BimAssetRepositoryProjectAccessTest','-Dsurefire.failIfNoSpecifiedTests=false','test'],cwd=repo,env=env,stdout=log,stderr=subprocess.STDOUT)
    if result.returncode:raise RuntimeError('Verification failed; inspect verification.log')
finally:
    report=repo/'backend/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.SimplePermissionsMysqlHttpIntegrationTest.xml'
    if report.exists() and report.stat().st_mtime>=started:shutil.copy2(report,e/'test-results.xml')
    if cid:
        current=json.loads(subprocess.check_output([docker,'inspect',cid]))[0]
        assert current['Id']==cid and current['Config']['Labels']['com.zhuoyu.owner']==owner
        if current['State']['Running']:subprocess.run([docker,'stop','--time','15',cid],check=True,stdout=subprocess.DEVNULL)
        stopped=json.loads(subprocess.check_output([docker,'inspect',cid]))[0]
        assert not stopped['State']['Running']
        (e/'stopped.json').write_text(json.dumps({'id':cid,'running':False}))
