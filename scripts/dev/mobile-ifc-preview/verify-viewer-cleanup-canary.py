#!/usr/bin/env python3
"""Verify live cleanup on one newly created tiny disposable probe, never a model.

Requires --run. Checks private bucket versioning before creating the probe.
Keeps an exact private registration if deletion fails, so a retry stays scoped.
"""
from pathlib import Path
import argparse,hashlib,importlib.util,json,logging,secrets,time

def module(name,filename):
 spec=importlib.util.spec_from_file_location(name,Path(__file__).with_name(filename));m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
cleanup=module('cleanup','cleanup-viewer-cos-cache.py');cache=module('cache','cache-viewer-to-cos.py')

def main():
 parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--credential-config',required=True,type=Path);parser.add_argument('--output-dir',required=True,type=Path);parser.add_argument('--run',action='store_true');args=parser.parse_args()
 logging.disable(logging.CRITICAL)
 if not args.run:parser.error('--run is required for the disposable live probe')
 try:
  cleanup.require(not args.output_dir.exists(),'OUTPUT_ALREADY_EXISTS');args.output_dir.mkdir(mode=0o700)
  from qcloud_cos import CosConfig,CosS3Client
  auth=cache.credentials(args.credential_config);cleanup.require(auth['bucket']==cleanup.BUCKET and auth['region']=='ap-guangzhou','CREDENTIAL_SCOPE_INVALID')
  client=CosS3Client(CosConfig(Region=auth['region'],SecretId=auth['secret_id'],SecretKey=auth['secret_key'],Scheme='https',Timeout=15))
  now=int(time.time());until=now+86400
  def signed(method,key,params=None):
   url=client.get_presigned_url(Bucket=cleanup.BUCKET,Key=key or '/',Method=method,Expired=until-int(time.time())-60,Params=params or {},SignHost=True)
   return cleanup.validate_authority(url,key,now,until)
  version=signed('GET',None,{'versioning':''});cleanup.unversioned_response(cleanup.cloud_request('GET',version))
  cid='cleanup-proof-'+secrets.token_hex(12);key='viewer-preview/'+cid+'/models/PROBE/assets/manifest.json';body=b'{"purpose":"disposable-viewer-expiry-cleanup-proof"}\n'
  row={'objectKey':key,'wireBytes':len(body),'etag':hashlib.md5(body).hexdigest(),'storedSha256':hashlib.sha256(body).hexdigest(),'headUrl':signed('HEAD',key),'deleteUrl':signed('DELETE',key)}
  payload={'cacheId':cid,'objects':[row],'references':[{'shareId':hashlib.sha256(cid.encode()).hexdigest(),'expiresAtUnix':now+600}],
   'delegation':{'validUntilUnix':until,'versioningUrl':version}}
  registry={'schemaVersion':cleanup.SCHEMA,'bucket':cleanup.BUCKET,'caches':[payload]};cleanup.validate_registry(registry)
  # Save ownership and retry authorities before creating anything remotely.
  cleanup.private_write(args.output_dir/'probe-registry.json',registry)
  client.put_object(Bucket=cleanup.BUCKET,Key=key,Body=body,EnableMD5=True,ContentType='application/json',Metadata={'x-cos-meta-stored-sha256':row['storedSha256']})
  cleanup.require(cleanup.head_state(cleanup.cloud_request('HEAD',row['headUrl']),row)=='PRESENT','PROBE_UPLOAD_NOT_VERIFIED')
  def forbidden(method,url):raise AssertionError('Active probe must not make cloud calls')
  active,_=cleanup.execute_cleanup(registry,int(time.time()),forbidden);cleanup.require(active['protectedObjectCount']==1,'ACTIVE_PROBE_NOT_PROTECTED')
  # Only the synthetic probe reference is expired; this never edits real shares.
  payload['references'][0]['expiresAtUnix']=now-1;cleanup.private_write(args.output_dir/'probe-registry.json',registry)
  deleted,state=cleanup.execute_cleanup(registry,int(time.time()),cleanup.cloud_request)
  cleanup.private_write(args.output_dir/'probe-state.json',state);cleanup.private_write(args.output_dir/'probe-delete-audit.json',deleted)
  cleanup.require(deleted['deletedObjectCount']==1 and deleted['failedCacheCount']==0,'LIVE_PROBE_DELETE_FAILED')
  cleanup.require(cleanup.cloud_request('HEAD',row['headUrl'])['status']==404,'LIVE_PROBE_STILL_PRESENT')
  result={'result':'PASS','activeReferenceProtected':True,'expiredProbeDeleted':True,'postDeleteHeadStatus':404,'createdBytes':len(body),'productionModelObjectsDeleted':0,'probeCacheId':cid,'checkedAtUnix':int(time.time())}
  cleanup.private_write(args.output_dir/'receipt.json',result);print(json.dumps(result));return 0
 except Exception as error:
  code=str(error);result={'result':'FAIL','reasonCode':code if cleanup.re.fullmatch('[A-Z0-9_]+',code) else type(error).__name__}
  if args.output_dir.is_dir():cleanup.private_write(args.output_dir/'failure.json',result)
  print(json.dumps(result));return 1
if __name__=='__main__':raise SystemExit(main())
