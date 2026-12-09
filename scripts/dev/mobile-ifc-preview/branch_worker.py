"""Single-process, persistent branch geometry queue (single + multi-model federation). No network listener."""
import argparse
import contextlib
import hashlib
import json
import os
import re
import shutil
import sqlite3
import subprocess
import tempfile
import threading
import time
from pathlib import Path
from branch_api import BRANCH_ID, SQL, branch_home, init_branch_schema, plane_count
from team_review import Problem, encode, scope_key, validate_snapshot


def load_job(db, scope, now):
    return db.execute("""
        SELECT b.id,b.expires,s.payload FROM branches b JOIN branch_sources s ON s.branch_id=b.id
        WHERE b.scope=? AND b.status='pending' AND b.expires>? ORDER BY b.rowid LIMIT 1
        """, (scope, now)).fetchone()


def store_progress(config, branch_id, stage, done=0, total=0):
    with contextlib.closing(sqlite3.connect(config['db'], timeout=5)) as db, db:
        db.execute('''INSERT INTO branch_progress VALUES(?,?,?,?) ON CONFLICT(branch_id) DO UPDATE SET
            stage=excluded.stage,completed=excluded.completed,total=excluded.total''', (branch_id, stage, done, total))


def monitor_progress(config, branch_id, sidecar, stopped):
    last = None
    while not stopped.is_set():
        try:
            with sidecar.open('rb') as f:
                record = json.loads(f.read(512))
            stage, done, total = record['stage'], record['completed'], record['total']
            if (stage in ('geometry', 'packaging') and type(done) is int and type(total) is int
                    and 0 <= done <= total <= 2**31 and total > 0 and last != (stage, done, total)):
                store_progress(config, branch_id, stage, done, total)
                last = (stage, done, total)
        except (OSError, ValueError, TypeError, KeyError, sqlite3.OperationalError):
            pass
        stopped.wait(0.3)


def sha256_file(path):
    h = hashlib.sha256()
    with path.open('rb') as content:
        while block := content.read(1048576):
            h.update(block)
    return h.hexdigest()


def verify_source_artifacts(artifacts, source, project_id, expected_project_id, unit=None):
    manifest = json.loads((artifacts / 'manifest.json').read_bytes())
    sha = next(s['checksum'] for s in manifest['artifacts'] if s['slot'] == 'FRAGMENTS_MODEL')
    frag_sha = sha256_file(artifacts / 'model.frag')
    if (project_id != expected_project_id
            or source['fragmentSha256'] != sha or frag_sha != sha
            or source['modelId'] != 'sample-' + manifest['source']['checksum']
            or source['revisionId'] != f"snapshot-{manifest['source']['checksum']}-{manifest['source']['sizeBytes']}"):
        raise ValueError('Invalid model binding')
    if unit is not None and unit['fragmentSha256'] != sha:
        raise ValueError('Invalid geometry unit binding')


def verify(stage, snapshot, config):
    descriptor = json.loads((stage / 'branch.json').read_bytes())
    binding = descriptor['binding']
    mode = descriptor.get('mode', 'single')
    expected_project = config['binding']['projectId']

    if mode == 'federation':
        fed = json.loads((stage / 'federation.json').read_bytes())
        members = fed['members']
        if len(members) < 2 or len(members) != len(binding['sources']):
            raise ValueError('Invalid federation branch count')
        for member, source in zip(members, binding['sources']):
            artifacts = stage / 'models' / member['key'] / 'artifacts'
            verify_source_artifacts(artifacts, source, binding['projectId'], expected_project, member['geometryUnit'])
    else:
        if len(binding['sources']) != 1:
            raise ValueError('Invalid single branch source count')
        source = binding['sources'][0]
        if not any(
            s['modelId'] == source['modelId'] and s['revisionId'] == source['revisionId']
            for s in config['binding']['sources']
        ):
            raise ValueError('Unknown parent source')
        verify_source_artifacts(stage / 'artifacts', source, binding['projectId'], expected_project, descriptor.get('geometryUnit'))

    offset = descriptor.get('cameraOffset') or [0, 0, 0]
    expected_camera = {
        **snapshot['camera'],
        'position': [snapshot['camera']['position'][i] - offset[i] for i in range(3)],
        'target': [snapshot['camera']['target'][i] - offset[i] for i in range(3)],
    }
    initial = descriptor['initialSnapshot']
    if initial['camera'] != expected_camera or initial['sections']:
        raise ValueError('Invalid initial camera / baked sections')
    validate_snapshot(initial, binding, config.get('node', '/usr/bin/node'))

    kept = {
        k: descriptor[k]
        for k in ('mode', 'binding', 'initialSnapshot', 'geometryUnit', 'cameraOffset', 'sourceKey', 'memberKeys')
        if k in descriptor
    }
    kept['basePlaneCount'] = plane_count(snapshot['sections'])
    (stage / 'branch.json').write_bytes(encode(kept))


