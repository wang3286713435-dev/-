#!/usr/bin/env python3
"""Prepare owner-only finite cleanup authorities from an admitted upload receipt.

Does not delete or publish anything. Register the result on the server under its
shared cleanup lock BEFORE issuing any new share that references this cache.
"""
from pathlib import Path
import argparse,hashlib,importlib.util,json,logging,time

def module(name,filename):
 spec=importlib.util.spec_from_file_location(name,Path(__file__).with_name(filename));value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value);return value
cache=module('cache_upload','cache-viewer-to-cos.py')
cleanup=module('cache_cleanup','cleanup-viewer-cos-cache.py')

def prepare(plan,receipt,share,client,now):
 cleanup.require(receipt.get('result')=='PASS' and plan['prefix']==receipt['prefix'],'UPLOAD_RECEIPT_INVALID')
 cleanup.require(cleanup.integer(share.get('expiresAtUnix')) and isinstance(share.get('token'),str) and len(share['token'])>=32,'SHARE_CONFIG_INVALID')
 cleanup.require(share['expiresAtUnix']>now,'SHARE_ALREADY_EXPIRED')
 expected={row['objectKey']:row for row in plan['objects']};verified={row['objectKey']:row for row in receipt['objects']}
 cleanup.require(expected.keys()==verified.keys() and len(expected)==len(plan['objects'])==len(receipt['objects']),'UPLOAD_RECEIPT_INVALID')
 until=share['expiresAtUnix']+7*86400
 def authority(method,key,params=None):
  # Leave one minute for SDK timestamp rounding; never exceed the declared end.
  url=client.get_presigned_url(Bucket=cleanup.BUCKET,Key=key or '/',Method=method,Expired=until-int(time.time())-60,Params=params or {},SignHost=True)
  cleanup.validate_authority(url,key,now,until);return url
 rows=[]
 for key,source in expected.items():
  admitted=verified[key];raw=Path(source['path']).read_bytes()
  cleanup.require(len(raw)==source['sizeBytes'] and cache.sha(raw)==source['sourceSha256']==admitted['sourceSha256'],'SOURCE_RECEIPT_MISMATCH')
  encoded=cache.encode_object(raw);body=encoded['body']
  cleanup.require(len(body)==admitted['wireBytes'] and encoded['storedSha256']==admitted['storedSha256'],'STORED_RECEIPT_MISMATCH')
  row={'objectKey':key,'wireBytes':len(body),'etag':hashlib.md5(body).hexdigest(),'storedSha256':encoded['storedSha256']}
  row.update(headUrl=authority('HEAD',key),deleteUrl=authority('DELETE',key));rows.append(row)
 result={'cacheId':plan['prefix'],'objects':rows,'references':[{'shareId':hashlib.sha256(share['token'].encode()).hexdigest(),'expiresAtUnix':share['expiresAtUnix']}],
  'delegation':{'validUntilUnix':until,'versioningUrl':authority('GET',None,{'versioning':''})}}
 cleanup.validate_registry({'schemaVersion':cleanup.SCHEMA,'bucket':cleanup.BUCKET,'caches':[result]})
 # Read-only live verification; registration repeats these HEADs inside its lock.
 cleanup.unversioned_response(cleanup.cloud_request('GET',result['delegation']['versioningUrl']))
 for row in rows:cleanup.require(cleanup.head_state(cleanup.cloud_request('HEAD',row['headUrl']),row)=='PRESENT','CACHE_NOT_PRESENT_FOR_REGISTRATION')
 return result

def main():
 parser=argparse.ArgumentParser(description=__doc__)
 for name in ['plan','receipt','share-config','credential-config','output']:parser.add_argument('--'+name,required=True,type=Path)
 args=parser.parse_args();logging.disable(logging.CRITICAL)
 try:
  cleanup.require(not args.output.exists(),'OUTPUT_ALREADY_EXISTS')
  from qcloud_cos import CosConfig,CosS3Client
  auth=cache.credentials(args.credential_config);cleanup.require(auth['bucket']==cleanup.BUCKET and auth['region']=='ap-guangzhou','CREDENTIAL_SCOPE_INVALID')
  client=CosS3Client(CosConfig(Region=auth['region'],SecretId=auth['secret_id'],SecretKey=auth['secret_key'],Scheme='https',Timeout=30))
  payload=prepare(json.loads(args.plan.read_text()),json.loads(args.receipt.read_text()),cache.owner_json(args.share_config),client,int(time.time()))
  cleanup.private_write(args.output,payload)
  print(json.dumps({'result':'PREPARED','cacheId':payload['cacheId'],'objectCount':len(payload['objects']),'expiresAtUnix':payload['references'][0]['expiresAtUnix'],'longLivedSecretIncluded':False,'deletionsExecuted':0}))
 except Exception as error:
  code=str(error);print(json.dumps({'result':'FAIL','reasonCode':code if cleanup.re.fullmatch('[A-Z0-9_]+',code) else type(error).__name__}));return 1
 return 0
if __name__=='__main__':raise SystemExit(main())
