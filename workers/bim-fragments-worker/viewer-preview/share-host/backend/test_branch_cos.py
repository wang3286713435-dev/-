import hashlib, io, json, os, sqlite3, tempfile, time, unittest
from pathlib import Path
from unittest.mock import patch
import branch_cos as cos
from branch_api import SQL

class Missing(Exception):
    def get_status_code(self):return 404

class Cloud:
    def __init__(self):
        self.objects={};self.down=False;self.fail_delete=set();self.puts=0
    def get_bucket_versioning(self,**kw):return {}
    def head_object(self,Bucket,Key):
        if self.down:raise IOError()
        if Key not in self.objects:raise Missing()
        body,meta=self.objects[Key]
        return {**meta,'Content-Length':str(len(body)),'ETag':'"'+hashlib.md5(body).hexdigest()+'"'}
    def put_object(self,Bucket,Key,Body,Metadata,**kw):
        if self.down:raise IOError()
        self.objects[Key]=(Body,dict(Metadata));self.puts+=1
    def delete_object(self,Bucket,Key):
        if Key in self.fail_delete:raise IOError()
        self.objects.pop(Key,None)
    def get_presigned_url(self,Method,Bucket,Key,Expired,**kw):
        return 'https://'+cos.HOST+'/'+Key+'?q-sign-time=100;'+str(int(time.time())+Expired)+'&q-signature=fixture'

class TestCache(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name)
        self.cfg={'db':str(self.root/'db'),'binding':{'sources':[{'fragmentSha256':'e'*64}]},'shareId':'example'}
        from team_review import scope_key
        self.scope=scope_key(self.cfg)
        self.now=int(time.time());self.cloud=Cloud()
        self.conn=sqlite3.connect(self.cfg['db']);self.conn.executescript(SQL);self.addCleanup(self.conn.close)
        self.id1,self.id2='a'*32,'b'*32
        self.add(self.id1,200)
        self.environment=patch.dict(os.environ,{'ZHUOYU_BRANCH_COS':'1'});self.environment.start();self.addCleanup(self.environment.stop)
    def add(self,id,seconds):
        root=self.root/'branches'/id/'artifacts';(root/'properties').mkdir(parents=True)
        articles=[];shards=[]
        for name,data in [('model.frag',b'geometry'*100),('properties/component-12.json',b'property'*50)]:
            (root/name).write_bytes(data)
            (shards if '/' in name else articles).append({'path':name,'sizeBytes':len(data),'checksum':hashlib.sha256(data).hexdigest()})
        (root/'manifest.json').write_text(json.dumps({'artifacts':articles,'localPreview':{'properties':{'shards':shards}}}))
        self.conn.execute("INSERT INTO branches VALUES(?,?,?,? ,?,'ready',NULL)",(id,self.scope,id,id,self.now+seconds));self.conn.commit()
    def step(self,now=None):
        return cos.synchronize(self.cfg,self.cloud,self.now if now is None else now)
    def get(self,id,name,until=None):
        return cos.asset_url(self.cfg,id,name,self.now,until or self.now+200)
    def test_authorized_catalog_dedup_cleanup_retry(self):
        self.add(self.id2,400);self.step()
        self.assertEqual(self.cloud.puts,2) # manifest + geometry, identical between shares
        self.assertTrue(self.get(self.id1,'model.frag'))
        self.assertIsNone(self.get('f'*32,'model.frag'))
        self.assertIsNone(self.get(self.id1,'properties/component-99.json'))
        self.assertIsNone(self.get(self.id1,'properties/component-12.json'))
        self.step();self.assertTrue(self.get(self.id1,'properties/component-12.json'))
        self.assertEqual(self.cloud.puts,3)
        self.step(self.now+202);self.assertEqual(len(self.cloud.objects),3)
        keys=list(self.cloud.objects);self.cloud.fail_delete.add(keys[0])
        self.step(self.now+401);self.assertEqual(list(self.cloud.objects),[keys[0]])
        self.cloud.fail_delete.clear();self.step(self.now+410);self.step(self.now+420)
        self.assertFalse(self.cloud.objects)
    def test_failures_and_expiry(self):
        self.cloud.down=True;self.step();self.assertIsNone(self.get(self.id1,'model.frag'))
        self.cloud.down=False;self.step();u=self.get(self.id1,'model.frag');self.assertTrue(u)
        self.assertIsNone(self.get(self.id1,'model.frag',until=self.now+1))
        self.assertIsNone(self.get(self.id1,'../../unrelated'))
        items=list(self.cloud.objects);key=items[0];body,meta=self.cloud.objects[key]
        self.cloud.objects[key]=(b'other bytes',meta)
        self.step(self.now+210)
        self.assertEqual(list(self.cloud.objects),[key])
    def test_federation_catalog_and_sync(self):
        fed_id = 'c' * 32
        bdir = self.root / 'branches' / fed_id
        members = []
        for mkey, data in [('S', b'frag-s' * 100), ('AXIS2425', b'frag-a' * 100)]:
            art = bdir / 'models' / mkey / 'artifacts'
            (art / 'properties').mkdir(parents=True)
            (art / 'model.frag').write_bytes(data)
            (art / 'manifest.json').write_text(json.dumps({
                'artifacts': [{'path': 'model.frag', 'sizeBytes': len(data), 'checksum': hashlib.sha256(data).hexdigest()}],
                'localPreview': {'properties': {'shards': []}},
            }))
            members.append({'key': mkey})
        (bdir / 'federation.json').write_text(json.dumps({'members': members}))
        self.conn.execute("INSERT INTO branches VALUES(?,?,?,?,?,'ready',NULL)", (fed_id, self.scope, fed_id, 'fed', self.now + 300))
        self.conn.commit()
        stats = self.step()
        self.assertEqual(stats['failures'], 0)
        self.assertTrue(self.get(fed_id, 'models/S/assets/model.frag', until=self.now + 300))
        self.assertTrue(self.get(fed_id, 'models/AXIS2425/assets/model.frag', until=self.now + 300))

    def test_sync_branch_runs_before_ready(self):
        pending_id = 'd' * 32
        art = self.root / 'branches' / pending_id / 'artifacts'
        (art / 'properties').mkdir(parents=True)
        frag_data = b'pending-frag' * 100
        (art / 'model.frag').write_bytes(frag_data)
        (art / 'manifest.json').write_text(json.dumps({
            'artifacts': [{'path': 'model.frag', 'sizeBytes': len(frag_data), 'checksum': hashlib.sha256(frag_data).hexdigest()}],
            'localPreview': {'properties': {'shards': []}},
        }))
        self.conn.execute("INSERT INTO branches VALUES(?,?,?,?,?,'pending',NULL)",
                          (pending_id, self.scope, pending_id, 'pending-view', self.now + 300))
        self.conn.commit()
        stats = cos.sync_branch(self.cfg, self.cloud, pending_id, self.now)
        self.assertEqual(stats['failures'], 0)
        self.assertEqual(stats['catalogs'], 1)
        self.assertGreaterEqual(stats['signed'], 2)
        self.assertTrue(self.get(pending_id, 'model.frag', until=self.now + 300))

if __name__=='__main__':unittest.main()
