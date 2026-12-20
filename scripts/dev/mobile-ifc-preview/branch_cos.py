"""Private COS distribution for authenticated snapshot-share assets (single + multi-model federation)."""
import argparse, contextlib, fcntl, gzip, hashlib, json, logging, os, re, sqlite3, stat, time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit
from team_review import scope_key

BUCKET = 'zhuoyu-viewer-preview-1410265976'
HOST = BUCKET + '.cos.ap-guangzhou.myqcloud.com'
FIXED = frozenset(('manifest.json', 'model.frag', 'component-index.json', 'relations.json', 'model-metadata.json',
                   'quality-report.json', 'properties.json', 'thumbnail.png', 'preview.png'))
SHARD = re.compile(r'properties/component-[1-9][0-9]{0,15}\.json')
FED_ROUTE = re.compile(r'models/([-_A-Za-z0-9]{1,64})/assets/(.+)')
HEX = re.compile('[a-f0-9]{64}')
SCHEMA = """
CREATE TABLE IF NOT EXISTS branch_cos_inventory(branch TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS branch_cos_files(
 branch TEXT NOT NULL, name TEXT NOT NULL, key TEXT NOT NULL, bytes INTEGER NOT NULL,
 wanted INTEGER NOT NULL, PRIMARY KEY(branch,name));
CREATE INDEX IF NOT EXISTS branch_cos_key ON branch_cos_files(key);
CREATE TABLE IF NOT EXISTS branch_cos_objects(
 key TEXT PRIMARY KEY, etag TEXT NOT NULL, wire_bytes INTEGER NOT NULL,
 source_sha TEXT NOT NULL, url TEXT, valid_until INTEGER NOT NULL DEFAULT 0);
"""

def prefix(config):
    share = config['shareId']
    if not re.fullmatch(r'[-a-z0-9]{1,64}', share):
        raise ValueError('shareId')
    return 'viewer-preview/' + share + '-viewpoints/'

def asset_rel(name):
    m = FED_ROUTE.fullmatch(name)
    return m[2] if m else name

def local_file(home, branch, name):
    m = FED_ROUTE.fullmatch(name)
    if m:
        return home / branch / 'models' / m[1] / 'artifacts' / m[2]
    return home / branch / 'artifacts' / name

def key_for(config, name, sha):
    rel = asset_rel(name)
    if (rel not in FIXED and not SHARD.fullmatch(rel)) or not HEX.fullmatch(sha):
        raise ValueError('Invalid asset')
    return prefix(config) + sha + Path(rel).suffix

def signed_end(url, key):
    parsed = urlsplit(url)
    if parsed.scheme != 'https' or parsed.netloc != HOST or parsed.path != '/' + key or parsed.fragment:
        raise ValueError('Unexpected COS authority')
    fields = parse_qs(parsed.query)
    signed = fields.get('q-sign-time', [])
    if len(signed) != 1 or not re.fullmatch(r'[0-9]+;[0-9]+', signed[0]) or not fields.get('q-signature'):
        raise ValueError('Invalid signed authority')
    return int(signed[0].split(';')[1])

def asset_url(config, branch, name, now, deadline):
    if os.environ.get('ZHUOYU_BRANCH_COS') != '1' or now >= deadline:
        return None
    try:
        with contextlib.closing(sqlite3.connect(config['db'], timeout=1.5)) as db, db:
            db.execute('PRAGMA busy_timeout=1500')
            row = db.execute("""SELECT f.key,f.wanted,o.url,o.valid_until FROM branch_cos_files f
                 LEFT JOIN branch_cos_objects o ON o.key=f.key
                 WHERE f.branch=? AND f.name=?""", (branch, name)).fetchone()
            if not row:
                return None
            key, wanted, url, end = row
            if not wanted:
                db.execute('UPDATE branch_cos_files SET wanted=1 WHERE branch=? AND name=?', (branch, name))
            if (url and now < end <= deadline and key == key_for(config, name, key.rsplit('/', 1)[-1].split('.')[0])
                    and signed_end(url, key) == end):
                return url
    except (sqlite3.Error, ValueError):
        pass
    return None

