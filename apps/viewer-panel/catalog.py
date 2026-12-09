"""Panel-owned metadata, temporary conversion queue and COS retention."""
import json
import logging
import os
import secrets
import shutil
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from threading import Event, Thread
from uuid import uuid4

DAY = 86400
RETENTION = 30 * DAY
DEFAULT_SHARE_DAYS = 7


class Catalog:
    def __init__(self, state_dir, clock=time.time):
        self.root = Path(state_dir).resolve()
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.jobs = self.root / 'jobs'
        self.jobs.mkdir(mode=0o700, exist_ok=True)
        self.db = self.root / 'catalog.sqlite3'
        self.clock = clock
        with self.transaction() as conn:
            conn.executescript("""
                CREATE TABLE IF NOT EXISTS models (
                    id TEXT PRIMARY KEY, owner TEXT NOT NULL, project TEXT NOT NULL,
                    name TEXT NOT NULL, digest TEXT NOT NULL, size INTEGER NOT NULL,
                    status TEXT NOT NULL, created INTEGER NOT NULL, expires INTEGER,
                    error TEXT, geometry_unit TEXT, cleanup INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS assets (
                    model TEXT NOT NULL REFERENCES models(id), path TEXT NOT NULL, PRIMARY KEY(model,path)
                );
                CREATE INDEX IF NOT EXISTS model_digest ON models(owner,project,digest);
                CREATE TABLE IF NOT EXISTS shares (
                    id TEXT PRIMARY KEY, model TEXT NOT NULL REFERENCES models(id),
                    token TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, expires INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS model_shares ON shares(model);
            """)
        os.chmod(self.db, 0o600)

    @contextmanager
    def transaction(self, write=False):
        conn = sqlite3.connect(self.db, timeout=15)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute('PRAGMA foreign_keys=ON')
            if write:
                conn.execute('BEGIN IMMEDIATE')
            yield conn
            conn.commit()
        finally:
            conn.close()

    def add(self, temp, owner, project, name, digest, size):
        now = int(self.clock())
        with self.transaction(True) as conn:
            existing = conn.execute("""
                SELECT * FROM models WHERE owner=? AND project=? AND digest=?
                AND (status IN ('queued','converting','uploading') OR (status='ready' AND expires>?))
                ORDER BY created DESC LIMIT 1""", (owner, project, digest, now)).fetchone()
            if existing:
                return existing, False
            model_id = uuid4().hex
            job = self.jobs / model_id
            job.mkdir(mode=0o700)
            try:
                temp.replace(job / 'source.ifc')
                conn.execute("""INSERT INTO models(id,owner,project,name,digest,size,status,created)
                    VALUES(?,?,?,?,?,?,'queued',?)""", (model_id, owner, project, name, digest, size, now))
                return conn.execute('SELECT * FROM models WHERE id=?', (model_id,)).fetchone(), True
            except Exception:
                shutil.rmtree(job)
                raise

    def model(self, model_id):
        with self.transaction() as conn:
            return conn.execute('SELECT * FROM models WHERE id=?', (model_id,)).fetchone()

    def models(self, owner):
        with self.transaction() as conn:
            return conn.execute('SELECT * FROM models WHERE owner=? ORDER BY created DESC, rowid DESC', (owner,)).fetchall()

    def ready(self, row):
        return row is not None and row['status'] == 'ready' and row['expires'] > int(self.clock())

    @staticmethod
    def insert_share(conn, model_id, now, expires):
        share_id = uuid4().hex
        conn.execute('INSERT INTO shares VALUES(?,?,?,?,?)',
                     (share_id, model_id, secrets.token_urlsafe(32), now, expires))
        return conn.execute('SELECT * FROM shares WHERE id=?', (share_id,)).fetchone()

    def create_share(self, model_id, owner, days):
        now = int(self.clock())
        with self.transaction(True) as conn:
            row = conn.execute('SELECT * FROM models WHERE id=? AND owner=?', (model_id,owner)).fetchone()
            if not self.ready(row):
                return None
            return self.insert_share(conn, model_id, now, min(row['expires'], now + days * DAY))

    def has_asset(self, model_id, path):
        with self.transaction() as conn:
            return bool(conn.execute("SELECT 1 FROM assets WHERE model=? AND path=?", (model_id,path)).fetchone())

    def shares(self, model_id):
        with self.transaction() as conn:
            return conn.execute('SELECT * FROM shares WHERE model=? AND expires>? ORDER BY created DESC,rowid DESC',
                                (model_id, int(self.clock()))).fetchall()

    def grant(self, model_id, token):
        if not token or len(token) > 100:
            return None
        with self.transaction() as conn:
            return conn.execute('SELECT * FROM shares WHERE model=? AND token=? AND expires>?',
                                (model_id, token, int(self.clock()))).fetchone()


