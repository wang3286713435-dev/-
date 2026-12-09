#!/usr/bin/env python3
"""Build an offline, source-free Linux bundle for the read-only federation Viewer.

The archive contains no credentials and starts no services. Model manifest bytes
remain unchanged; their existing descriptors bind every admitted property shard.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import tarfile

HERE=Path(__file__).resolve().parent
SERVICE_NAMES=('serve-federation-preview.py','serve-temporary-share.py')
PRIVATE_CONFIG_NAMES=frozenset({'gateway.json','share.json','runtime.json'})


def import_script(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
    return module


origin=import_script('bundle_federation_origin',HERE/SERVICE_NAMES[0])
gateway=import_script('bundle_temporary_gateway',HERE/SERVICE_NAMES[1])


def encoded(value):
    return (json.dumps(value,ensure_ascii=False,sort_keys=True,indent=2,allow_nan=False)+'\n').encode('utf8')


def archive_name(name):
    path=PurePosixPath(name)
    if not name.startswith('release/') or path.is_absolute() or any(part in ('','..','.') for part in name.split('/')):
        raise ValueError('Invalid archive member path')
    return name


RUNBOOK='''# Read-only Viewer Linux bundle

This is an isolated temporary preview, not a formal platform release. All model
publication states remain LOCAL_PREVIEW_ONLY / not readyForBimView. Rendering runs
in the visiting browser. The server only delivers already converted model files.

## Prerequisites and placement

- Linux, Python >=3.9 using only the standard library; no pip/Node build needed.
- TLS reverse proxy (for example an existing isolated Nginx site), with an HTTPS
  hostname or another HTTPS ingress. Secure __Host cookies require HTTPS.
- Check the intended directory, disk space, user and free ports first. Do not
  replace existing business sites/services or bind production ports by assumption.
- Extract this archive into a NEW empty deployment directory. Keep release/scripts/
  dev/mobile-ifc-preview/ intact: the gateway's outside-repository check depends on
  that layout. Store private configuration beside release/, never inside it.
- Only regular admitted files are packaged. No source IFC, repository, private
  key, gateway token, node_modules or platform database is included.

## Verify before serving

The transfer archive SHA-256 is emitted by the builder separately; compare it after
upload. BUNDLE-RECEIPT.json records static/service/config SHA-256 and each model's
unchanged manifest SHA-256. Each manifest binds its complete artifact and property
shard inventory. Starting the origin revalidates all declared bytes before listen:

    python3 release/scripts/dev/mobile-ifc-preview/serve-federation-preview.py \\
      --dist release/viewer --config release/federation.json \\
      --bind 127.0.0.1 --port 15455

That command must report sourceBindingAndAllArtifactBytesVerified=true. Do not
remove property shards merely to reduce upload count: all declared shards are
required by the origin validator and arbitrary component detail requests.

## Create a fresh private share configuration

Use a dedicated service account. Under that account, create private/ with mode700
beside release/, then create private/gateway.json with mode600 BEFORE writing its
content. Its exact JSON schema is {"token":"<32-256 URL-safe random characters>",
"expiresAtUnix":<integer Unix deadline>}. Generate a new secrets.token_urlsafe(32)
token and an explicit deadline; this package intentionally supplies neither.
Do not put credentials in shell history, service argv, request logs or this file.

    python3 release/scripts/dev/mobile-ifc-preview/serve-temporary-share.py \\
      --config private/gateway.json --port 15457

Run both commands under a service manager such as systemd, with a dedicated user,
an explicit working directory and restart policy; independent of an SSH session.
The gateway's fixed origin is 127.0.0.1:15455. The gateway itself binds loopback.
Only the HTTPS ingress is public. Check that 15455/15457 are unused first.

## HTTPS ingress contract

    Browser HTTPS -> isolated reverse-proxy site -> 127.0.0.1:15457 gateway
                 -> 127.0.0.1:15455 verified read-only origin

Proxy the complete same-origin Viewer route namespace through the gateway. Do not
add a public alias for release/viewer or release/models, which would bypass expiry
and Cookie checks. Preserve Set-Cookie, no-store, Content-Encoding and Vary, disable
shared caching of these protected responses, and omit query arguments from access
logs. Do not log the secret-bearing first entrance URL or Cookie/Authorization.
The entry /?share=<token>&v=<viewer-version> returns303 and clears the share query.
After expiry every allowed request returns410; an unauthenticated request returns
403. Unknown paths return404 and write methods405. The gateway injects the existing
same-origin Cookie transport adapter into HTML; Viewer/model bytes stay unchanged.

This package retains the gateway's bounded streaming dynamic gzip. It does not
enable gzip_static or directly expose a CDN/object bucket. Future compressed/CDN
delivery must preserve decoded byte hashes, existing units and same-origin access
control; introducing a public bucket would bypass the current temporary share.

## Acceptance and rollback

Use a fresh browser session to confirm HTTPS entrance, all professional models,
tree selection and full component details on desktop and mobile. Check that root,
catalog, Worker, geometry and property routes reject a client without the Cookie,
and that API/repository/raw IFC paths remain unavailable. Check the deadline and
write-method denial. A successful process start does not replace model acceptance.

To revoke, stop the dedicated gateway/HTTPS site; stop the dedicated origin if no
other preview needs it. Preserve any existing business service. Replace a release
only after verification; retain the previous directory for a reversible rollback.
'''


class HashingReader:
    def __init__(self,stream):
        self.stream=stream;self.hasher=hashlib.sha256();self.length=0

    def read(self,size=-1):
        data=self.stream.read(size);self.hasher.update(data);self.length+=len(data)
        return data


def tar_bytes(archive,name,content,mode=0o644):
    info=tarfile.TarInfo(archive_name(name));info.size=len(content);info.mode=mode;info.mtime=0
    archive.addfile(info,io.BytesIO(content))


def tar_verified_file(archive,name,snapshot):
    path=origin.safe_path(snapshot['path'])
    fd=os.open(path,os.O_RDONLY|getattr(os,'O_NOFOLLOW',0))
    with os.fdopen(fd,'rb') as stream:
        before=os.fstat(stream.fileno())
        identity=(before.st_dev,before.st_ino,before.st_size,before.st_mtime_ns)
        origin.require(stat.S_ISREG(before.st_mode) and before.st_nlink==1 and identity==snapshot['identity'],'Admitted file changed before packing')
        info=tarfile.TarInfo(archive_name(name));info.size=snapshot['sizeBytes'];info.mode=0o644;info.mtime=0
        reader=HashingReader(stream);archive.addfile(info,reader)
        extra=stream.read(1);after=os.fstat(stream.fileno())
        origin.require(not extra and reader.length==snapshot['sizeBytes'] and reader.hasher.hexdigest()==snapshot['checksum']
            and (after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns)==identity,'Admitted bytes changed while packing')


def file_receipt(name,snapshot):
    return {'path':archive_name(name),'sizeBytes':snapshot['sizeBytes'],'sha256':snapshot['checksum']}


def plan_bundle(dist,config_path,viewer_version):
    origin.require(isinstance(viewer_version,str) and re.fullmatch(r'[0-9A-Za-z][0-9A-Za-z._+-]{0,95}',viewer_version),'An explicit safe Viewer version is required')
    config_path=origin.safe_path(config_path)
    config=origin.read_json(config_path,1_048_576)
    state=origin.load_configuration(config_path)
    static=origin.static_files(dist)
    sources=[];seen=set();files=[]
    for route,snapshot in sorted(static.items()):
        if route=='/' or gateway.allowed_route(route) is None:continue
        origin.require(Path(route).name.lower() not in PRIVATE_CONFIG_NAMES,'Private share configuration must not enter a bundle')
        name='release/viewer'+route
        origin.require(name not in seen,'Archive route collision');seen.add(name)
        sources.append((name,snapshot));files.append(file_receipt(name,snapshot))
    origin.require('release/viewer/index.html' in seen,'Missing admitted Viewer entry')
    rewritten={'schemaVersion':config['schemaVersion'],'coordinateSystemKey':config['coordinateSystemKey'],'members':[]}
    models=[]
    for member in config['members']:
        key=member['key'];prefix='/models/'+key+'/assets/'
        approved={k:member[k] for k in ('key','name','discipline','fileName','expectedSourceSha256')}
        if 'geometryUnit' in member:approved['geometryUnit']=member['geometryUnit']
        if 'sourceFrame' in member:approved['sourceFrame']=member['sourceFrame']
        approved['artifactsDirectory']='models/'+key+'/artifacts'
        rewritten['members'].append(approved)
        count=size=0;manifest=None
        for route,snapshot in sorted(state['routes'].items()):
            if not route.startswith(prefix):continue
            name='release/models/'+key+'/artifacts/'+route[len(prefix):]
            origin.require(name not in seen and gateway.allowed_route(route) is not None,'Unsupported admitted model route')
            seen.add(name);sources.append((name,snapshot));count+=1;size+=snapshot['sizeBytes']
            if route==prefix+'manifest.json':manifest=file_receipt(name,snapshot)
        origin.require(manifest is not None,'Missing fixed model manifest')
        models.append({'key':key,'sourceSha256':member['expectedSourceSha256'],'manifest':manifest,'artifactFileCount':count,'totalBytes':size,
            'transitiveShaInventory':'Unchanged manifest.artifacts and manifest.localPreview.properties.shards descriptors'})
    for service in SERVICE_NAMES:
        name='release/scripts/dev/mobile-ifc-preview/'+service;snapshot=origin.file_snapshot(HERE/service)
        sources.append((name,snapshot));files.append(file_receipt(name,snapshot))
    config_bytes=encoded(rewritten)
    files.append({'path':'release/federation.json','sizeBytes':len(config_bytes),'sha256':hashlib.sha256(config_bytes).hexdigest()})
    runbook_bytes=RUNBOOK.encode('utf8')
    files.append({'path':'release/RUNBOOK.md','sizeBytes':len(runbook_bytes),'sha256':hashlib.sha256(runbook_bytes).hexdigest()})
    receipt={'schemaVersion':'viewer-readonly-server-bundle/1','viewerVersion':viewer_version,'publicationState':'LOCAL_PREVIEW_ONLY',
        'readyForBimView':False,'sourceBindingAndAllArtifactBytesVerified':True,'coordinateSystemKey':config['coordinateSystemKey'],
        'modelArtifactFileCount':state['verification']['verifiedArtifactFileCount'],'modelCount':len(models),
        'files':files,'models':models,'credentialsIncluded':False,'sourceIfcIncluded':False,
        'runtime':{'minimumPython':'3.9','pythonPackages':[],'publicIngress':'HTTPS reverse proxy to loopback gateway','gatewayPort':15457,'originPort':15455}}
    return sources,config_bytes,runbook_bytes,receipt


def build_bundle(dist,config_path,output,*,viewer_version,prepare_only=False):
    output=Path(output).absolute()
    origin.safe_path(output.parent,directory=True)
    if os.path.lexists(output):raise FileExistsError('The output path already exists; refusing to replace it')
    sources,config_bytes,runbook_bytes,receipt=plan_bundle(dist,config_path,viewer_version)
    receipt_bytes=encoded(receipt)
    summary={'schemaVersion':'viewer-readonly-bundle-result/1','viewerVersion':viewer_version,
        'modelCount':receipt['modelCount'],'modelArtifactFileCount':receipt['modelArtifactFileCount'],
        'archiveFileCount':len(sources)+3,'uncompressedFileBytes':sum(s['sizeBytes'] for _,s in sources)+len(config_bytes)+len(runbook_bytes)+len(receipt_bytes),
        'preparedOnly':bool(prepare_only),'credentialsIncluded':False,'sourceIfcIncluded':False}
    if prepare_only:return summary
    fd=os.open(output,os.O_WRONLY|os.O_CREAT|os.O_EXCL|getattr(os,'O_NOFOLLOW',0),0o600)
    try:
        with os.fdopen(fd,'wb') as destination:
            with gzip.GzipFile(filename='',mode='wb',fileobj=destination,compresslevel=6,mtime=0) as compressed:
                with tarfile.open(mode='w|',fileobj=compressed,format=tarfile.PAX_FORMAT) as archive:
                    for name,snapshot in sources:tar_verified_file(archive,name,snapshot)
                    tar_bytes(archive,'release/federation.json',config_bytes)
                    tar_bytes(archive,'release/RUNBOOK.md',runbook_bytes)
                    tar_bytes(archive,'release/BUNDLE-RECEIPT.json',receipt_bytes)
            destination.flush();os.fsync(destination.fileno())
        archive_snapshot=origin.file_snapshot(output)
        summary.update(archiveSizeBytes=archive_snapshot['sizeBytes'],archiveSha256=archive_snapshot['checksum'])
        return summary
    except BaseException:
        try:output.unlink()
        except FileNotFoundError:pass
        raise


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dist',required=True,type=Path)
    parser.add_argument('--config',required=True,type=Path)
    parser.add_argument('--output',required=True,type=Path)
    parser.add_argument('--viewer-version',required=True)
    parser.add_argument('--prepare-only',action='store_true')
    args=parser.parse_args()
    try:result=build_bundle(args.dist,args.config,args.output,viewer_version=args.viewer_version,prepare_only=args.prepare_only)
    except (ValueError,OSError,KeyError,TypeError):parser.error('Cannot build the verified, source-free bundle; check inputs, hashes, paths and the new output location')
    print(json.dumps(result,sort_keys=True))


if __name__=='__main__':main()