def collect_artifacts(branch, directory, route_prefix, config):
    body = (directory / 'manifest.json').read_bytes()
    manifest = json.loads(body)
    rows = [(branch, route_prefix + 'manifest.json', key_for(config, route_prefix + 'manifest.json', hashlib.sha256(body).hexdigest()), len(body), 1)]
    for entry in manifest['artifacts'] + manifest['localPreview']['properties']['shards']:
        name = entry['path']
        sha = entry['checksum']
        size = entry['sizeBytes']
        if type(size) is not int or size < 0 or name == 'manifest.json':
            raise ValueError('Invalid manifest entry')
        route_name = route_prefix + name
        rows.append((branch, route_name, key_for(config, route_name, sha), size, int(name in FIXED)))
    return rows

def catalog(config, home, branch, db):
    fed_file = home / branch / 'federation.json'
    rows = []
    if fed_file.is_file():
        fed = json.loads(fed_file.read_bytes())
        for member in fed['members']:
            key = member['key']
            if not re.fullmatch(r'[-_A-Za-z0-9]{1,64}', key):
                raise ValueError('Invalid federation member key')
            rows.extend(collect_artifacts(branch, home / branch / 'models' / key / 'artifacts', f'models/{key}/assets/', config))
    else:
        rows.extend(collect_artifacts(branch, home / branch / 'artifacts', '', config))
    with db:
        db.executemany('INSERT INTO branch_cos_files VALUES(?,?,?,?,?)', rows)
        db.execute('INSERT INTO branch_cos_inventory VALUES(?)', (branch,))

def head(client, key):
    try:
        return {k.lower(): v for k, v in client.head_object(Bucket=BUCKET, Key=key).items()}
    except Exception as e:
        if getattr(e, 'get_status_code', lambda: 0)() == 404:
            return None
        raise

def same_object(headers, etag, size, sha):
    return (headers and headers.get('etag', '').strip('"') == etag and headers.get('content-length') == str(size)
            and headers.get('x-cos-meta-source-sha256') == sha)

def sync_one(config, home, db, client, row, now):
    key, name, branch, total, deadline, url_end = row
    if url_end and now + 150 < url_end <= deadline:
        return False
    sha = key[len(prefix(config)):].split('.')[0]
    if key_for(config, name, sha) != key:
        raise ValueError('Object outside namespace')
    previous = db.execute('SELECT etag,wire_bytes FROM branch_cos_objects WHERE key=?', (key,)).fetchone()
    current = head(client, key)
    if not (previous and same_object(current, *previous, sha)):
        if current and previous:
            raise ValueError('Immutable object changed')
        raw = local_file(home, branch, name).read_bytes()
        if len(raw) != total or hashlib.sha256(raw).hexdigest() != sha:
            raise ValueError('Local source changed')
        compress = len(raw) >= 512 and not name.endswith('.png')
        body = gzip.compress(raw, compresslevel=4, mtime=0) if compress else raw
        etag = hashlib.md5(body).hexdigest()
        if previous and tuple(previous) != (etag, len(body)):
            raise ValueError('Encoded object changed')
        with db:
            db.execute('INSERT OR IGNORE INTO branch_cos_objects(key,etag,wire_bytes,source_sha) VALUES(?,?,?,?)',
                       (key, etag, len(body), sha))
        if current is None:
            mime = {'.json': 'application/json', '.frag': 'application/octet-stream', '.png': 'image/png'}[Path(name).suffix]
            opts = {'ContentEncoding': 'gzip'} if compress else {}
            client.put_object(Bucket=BUCKET, Key=key, Body=body, EnableMD5=True, ContentType=mime, CacheControl='private, no-store',
                              Metadata={'x-cos-meta-source-sha256': sha}, **opts)
            current = head(client, key)
        if not same_object(current, etag, len(body), sha):
            raise ValueError('COS verification failed')
    seconds = min(600, deadline - int(time.time()) - 2)
    if seconds <= 0:
        return False
    url = client.get_presigned_url(Bucket=BUCKET, Key=key, Method='GET', Expired=seconds, SignHost=True)
    end = signed_end(url, key)
    if end > deadline or end > int(time.time()) + 602 or end <= now:
        raise ValueError('Unexpected deadline')
    with db:
        db.execute('UPDATE branch_cos_objects SET url=?,valid_until=? WHERE key=?', (url, end, key))
    return True

