#!/usr/bin/env python3
"""Immutable private COS cache for admitted Viewer startup artifacts.

Requires the official cos-python-sdk-v5 only for --upload. No bucket ACL/CORS
changes, source conversion, arbitrary URL proxying or automatic object deletion.
"""
from pathlib import Path
import argparse,gzip,hashlib,importlib.util,json,logging,os,re,stat,time
from urllib.parse import parse_qs,urlsplit
FILES=('manifest.json','model.frag','component-index.json','relations.json','model-metadata.json','properties.json')
HOSTS=frozenset({'cos-datahub-1410265976.cos.ap-guangzhou.myqcloud.com','zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com'})
def cache_host(auth):
 host=auth['bucket']+'.cos.'+auth['region']+'.myqcloud.com'
 if host not in HOSTS:raise ValueError('Cache bucket does not match an admitted host')
 return host
def sha(data):return hashlib.sha256(data).hexdigest()
def encode_object(data):
 encoded=gzip.compress(data,compresslevel=4,mtime=0) if len(data)>=512 else data
 return {'body':encoded,'contentEncoding':'gzip' if len(data)>=512 else None,'sourceSha256':sha(data),'storedSha256':sha(encoded)}
def signature_lifetime(deadline,now):
 value=deadline-now
 if type(deadline) is not int or type(now) is not int or value<=0:raise ValueError('Cache authorization has expired')
 return value
def object_key(prefix,key,name):
 if not re.fullmatch(r'[-_A-Za-z0-9]{1,128}',prefix) or not re.fullmatch(r'[-_A-Za-z0-9]{1,64}',key) or name not in FILES:raise ValueError('Invalid cache identity')
 return 'viewer-preview/'+prefix+'/models/'+key+'/assets/'+name
def owner_json(path):
 path=Path(path);s=path.lstat()
 if not stat.S_ISREG(s.st_mode) or s.st_mode&0o077 or s.st_uid!=os.getuid() or s.st_nlink!=1:raise ValueError('Configuration must be owner-only, regular and chmod 600')
 return json.loads(path.read_text())
def credentials(path):
 path=Path(path);s=path.lstat()
 if not stat.S_ISREG(s.st_mode) or s.st_mode&0o077 or s.st_uid!=os.getuid():raise ValueError('COS credential file must be owner-only and chmod 600')
 values={}
 for line in path.read_text().splitlines():
  if '=' in line and not line.lstrip().startswith('#'):
   key,value=line.split('=',1);values[key.strip()]=value.strip()
 prefix='delivery.file-delivery.cos.'
 return {key:values[prefix+name] for key,name in [('region','region'),('bucket','bucket'),('secret_id','secret-id'),('secret_key','secret-key')]}
def plan_cache(path):
 spec=importlib.util.spec_from_file_location('origin',Path(__file__).with_name('serve-federation-preview.py'));origin=importlib.util.module_from_spec(spec);spec.loader.exec_module(origin)
 config_path=origin.safe_path(path);config=origin.read_json(config_path,1048576)
 # Admission verifies every original model artifact before any cloud operation.
 state=origin.load_configuration(config_path)
 records=[];identity=[]
 for member in config['members']:
  key=member['key'];directory=origin.safe_path(member['artifactsDirectory'],directory=True,relative_to=config_path.parent)
  for name in FILES:
   route='/models/'+key+'/assets/'+name;entry=state['routes'][route]
   records.append({'modelKey':key,'name':name,'path':str(entry['path']),'route':route,'sourceSha256':entry['checksum'],'sizeBytes':entry['sizeBytes']})
  identity.append([key,sha((directory/'manifest.json').read_bytes())])
 prefix='v035-'+sha(json.dumps(identity,separators=(',',':')).encode())[:32]
 for row in records:row['objectKey']=object_key(prefix,row['modelKey'],row['name'])
 return {'schemaVersion':'viewer-private-cos-cache-plan/1','prefix':prefix,'objects':records,'publicationState':'PRIVATE_CACHE_ONLY','modelCount':len(config['members'])}
