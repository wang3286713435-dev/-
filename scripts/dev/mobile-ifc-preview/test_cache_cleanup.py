"""Bounded cleanup fixtures; tests never touch cloud objects or real models."""
import importlib.util,json,tempfile,unittest,time,hashlib
from unittest.mock import patch
from pathlib import Path
P=Path(__file__).with_name('cleanup-viewer-cos-cache.py')
spec=importlib.util.spec_from_file_location('cleanup',P)
cleanup=importlib.util.module_from_spec(spec);spec.loader.exec_module(cleanup)

def registry():
 return {'schemaVersion':'viewer-cache-cleanup-registry/1','bucket':'zhuoyu-viewer-preview-1410265976','caches':[{
  'cacheId':'fixture-v1','objects':[{'objectKey':'viewer-preview/fixture-v1/models/A/assets/model.frag','wireBytes':10,'etag':'a'*32,'storedSha256':'b'*64}],
  'references':[{'shareId':'c'*64,'expiresAtUnix':2000}]}]}

def signed(path,version=False,end=9000):
 from urllib.parse import urlencode
 params={'q-sign-algorithm':'sha1','q-ak':'AKID'+'A'*24,'q-sign-time':'1000;'+str(end),'q-key-time':'1000;'+str(end),'q-header-list':'host','q-url-param-list':'versioning' if version else '', 'q-signature':'a'*40}
 if version:params['versioning']=''
 return 'https://zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com'+path+'?'+urlencode(params)

def delegated():
 r=registry();c=r['caches'][0];c['delegation']={'validUntilUnix':9000,'versioningUrl':signed('/',True)}
 for row in c['objects']:row.update(headUrl=signed('/'+row['objectKey']),deleteUrl=signed('/'+row['objectKey']))
 return r

