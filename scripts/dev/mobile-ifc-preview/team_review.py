"""Authenticated shared viewpoints for one existing temporary share gateway."""
import argparse
import contextlib
import datetime
import hashlib
import hmac
import json
import subprocess
import threading
import os
import re
import secrets
import sqlite3
from http.cookies import CookieError, SimpleCookie
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

USERNAME = re.compile(r'[a-zA-Z0-9._-]{1,64}')
MAX_JSON = 16 * 1024 * 1024
DIGITS = re.compile(r'[0-9]{1,10}')
DUMMY_SALT = os.urandom(16)
SCHEMA = """
CREATE TABLE IF NOT EXISTS members(
 scope TEXT, username TEXT, display_name TEXT NOT NULL, salt BLOB NOT NULL,
 verifier BLOB NOT NULL, enabled INTEGER NOT NULL, PRIMARY KEY(scope, username));
CREATE TABLE IF NOT EXISTS sessions(
 token TEXT PRIMARY KEY, scope TEXT NOT NULL, username TEXT NOT NULL, expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS attempts(scope TEXT, bucket TEXT, start INTEGER, count INTEGER,
 PRIMARY KEY(scope,bucket));
CREATE TABLE IF NOT EXISTS views(
 scope TEXT NOT NULL, id TEXT PRIMARY KEY, username TEXT NOT NULL, name TEXT NOT NULL,
 created TEXT NOT NULL, payload TEXT NOT NULL, request_key TEXT,
 UNIQUE(scope,username,request_key));
CREATE INDEX IF NOT EXISTS view_list ON views(scope,created);
CREATE TABLE IF NOT EXISTS view_deletion_keys(scope TEXT,username TEXT,request_key TEXT,PRIMARY KEY(scope,username,request_key));
"""

class Problem(Exception):
    def __init__(self,status,code=None):
        self.status=status
        self.code=code

def require(condition, status=400):
    if not condition:
        raise Problem(status)

def encode(data):
    return json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(',', ':')).encode('utf8')

def digest(value):
    return hashlib.sha256(value).hexdigest()

def derive(password,salt):
    return hashlib.pbkdf2_hmac('sha256',password.encode(),salt,600000)

def stamp(ts):
    return datetime.datetime.fromtimestamp(ts,datetime.timezone.utc).isoformat(timespec='seconds').replace('+00:00','Z')

def scope_key(config):
    return config['shareId']+':'+digest(encode(config['binding']))

def init_db(config):
    with contextlib.closing(sqlite3.connect(config['db'])) as db:
        db.execute('PRAGMA journal_mode=WAL')
        db.executescript(SCHEMA)
    os.chmod(config['db'],0o600)

