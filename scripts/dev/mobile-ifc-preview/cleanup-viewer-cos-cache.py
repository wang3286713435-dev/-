#!/usr/bin/env python3
"""Expiry cleanup for explicitly registered private Viewer cache objects only.

The server uses finite, operation-bound URLs, not a long-lived COS SecretKey.
Default CLI mode is a dry run. No model source or unregistered key is deleted.
"""
from __future__ import annotations
import hashlib,json,re,os,stat,tempfile,fcntl
from pathlib import Path
from contextlib import contextmanager

BUCKET='zhuoyu-viewer-preview-1410265976'
HOST=BUCKET+'.cos.ap-guangzhou.myqcloud.com'
SCHEMA='viewer-cache-cleanup-registry/1'
FILES=r'(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|properties\.json|properties/component-[1-9][0-9]{0,15}\.json)'
KEY=re.compile(r'viewer-preview/([-_A-Za-z0-9]{1,128})/models/[-_A-Za-z0-9]{1,64}/assets/'+FILES)
DIGEST=re.compile(r'[a-f0-9]{64}')

def require(ok,code):
 if not ok:raise ValueError(code)
def integer(value):return type(value) is int and 0<value<=9_007_199_254_740_991

def private_read(path):
 fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW)
 try:
  info=os.fstat(fd)
  require(stat.S_ISREG(info.st_mode) and info.st_uid==os.geteuid() and info.st_nlink==1 and info.st_mode&0o777==0o600 and info.st_size<=8*1024*1024,'PRIVATE_FILE_INVALID')
  with os.fdopen(fd,'r',encoding='utf-8',closefd=False) as stream:return json.load(stream)
 finally:os.close(fd)

def private_write(path,value):
 path=Path(path);require(path.parent.is_dir() and not path.is_symlink(),'PRIVATE_PATH_INVALID')
 fd,name=tempfile.mkstemp(prefix='.'+path.name+'.',dir=path.parent)
 try:
  os.fchmod(fd,0o600)
  with os.fdopen(fd,'w',encoding='utf-8') as stream:
   json.dump(value,stream,ensure_ascii=False,sort_keys=True,indent=2);stream.write('\n');stream.flush();os.fsync(stream.fileno())
  os.replace(name,path)
  parent=os.open(path.parent,os.O_RDONLY)
  try:os.fsync(parent)
  finally:os.close(parent)
 finally:
  if os.path.exists(name):os.unlink(name)

@contextmanager
def registry_lock(path):
 fd=os.open(str(path)+'.lock',os.O_CREAT|os.O_RDWR|os.O_NOFOLLOW,0o600)
 try:
  info=os.fstat(fd);require(stat.S_ISREG(info.st_mode) and info.st_uid==os.geteuid() and info.st_nlink==1 and info.st_mode&0o777==0o600,'LOCK_FILE_INVALID')
  fcntl.flock(fd,fcntl.LOCK_EX);yield
 finally:os.close(fd)

def object_identity(cache):
 return sorted(({k:row[k] for k in ('objectKey','wireBytes','etag','storedSha256')} for row in cache['objects']),key=lambda row:row['objectKey'])

def register_cache(path,cache,now=None,transport=None):
 path=Path(path);cache=json.loads(json.dumps(cache))
 validate_registry({'schemaVersion':SCHEMA,'bucket':BUCKET,'caches':[cache]})
 with registry_lock(path):
  registry=private_read(path) if path.exists() else {'schemaVersion':SCHEMA,'bucket':BUCKET,'caches':[]}
  validate_registry(registry)
  if transport is not None:
   until=cache.get('delegation',{}).get('validUntilUnix');require(integer(until),'CLEANUP_DELEGATION_MISSING_OR_EXPIRED')
   require(until>max(ref['expiresAtUnix'] for ref in cache['references'])+300,'DELEGATION_RETRY_WINDOW_REQUIRED')
   # Check again *inside* the deletion lock. An upload/HEAD before acquiring the
   # lock alone would permit deletion between verification and publication.
   for row in cache['objects']:
    validate_authority(row.get('deleteUrl'),row['objectKey'],now,until)
    require(head_state(transport('HEAD',validate_authority(row.get('headUrl'),row['objectKey'],now,until)),row)=='PRESENT','CACHE_NOT_PRESENT_FOR_REGISTRATION')
   unversioned_response(transport('GET',validate_authority(cache['delegation'].get('versioningUrl'),None,now,until)))
  previous=next((c for c in registry['caches'] if c['cacheId']==cache['cacheId']),None)
  if previous is not None:
   require(object_identity(previous)==object_identity(cache),'CACHE_CONTENT_COLLISION')
   refs={ref['shareId']:ref for ref in previous['references']}
   for ref in cache['references']:
    if ref['shareId'] not in refs or ref['expiresAtUnix']>refs[ref['shareId']]['expiresAtUnix']:refs[ref['shareId']]=ref
   previous['references']=list(refs.values())
   if cache.get('delegation',{}).get('validUntilUnix',0)>previous.get('delegation',{}).get('validUntilUnix',0):
    previous['delegation']=cache['delegation'];previous['objects']=cache['objects']
  else:registry['caches'].append(cache)
  validate_registry(registry);private_write(path,registry)
 return registry

