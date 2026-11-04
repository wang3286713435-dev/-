#!/usr/bin/env python3
"""Own-container NAS sync acceptance; no shared endpoints, volumes, or NAS files."""
import argparse
import json
import os
from pathlib import Path
import secrets
import signal
import shutil
import subprocess
import time

parser = argparse.ArgumentParser()
parser.add_argument('--evidence', required=True, type=Path)
parser.add_argument('--java-home', required=True, type=Path)
args = parser.parse_args()
repo = Path(__file__).resolve().parents[2]
evidence = args.evidence.resolve()
evidence.mkdir(parents=True, exist_ok=False)
private = evidence / 'private'
private.mkdir(mode=0o700)
docker = shutil.which('docker') or '/Users/vc/.docker/bin/docker'
owner = 'nas-continuous-sync-20261105'
manifest = {'owner': owner, 'containers': {}}
credentials = {'mysqlPassword': secrets.token_hex(24), 'minioAccess': secrets.token_hex(12), 'minioSecret': secrets.token_hex(24)}

def secret_file(name, contents):
    path = private / name
    with path.open('x') as stream:
        os.chmod(path, 0o600)
        stream.write(contents)
    return path

secret_file('credentials.json', json.dumps(credentials))
mysql_env = secret_file('mysql.env', 'MYSQL_ROOT_PASSWORD=' + credentials['mysqlPassword'] + '\n')
minio_env = secret_file('minio.env', 'MINIO_ROOT_USER=' + credentials['minioAccess'] + '\nMINIO_ROOT_PASSWORD=' + credentials['minioSecret'] + '\n')
owned = []
child = None
def stop_signal(*_):
    raise KeyboardInterrupt()
signal.signal(signal.SIGTERM, stop_signal)
(evidence / 'owned-process.json').write_text(json.dumps({'pid': os.getpid(), 'script': str(Path(__file__).resolve()), 'repository': str(repo)}))
try:
    for kind, image, container_port, mount, env_file, extra in [
        ('mysql', 'mysql:8.0.39', '3306', '/var/lib/mysql', mysql_env, []),
        ('minio', 'minio/minio:RELEASE.2025-04-22T22-12-26Z', '9000', '/data', minio_env, ['server', '/data'])]:
        # Inspect first: this tool never pulls images or starts the Docker daemon.
        subprocess.run([docker, 'image', 'inspect', image], check=True, stdout=subprocess.DEVNULL)
        cid = subprocess.check_output([docker, 'run', '-d', '--name', owner + '-' + kind + '-' + secrets.token_hex(4),
            '--label', 'com.zhuoyu.owner=' + owner, '--memory=768m', '--tmpfs', mount + ':rw,size=512m',
            '-p', '127.0.0.1::' + container_port, '--env-file', str(env_file), image] + extra, text=True).strip()
        owned.append(cid)
        actual = json.loads(subprocess.check_output([docker, 'inspect', cid]))[0]
        manifest['containers'][kind] = {'id': cid, 'image': actual['Image'], 'ports': actual['NetworkSettings']['Ports']}
        (evidence / 'fixture.json').write_text(json.dumps(manifest, indent=2))
    # Bounded readiness probe; credentials stay in the child environment, never argv or output.
    mysql = manifest['containers']['mysql']['id']
    for attempt in range(60):
        result = subprocess.run([docker, 'exec', mysql, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin -uroot ping --silent'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if result.returncode == 0:
            break
        time.sleep(1)
    else:
        raise RuntimeError('Owned MySQL did not become ready')
    env = dict(os.environ, JAVA_HOME=str(args.java_home.resolve()), NAS_SYNC_FIXTURE=str(evidence), NAS_SYNC_REPOSITORY=str(repo))
    with (evidence / 'integration.log').open('w') as log:
        child = subprocess.Popen([str(repo / 'backend/mvnw'), '-o', '-f', str(repo / 'backend/pom.xml'), '-pl', 'delivery-app', '-am',
            '-Dtest=NasContinuousSyncMysqlMinioTest,NasContinuousSyncSchedulerTest,FileRevisionApplicationServiceTest,NasProjectIntakeSourceRefreshTest,DynamicNasSourceBindingServiceSafetyTest,StorageServiceProjectObjectReuseTest',
            '-Dsurefire.failIfNoSpecifiedTests=false', 'test'], cwd=repo, env=env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        code = child.wait()
    if code:
        raise RuntimeError('Acceptance failed; inspect integration.log')
finally:
    if child is not None and child.poll() is None:
        os.killpg(child.pid, signal.SIGTERM)
        try:
            child.wait(timeout=15)
        except subprocess.TimeoutExpired:
            os.killpg(child.pid, signal.SIGKILL)
            child.wait()
    stopped = []
    for cid in owned:
        actual = json.loads(subprocess.check_output([docker, 'inspect', cid]))[0]
        if actual['Id'] != cid or actual['Config']['Labels'].get('com.zhuoyu.owner') != owner:
            raise RuntimeError('Owned container identity changed; will not stop it')
        if actual['State']['Running']:
            subprocess.run([docker, 'stop', '--time', '15', cid], check=True, stdout=subprocess.DEVNULL)
        stopped.append(cid)
    (evidence / 'stopped.json').write_text(json.dumps({'stopped': stopped}, indent=2))