class CleanupTests(unittest.TestCase):
 def test_only_last_expired_reference_makes_an_owned_cache_eligible(self):
  r=registry();p=cleanup.expiry_plan(r,1999);self.assertEqual(p['eligibleObjectCount'],0);self.assertEqual(p['protectedObjectCount'],1)
  r['caches'][0]['references'].append({'shareId':'d'*64,'expiresAtUnix':3000})
  self.assertEqual(cleanup.expiry_plan(r,2000)['eligibleObjectCount'],0)
  self.assertEqual(cleanup.expiry_plan(r,3000)['eligibleObjectCount'],1)
  for key,value in [('bucket','cos-datahub-1410265976')]:
   invalid=json.loads(json.dumps(r));invalid[key]=value
   with self.assertRaises(ValueError):cleanup.expiry_plan(invalid,3000)
  r['caches'][0]['objects'][0]['objectKey']='viewer-preview/other-owner/models/A/assets/model.frag'
  with self.assertRaises(ValueError):cleanup.expiry_plan(r,3000)

 def test_signed_authority_is_bound_to_exact_bucket_key_and_lifetime(self):
  key=registry()['caches'][0]['objects'][0]['objectKey'];url=signed('/'+key)
  self.assertEqual(cleanup.validate_authority(url,key,2000,9000),url)
  cleanup.validate_authority(signed('/',True),None,2000,9000)
  for bad in [url.replace('https:','http:'),url.replace('zhuoyu-viewer-preview-1410265976','cos-datahub-1410265976'),url.replace('/model.frag?','/properties.json?'),url+'#extra']:
   with self.assertRaises(ValueError):cleanup.validate_authority(bad,key,2000,9000)
  with self.assertRaises(ValueError):cleanup.validate_authority(url,key,9000,9000)

 def test_active_cache_has_no_network_calls_and_expired_cache_is_deleted_then_verified(self):
  r=delegated();calls=[];deleted=False
  def request(method,url):
   nonlocal deleted
   calls.append(method)
   if method=='GET':return {'status':200,'headers':{},'body':b'<VersioningConfiguration/>'}
   if method=='DELETE':deleted=True;return {'status':204,'headers':{},'body':b''}
   return {'status':404 if deleted else 200,'headers':{'content-length':'10','etag':'"'+'a'*32+'"'},'body':b''}
  protected,state=cleanup.execute_cleanup(r,1999,request);self.assertEqual(calls,[]);self.assertEqual(protected['protectedObjectCount'],1)
  result,state=cleanup.execute_cleanup(r,2000,request,state);self.assertEqual(calls,['GET','HEAD','DELETE','HEAD']);self.assertEqual(result['deletedObjectCount'],1);self.assertEqual(result['caches'][0]['status'],'COMPLETED')
  calls.clear();again,_=cleanup.execute_cleanup(r,2001,request,state);self.assertEqual(calls,[]);self.assertEqual(again['caches'][0]['status'],'ALREADY_COMPLETED')

 def test_unknown_version_permission_denial_and_object_replacement_never_delete(self):
  for mode in ['versioned','denied','replaced']:
   with self.subTest(mode=mode):
    calls=[]
    def request(method,url):
     calls.append(method)
     if method=='GET':return {'status':403 if mode=='denied' else 200,'headers':{},'body':b'<VersioningConfiguration><Status>Enabled</Status></VersioningConfiguration>' if mode=='versioned' else b'<VersioningConfiguration/>'}
     return {'status':200,'headers':{'content-length':'10','etag':'"'+'e'*32+'"'},'body':b''}
    result,state=cleanup.execute_cleanup(delegated(),2000,request)
    self.assertEqual(result['caches'][0]['status'],'BLOCKED');self.assertNotIn('DELETE',calls);self.assertEqual(state['completed'],{})

 def test_registration_merges_shared_references_atomically_and_refuses_content_collisions(self):
  with tempfile.TemporaryDirectory() as directory:
   path=Path(directory)/'registry.json';first=registry()['caches'][0]
   cleanup.register_cache(path,first)
   second=json.loads(json.dumps(first));second['references']=[{'shareId':'d'*64,'expiresAtUnix':3000}]
   cleanup.register_cache(path,second);saved=json.loads(path.read_text())
   self.assertEqual(len(saved['caches']),1);self.assertEqual(len(saved['caches'][0]['references']),2)
   self.assertEqual(path.stat().st_mode&0o777,0o600)
   wrong=json.loads(json.dumps(first));wrong['objects'][0]['etag']='e'*32
   with self.assertRaises(ValueError):cleanup.register_cache(path,wrong)
   self.assertEqual(json.loads(path.read_text()),saved)

 def test_private_files_reject_symlinks_and_public_permissions(self):
  with tempfile.TemporaryDirectory() as directory:
   path=Path(directory)/'private.json';cleanup.private_write(path,registry())
   self.assertEqual(cleanup.private_read(path),registry())
   path.chmod(0o644)
   with self.assertRaises(ValueError):cleanup.private_read(path)
   link=Path(directory)/'link.json';link.symlink_to(path)
   with self.assertRaises(OSError):cleanup.private_read(link)

 def test_partial_failure_retries_only_remaining_objects_and_verifies_404(self):
  r=delegated();c=r['caches'][0];extra=json.loads(json.dumps(c['objects'][0]));extra['objectKey']=extra['objectKey'].replace('model.frag','manifest.json');extra.update(headUrl=signed('/'+extra['objectKey']),deleteUrl=signed('/'+extra['objectKey']));c['objects'].append(extra)
  removed=set();fail=True
  def request(method,url):
   key=url.split('?',1)[0].split('/assets/')[1] if '/assets/' in url else ''
   if method=='GET':return {'status':200,'body':b'<VersioningConfiguration/>'}
   if method=='DELETE':
    if fail and key=='manifest.json':return {'status':503}
    removed.add(key);return {'status':204}
   return {'status':404 if key in removed else 200,'headers':{'content-length':'10','etag':'"'+'a'*32+'"'}}
  first,state=cleanup.execute_cleanup(r,2000,request);self.assertEqual(first['deletedObjectCount'],1);self.assertEqual(first['failedCacheCount'],1);self.assertEqual(state['completed'],{})
  fail=False;second,state=cleanup.execute_cleanup(r,2001,request,state);self.assertEqual(second['deletedObjectCount'],1);self.assertEqual(second['alreadyAbsentCount'],1);self.assertEqual(second['failedCacheCount'],0)

 def test_cli_dry_run_does_not_call_transport_and_apply_persists_audit(self):
  with tempfile.TemporaryDirectory() as directory:
   root=Path(directory);cleanup.private_write(root/'registry.json',delegated())
   calls=[]
   def request(method,url):
    calls.append(method)
    return {'status':200,'body':b'<VersioningConfiguration/>'} if method=='GET' else {'status':404,'headers':{}}
   result=cleanup.run_job(root/'registry.json',root/'state.json',root/'audit.json',False,2000,request)
   self.assertEqual(calls,[]);self.assertEqual(result['mode'],'DRY_RUN');self.assertFalse((root/'state.json').exists())
   result=cleanup.run_job(root/'registry.json',root/'state.json',root/'audit.json',True,2000,request)
   self.assertEqual(calls,['GET','HEAD']);self.assertEqual(result['caches'][0]['status'],'COMPLETED');self.assertEqual(cleanup.private_read(root/'audit.json')['mode'],'APPLY')
   self.assertNotIn('q-signature',(root/'audit.json').read_text())

 def test_registration_checks_cloud_presence_inside_lock_before_adding_a_share(self):
  with tempfile.TemporaryDirectory() as directory:
   path=Path(directory)/'registry.json';payload=delegated()['caches'][0]
   with self.assertRaises(ValueError):cleanup.register_cache(path,payload,2000,lambda method,url:{'status':404,'headers':{}})
   self.assertFalse(path.exists())
   def present(method,url):
    return {'status':200,'body':b'<VersioningConfiguration/>'} if method=='GET' else {'status':200,'headers':{'etag':'a'*32,'content-length':'10'}}
   cleanup.register_cache(path,payload,2000,present)
   self.assertEqual(cleanup.private_read(path)['caches'][0]['cacheId'],payload['cacheId'])

 def test_registration_and_cleanup_use_one_exclusive_process_lock(self):
  import subprocess,sys
  with tempfile.TemporaryDirectory() as directory:
   path=Path(directory)/'registry.json'
   probe='import os,fcntl,sys; f=os.open(sys.argv[1],os.O_RDWR); fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)'
   with cleanup.registry_lock(path):
    result=subprocess.run([sys.executable,'-c',probe,str(path)+'.lock'],capture_output=True)
    self.assertNotEqual(result.returncode,0);self.assertIn(b'BlockingIOError',result.stderr)
   self.assertEqual(subprocess.run([sys.executable,'-c',probe,str(path)+'.lock'],capture_output=True).returncode,0)

 def test_preparation_binds_receipt_bytes_and_issues_only_finite_operation_urls(self):
  spec=importlib.util.spec_from_file_location('prepare',P.with_name('prepare-viewer-cache-cleanup.py'));prep=importlib.util.module_from_spec(spec);spec.loader.exec_module(prep)
  now=int(time.time());deadline=now+3600;calls=[]
  class Client:
   def get_presigned_url(self,**kwargs):
    calls.append(kwargs);return signed('/'+kwargs['Key'].lstrip('/'),version=bool(kwargs['Params']),end=deadline+86400)
  def live(method,url):
   return {'status':200,'body':b'<VersioningConfiguration/>'} if method=='GET' else {'status':200,'headers':{'content-length':'10','etag':hashlib.md5(b'0123456789').hexdigest()}}
  with tempfile.TemporaryDirectory() as directory:
   artifact=Path(directory)/'model.frag';artifact.write_bytes(b'0123456789');key='viewer-preview/fixture-v1/models/A/assets/model.frag';digest=hashlib.sha256(artifact.read_bytes()).hexdigest()
   row={'objectKey':key,'path':str(artifact),'sourceSha256':digest,'storedSha256':digest,'wireBytes':10,'sizeBytes':10};plan={'prefix':'fixture-v1','objects':[row]};receipt={'result':'PASS','prefix':'fixture-v1','objects':[row]}
   with patch.object(prep.cleanup,'cloud_request',live):payload=prep.prepare(plan,receipt,{'token':'secret-placeholder'*3,'expiresAtUnix':deadline},Client(),now)
   self.assertEqual([c['Method'] for c in calls],['HEAD','DELETE','GET']);self.assertEqual(payload['delegation']['validUntilUnix'],deadline+7*86400)
   self.assertNotIn('secret-placeholder',json.dumps(payload));self.assertEqual(payload['objects'][0]['etag'],hashlib.md5(artifact.read_bytes()).hexdigest())
   artifact.write_bytes(b'changed')
   with self.assertRaises(ValueError):prep.prepare(plan,receipt,{'token':'secret-placeholder'*3,'expiresAtUnix':deadline},Client(),now)

 def test_entire_cache_is_preflighted_before_the_first_delete(self):
  r=delegated();c=r['caches'][0];second=json.loads(json.dumps(c['objects'][0]));second['objectKey']=second['objectKey'].replace('model.frag','manifest.json');second.update(headUrl=signed('/'+second['objectKey']),deleteUrl=signed('/'+second['objectKey']));c['objects'].append(second);calls=[]
  def request(method,url):
   calls.append(method)
   if method=='GET':return {'status':200,'body':b'<VersioningConfiguration/>'}
   return {'status':200,'headers':{'content-length':'10','etag':('e' if 'manifest.json' in url else 'a')*32}}
  report,_=cleanup.execute_cleanup(r,2000,request);self.assertEqual(calls,['GET','HEAD','HEAD']);self.assertEqual(report['caches'][0]['status'],'BLOCKED')

 def test_suspended_versions_and_unconfirmed_deletes_are_not_marked_complete(self):
  for xml in [b'<VersioningConfiguration><Status>Suspended</Status></VersioningConfiguration>',b'<!DOCTYPE x><VersioningConfiguration/>']:
   with self.assertRaises(ValueError):cleanup.unversioned_response({'status':200,'body':xml})
  def request(method,url):
   if method=='GET':return {'status':200,'body':b'<VersioningConfiguration/>'}
   if method=='DELETE':return {'status':204}
   return {'status':200,'headers':{'content-length':'10','etag':'a'*32}}
  report,state=cleanup.execute_cleanup(delegated(),2000,request);self.assertEqual(report['deletedObjectCount'],0);self.assertEqual(report['caches'][0]['status'],'PARTIAL_FAILED');self.assertEqual(state['completed'],{})

 def test_transient_read_connections_retry_but_uncertain_deletes_and_invalid_certificates_do_not(self):
  import ssl
  with patch.object(cleanup,'cloud_request_once',side_effect=[ssl.SSLEOFError(),{'status':200}]) as request:
   self.assertEqual(cleanup.cloud_request('HEAD','unused')['status'],200);self.assertEqual(request.call_count,2)
  with patch.object(cleanup,'cloud_request_once',side_effect=ssl.SSLEOFError()) as request:
   with self.assertRaises(ssl.SSLEOFError):cleanup.cloud_request('DELETE','unused')
   self.assertEqual(request.call_count,1)
  with patch.object(cleanup,'cloud_request_once',side_effect=ssl.SSLCertVerificationError()) as request:
   with self.assertRaises(ssl.SSLCertVerificationError):cleanup.cloud_request('GET','unused')
   self.assertEqual(request.call_count,1)

if __name__=='__main__':unittest.main()