def upload_cache(plan,client,bucket,deadline):
 host=cache_host({'bucket':bucket,'region':'ap-guangzhou'})
 redirects={};receipt=[]
 for row in plan['objects']:
  raw=Path(row['path']).read_bytes()
  if len(raw)!=row['sizeBytes'] or sha(raw)!=row['sourceSha256']:raise ValueError('Admitted artifact changed before upload')
  encoded=encode_object(raw);key=row['objectKey'];exists=False
  try:client.head_object(Bucket=bucket,Key=key);exists=True
  except Exception as error:
   if not hasattr(error,'get_status_code') or error.get_status_code()!=404:raise
  if not exists:
   options={'ContentType':'application/json' if row['name'].endswith('.json') else 'application/vnd.zhuoyu.bim.fragments','CacheControl':'private, max-age=86400','Metadata':{'x-cos-meta-source-sha256':row['sourceSha256'],'x-cos-meta-stored-sha256':encoded['storedSha256']}}
   if encoded['contentEncoding']:options['ContentEncoding']=encoded['contentEncoding']
   client.put_object(Bucket=bucket,Key=key,Body=encoded['body'],EnableMD5=True,**options)
  response=client.get_object(Bucket=bucket,Key=key);stored=response['Body'].get_raw_stream().read()
  # requests uses an undecoded raw stream here. Stored and decoded hashes both
  # bind the object; an existing mismatched object is never overwritten.
  if sha(stored)!=encoded['storedSha256'] or sha(gzip.decompress(stored) if encoded['contentEncoding'] else stored)!=row['sourceSha256']:raise ValueError('COS cache readback integrity mismatch')
  now=int(time.time());url=client.get_presigned_url(Bucket=bucket,Key=key,Method='GET',Expired=signature_lifetime(deadline,now))
  end=int(parse_qs(urlsplit(url).query)['q-sign-time'][0].split(';')[1])
  if end>deadline:raise ValueError('Signed cache deadline exceeds share deadline')
  redirects[row['route']]=url
  receipt.append({k:row[k] for k in ['route','objectKey','sourceSha256','sizeBytes']}|{'storedSha256':encoded['storedSha256'],'wireBytes':len(stored),'reused':exists})
  print(json.dumps({'cachedRoute':row['route'],'reused':exists,'wireBytes':len(stored)}),flush=True)
 return {'schemaVersion':'temporary-viewer-cos-redirects/1','host':host,'expiresAtUnix':deadline,'routes':redirects},receipt
def main():
 parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--artifact-config',required=True,type=Path);parser.add_argument('--credential-config',type=Path);parser.add_argument('--share-config',type=Path);parser.add_argument('--output-dir',required=True,type=Path);parser.add_argument('--upload',action='store_true');args=parser.parse_args()
 if args.output_dir.exists():parser.error('Use a new private output directory')
 args.output_dir.mkdir(mode=0o700,parents=True);plan=plan_cache(args.artifact_config)
 (args.output_dir/'plan.json').write_text(json.dumps(plan,indent=2)+'\n')
 if not args.upload:print(json.dumps({'result':'PREPARED','objects':len(plan['objects']),'prefix':plan['prefix']}));return
 logging.disable(logging.CRITICAL)
 from qcloud_cos import CosConfig,CosS3Client
 try:
  auth=credentials(args.credential_config);share=owner_json(args.share_config);deadline=share['expiresAtUnix'];signature_lifetime(deadline,int(time.time()))
  cache_host(auth)
  client=CosS3Client(CosConfig(Region=auth['region'],SecretId=auth['secret_id'],SecretKey=auth['secret_key'],Scheme='https',Timeout=45))
  mapping,receipt=upload_cache(plan,client,auth['bucket'],deadline)
  secret=args.output_dir/'redirects.json';secret.write_text(json.dumps(mapping));secret.chmod(0o600)
  (args.output_dir/'receipt.json').write_text(json.dumps({'result':'PASS','prefix':plan['prefix'],'expiresAtUnix':deadline,'objects':receipt,'credentialsIncluded':False},indent=2)+'\n')
  print(json.dumps({'result':'PASS','verifiedObjects':len(receipt),'redirectConfig':str(secret)}))
 except Exception as error:
  result={'result':'FAIL','errorType':type(error).__name__}
  if hasattr(error,'get_error_code'):result['errorCode']=error.get_error_code();result['statusCode']=error.get_status_code()
  (args.output_dir/'failure.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result));raise SystemExit(1)
if __name__=='__main__':main()