def validate_registry(registry):
 require(isinstance(registry,dict) and registry.get('schemaVersion')==SCHEMA and registry.get('bucket')==BUCKET,'REGISTRY_SCOPE_INVALID')
 caches=registry.get('caches');require(isinstance(caches,list) and len(caches)<=128,'CACHE_COUNT_INVALID');seen=set();keys=set();total=0
 for cache in caches:
  cid=cache.get('cacheId');require(isinstance(cid,str) and re.fullmatch(r'[-_A-Za-z0-9]{1,128}',cid) and cid not in seen,'CACHE_ID_INVALID');seen.add(cid)
  objects=cache.get('objects');refs=cache.get('references');require(isinstance(objects,list) and 0<len(objects)<=4096 and isinstance(refs,list) and 0<len(refs)<=128,'CACHE_CONTENT_INVALID')
  total+=len(objects);require(total<=4096,'REGISTRY_OBJECT_BUDGET_EXCEEDED');refs_seen=set()
  for ref in refs:
   sid=ref.get('shareId');require(isinstance(sid,str) and DIGEST.fullmatch(sid) and sid not in refs_seen and integer(ref.get('expiresAtUnix')),'SHARE_REFERENCE_INVALID');refs_seen.add(sid)
  for row in objects:
   key=row.get('objectKey');match=KEY.fullmatch(key) if isinstance(key,str) else None
   require(match is not None and match.group(1)==cid and key not in keys,'OBJECT_SCOPE_INVALID');keys.add(key)
   require(integer(row.get('wireBytes')) and isinstance(row.get('etag'),str) and re.fullmatch(r'[a-f0-9]{32}',row['etag']) and isinstance(row.get('storedSha256'),str) and DIGEST.fullmatch(row['storedSha256']),'OBJECT_IDENTITY_INVALID')
 return registry

def expiry_plan(registry,now):
 validate_registry(registry);require(type(now) is int and now>0,'CLOCK_INVALID')
 eligible=[];protected=[]
 for cache in registry['caches']:
  (eligible if all(ref['expiresAtUnix']<=now for ref in cache['references']) else protected).append(cache)
 return {'eligibleCaches':[c['cacheId'] for c in eligible],'protectedCaches':[c['cacheId'] for c in protected],
  'eligibleObjectCount':sum(len(c['objects']) for c in eligible),'protectedObjectCount':sum(len(c['objects']) for c in protected)}

SIGNATURE_FIELDS=frozenset({'q-sign-algorithm','q-ak','q-sign-time','q-key-time','q-header-list','q-url-param-list','q-signature'})
def validate_authority(url,key,now,valid_until):
 from urllib.parse import urlsplit,parse_qsl
 require(isinstance(url,str) and len(url)<=4096 and not re.search(r'[\x00-\x20\x7f]',url),'AUTHORITY_INVALID')
 u=urlsplit(url);require(u.scheme=='https' and u.hostname==HOST and u.port in (None,443) and not u.username and not u.password and not u.fragment,'AUTHORITY_HOST_INVALID')
 require(u.path==('/'+key if key is not None else '/') and '%' not in u.path,'AUTHORITY_KEY_INVALID')
 pairs=parse_qsl(u.query,keep_blank_values=True,max_num_fields=12);params=dict(pairs)
 require(len(params)==len(pairs) and set(params)==SIGNATURE_FIELDS|({'versioning'} if key is None else set()),'AUTHORITY_QUERY_INVALID')
 require(params['q-sign-algorithm']=='sha1' and params['q-header-list']=='host' and params['q-url-param-list']==('versioning' if key is None else '')
  and re.fullmatch(r'[A-Za-z0-9]{8,256}',params['q-ak']) and re.fullmatch(r'[a-f0-9]{40}',params['q-signature']),'AUTHORITY_SIGNATURE_INVALID')
 require(key is not None or params['versioning']=='','AUTHORITY_OPERATION_INVALID')
 try:
  start,end=[int(x) for x in params['q-sign-time'].split(';')];key_start,key_end=[int(x) for x in params['q-key-time'].split(';')]
 except (ValueError,TypeError):raise ValueError('AUTHORITY_TIME_INVALID') from None
 require(integer(start) and integer(end) and key_start<=start<=now<end<=key_end and end<=valid_until,'AUTHORITY_EXPIRED_OR_UNBOUNDED')
 return url