def synchronize(config, client, now, *, cleanup_only=False):
    scope = scope_key(config)
    home = Path(config['db']).absolute().parent / 'branches'
    stats = dict(catalogs=0, signed=0, deleted=0, failures=0)
    with (home.parent / 'branch-cos.lock').open('a') as lock, contextlib.closing(sqlite3.connect(config['db'], timeout=8)) as db:
        fcntl.flock(lock.fileno(), fcntl.LOCK_EX)
        db.execute('PRAGMA journal_mode=WAL')
        db.execute('PRAGMA busy_timeout=8000')
        db.executescript(SCHEMA)
        active = db.execute("""SELECT id FROM branches WHERE scope=? AND status='ready' AND expires>?
            AND id NOT IN (SELECT branch FROM branch_cos_inventory)""", (scope, now)).fetchall()
        for (branch,) in active:
            try:
                if not re.fullmatch(r'[a-f0-9]{32}', branch):
                    raise ValueError('Invalid branch')
                catalog(config, home, branch, db)
                stats['catalogs'] += 1
            except (OSError, KeyError, ValueError, sqlite3.Error):
                stats['failures'] += 1
        catalog_failure = bool(stats['failures'])
        with db:
            db.execute('DELETE FROM branch_cos_files WHERE branch IN (SELECT id FROM branches WHERE scope=? AND expires<=?)', (scope, now))
            db.execute('DELETE FROM branch_cos_inventory WHERE branch IN (SELECT id FROM branches WHERE scope=? AND expires<=?)', (scope, now))
        if not catalog_failure:
            stale = db.execute("""SELECT key,etag,wire_bytes,source_sha FROM branch_cos_objects WHERE key NOT IN
                 (SELECT key FROM branch_cos_files) AND substr(key,1,?)=?""", (len(prefix(config)), prefix(config))).fetchall()
            if stale:
                try:
                    if client.get_bucket_versioning(Bucket=BUCKET).get('Status'):
                        raise ValueError('Versioned bucket')
                except Exception:
                    stats['failures'] += 1
                    stale = []
            for key, etag, size, sha in stale:
                try:
                    if key not in {prefix(config) + sha + e for e in ('.frag', '.json', '.png')} or not HEX.fullmatch(sha):
                        raise ValueError('Unknown key')
                    current = head(client, key)
                    if current is not None:
                        if not same_object(current, etag, size, sha):
                            raise ValueError('Remote identity changed')
                        client.delete_object(Bucket=BUCKET, Key=key)
                        if head(client, key) is not None:
                            raise ValueError('Delete not confirmed')
                    with db:
                        db.execute('DELETE FROM branch_cos_objects WHERE key=?', (key,))
                    stats['deleted'] += 1
                except Exception:
                    stats['failures'] += 1
        if not cleanup_only:
            rows = db.execute("""SELECT f.key,f.name,f.branch,f.bytes,
               (SELECT MIN(r.expires) FROM branch_cos_files a JOIN branches r ON r.id=a.branch
                WHERE a.key=f.key AND r.status='ready' AND r.expires>?) AS expiry, o.valid_until
               FROM branch_cos_files f JOIN branches b ON b.id=f.branch LEFT JOIN branch_cos_objects o ON o.key=f.key
               WHERE f.wanted=1 AND b.scope=? AND b.expires>? AND b.status='ready'
               GROUP BY f.key ORDER BY CASE WHEN f.name='model.frag' OR f.name LIKE '%/model.frag' THEN 0 ELSE 1 END""", (now, scope, now)).fetchall()
            for row in rows:
                try:
                    if sync_one(config, home, db, client, row, now):
                        stats['signed'] += 1
                except Exception:
                    with db:
                        db.execute('UPDATE branch_cos_objects SET url=NULL,valid_until=0 WHERE key=?', (row[0],))
                    stats['failures'] += 1
    return stats