def issue(config, username, display_name, file):
    if not USERNAME.fullmatch(username) or not display_name.strip() or len(display_name)>64:
        raise ValueError('Invalid account label')
    init_db(config)
    secret=secrets.token_urlsafe(20)
    salt=secrets.token_bytes(16)
    # Keep output private and exclusive; a retry never rotates an existing account.
    with contextlib.closing(sqlite3.connect(config['db'])) as db, db:
        db.execute('INSERT INTO members VALUES(?,?,?,?,?,1)',
                   (scope_key(config),username,display_name,salt,derive(secret,salt)))
        with os.fdopen(os.open(file,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'wb') as out:
            out.write(encode({'username':username,'password':secret}))

def disable(config, username):
    with contextlib.closing(sqlite3.connect(config['db'])) as db, db:
        scope=scope_key(config)
        db.execute('UPDATE members SET enabled=0 WHERE scope=? AND username=?',(scope,username))
        db.execute('DELETE FROM sessions WHERE scope=? AND username=?',(scope,username))

def validate_snapshot(payload,binding,node):
    require(isinstance(payload,dict) and payload.get('binding')==binding,403)
    raw=encode(payload)
    try:
        checked=subprocess.run([node,'--max-old-space-size=96',
                                str(Path(__file__).with_name('validator')/'check.mjs')],
                               input=raw,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=8)
    except (OSError,subprocess.TimeoutExpired):
        raise Problem(503)
    require(checked.returncode==0,400)
    return raw.decode('utf8')

def attach(base, state, config_file):
    config=json.loads(Path(config_file).read_bytes())
    if state['base_path']!='/p/'+config['shareId']+'/':
        raise ValueError('Share configuration mismatch')
    binding=config['binding'];scope=scope_key(config)
    binding_digest=digest(encode(binding))
    cookie_name='__Host-viewer-team-'+config['shareId']
    prefix=state['base_path']+'team/'
    save_slot=threading.BoundedSemaphore(1)
    init_db(config)
    branches=None
    if os.environ.get('ZHUOYU_BRANCH_STATIC') and (os.environ.get('ZHUOYU_BRANCH_SOURCE') or os.environ.get('ZHUOYU_BRANCH_FEDERATION')):
        from branch_api import Branches
        branches=Branches(config,state)

    class ReviewHandler(base):
        def branch_call(self):
            if not branches or not self.path.startswith(state['base_path']+'b/'):
                return False
            try:
                branches.serve(self)
            except Problem as problem:
                if self.command=='HEAD':
                    self.send_response(problem.status); self.end_headers()
                else:
                    self.respond(problem.status,{'error':'BRANCH_UNAVAILABLE'})
            except (UnicodeError,ValueError,RecursionError,OverflowError):
                self.respond(400,{'error':'INVALID_REQUEST'})
            return True

        def do_HEAD(self):
            if not self.branch_call():super().do_HEAD()

        def do_GET(self):
            if self.branch_call():return
            if self.path.startswith(prefix): self.team()
            else: super().do_GET()
        def do_DELETE(self):
            if self.branch_call():return
            if self.path.startswith(prefix):self.team()
            else:self.send_error(405)
        def do_POST(self):
            if self.branch_call():return
            if self.path.startswith(prefix): self.team()
            else: super().do_POST()

        def respond(self,status,body,cookie=None):
            payload=encode(body)
            self.send_response(status)
            self.send_header('Content-Type','application/json; charset=utf-8')
            self.send_header('Content-Length',str(len(payload)))
            if cookie: self.send_header('Set-Cookie',cookie)
            self.end_headers()
            self.wfile.write(payload)

        def team(self,context=None):
            self.context=context
            self.view_scope=context['scope'] if context else scope
            self.binding=context['binding'] if context else binding
            self.binding_digest=digest(encode(self.binding))
            self.member_cookie=cookie_name+('-'+context['id'] if context else '')
            gate=context if context else state
            now=int(state['clock']())
            try:
                require(now<gate['expiresAtUnix'],410)
                jar=SimpleCookie()
                try: jar.load(self.headers.get('Cookie',''))
                except CookieError: raise Problem(403)
                share=jar.get(gate['cookie_name'])
                require(share and hmac.compare_digest(share.value.encode(),gate['cookie'].encode()),403)
                request=urlsplit(self.path)
                route=request.path[len(context['base']+'team/' if context else prefix):]
                require(not request.query or ((route=='viewpoints' or route.startswith('branches')) and self.command=='GET'))
                if self.command in ('POST','DELETE'):
                    require(self.headers.get('Origin')==config['origin'],403)
                with contextlib.closing(sqlite3.connect(config['db'],timeout=5)) as db, db:
                    db.row_factory=sqlite3.Row
                    token=jar.get(self.member_cookie)
                    token_hash=digest(token.value.encode()) if token else None
                    user=db.execute('''SELECT m.username,m.display_name,s.expires FROM sessions s JOIN members m
                     ON m.scope=? AND s.username=m.username WHERE s.token=? AND s.scope=?
                     AND s.expires>? AND m.enabled=1''',(scope,token_hash,self.view_scope,now)).fetchone() if token else None
                    saving=self.command=='POST' and route=='viewpoints'
                    if saving:
                        require(save_slot.acquire(blocking=False),429)
                    try:
                        status,body,cookie=self.action(db,user,token_hash,route,request.query,now)
                    finally:
                        if saving: save_slot.release()
                self.respond(status,body,cookie)
            except Problem as exc:
                self.respond(exc.status,{'error':exc.code or {400:'INVALID_REQUEST',401:'LOGIN_REQUIRED',403:'ACCESS_DENIED',
                    404:'NOT_FOUND',409:'SAVE_CONFLICT',410:'SHARE_EXPIRED',413:'SIZE_LIMIT',
                    415:'JSON_REQUIRED',429:'LIMIT_REACHED'}.get(exc.status,'REVIEW_ERROR')})
            except (UnicodeError,ValueError,RecursionError,OverflowError):
                self.respond(400,{'error':'INVALID_REQUEST'})

        def body(self,budget):
            require(not self.headers.get('Transfer-Encoding'))
            require(self.headers.get_content_type()=='application/json',415)
            size=self.headers.get('Content-Length','')
            require(DIGITS.fullmatch(size))
            require(int(size)<=budget,413)
            raw=self.rfile.read(int(size))
            require(len(raw)==int(size))
            obj=json.loads(raw.decode('utf8'),parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))
            require(isinstance(obj,dict))
            return obj

        def action(self,db,user,token_hash,route,query,now):
            binding=self.binding
            binding_digest=self.binding_digest
            method=self.command
            private_cookie=lambda value,age:f'{self.member_cookie}={value}; Path=/; Max-Age={age}; Secure; HttpOnly; SameSite=Strict'
            if method=='GET' and route=='session':
                return 200,{'user':{'username':user['username'],'displayName':user['display_name']} if user else None},None
            if method=='POST' and route=='login':
                data=self.body(4096)
                username=data.get('username');password=data.get('password')
                require(isinstance(username,str) and USERNAME.fullmatch(username) and isinstance(password,str) and 0<len(password)<=256)
                db.execute('BEGIN IMMEDIATE')
                member=db.execute('SELECT * FROM members WHERE scope=? AND username=? AND enabled=1',(scope,username)).fetchone()
                bucket=username if member else ':unknown'
                db.execute('''INSERT INTO attempts VALUES(?,?,?,1) ON CONFLICT(scope,bucket) DO UPDATE SET
                   count=CASE WHEN start+600<=excluded.start THEN 1 ELSE count+1 END,
                   start=CASE WHEN start+600<=excluded.start THEN excluded.start ELSE start END''',(scope,bucket,now))
                count=db.execute('SELECT count FROM attempts WHERE scope=? AND bucket=?',(scope,bucket)).fetchone()[0]
                db.commit()
                require(count<=12,429)
                guess=derive(password,member['salt'] if member else DUMMY_SALT)
                require(member and hmac.compare_digest(guess,member['verifier']),401)
                db.execute('DELETE FROM attempts WHERE scope=? AND bucket=?',(scope,bucket))
                db.execute('DELETE FROM sessions WHERE expires<=? OR (token=? AND scope=?)',(now,token_hash,self.view_scope))
                raw=secrets.token_urlsafe(32)
                expires=min(now+86400,self.context['expiresAtUnix'] if self.context else state['expiresAtUnix'])
                db.execute('INSERT INTO sessions VALUES(?,?,?,?)',(digest(raw.encode()),self.view_scope,username,expires))
                return 200,{'user':{'username':username,'displayName':member['display_name']}},private_cookie(raw,expires-now)
            if method=='POST' and route=='logout':
                db.execute('DELETE FROM sessions WHERE token=? AND scope=?',(token_hash,self.view_scope))
                return 200,{'user':None},private_cookie('',0)
            require(user is not None,401)
            username=user['username']
            if branches and (route=='branches' or route.startswith('branches/')):
                require(not self.context,403)
                return branches.action(self,db,route,query,now)
            if method=='POST' and route=='authorize':
                require(self.body(32768).get('binding')==binding,403)
                capabilities=dict(read=True,create=True,edit=False,delete=False,restore=False,attachImage=False)
                return 200,dict(projectId=binding['projectId'],userId=username,memberId=username,principalKind='EXTERNAL',
                                authVersion=1,expiresAt=stamp(user['expires']),bindingDigest=binding_digest,capabilities=capabilities),None
            if method=='GET' and route=='viewpoints':
                args=parse_qs(query,strict_parsing=True,max_num_fields=2) if query else {}
                require(set(args)<= {'offset','limit'} and all(len(v)==1 and DIGITS.fullmatch(v[0]) for v in args.values()))
                limit=int(args.get('limit',['5'])[0]);offset=int(args.get('offset',['0'])[0]);require(1<=limit<=100)
                rows=db.execute('''SELECT id,username,name,created FROM views WHERE scope=?
                   ORDER BY rowid DESC LIMIT ? OFFSET ?''',(self.view_scope,limit,offset))
                return 200,{'records':[self.record(row) for row in rows]},None
            if method in ('GET','DELETE') and re.fullmatch(r'viewpoints/[a-f0-9]{32}',route):
                if method=='DELETE':db.execute('BEGIN IMMEDIATE')
                row=db.execute('SELECT * FROM views WHERE scope=? AND id=?',(self.view_scope,route.split('/')[1])).fetchone()
                require(row is not None,404)
                record=self.record(row,True)
                if method=='DELETE':
                    require(row['username']==username,403)
                    require(self.headers.get('If-Match') in (None,'1','"1"'),412)
                    if row['request_key']:
                        db.execute('INSERT OR IGNORE INTO view_deletion_keys VALUES(?,?,?)',(self.view_scope,username,row['request_key']))
                    db.execute('DELETE FROM views WHERE scope=? AND id=?',(self.view_scope,row['id']))
                    record.update(version=2,updatedAt=stamp(now),deletedAt=stamp(now))
                return 200,record,None
            if method=='POST' and route=='viewpoints':
                data=self.body(MAX_JSON)
                require(data.get('kind')=='viewpoint' and data.get('binding')==binding,403)
                name=data.get('name')
                require(isinstance(name,str) and name.strip() and len(name.encode('utf-16-le'))<=512
                        and all(ord(c)>=32 and ord(c)!=127 for c in name))
                data_payload=data.get('payload')
                payload=validate_snapshot(data_payload,binding,config.get('node','/usr/bin/node'))
                if self.context: branches.validate_child(self.context,data_payload)
                req_key=self.headers.get('Idempotency-Key')
                if req_key: require(re.fullmatch(r'[A-Za-z0-9_.:-]{1,128}',req_key))
                db.execute('BEGIN IMMEDIATE')
                if req_key:
                    require(not db.execute('SELECT 1 FROM view_deletion_keys WHERE scope=? AND username=? AND request_key=?',
                        (self.view_scope,username,req_key)).fetchone(),409)
                prior=db.execute('SELECT * FROM views WHERE scope=? AND username=? AND request_key=?',
                                 (self.view_scope,username,req_key)).fetchone() if req_key else None
                if prior:
                    require(prior['name']==name.strip() and prior['payload']==payload,409)
                    return 200,self.record(prior,True),None
                count,size=db.execute('SELECT count(*),coalesce(sum(length(CAST(payload AS BLOB))),0) FROM views WHERE scope=?',(self.view_scope,)).fetchone()
                require(count<2000 and size+len(payload.encode())<268435456,429)
                record_id=secrets.token_hex(16)
                db.execute('INSERT INTO views VALUES(?,?,?,?,?,?,?)',(self.view_scope,record_id,username,name.strip(),stamp(now),payload,req_key))
                row=db.execute('SELECT * FROM views WHERE id=?',(record_id,)).fetchone()
                record=self.record(row,True)
                require(len(encode(record))<=MAX_JSON,413)
                return 201,record,None
            raise Problem(404)

        def record(self,row,full=False):
            result=dict(id=row['id'],kind='viewpoint',name=row['name'],version=1,createdBy=row['username'],
                        updatedBy=row['username'],createdAt=row['created'],updatedAt=row['created'],deletedAt=None,
                        imageAvailable=False,projectId=self.binding['projectId'],bindingDigest=self.binding_digest)
            if full: result.update(binding=self.binding,payload=json.loads(row['payload']))
            return result
    return ReviewHandler

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('action',choices=['issue','disable'])
    parser.add_argument('--config',required=True,type=Path)
    parser.add_argument('--username',required=True)
    parser.add_argument('--display-name')
    parser.add_argument('--credential-file',type=Path)
    opts=parser.parse_args()
    config=json.loads(opts.config.read_bytes())
    if opts.action=='issue':
        if not opts.display_name or not opts.credential_file:parser.error('Provide --display-name and --credential-file')
        issue(config,opts.username,opts.display_name,opts.credential_file)
    else: disable(config,opts.username)