def cache_fingerprint(cache):
 content={'cacheId':cache['cacheId'],'objects':[{k:row[k] for k in ('objectKey','wireBytes','etag','storedSha256')} for row in cache['objects']],
  'references':sorted(cache['references'],key=lambda ref:ref['shareId'])}
 return hashlib.sha256(json.dumps(content,sort_keys=True,separators=(',',':')).encode()).hexdigest()

def unversioned_response(response):
 import xml.etree.ElementTree as ET
 require(response['status']==200,'VERSIONING_READ_FAILED')
 body=response.get('body',b'');require(isinstance(body,bytes) and len(body)<=65536 and b'<!DOCTYPE' not in body.upper() and b'<!ENTITY' not in body.upper(),'VERSIONING_RESPONSE_INVALID')
 try:root=ET.fromstring(body)
 except ET.ParseError:raise ValueError('VERSIONING_RESPONSE_INVALID') from None
 require(root.tag.rsplit('}',1)[-1]=='VersioningConfiguration','VERSIONING_RESPONSE_INVALID')
 status=root.find('./{*}Status');require(status is None or not (status.text or '').strip(),'VERSIONED_BUCKET_REQUIRES_EXPLICIT_VERSION_PLAN')

def head_state(response,row):
 headers={str(k).lower():str(v) for k,v in response.get('headers',{}).items()}
 require(headers.get('x-cos-delete-marker','false').lower()!='true' and headers.get('x-cos-version-id') in (None,'null'),'UNREGISTERED_OBJECT_VERSION')
 if response['status']==404:return 'ABSENT'
 require(response['status']==200,'OBJECT_HEAD_FAILED')
 require(headers.get('content-length','').isdecimal() and int(headers['content-length'])==row['wireBytes']
  and headers.get('etag','').strip('"')==row['etag'],'OBJECT_IDENTITY_MISMATCH')
 return 'PRESENT'

def execute_cleanup(registry,now,transport,state=None):
 plan=expiry_plan(registry,now);state=json.loads(json.dumps(state or {'schemaVersion':'viewer-cache-cleanup-state/1','completed':{}}))
 require(state.get('schemaVersion')=='viewer-cache-cleanup-state/1' and isinstance(state.get('completed'),dict),'CLEANUP_STATE_INVALID')
 report={**plan,'checkedAtUnix':now,'deletedObjectCount':0,'alreadyAbsentCount':0,'failedCacheCount':0,'caches':[]}
 for cache in registry['caches']:
  cid=cache['cacheId'];record={'cacheId':cid,'objects':[]};report['caches'].append(record)
  if cid in plan['protectedCaches']:record['status']='PROTECTED';continue
  fingerprint=cache_fingerprint(cache)
  if fingerprint in state['completed']:record['status']='ALREADY_COMPLETED';continue
  try:
   delegation=cache.get('delegation',{});until=delegation.get('validUntilUnix');require(integer(until) and until>now,'CLEANUP_DELEGATION_MISSING_OR_EXPIRED')
   # Prevalidate every authority before any cloud operation. No redirects or
   # arbitrary hosts/keys may be introduced by a private registration payload.
   version_url=validate_authority(delegation.get('versioningUrl'),None,now,until)
   for row in cache['objects']:
    validate_authority(row.get('headUrl'),row['objectKey'],now,until);validate_authority(row.get('deleteUrl'),row['objectKey'],now,until)
   unversioned_response(transport('GET',version_url))
   # Validate the complete cache before deleting its first object.
   checked=[(row,head_state(transport('HEAD',row['headUrl']),row)) for row in cache['objects']]
   failed=False
   for row,presence in checked:
    item={'objectKey':row['objectKey']};record['objects'].append(item)
    if presence=='ABSENT':item['status']='ALREADY_ABSENT';report['alreadyAbsentCount']+=1;continue
    try:
     deleted=transport('DELETE',row['deleteUrl']);require(deleted['status'] in (200,204,404),'OBJECT_DELETE_FAILED')
     require(head_state(transport('HEAD',row['headUrl']),row)=='ABSENT','OBJECT_DELETE_NOT_CONFIRMED')
     item['status']='DELETED';report['deletedObjectCount']+=1
    except Exception as error:
     failed=True;code=str(error);item.update(status='FAILED',reasonCode=code if re.fullmatch('[A-Z0-9_]+',code) else type(error).__name__)
   record['status']='PARTIAL_FAILED' if failed else 'COMPLETED'
   if failed:report['failedCacheCount']+=1
   else:state['completed'][fingerprint]={'cacheId':cid,'confirmedAtUnix':now}
  except Exception as error:
   code=str(error);record.update(status='BLOCKED',reasonCode=code if re.fullmatch('[A-Z0-9_]+',code) else type(error).__name__);report['failedCacheCount']+=1
 return report,state

