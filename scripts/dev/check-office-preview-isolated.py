#!/usr/bin/env python3
"""Run Office V118 acceptance only against two newly-owned disposable containers."""
import json, os, secrets, signal, socket, subprocess, sys, time
from pathlib import Path
root=Path(__file__).resolve().parents[2]
run=Path.home()/'.zhuoyu-delivery/acceptance/office-preview-core-20261105'/('isolated-'+time.strftime('%Y%m%d-%H%M%S'))
run.mkdir(parents=True)
cids=[]; child=None
mysql_password=secrets.token_urlsafe(24); minio_key='office'+secrets.token_hex(8); minio_secret=secrets.token_urlsafe(32)
def command(args,**kw):return subprocess.check_output(args,text=True,timeout=kw.pop('timeout',30),**kw).strip()
def free_port():
    with socket.socket() as listener:
        listener.bind(('127.0.0.1',0));return str(listener.getsockname()[1])
def stop_signal(*_):raise KeyboardInterrupt()
signal.signal(signal.SIGTERM,stop_signal)
try:
    for name,lines in [('mysql.env',[f'MYSQL_ROOT_PASSWORD={mysql_password}','MYSQL_DATABASE=office_preview_isolated']),('minio.env',[f'MINIO_ROOT_USER={minio_key}',f'MINIO_ROOT_PASSWORD={minio_secret}'])]:
        p=run/name;p.write_text('\n'.join(lines)+'\n');p.chmod(0o600)
    suffix=secrets.token_hex(5)
    mysql_port=free_port();minio_port=free_port()
    while minio_port==mysql_port:minio_port=free_port()
    mysql=command(['docker','run','-d','--rm','--name','codex-office-mysql-'+suffix,'--label','codex.owner=office-preview-isolated','--memory','1g','--env-file',str(run/'mysql.env'),'-p',f'127.0.0.1:{mysql_port}:3306',os.environ.get('OFFICE_ISOLATED_MYSQL_IMAGE','mysql:8.0.39'),'--character-set-server=utf8mb4','--collation-server=utf8mb4_unicode_ci']);cids.append(mysql)
    minio=command(['docker','run','-d','--rm','--name','codex-office-minio-'+suffix,'--label','codex.owner=office-preview-isolated','--memory','768m','--env-file',str(run/'minio.env'),'-p',f'127.0.0.1:{minio_port}:9000','minio/minio:RELEASE.2025-04-22T22-12-26Z','server','/data']);cids.append(minio)
    mysql_port=command(['docker','port',mysql,'3306/tcp']).rsplit(':',1)[1]
    minio_port=command(['docker','port',minio,'9000/tcp']).rsplit(':',1)[1]
    (run/'owned-containers.json').write_text(json.dumps({'mysql':mysql,'minio':minio,'mysqlPort':mysql_port,'minioPort':minio_port},indent=2))
    print('OWNED_FIXTURE '+str(run),flush=True)
    for _ in range(100):
        ready=subprocess.run(['docker','exec',mysql,'sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin -uroot ping --silent'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=5).returncode==0
        if ready:break
        time.sleep(1)
    else:raise RuntimeError('owned MySQL did not become ready')
    env=os.environ.copy();env.update({'JAVA_HOME':'/Users/vc/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home','OFFICE_ISOLATED_MYSQL_URL':f'jdbc:mysql://127.0.0.1:{mysql_port}/office_preview_isolated?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC','OFFICE_ISOLATED_MYSQL_PASSWORD':mysql_password,'OFFICE_ISOLATED_MINIO_URL':f'http://127.0.0.1:{minio_port}','OFFICE_ISOLATED_MINIO_ACCESS_KEY':minio_key,'OFFICE_ISOLATED_MINIO_SECRET_KEY':minio_secret,'OFFICE_ISOLATED_EVIDENCE':str(run),'OFFICE_TEST_EXECUTABLE':str(Path.home()/'.zhuoyu-delivery/tools/office-preview-26.8.2/LibreOffice.app/Contents/MacOS/soffice')})
    with (run/'maven.log').open('w') as log:
        child=subprocess.Popen(['./mvnw','-o','-pl','delivery-app','-am','-Dtest=OfficePreviewV118IsolatedIntegrationTest','-Dsurefire.failIfNoSpecifiedTests=false','test'],cwd=root/'backend',env=env,stdout=log,stderr=subprocess.STDOUT,start_new_session=True)
        restarted=False
        while child.poll() is None:
            if not restarted and (run/'restart-owned-infrastructure.request').exists():
                events=[]
                for cid in cids:
                    command(['docker','restart','--time','10',cid],timeout=40);events.append({'cid':cid,'action':'restart'})
                for _ in range(60):
                    db_ok=subprocess.run(['docker','exec',mysql,'sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin -uroot ping --silent'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=5).returncode==0
                    object_ok=subprocess.run(['/usr/bin/curl','-fsS','--max-time','2',f'http://127.0.0.1:{minio_port}/minio/health/live'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=3).returncode==0
                    if db_ok and object_ok:break
                    time.sleep(1)
                else:raise RuntimeError('owned infrastructure did not recover after restart')
                (run/'restart-owned-infrastructure.done').write_text(json.dumps(events,indent=2));restarted=True
            time.sleep(0.5)
        code=child.returncode
    (run/'result.json').write_text(json.dumps({'exitCode':code},indent=2));print('TEST_EXIT '+str(code),flush=True)
    sys.exit(code)
finally:
    if child is not None and child.poll() is None:
        os.killpg(child.pid,signal.SIGTERM)
        try:child.wait(timeout=10)
        except subprocess.TimeoutExpired:os.killpg(child.pid,signal.SIGKILL);child.wait()
    if cids:
        sql="SELECT version,success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 3; SELECT id,office_key,preview_status,office_error_code,office_lease_epoch FROM data_preview_artifacts WHERE office_key IS NOT NULL; SELECT task_uuid,state,lease_epoch,recovery_count,failure_code FROM data_collaboration_file_tasks WHERE task_type='OFFICE_PREVIEW'; SELECT artifact_id,lease_epoch,state,object_version FROM data_office_preview_object_intents;"
        try:
            snapshot=subprocess.run(['docker','exec',cids[0],'sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot office_preview_isolated -N -e "$1"','fixture-snapshot',sql],capture_output=True,text=True,timeout=10)
            (run/'database-summary.txt').write_text(snapshot.stdout+snapshot.stderr)
        except (subprocess.TimeoutExpired,OSError):pass
    stopped=[]
    for cid in reversed(cids):
        live=subprocess.run(['docker','inspect','--format','{{.State.Running}}',cid],capture_output=True,text=True,timeout=10)
        if live.returncode==0 and live.stdout.strip()=='true':
            r=subprocess.run(['docker','stop','--time','10',cid],capture_output=True,text=True,timeout=25);stopped.append({'cid':cid,'stopExit':r.returncode})
    (run/'cleanup.json').write_text(json.dumps(stopped,indent=2))
    for name in ['mysql.env','minio.env']:(run/name).unlink(missing_ok=True)
