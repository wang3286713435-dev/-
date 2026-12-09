#!/usr/bin/env python3
"""Serve a built Viewer and explicitly admitted local federation artifacts only.

No IFC sources, repository routes, directory listings, platform sessions or writes.
The caller declares the already checked shared source frame; boxes are never used
to guess alignment. All publication remains LOCAL_PREVIEW_ONLY.
"""
from __future__ import annotations

import argparse
from functools import partial
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import mimetypes
import os
from pathlib import Path
import re
import stat
from urllib.parse import unquote, urlsplit

DIGEST = re.compile(r'[a-f0-9]{64}')
KEY = re.compile(r'[-_A-Za-z0-9]{1,64}')
SHARD = re.compile(r'properties/component-([1-9][0-9]{0,15})\.json')
SLOTS = {'FRAGMENTS_MODEL':'model.frag','COMPONENT_INDEX':'component-index.json','RELATIONS':'relations.json',
         'MODEL_METADATA':'model-metadata.json','QUALITY_REPORT':'quality-report.json','THUMBNAIL_IMAGE':'thumbnail.png',
         'PREVIEW_IMAGE':'preview.png'}
STATIC_SUFFIXES = frozenset({'.html','.js','.mjs','.css','.wasm','.png','.jpg','.jpeg','.svg','.ico','.webp','.avif','.woff','.woff2','.ttf','.otf','.json','.map'})
RESERVED = frozenset({'api','models','auth','sessions','session'})
UNIT_KEYS = frozenset({'evidence','symbol','metersPerUnit','fragmentSha256'})


def require(value, message):
    if not value:
        raise ValueError(message)


def text(value, limit):
    return isinstance(value,str) and bool(value.strip()) and len(value)<=limit and not any(ord(x)<32 or ord(x)==127 for x in value)


def positive(value):
    return type(value) is int and 0<value<=9_007_199_254_740_991


def digest(value):
    return isinstance(value,str) and DIGEST.fullmatch(value) is not None


def json_bytes(value):
    return (json.dumps(value,ensure_ascii=False,allow_nan=False,sort_keys=True,indent=2)+'\n').encode('utf8')


def safe_path(value, *, directory=False, relative_to=None):
    """Reject symlinks in every supplied path component before resolution."""
    path=Path(value)
    if not path.is_absolute():
        path=(relative_to or Path.cwd())/path
    require('..' not in path.parts,'Parent traversal is not an admitted local path')
    current=Path(path.anchor)
    for part in path.parts[1:]:
        current=current/part
        require(not stat.S_ISLNK(current.lstat().st_mode),'Symlink paths are not admitted')
    resolved=path.resolve(strict=True)
    info=resolved.lstat()
    require(stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode),'Expected an existing regular local '+('directory' if directory else 'file'))
    return resolved


def file_snapshot(path, descriptor=None):
    """Hash an admitted regular file without following a final symlink."""
    before=path.lstat()
    require(stat.S_ISREG(before.st_mode) and before.st_nlink==1,'Artifacts must be regular single-link files')
    fd=os.open(path,os.O_RDONLY|getattr(os,'O_NOFOLLOW',0))
    hasher=hashlib.sha256()
    with os.fdopen(fd,'rb') as stream:
        opened=os.fstat(stream.fileno())
        require((opened.st_dev,opened.st_ino)==(before.st_dev,before.st_ino),'Artifact changed while opening')
        for block in iter(lambda:stream.read(1024*1024),b''):
            hasher.update(block)
        after=os.fstat(stream.fileno())
    identity=(after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns)
    require(identity==(before.st_dev,before.st_ino,before.st_size,before.st_mtime_ns),'Artifact changed while hashing')
    checksum=hasher.hexdigest()
    if descriptor is not None:
        require(positive(descriptor.get('sizeBytes')) and digest(descriptor.get('checksum'))
                and after.st_size==descriptor['sizeBytes'] and checksum==descriptor['checksum'],'Artifact byte size/SHA mismatch')
    return {'path':path,'checksum':checksum,'sizeBytes':after.st_size,'identity':identity}


def read_json(path, max_bytes):
    require(path.stat().st_size<=max_bytes,'JSON exceeds its local preview budget')
    return json.loads(path.read_bytes().decode('utf8'))