class Processor:
    def __init__(self, catalog, storage, convert):
        self.catalog = catalog
        self.storage = storage
        self.convert = convert
        self.wake = Event()
        self.stop = Event()

    def recover(self):
        c = self.catalog
        with c.transaction(True) as conn:
            rows = conn.execute("SELECT id,status FROM models WHERE status IN ('queued','uploading','converting')").fetchall()
            pending = set()
            for row in rows:
                model_id = row['id']
                if (c.jobs / model_id / 'source.ifc').is_file():
                    pending.add(model_id)
                    conn.execute("UPDATE models SET status='queued' WHERE id=?", (model_id,))
                else:
                    conn.execute("UPDATE models SET status='failed',error='转换中断，请重新拖入模型' WHERE id=?", (model_id,))
        for job in c.jobs.iterdir():
            if job.name not in pending:
                if job.is_dir():
                    shutil.rmtree(job)
                else:
                    job.unlink()

    def process_one(self):
        c = self.catalog
        with c.transaction(True) as conn:
            row = conn.execute("SELECT * FROM models WHERE status='queued' ORDER BY created,rowid LIMIT 1").fetchone()
            if row is None:
                return False
            model_id = row['id']
            conn.execute("UPDATE models SET status='converting' WHERE id=?", (model_id,))
        folder = c.jobs / model_id
        stage = '转换'
        try:
            if row['cleanup']:
                self.storage.delete_package(model_id)
            output = folder / 'package'
            if output.exists():
                shutil.rmtree(output)
            self.convert(folder / 'source.ifc', output)
            stage = '上传'
            with c.transaction(True) as conn:
                conn.execute("UPDATE models SET status='uploading',cleanup=1 WHERE id=?", (model_id,))
            manifest = json.loads((output / 'manifest.json').read_bytes())
            unit = manifest.get('geometryUnit')
            paths = self.storage.upload_package(model_id, output)
            now = int(c.clock())
            with c.transaction(True) as conn:
                conn.executemany('INSERT INTO assets VALUES(?,?)', ((model_id,path) for path in paths))
                conn.execute("UPDATE models SET status='ready',geometry_unit=?,expires=?,error=NULL WHERE id=?",
                             (json.dumps(unit) if unit else None, now + RETENTION, model_id))
                c.insert_share(conn, model_id, now, now + DEFAULT_SHARE_DAYS * DAY)
        except Exception as exc:
            logging.error('Model %s %s failed (%s)', model_id, stage, type(exc).__name__)
            with c.transaction(True) as conn:
                conn.execute("UPDATE models SET status='failed',error=? WHERE id=?",
                             (f'{stage}失败，请检查服务配置后重新拖入模型', model_id))
        finally:
            shutil.rmtree(folder, ignore_errors=True)
        return True

    def cleanup(self):
        c = self.catalog
        now = int(c.clock())
        with c.transaction(True) as conn:
            conn.execute("UPDATE models SET status='expired' WHERE status='ready' AND expires<=?", (now,))
            conn.execute('DELETE FROM shares WHERE expires<=?', (now,))
            pending = conn.execute("SELECT id FROM models WHERE status IN ('failed','expired') AND cleanup=1").fetchall()
        for row in pending:
            try:
                self.storage.delete_package(row['id'])
            except Exception as exc:
                logging.error('COS cleanup pending for %s (%s)', row['id'], type(exc).__name__)
                continue
            with c.transaction(True) as conn:
                conn.execute("DELETE FROM assets WHERE model=?", (row['id'],))
                conn.execute("UPDATE models SET cleanup=0 WHERE id=?", (row['id'],))

    def start(self):
        self.recover()

        def run_jobs():
            while not self.stop.is_set():
                self.wake.clear()
                if not self.process_one():
                    self.wake.wait(5)

        def reap():
            while not self.stop.is_set():
                self.cleanup()
                self.stop.wait(60)

        Thread(target=run_jobs, name='mac-converter', daemon=True).start()
        Thread(target=reap, name='cos-retention', daemon=True).start()