def cloud_request_once(method,url):
 """Use fixed-host HTTPS directly; never follow redirects or environment proxies."""
 import http.client,ssl
 from urllib.parse import urlsplit
 u=urlsplit(url);require(method in ('GET','HEAD','DELETE') and u.scheme=='https' and u.hostname==HOST,'HTTP_SCOPE_INVALID')
 connection=http.client.HTTPSConnection(HOST,timeout=15,context=ssl.create_default_context())
 try:
  connection.request(method,u.path+'?'+u.query,headers={'User-Agent':'ZhuoyuViewerCacheCleanup/1'})
  response=connection.getresponse();body=response.read(65537) if method=='GET' else b''
  require(len(body)<=65536,'HTTP_RESPONSE_TOO_LARGE')
  return {'status':response.status,'headers':dict(response.getheaders()),'body':body}
 finally:connection.close()

def cloud_request(method,url):
 import ssl,http.client
 # Transient read failures can be retried safely. DELETE transport errors are
 # ambiguous: the next scheduled run must HEAD first instead of blindly retrying.
 attempts=3 if method in ('GET','HEAD') else 1
 for attempt in range(attempts):
  try:return cloud_request_once(method,url)
  except ssl.SSLCertVerificationError:raise
  except (OSError,http.client.HTTPException):
   if attempt+1==attempts:raise

def run_job(registry_path,state_path,audit_path,apply,now,transport=cloud_request):
 # Publisher registration and expiry deletion share this lock. Registration must
 # complete before publishing a new link; no active reference can be lost.
 with registry_lock(registry_path):
  registry=private_read(registry_path)
  if apply:
   state=private_read(state_path) if Path(state_path).exists() else None
   report,state=execute_cleanup(registry,now,transport,state)
   private_write(state_path,state)
  else:report={**expiry_plan(registry,now),'checkedAtUnix':now,'deletedObjectCount':0,'failedCacheCount':0}
  report['mode']='APPLY' if apply else 'DRY_RUN';private_write(audit_path,report)
 return report

def main():
 import argparse,time
 parser=argparse.ArgumentParser(description=__doc__)
 parser.add_argument('--registry',required=True,type=Path);parser.add_argument('--state',required=True,type=Path);parser.add_argument('--audit',required=True,type=Path)
 parser.add_argument('--apply',action='store_true');parser.add_argument('--register',type=Path,help='Private cache registration payload; merges references under the same lock.')
 args=parser.parse_args()
 try:
  require(not(args.apply and args.register),'CLI_MODE_CONFLICT')
  for path in (args.registry,args.state,args.audit):
   info=path.parent.stat();require(info.st_uid==os.geteuid() and info.st_mode&0o777==0o700,'PRIVATE_DIRECTORY_REQUIRED')
  if args.register:
   register_cache(args.registry,private_read(args.register),int(time.time()),cloud_request);print(json.dumps({'status':'REGISTERED'}));return 0
  report=run_job(args.registry,args.state,args.audit,args.apply,int(time.time()))
  # Sanitized per-object results are retained in the service journal as well as
  # the latest private audit. Signed authorities never enter this report.
  print(json.dumps(report))
  return 1 if report['failedCacheCount'] else 0
 except Exception as error:
  code=str(error);print(json.dumps({'status':'FAILED','reasonCode':code if re.fullmatch('[A-Z0-9_]+',code) else type(error).__name__}));return 1

if __name__=='__main__':raise SystemExit(main())