def geometry_unit(value, fragment_checksum):
    require(isinstance(value,dict) and set(value)==UNIT_KEYS and value.get('evidence')=='CONVERTER_GEOMETRY_FRAME'
            and text(value.get('symbol'),24) and type(value.get('metersPerUnit')) in (int,float)
            and math.isfinite(value['metersPerUnit']) and value['metersPerUnit']>0
            and digest(value.get('fragmentSha256')) and value['fragmentSha256']==fragment_checksum,
            'Geometry unit must explicitly bind the converted fragment SHA')
    return dict(value)


def validate_building_frames(members):
    if not any('sourceFrame' in member for member in members):return
    frames=[]
    for member in members:
        f=member.get('sourceFrame');require(isinstance(f,dict) and f.get('schemaVersion')=='viewer-building-frame/1'
            and f.get('evidence')=='SOURCE_IFC_BUILDING_PLACEMENT' and f.get('axisConvention')=='IFC_Z_UP_TO_VIEWER_Y_UP'
            and all(digest(f.get(k)) for k in ('sourceSha256','fragmentSha256','referenceSourceSha256','auditSha256'))
            and f['sourceSha256']==member['sourceSha256'] and f['fragmentSha256']==member['geometryUnit']['fragmentSha256']
            and member['geometryUnit']['metersPerUnit']==1,'Invalid source-bound building frame')
        for name in ('sourceBuilding','referenceBuilding'):
            b=f.get(name);m=b.get('matrixMeters') if isinstance(b,dict) else None
            require(isinstance(b,dict) and isinstance(b.get('globalId'),str) and re.fullmatch(r'[0-3][0-9A-Za-z_$]{21}',b['globalId'])
                and isinstance(m,list) and len(m)==16 and all(type(n) in (int,float) and math.isfinite(n) for n in m),'Invalid building matrix')
            for i,n in enumerate(m):
                require(abs(n)<=1e6 if i in (3,7,11) else abs(n-(1 if i in (0,5,10,15) else 0))<=1e-10,'Unsupported building rotation or scale')
        frames.append(f)
    reference=next((f for f in frames if f['sourceSha256']==frames[0]['referenceSourceSha256']),None)
    require(reference is not None,'Missing reference building source')
    for f in frames:
        require(f['referenceSourceSha256']==reference['sourceSha256'] and f['referenceBuilding']['globalId']==reference['sourceBuilding']['globalId']
            and all(abs(a-b)<=1e-10 for a,b in zip(f['referenceBuilding']['matrixMeters'],reference['sourceBuilding']['matrixMeters'])),'Inconsistent reference building')


