import sqlite3
import http.client
import json
import shutil
import tempfile
import threading
import unittest
from functools import partial
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import team_review as team

class Base(BaseHTTPRequestHandler):
    def __init__(self,*args,state,**kwargs):
        self.state=state
        super().__init__(*args,**kwargs)
    def do_GET(self):
        self.send_response(299)
        self.end_headers()
    def do_POST(self):
        self.send_error(405)
    def log_message(self,*args): pass

class Gate(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        p=Path(self.tmp.name)
        self.config=json.loads(Path(__file__).with_name('review-config.json').read_text())
        self.config['db']=str(p/'review.sqlite3')
        self.config['node']=shutil.which('node')
        self.binding=self.config['binding']
        cp=p/'config.json';cp.write_text(json.dumps(self.config))
        self.clock=10000000
        state={'clock':lambda:self.clock, 'expiresAtUnix':self.clock+10000,'cookie_name':'sharekey','cookie':'abc123','base_path':'/p/'+self.config['shareId']+'/'}
        self.base=state['base_path']
        self.http=ThreadingHTTPServer(('127.0.0.1',0),partial(team.attach(Base,state,cp),state=state))
        thread=threading.Thread(target=self.http.serve_forever,daemon=True)
        thread.start()
        self.addCleanup(self.http.server_close);self.addCleanup(self.http.shutdown)
        self.pw={}
        for u in ('qa1','qa2'):
            credential=p/(u+'.json')
            team.issue(self.config,u,u,credential)
            self.pw[u]=json.loads(credential.read_bytes())['password']
    def call(self,method,route,body=None,cookie='sharekey=abc123',origin=True,key=None):
        headers={'Cookie':cookie}
        if origin: headers['Origin']=self.config['origin']
        if key:headers['Idempotency-Key']=key
        if body is not None:headers['Content-Type']='application/json'
        c=http.client.HTTPConnection('127.0.0.1',self.http.server_port)
        c.request(method,self.base+'team/'+route,body=None if body is None else json.dumps(body),headers=headers)
        response=c.getresponse()
        status=response.status
        raw=response.read()
        auth=response.getheader('set-cookie','').split(';')[0]
        c.close()
        return status,json.loads(raw) if raw else None,auth
    def login(self,u):
        status,response,auth=self.call('POST','login',{'username':u,'password':self.pw[u]})
        self.assertEqual(status,200); self.assertEqual(response['user']['username'],u)
        return 'sharekey=abc123; '+auth
    def test_cross_account(self):
        self.assertEqual(self.call('GET','session')[1],{'user':None})
        a,b=self.login('qa1'),self.login('qa2')
        camera=dict(position=[1,2,3],target=[0,0,0],up=[0,1,0],fov=60,zoom=1)
        source=self.binding['sources'][0]
        identity={k:source[k] for k in ('modelId','revisionId')}
        colors={k:'#112233' for k in ('DUCT','PIPE','ELECTRICAL','EQUIPMENT','ARCHITECTURE','STRUCTURE','COVERING','PROXY','OTHER')}
        appearance=dict(palette=colors,selectionColor='#ff0000',opacity=1,categoryOpacity=dict.fromkeys(colors,1),selectionOpacity=1,paletteVersion=3)
        payload=dict(schemaVersion='bim-viewer-viewpoint/1',binding=self.binding,camera=camera,appearance=appearance,visibility={'models':[{**identity,'visible':True}],'manualHidden':[],'tools':[]},floor={'kind':'all'},sections=[])
        req=dict(kind='viewpoint',name='检查点',binding=self.binding,payload=payload)
        status,record,_=self.call('POST','viewpoints',req,a,key='proof-one')
        self.assertEqual(status,201); self.assertEqual(self.call('POST','viewpoints',req,a,key='proof-one')[1]['id'],record['id'])
        self.assertEqual(self.call('POST','viewpoints',{**req,'name':'另一视点'},a,key='proof-one')[0],409)
        for invalid_name in ('😀'*130, 'test'+chr(127)):
            self.assertEqual(self.call('POST','viewpoints',{**req,'name':invalid_name},a)[0],400)
        incorrect={**req,'payload':{**payload,'camera':{**camera,'fov':'wide'}}}
        self.assertEqual(self.call('POST','viewpoints',incorrect,a)[0],400)
        self.assertEqual(self.call('POST','viewpoints',req,a,origin=False)[0],403)
        with sqlite3.connect(self.config['db']) as reopened:
            self.assertEqual(reopened.execute('SELECT COUNT(*) FROM views').fetchone()[0],1)
        self.assertEqual(self.call('GET','viewpoints?limit=5&offset=0',cookie=b)[1]['records'][0]['id'],record['id'])
        self.assertEqual(self.call('GET','viewpoints/'+record['id'],cookie=b)[1]['payload'],payload)
        self.assertEqual(self.call('POST','authorize',{'binding':self.binding},b)[1]['bindingDigest'],record['bindingDigest'])
        self.assertEqual(self.call('GET','viewpoints')[0],401)
        self.assertEqual(self.call('GET','viewpoints',cookie=b.split('; ')[1])[0],403)
        self.assertEqual(self.call('POST','logout',{},a,origin=False)[0],403)
        self.assertEqual(self.call('POST','logout',{},a)[0],200)
        self.assertEqual(self.call('GET','viewpoints',cookie=a)[0],401)
        self.assertEqual(self.call('POST','authorize',{'binding':{**self.binding,'projectId':'99'}},b)[0],403)
        old_geometry={**self.binding,'sources':[{**source,'fragmentSha256': '85226faa94eee61d3a4b1f0ed8d91ab67a8c675c5c3287a2e02df7ac01dc1672'}]}
        self.assertEqual(self.call('POST','authorize',{'binding':old_geometry},b)[0],403)
        self.assertEqual(self.call('POST','viewpoints',{**req,'binding':old_geometry},b)[0],403)
        self.clock+=10000
        self.assertEqual(self.call('GET','viewpoints',cookie=b)[0],410)
    def test_disable_and_rate_limit(self):
        active=self.login('qa1')
        team.disable(self.config,'qa1')
        self.assertEqual(self.call('GET','viewpoints',cookie=active)[0],401)
        self.assertEqual(self.call('GET','session',cookie=active)[1],{'user':None})
        for _ in range(12):
            self.assertEqual(self.call('POST','login',{'username':'qa2','password':'bad'})[0],401)
        self.assertEqual(self.call('POST','login',{'username':'qa2','password':self.pw['qa2']})[0],429)
        self.clock+=601
        self.login('qa2')

if __name__=='__main__':
    unittest.main()