def sync_branch_cos(config, branch_id, cos_sync_cmd, run):
    if not cos_sync_cmd:
        return
    store_progress(config, branch_id, 'uploading', 0, 1)
    try:
        run([*cos_sync_cmd, '--branch', branch_id], check=False,
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=180)
    except (OSError, subprocess.TimeoutExpired):
        pass


def work(config, source, runner, *, now=None, run=subprocess.run, federation=None, cos_sync_cmd=None):
    scope = scope_key(config)
    home = branch_home(config)
    home.mkdir(mode=0o700, exist_ok=True)
    now = int(time.time()) if now is None else now
    with contextlib.closing(sqlite3.connect(config['db'], timeout=10)) as db, db:
        db.row_factory = sqlite3.Row
        db.executescript(SQL)
        for stale in db.execute("SELECT id FROM branches WHERE expires<=? AND status!='expired'", (now,)).fetchall():
            if re.fullmatch(BRANCH_ID, stale['id']):
                directory = home / stale['id']
                if directory.is_dir():
                    shutil.rmtree(directory)
                db.execute("UPDATE branches SET status='expired' WHERE id=?", (stale['id'],))
                db.execute('DELETE FROM branch_sources WHERE branch_id=?', (stale['id'],))
                db.execute('DELETE FROM branch_progress WHERE branch_id=?', (stale['id'],))
        row = load_job(db, scope, now)
    if row is None:
        return False
    dest = home / row['id']
    try:
        snapshot = json.loads(row['payload'])
        if dest.exists():
            verify(dest, snapshot, config)
            sync_branch_cos(config, row['id'], cos_sync_cmd, run)
        else:
            if shutil.disk_usage(home).free < 4 * 1024**3:
                raise Problem(507, 'INSUFFICIENT_DISK')
            with tempfile.TemporaryDirectory(prefix='.build-' + row['id'] + '-', dir=home) as scratch:
                scratch = Path(scratch)
                request = scratch / 'snapshot.json'
                request.write_bytes(encode(snapshot))
                stage = scratch / 'result'
                sidecar = scratch / 'progress.json'
                stopped = threading.Event()
                monitor = threading.Thread(target=monitor_progress, args=(config, row['id'], sidecar, stopped), daemon=True)
                store_progress(config, row['id'], 'geometry')
                monitor.start()
                try:
                    source_flag = ['--federation', str(federation)] if federation is not None else ['--source', str(source)]
                    proc = run([config.get('node', '/usr/bin/node'), str(runner), *source_flag, '--snapshot', str(request), '--output', str(stage)], check=False,
                               stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=1800,
                               env={**os.environ, 'ZHUOYU_BRANCH_PROGRESS_FILE': str(sidecar)})
                finally:
                    stopped.set()
                    monitor.join()
                if proc.returncode in (3, 4):
                    raise Problem(422, 'EMPTY_SELECTION' if proc.returncode == 3 else 'EMPTY_REGION')
                if proc.returncode:
                    raise RuntimeError('Branch generation failed')
                store_progress(config, row['id'], 'verifying')
                verify(stage, snapshot, config)
                stage.rename(dest)
                sync_branch_cos(config, row['id'], cos_sync_cmd, run)
        status, error = 'ready', None
    except Problem as problem:
        status, error = 'failed', problem.code or 'GEOMETRY_FAILED'
    except subprocess.TimeoutExpired:
        status, error = 'failed', 'BUILD_TIMEOUT'
    except (ValueError, OSError, IndexError, KeyError, StopIteration, RuntimeError):
        status, error = 'failed', 'GEOMETRY_FAILED'
    with contextlib.closing(sqlite3.connect(config['db'], timeout=10)) as db, db:
        db.execute('UPDATE branches SET status=?,error=? WHERE id=? AND scope=? AND status=?', (status, error, row['id'], scope, 'pending'))
    return True


def build_parser():
    parser = argparse.ArgumentParser()
    parser.add_argument('--config', type=Path, required=True)
    parser.add_argument('--source', type=Path)
    parser.add_argument('--federation', type=Path)
    parser.add_argument('--runner', type=Path, required=True)
    parser.add_argument('--cos-sync-cmd', nargs=argparse.REMAINDER)
    return parser


if __name__ == '__main__':
    parser = build_parser()
    opts = parser.parse_args()
    if not opts.source and not opts.federation:
        parser.error('Provide --source or --federation')
    config = json.loads(opts.config.read_bytes())
    import fcntl
    home = branch_home(config)
    home.mkdir(mode=0o700, exist_ok=True)
    with (home / '.worker-lock').open('a') as lock:
        fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        for abandoned in home.glob('.build-*'):
            if abandoned.is_dir():
                shutil.rmtree(abandoned)
        with contextlib.closing(sqlite3.connect(config['db'], timeout=10)) as db, db:
            init_branch_schema(db)
        while True:
            if not work(config, opts.source, opts.runner, federation=opts.federation, cos_sync_cmd=opts.cos_sync_cmd):
                time.sleep(3)