def load_configuration(config_path):
    config_path=safe_path(config_path)
    config=read_json(config_path,1_048_576)
    require(config.get('schemaVersion')=='bim-viewer-federation-server/1' and text(config.get('coordinateSystemKey'),256)
            and isinstance(config.get('members'),list) and 2<=len(config['members'])<=12,'Invalid federation server configuration')
    catalog={'schemaVersion':'bim-viewer-federation-preview/1','publicationState':'LOCAL_PREVIEW_ONLY',
             'coordinateSystemKey':config['coordinateSystemKey'],'members':[]}
    routes={};keys=set();sources=set();frame=None;verified_files=0
    for member in config['members']:
        require(isinstance(member,dict) and isinstance(member.get('key'),str) and KEY.fullmatch(member['key'])
                and member['key'] not in keys and text(member.get('name'),128) and text(member.get('discipline'),64)
                and text(member.get('fileName'),256) and '/' not in member['fileName'] and '\\' not in member['fileName']
                and digest(member.get('expectedSourceSha256')) and member['expectedSourceSha256'] not in sources,
                'Duplicate or invalid federation member identity')
        keys.add(member['key']);sources.add(member['expectedSourceSha256'])
        require(isinstance(member.get('artifactsDirectory'),str),'Missing artifactsDirectory')
        root=safe_path(member['artifactsDirectory'],directory=True,relative_to=config_path.parent)
        manifest_path=root/'manifest.json';manifest_asset=file_snapshot(manifest_path)
        manifest=read_json(manifest_path,16_777_216)
        source=manifest.get('source',{})
        require(source.get('checksum')==member['expectedSourceSha256'] and positive(source.get('sizeBytes'))
                and manifest.get('modelId')=='bimmodel_'+source['checksum'],'Manifest source binding mismatch')
        native=manifest.get('profile')=='MAC_NATIVE_PREVIEW'
        require((native and manifest.get('manifestSchemaVersion')=='bim-lw-local-preview-artifact-set/1'
                 and manifest.get('publicationState')=='LOCAL_PREVIEW_ONLY' and manifest.get('standardCandidateCompliant') is False
                 and manifest.get('localPreview',{}).get('independentGeometryValidation')=='NOT_COMPLETED'
                 and manifest.get('localPreview',{}).get('validationProfile')=='SEMANTIC_REPRESENTATION_COVERAGE')
                or (manifest.get('profile')=='BIM_VIEW' and manifest.get('manifestSchemaVersion')=='bim-lw-artifact-set/1'
                    and manifest.get('publicationState')=='CANDIDATE_UNBOUND'),'Only explicit local native previews or unbound BIM_VIEW candidates are admitted')
        require(manifest.get('readyForBimView') is False,'A local server must not admit a formal READY binding')
        expected={**SLOTS,'LOCAL_PROPERTIES_SUMMARY' if native else 'PROPERTIES':'properties.json'}
        artifacts=manifest.get('artifacts')
        require(isinstance(artifacts,list) and len(artifacts)==len(expected)
                and all(isinstance(x,dict) for x in artifacts)
                and {x.get('slot'):x.get('path') for x in artifacts}==expected,'Unexpected artifact slot inventory')
        prefix='/models/'+member['key']+'/assets/'
        routes[prefix+'manifest.json']=manifest_asset
        fragment_checksum=None
        for artifact in artifacts:
            name=expected[artifact['slot']]
            routes[prefix+name]=file_snapshot(root/name,artifact)
            if artifact['slot']=='FRAGMENTS_MODEL':fragment_checksum=artifact['checksum']
        if native:
            unit=geometry_unit(manifest.get('geometryUnit'),fragment_checksum)
            if 'geometryUnit' in member:
                require(geometry_unit(member['geometryUnit'],fragment_checksum)==unit,'Config must not override the manifest geometry frame')
            layout=manifest['localPreview'].get('properties',{})
            shards=layout.get('shards')
            require(layout.get('layout')=='PER_COMPONENT' and isinstance(shards,list) and 1<=len(shards)<=500_000
                    and layout.get('recordCount')==len(shards),'Invalid local property shard inventory')
            safe_path(root/'properties',directory=True)
            ids=set()
            for shard in shards:
                require(isinstance(shard,dict) and positive(shard.get('localId')) and shard['localId'] not in ids
                        and shard.get('path')=='properties/component-'+str(shard['localId'])+'.json'
                        and text(shard.get('sourceStableId'),4096),'Invalid or duplicate declared property shard')
                ids.add(shard['localId'])
                routes[prefix+shard['path']]=file_snapshot(root/shard['path'],shard)
        else:
            require('geometryUnit' in member,'BIM_VIEW needs explicit converted-geometry unit evidence in config')
            unit=geometry_unit(member['geometryUnit'],fragment_checksum)
        current=(unit['symbol'],unit['metersPerUnit'])
        if frame is None:frame=current
        require(current==frame,'Final geometry frame units must agree; no bounding-box alignment is inferred')
        catalog['members'].append({'key':member['key'],'name':member['name'],'discipline':member['discipline'],'fileName':member['fileName'],
            'resourcePrefix':'/models/'+member['key'],'sourceSha256':source['checksum'],'manifestSha256':manifest_asset['checksum'],'geometryUnit':unit})
        if 'sourceFrame' in member:catalog['members'][-1]['sourceFrame']=member['sourceFrame']
    validate_building_frames(catalog['members'])
    verified_files=len(routes)
    return {'catalog':catalog,'catalogBytes':json_bytes(catalog),'routes':routes,
            'verification':{'profile':'LOCAL_FEDERATION_SERVER','publicationState':'LOCAL_PREVIEW_ONLY','readyForBimView':False,
                'coordinateSystemKey':catalog['coordinateSystemKey'],'memberCount':len(keys),'verifiedArtifactFileCount':verified_files,
                'fixedGeometryFrame':{'symbol':frame[0],'metersPerUnit':frame[1],'alignmentEvidence':'CALLER_DECLARED_SHARED_SOURCE_FRAME'},
                'sourceBindingAndAllArtifactBytesVerified':True,'automaticBoxCenterAlignment':False}}


