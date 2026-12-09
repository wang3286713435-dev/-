import copy, contextlib, hashlib, hmac, http.client, json, os, shutil, sqlite3, tempfile, threading, unittest
from functools import partial
from http.server import ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from urllib.parse import urlsplit
from unittest.mock import patch
from test_team_review import Base
import team_review, branch_worker, branch_api
import time

class BranchTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name);self.static=self.root/'static';self.source=self.root/'model'
        self.static.mkdir();self.source.mkdir();(self.static/'index.html').write_text('<html><head><title>原模型名称</title></head><body>VIEWER</body></html>')
        self.parent_ids=['inside','outside'] + ['outside-'+str(i) for i in range(33171)];self.inside=['inside']
        self.index(self.source,self.parent_ids)
        self.config=json.loads(Path(__file__).with_name('review-config.json').read_bytes())
        self.config.update(db=str(self.root/'data.db'),node=shutil.which('node'))
        cfg=self.root/'config.json';cfg.write_text(json.dumps(self.config))
        self.base='/p/'+self.config['shareId']+'/'
        self.now=100000000
        self.state=dict(base_path=self.base,token='parent-link-test-fixture',cookie_name='parent',cookie='parent-cookie',
                       expiresAtUnix=self.now+86400,clock=lambda:self.now,bootstrap=b'(()=>{})();')
        with patch.dict(os.environ,{'ZHUOYU_BRANCH_STATIC':str(self.static),'ZHUOYU_BRANCH_SOURCE':str(self.source)}):
            klass=team_review.attach(Base,self.state,cfg)
        self.http=ThreadingHTTPServer(('127.0.0.1',0),partial(klass,state=self.state))
        threading.Thread(target=self.http.serve_forever,daemon=True).start()
        self.addCleanup(self.http.server_close);self.addCleanup(self.http.shutdown)
        self.priv={}
        for username in ['zhuoyu-01','zhuoyu-05','other']:
            dest=self.root/(username+'.json');team_review.issue(self.config,username,username,dest)
            self.priv[username]=json.loads(dest.read_bytes())
        self.binding=self.config['binding']
        src=self.binding['sources'][0];identity={k:src[k] for k in ('modelId','revisionId')}
        palette=dict.fromkeys(['DUCT','PIPE','ELECTRICAL','EQUIPMENT','ARCHITECTURE','STRUCTURE','COVERING','PROXY','OTHER'],'#112233')
        self.snap=dict(schemaVersion='bim-viewer-viewpoint/1',binding=self.binding,
            camera=dict(position=[4,5,6],target=[0,0,0],up=[0,1,0],fov=45,zoom=1),
            appearance=dict(palette=palette,categoryOpacity=dict.fromkeys(palette,1),selectionColor='#333333',selectionOpacity=1,opacity=1,paletteVersion=3),
            floor={'kind':'all'},visibility=dict(models=[{**identity,'visible':True}],manualHidden=[],tools=[]),
            sections=[dict(kind='plane',axis='Y',position=[0,2,0],normal=[0,-1,0],flipped=False,helpersVisible=True)])

    def index(self,directory,ids):
        (directory/'component-index.json').write_text(json.dumps({'components':[{'sourceStableId':v} for v in ids]}))
    def call(self,method,path,body=None,cookie='',origin=True,headers_extra=None):
        conn=http.client.HTTPConnection('127.0.0.1',self.http.server_port)
        headers={'Cookie':cookie,**(headers_extra or {})}
        if origin:headers['Origin']=self.config['origin']
        if body is not None:headers['Content-Type']='application/json'
        conn.request(method,self.base+path,body=None if body is None else json.dumps(body),headers=headers)
        r=conn.getresponse();data=r.read();result=(r.status,json.loads(data) if r.getheader('Content-Type','').startswith('application/json') else data,r.getheader('Set-Cookie','').split(';')[0]);conn.close()
        return result
    def login(self,path,gate,username):
        status,_,session=self.call('POST',path+'team/login',self.priv[username],gate)
        self.assertEqual(status,200)
        return gate+'; '+session
    def save(self,path,cookie,name,payload):
        return self.call('POST',path+'team/viewpoints',{'kind':'viewpoint','name':name,'binding':payload['binding'],'payload':payload},cookie)
    def mock_geometry(self,args,**kwargs):
        working=Path(args[args.index('--output')+1]);assets=working/'artifacts'; assets.mkdir(parents=True)
        fragment=b'only one cropped test triangle';sha=hashlib.sha256(fragment).hexdigest()
        (assets/'model.frag').write_bytes(fragment); self.index(assets,self.inside)
        (assets/'properties').mkdir();(assets/'properties'/'component-1.json').write_bytes(b'{"inside":1}')
        src=self.config['binding']['sources'][0]
        manifest=dict(source=dict(checksum=src['modelId'][7:],sizeBytes=350205043),artifacts=[dict(slot='FRAGMENTS_MODEL',checksum=sha)])
        (assets/'manifest.json').write_text(json.dumps(manifest))
        child=copy.deepcopy(self.snap); child['sections']=[]; child['binding']['sources'][0]['fragmentSha256']=sha
        (working/'branch.json').write_text(json.dumps(dict(binding=child['binding'],initialSnapshot=child,
            geometryUnit={'fragmentSha256':sha,'metersPerUnit':1,'symbol':'m','evidence':'CONVERTER_GEOMETRY_FRAME'})))
        return SimpleNamespace(returncode=0)

    def test_branch_isolation_and_parent_restore(self):
        parent_gate='parent=parent-cookie'
        parent=self.login('',parent_gate,'zhuoyu-01')
        parent_id=self.save('',parent,'父截面',self.snap)[1]['id']
        body={'viewpointId':parent_id}
        self.assertEqual(self.call('POST','team/branches',body,parent_gate)[0],401)
        self.assertEqual(self.call('POST','team/branches',body,parent,origin=False)[0],403)
        self.assertEqual(self.call('POST','team/branches',{'viewpointId':'a'*32},parent)[0],404)
        status,job,_=self.call('POST','team/branches',body,parent)
        self.assertEqual(status,202);self.assertIsNone(job['shareUrl'])
        self.assertEqual((job['childViewpointCount'],job['sourceViewpointExists']),(0,True))
        self.assertEqual(self.call('POST','team/branches',body,parent)[1]['id'],job['id'])
        with patch('branch_worker.shutil.disk_usage',return_value=SimpleNamespace(free=1024)):
            self.assertTrue(branch_worker.work(self.config,self.source,Path('test-runner'),now=self.now,run=self.mock_geometry))
        failed=self.call('GET','team/branches/'+job['id'],cookie=parent)[1]
        self.assertEqual((failed['status'],failed['error'],failed['shareUrl']),('failed','INSUFFICIENT_DISK',None))
        self.assertEqual(self.call('POST','team/branches',body,parent)[1]['id'],job['id'])
        original_state=self.call('GET','team/branches',cookie=parent)[1]['branches'][0]
        self.assertEqual(original_state['progress']['stage'],'queued')
        self.assertEqual(self.call('DELETE','team/viewpoints/'+parent_id,cookie=self.login('',parent_gate,'other'))[0],403)
        self.assertEqual(self.call('DELETE','team/viewpoints/'+parent_id,cookie=parent,origin=False)[0],403)
        self.assertEqual(self.call('DELETE','team/viewpoints/'+parent_id,cookie=parent,headers_extra={'If-Match':'8'})[0],412)
        # An existing branch from the prior release gets its source copied on startup.
        with sqlite3.connect(self.config['db']) as reopened:
            reopened.execute('DELETE FROM branch_sources WHERE branch_id=?',(job['id'],))
            branch_api.init_branch_schema(reopened)
        deleted=self.call('DELETE','team/viewpoints/'+parent_id,cookie=parent,headers_extra={'If-Match':'1'})
        self.assertEqual(deleted[0],200)
        self.assertIsNotNone(deleted[1]['deletedAt'])
        self.assertEqual(self.call('GET','team/viewpoints/'+parent_id,cookie=parent)[0],404)
        self.assertEqual(self.call('GET','team/branches/'+job['id']+'/source-viewpoint',cookie=parent)[1]['snapshot'],self.snap)
        def reporting(args,**kwargs):
            progress_file=Path(kwargs['env']['ZHUOYU_BRANCH_PROGRESS_FILE'])
            progress_file.write_text(json.dumps(dict(stage='geometry',completed=321,total=1000)))
            for _ in range(30):
                page=self.call('GET','team/branches?limit=5',cookie=parent)[1]
                report=page['branches'][0]['progress']
                if report['completed']==321:break
                time.sleep(0.05)
            self.assertEqual((report['stage'],report['completed'],report['total']),('geometry',321,1000))
            self.assertGreater(report['percent'],0)
            with sqlite3.connect(self.config['db']) as reopened:
                self.assertEqual(reopened.execute('SELECT completed FROM branch_progress WHERE branch_id=?',(job['id'],)).fetchone()[0],321)
            return self.mock_geometry(args,**kwargs)
        self.assertTrue(branch_worker.work(self.config,self.source,Path('test-runner'),now=self.now,run=reporting))
        resp=self.call('GET','team/branches/'+job['id'],cookie=parent)[1]
        self.assertEqual(resp['status'],'ready');self.assertEqual(resp['progress']['percent'],100)
        self.assertEqual((resp['childViewpointCount'],resp['sourceViewpointExists']),(0,False))
        self.assertEqual(self.call('POST','team/branches',body,parent)[1]['shareUrl'],resp['shareUrl'])
        link=urlsplit(resp['shareUrl']); prefix=link.path.removeprefix(self.base)
        # A holder of the parent link has the old derivation inputs, but lacks
        # the server-private branch signing key. A process restart retains the key.
        public_input=f'branch/1/{job["id"]}/link/{self.state["expiresAtUnix"]}'.encode()
        old_signature=hmac.new(self.state['token'].encode(),public_input,'sha256').hexdigest()
        self.assertNotEqual(link.query,'share='+old_signature)
        self.assertEqual(self.call('GET',prefix+'?share='+old_signature)[0],403)
        with patch.dict(os.environ,{'ZHUOYU_BRANCH_STATIC':str(self.static),'ZHUOYU_BRANCH_SOURCE':str(self.source)}):
            reopened=branch_api.Branches(self.config,self.state)
        self.assertEqual(link.query,'share='+reopened.ticket(job['id'],'link'))
        self.assertNotEqual(reopened.ticket(job['id'],'link'),reopened.ticket(job['id'],'session'))
        self.assertEqual(self.call('GET',prefix+'?share=parent-link-test-fixture')[0],403)
        status,_,gate=self.call('GET',prefix+'?'+link.query)
        self.assertEqual(status,303); self.assertFalse(gate.startswith('parent='))
        for url in ('team/session','team/viewpoints','team/branches'):
            self.assertEqual(self.call('GET',url,cookie=gate)[0],403)
        self.assertEqual(self.call('GET',prefix+'team/branch-context',cookie=parent)[0],403)
        page_status,markup,_=self.call('GET',prefix,cookie=gate)
        self.assertEqual(page_status,200)
        self.assertIn('<title>父截面视点</title>'.encode(),markup)
        ctx=self.call('GET',prefix+'team/branch-context',cookie=gate)[1]
        self.assertEqual(ctx['initialSnapshot']['camera'],self.snap['camera'])
        self.assertEqual(ctx['initialSnapshot']['sections'],[])
        self.assertEqual(self.call('GET',prefix+'assets/model.frag',cookie=gate)[1],b'only one cropped test triangle')
        with patch('branch_api.asset_url',return_value='https://example.invalid/private') as signing:
            self.assertEqual(self.call('GET',prefix+'assets/model.frag')[0],403)
            self.assertEqual(self.call('GET',prefix+'assets/model.frag',cookie=parent)[0],403)
            self.assertEqual(self.call('GET',prefix+'models/mep/assets/properties/component-999.json',cookie=gate)[0],404)
            signing.assert_not_called()
            self.assertEqual(self.call('GET',prefix+'models/mep/assets/model.frag',cookie=gate)[0],307)
            signing.assert_called_once_with(self.config,job['id'],'model.frag',self.now,self.state['expiresAtUnix'])
            local=prefix+'models/mep/assets/model.frag?delivery=local'
            self.assertEqual(self.call('GET',local,cookie=gate,headers_extra={'Range':'bytes=9-'})[:2],
                             (206,b'cropped test triangle'))
            self.assertEqual(self.call('GET',local,cookie=gate,headers_extra={'Range':'bytes=900-'})[0],416)
            self.assertEqual(self.call('GET',local,cookie=parent)[0],403)
            self.assertEqual(self.call('GET',local,cookie=gate)[0],200)
            self.assertEqual(signing.call_count,1)
        self.assertEqual(self.call('GET',prefix+'models/mep/assets/properties/component-999.json',cookie=gate)[0],404)
        self.assertEqual(self.call('GET',prefix+'models/mep/assets/properties/component-1.json',cookie=gate)[0],200)
        self.assertEqual(self.call('GET',prefix+'team/viewpoints',cookie=gate)[0],401)
        # Parent login session cookie works seamlessly on the branch without re-logging in,
        # while a branch session cookie + branch gate alone cannot access parent routes (403).
        inherited=gate+'; '+parent.split('; ',1)[1]
        self.assertEqual(self.call('GET',prefix+'team/session',cookie=inherited)[1]['user']['username'],'zhuoyu-01')
        self.assertEqual(self.call('GET',prefix+'team/viewpoints',cookie=inherited)[0],200)
        self.assertEqual(self.call('GET','team/session',cookie=inherited)[0],403)
        self.assertEqual(self.call('GET','team/viewpoints',cookie=inherited)[0],403)
        self.assertEqual(self.call('GET','team/branches',cookie=inherited)[0],403)
        self.assertEqual(self.call('POST',prefix+'team/login',self.priv['other'],gate)[0],200)
        child=self.login(prefix,gate,'zhuoyu-05');other=self.login(prefix,gate,'zhuoyu-01')
        self.assertEqual(self.call('POST',prefix+'team/authorize',{'binding':ctx['binding']},child)[0],200)
        self.assertEqual(self.call('POST',prefix+'team/authorize',{'binding':self.binding},child)[0],403)
        snapshot=copy.deepcopy(ctx['initialSnapshot']);snapshot['camera']['position']=[9,8,7]
        over=copy.deepcopy(snapshot);over['sections']=self.snap['sections']*24
        rejected=self.save(prefix,child,'超出组合剪切面数',over)
        self.assertEqual((rejected[0],rejected[1]['error']),(422,'SECTION_LIMIT'))
        status,view,_=self.save(prefix,child,'分支标高',snapshot);self.assertEqual(status,201,view)
        self.assertEqual(self.call('GET',prefix+'team/viewpoints',cookie=other)[1]['records'][0]['id'],view['id'])
        parent_listing=self.call('GET','team/branches?limit=20',cookie=parent)[1]['branches']
        self.assertEqual((parent_listing[0]['childViewpointCount'],parent_listing[0]['sourceViewpointExists']),(1,False))
        self.assertEqual(self.call('POST',prefix+'team/branches',{'viewpointId':view['id']},child)[0],403)
        bad=copy.deepcopy(snapshot);s=ctx['binding']['sources'][0]
        bad['visibility']['manualHidden']=[{'modelId':s['modelId'],'revisionId':s['revisionId'],'sourceStableId':'outside'}]
        self.assertEqual(self.save(prefix,child,'越界',bad)[0],400)
        self.assertEqual(self.call('GET','team/viewpoints/'+view['id'],cookie=parent)[0],404)
        listed=self.call('GET','team/branches/'+job['id']+'/viewpoints',cookie=parent)[1]['records']
        self.assertEqual([i['id'] for i in listed],[view['id']])
        restored=self.call('GET','team/branches/'+job['id']+'/viewpoints/'+view['id'],cookie=parent)[1]['snapshot']
        self.assertEqual(restored['binding'],self.binding);self.assertEqual(restored['sections'],self.snap['sections'])
        self.assertEqual(restored['camera'],snapshot['camera'])
        self.assertEqual(restored['visibility']['manualHidden'],[])
        self.assertLess(len(json.dumps(restored)),2500)
        self.assertEqual(self.call('DELETE','team/viewpoints/'+view['id'],cookie=parent)[0],404)
        self.assertEqual(self.call('DELETE',prefix+'team/viewpoints/'+view['id'],cookie=other)[0],403)
        self.assertEqual(self.call('DELETE',prefix+'team/viewpoints/'+view['id'],cookie=child)[0],200)
        self.assertEqual(self.call('GET','team/branches/'+job['id']+'/viewpoints',cookie=parent)[1]['records'],[])
        self.assertEqual(self.call('GET','team/branches/'+job['id'],cookie=parent)[1]['childViewpointCount'],0)
        self.assertEqual(self.call('GET',prefix+'team/viewpoints',cookie=other)[1]['records'],[])
        self.assertEqual(self.call('GET','team/branches/'+job['id']+'/viewpoints/'+view['id'],cookie=parent)[0],404)
        team_review.disable(self.config,'zhuoyu-05')
        self.assertEqual(self.call('GET',prefix+'team/viewpoints',cookie=child)[0],401)
        self.now+=86400
        self.assertEqual(self.call('GET',prefix+'models/mep/assets/model.frag',cookie=gate)[0],410)
        branch_worker.work(self.config,self.source,Path('test-runner'),now=self.now,run=self.mock_geometry)
        self.assertFalse((self.root/'branches'/job['id']).exists())
    def test_empty_snapshot_errors_are_visible_without_publishing(self):
        parent=self.login('','parent=parent-cookie','other')
        for rc,reason in [(3,'EMPTY_SELECTION'),(4,'EMPTY_REGION'),(1,'GEOMETRY_FAILED')]:
            with self.subTest(rc=rc):
                view=self.save('',parent,'空构件测试'+str(rc),self.snap)[1]
                job=self.call('POST','team/branches',{'viewpointId':view['id']},parent)[1]
                self.assertTrue(branch_worker.work(self.config,self.source,Path('test-runner'),now=self.now,
                    run=lambda *args,**kwargs:SimpleNamespace(returncode=rc)))
                data=self.call('GET','team/branches/'+job['id'],cookie=parent)[1]
                self.assertEqual((data['status'],data['error'],data['shareUrl']),('failed',reason,None))

    def test_zero_planes_preserve_source_state(self):
        parent=self.login('','parent=parent-cookie','other')
        flat=copy.deepcopy(self.snap);flat['sections']=[]
        source={k:flat['binding']['sources'][0][k] for k in ('modelId','revisionId')}
        flat['visibility']['manualHidden']=[{**source,'sourceStableId':'outside'}]
        flat['visibility']['tools']=[dict(kind='isolate',scope='component',targets=[{**source,'sourceStableId':'inside'}])]
        flat['floor']={'kind':'unassigned'}
        view=self.save('',parent,'<&>视点',flat)[1]
        status,job,_=self.call('POST','team/branches',{'viewpointId':view['id']},parent)
        self.assertEqual(status,202)
        self.assertEqual((job['childViewpointCount'],job['sourceViewpointExists']),(0,True))
        self.assertEqual(self.call('GET','team/branches/'+job['id']+'/source-viewpoint',cookie=parent)[1]['snapshot'],flat)

    def test_cos_sync_hook_and_gateway_gzip(self):
        import gzip as gzip_mod
        parent=self.login('','parent=parent-cookie','zhuoyu-01')
        view=self.save('',parent,'gzip与COS同步测试',self.snap)[1]
        job=self.call('POST','team/branches',{'viewpointId':view['id']},parent)[1]
        seen_cmds=[]
        def runner_with_hook(args,**kwargs):
            seen_cmds.append(list(args))
            if args and args[0]=='cos-hook':
                return SimpleNamespace(returncode=1) # Non-zero COS exit must not fail branch readiness
            working=Path(args[args.index('--output')+1]);self.mock_geometry(args,**kwargs)
            assets=working/'artifacts';big_json=(json.dumps({'items':['x'*32]*40})).encode()
            (assets/'properties.json').write_bytes(big_json)
            (assets/'model.frag').write_bytes(b'frag-payload-'*120)
            sha=hashlib.sha256((assets/'model.frag').read_bytes()).hexdigest()
            src=self.config['binding']['sources'][0]
            manifest=dict(source=dict(checksum=src['modelId'][7:],sizeBytes=350205043),artifacts=[dict(slot='FRAGMENTS_MODEL',checksum=sha)])
            (assets/'manifest.json').write_text(json.dumps(manifest))
            bjson=json.loads((working/'branch.json').read_text())
            bjson['binding']['sources'][0]['fragmentSha256']=sha
            bjson['initialSnapshot']['binding']['sources'][0]['fragmentSha256']=sha
            bjson['geometryUnit']['fragmentSha256']=sha
            (working/'branch.json').write_text(json.dumps(bjson))
            return SimpleNamespace(returncode=0)

        self.assertTrue(branch_worker.work(self.config,self.source,Path('test-runner'),now=self.now,
            run=runner_with_hook,cos_sync_cmd=['cos-hook','--cfg','x']))
        self.assertIn(['cos-hook','--cfg','x','--branch',job['id']],seen_cmds)
        resp=self.call('GET','team/branches/'+job['id'],cookie=parent)[1]
        self.assertEqual(resp['status'],'ready')

        prefix='b/'+job['id']+'/'
        _,_,gate=self.call('GET',prefix+'?share='+resp['shareUrl'].split('share=')[1])
        orig_bootstrap=self.state['bootstrap']
        self.state['bootstrap']=b'(() => { /* ' + b'x'*600 + b' */ })();'
        self.addCleanup(lambda: self.state.__setitem__('bootstrap', orig_bootstrap))
        for route in (prefix+'share-bootstrap.js', prefix+'assets/properties.json', prefix+'assets/model.frag'):
            conn=http.client.HTTPConnection('127.0.0.1',self.http.server_port)
            conn.request('GET',self.base+route,headers={'Cookie':gate,'Accept-Encoding':'gzip'})
            r=conn.getresponse();raw=r.read();conn.close()
            self.assertEqual(r.status,200,route)
            self.assertEqual(r.getheader('Content-Encoding'),'gzip',route)
            self.assertGreater(len(gzip_mod.decompress(raw)),512)
        conn=http.client.HTTPConnection('127.0.0.1',self.http.server_port)
        conn.request('GET',self.base+prefix+'models/mep/assets/model.frag?delivery=local',
                     headers={'Cookie':gate,'Accept-Encoding':'gzip','Range':'bytes=0-'})
        r=conn.getresponse();raw=r.read();conn.close()
        self.assertEqual(r.status,206)
        self.assertIsNone(r.getheader('Content-Encoding'))
        self.assertTrue(raw.startswith(b'frag-payload-'))

    def test_cos_sync_cli_accepts_subcommand_flags(self):
        opts=branch_worker.build_parser().parse_args([
            '--config','a','--runner','r',
            '--cos-sync-cmd','/usr/bin/python3','-B','cred.py','--config','c'])
        self.assertEqual(str(opts.config),'a')
        self.assertEqual(opts.cos_sync_cmd,['/usr/bin/python3','-B','cred.py','--config','c'])

if __name__=='__main__':unittest.main()