def sync_branch(config, client, branch_id, now):
    if not isinstance(branch_id, str) or not re.fullmatch(r'[a-f0-9]{32}', branch_id):
        raise ValueError('Invalid branch')
    scope = scope_key(config)
    home = Path(config['db']).absolute().parent / 'branches'
    stats = dict(catalogs=0, signed=0, deleted=0, failures=0)
    with (home.parent / 'branch-cos.lock').open('a') as lock, contextlib.closing(sqlite3.connect(config['db'], timeout=8)) as db:
        fcntl.flock(lock.fileno(), fcntl.LOCK_EX)
        db.execute('PRAGMA journal_mode=WAL')
        db.execute('PRAGMA busy_timeout=8000')
        db.executescript(SCHEMA)
        branch_row = db.execute(
            "SELECT expires FROM branches WHERE id=? AND scope=? AND status IN ('pending','ready') AND expires>?",
            (branch_id, scope, now),
        ).fetchone()
        if not branch_row:
            return stats
        deadline = branch_row[0]
        if not db.execute('SELECT 1 FROM branch_cos_inventory WHERE branch=?', (branch_id,)).fetchone():
            try:
                catalog(config, home, branch_id, db)
                stats['catalogs'] += 1
            except (OSError, KeyError, ValueError, sqlite3.Error):
                stats['failures'] += 1
                return stats
        rows = db.execute("""SELECT f.key,f.name,f.branch,f.bytes,? AS expiry,o.valid_until
           FROM branch_cos_files f LEFT JOIN branch_cos_objects o ON o.key=f.key
           WHERE f.branch=? AND f.wanted=1
           ORDER BY CASE WHEN f.name='model.frag' OR f.name LIKE '%/model.frag' THEN 0 ELSE 1 END""",
                          (deadline, branch_id)).fetchall()
        for row in rows:
            try:
                if sync_one(config, home, db, client, row, now):
                    stats['signed'] += 1
            except Exception:
                with db:
                    db.execute('UPDATE branch_cos_objects SET url=NULL,valid_until=0 WHERE key=?', (row[0],))
                stats['failures'] += 1
    return stats

def sdk_client(file):
    from qcloud_cos import CosConfig, CosS3Client
    st = file.stat()
    if not stat.S_ISREG(st.st_mode) or st.st_mode & 0o077:
        raise ValueError('Invalid credential permissions')
    values = {}
    for line in file.read_text().splitlines():
        if '=' in line and not line.lstrip().startswith('#'):
            name, value = line.split('=', 1)
            values[name.strip()] = value.strip()
    base = 'delivery.file-delivery.cos.'
    if values[base + 'bucket'] != BUCKET or values[base + 'region'] != 'ap-guangzhou':
        raise ValueError('Unknown destination')
    return CosS3Client(CosConfig(Region='ap-guangzhou', Scheme='https', Timeout=12,
        SecretId=values[base + 'secret-id'], SecretKey=values[base + 'secret-key'], Token=values.get(base + 'token')))

if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--config', required=True, type=Path)
    cli.add_argument('--credential-config', required=True, type=Path)
    cli.add_argument('--once', action='store_true')
    cli.add_argument('--cleanup-only', action='store_true')
    cli.add_argument('--branch')
    args = cli.parse_args()
    logging.disable(logging.CRITICAL)
    try:
        cfg = json.loads(args.config.read_bytes())
        client = sdk_client(args.credential_config)
        now = int(time.time())
        stats = (sync_branch(cfg, client, args.branch, now)
                 if args.branch else synchronize(cfg, client, now, cleanup_only=args.cleanup_only))
        print(json.dumps(stats))
        raise SystemExit(int(bool(stats['failures'])))
    except Exception as error:
        print(json.dumps({'error': type(error).__name__}))
        raise SystemExit(1)