def static_files(dist):
    dist=safe_path(dist,directory=True)
    require((dist/'index.html').is_file() and not (dist/'package.json').exists() and not (dist/'.git').exists(),
            '--dist must be a built output directory with index.html')
    routes={}
    for path in dist.rglob('*'):
        require(not path.is_symlink(),'Built output must not contain symlinks')
        if not path.is_file():continue
        relative=path.relative_to(dist)
        if any(p.startswith('.') for p in relative.parts) or relative.parts[0].lower() in RESERVED:continue
        if path.suffix.lower() not in STATIC_SUFFIXES:continue
        route='/'+relative.as_posix()
        if route=='/assets/federation.json':continue
        routes[route]=file_snapshot(path)
    require('/index.html' in routes,'Built index.html is not a regular admitted static file')
    routes['/']=routes['/index.html']
    return routes


def route_path(raw):
    path=urlsplit(raw).path
    require(not re.search(r'%(?:2f|5c|2e|00)',path,re.I),'Encoded path delimiters/traversal are denied')
    decoded=unquote(path,encoding='utf8',errors='strict')
    require(decoded.startswith('/') and '\\' not in decoded and '%' not in decoded
            and not any(ord(c)<32 or ord(c)==127 for c in decoded),'Invalid request path')
    if decoded!='/':
        require(all(part and not part.startswith('.') for part in decoded[1:].split('/')),'Directory or dot traversal is denied')
    return decoded


class FederationPreviewHandler(BaseHTTPRequestHandler):
    server_version='LocalFederationPreview'

    def __init__(self,*args,state,**kwargs):
        self.state=state
        super().__init__(*args,**kwargs)

    def end_headers(self):
        self.send_header('Cache-Control','no-cache')
        self.send_header('X-Content-Type-Options','nosniff')
        self.send_header('Referrer-Policy','no-referrer')
        super().end_headers()

    def log_message(self,format,*args):
        try:path=urlsplit(self.path).path
        except ValueError:path=self.path.split('?',1)[0]
        print('%s %s %s'%(self.log_date_time_string(),self.command,path),flush=True)

    def serve_asset(self,head=False):
        try:
            route=route_path(self.path)
            if route=='/assets/federation.json':
                content=self.state['catalogBytes'];mime='application/json; charset=utf-8'
            else:
                asset=self.state['routes'].get(route)
                require(asset is not None,'Not found')
                path=safe_path(asset['path'])
                fd=os.open(path,os.O_RDONLY|getattr(os,'O_NOFOLLOW',0))
                with os.fdopen(fd,'rb') as stream:
                    info=os.fstat(stream.fileno())
                    require((info.st_dev,info.st_ino,info.st_size,info.st_mtime_ns)==asset['identity'],'Admitted file changed')
                    content=stream.read()
                require(len(content)==asset['sizeBytes'] and hashlib.sha256(content).hexdigest()==asset['checksum'],'Admitted bytes changed')
                mime='application/vnd.zhuoyu.bim.fragments' if path.suffix=='.frag' else mimetypes.guess_type(path.name)[0] or 'application/octet-stream'
            self.send_response(200);self.send_header('Content-Type',mime);self.send_header('Content-Length',str(len(content)));self.end_headers()
            if not head:self.wfile.write(content)
        except (ValueError,OSError,UnicodeError,KeyError):
            self.send_error(404,'Not found')

    def do_GET(self):self.serve_asset()
    def do_HEAD(self):self.serve_asset(head=True)
    def deny_write(self):self.send_error(405,'Read-only local preview')
    do_POST=deny_write
    do_PUT=deny_write
    do_DELETE=deny_write
    do_PATCH=deny_write


def create_server(dist,config_path,*,bind='127.0.0.1',port=0):
    state=load_configuration(config_path)
    static=static_files(dist)
    require(not (set(static)&set(state['routes'])),'Static/model route collision')
    state['routes']={**static,**state['routes']}
    handler=partial(FederationPreviewHandler,state=state)
    server=ThreadingHTTPServer((bind,port),handler)
    server.preview_state=state
    return server


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dist',type=Path,required=True)
    parser.add_argument('--config',type=Path,required=True)
    parser.add_argument('--bind',default='127.0.0.1')
    parser.add_argument('--port',type=int,default=15455)
    options=parser.parse_args()
    try:server=create_server(options.dist,options.config,bind=options.bind,port=options.port)
    except (ValueError,OSError,KeyError,TypeError) as error:parser.error(str(error))
    with server:
        print(json.dumps({**server.preview_state['verification'],'listening':{'bind':server.server_address[0],'port':server.server_address[1]}},ensure_ascii=False,sort_keys=True),flush=True)
        try:server.serve_forever()
        except KeyboardInterrupt:pass


if __name__=='__main__':main()
