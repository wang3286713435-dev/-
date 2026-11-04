#!/usr/bin/env python3
"""Private, bounded, descriptor-pinned create-or-verify protocol.

No arbitrary filename, replacement, deletion, SQL, or update/CAS operation.
A failed/partial creation remains in place for an audited caller to reconcile.
"""
import base64
import decimal
import hashlib
import json
import os
from pathlib import PurePosixPath
import re
import signal
import stat
import sys

NAME='\u9879\u76ee\u5c5e\u6027.json'
MAX_DOCUMENT=16*1024
MAX_REQUEST=64*1024
KEYS=frozenset(('protocolVersion','operationId','operation','authority','root','authorityDev','authorityIno',
                'rootDev','rootIno','projectId','contentBase64','contentSha256','timeoutSeconds'))
DOCUMENT_KEYS=frozenset(('documentType','schemaVersion','projectId','projectCode','projectName','projectProgressPercent',
    'budgetAmount','currencyCode','contractClientName','responsiblePerson','plannedStartDate','plannedDeliveryDate','version','updatedAt'))
class Rejected(Exception):
    def __init__(self,reason,may_have_written=False):
        super().__init__(reason);self.reason=reason;self.may_have_written=may_have_written

def require(value,reason='INVALID_OPERATION'):
    if not value:raise Rejected(reason)
def integer(value,minimum=0,maximum=(1<<63)-1):return type(value) is int and minimum<=value<=maximum
def unique_pairs(pairs):
    result={}
    for key,value in pairs:
        require(key not in result,'INVALID_DOCUMENT');result[key]=value
    return result
def reject_constant(value):raise Rejected('INVALID_DOCUMENT')
def strict_json(data):
    try:return json.loads(data.decode('utf-8','strict'),object_pairs_hook=unique_pairs,parse_constant=reject_constant,parse_float=decimal.Decimal)
    except Rejected:raise
    except Exception:raise Rejected('INVALID_DOCUMENT') from None

def document_identity(data,project_id,existing=False):
    require(0<len(data)<=MAX_DOCUMENT,'DOCUMENT_TOO_LARGE')
    value=strict_json(data)
    require(isinstance(value,dict) and set(value)==DOCUMENT_KEYS,'INVALID_DOCUMENT')
    require(value['documentType']=='ZHUOYU_PROJECT_ATTRIBUTES' and type(value['schemaVersion']) is int and value['schemaVersion']==1,'UNSUPPORTED_SCHEMA')
    require(integer(value['projectId'],1) and integer(value['version'],1),'INVALID_DOCUMENT')
    require(value['projectId']==project_id,'EXISTING_CONTENT_CONFLICT' if existing else 'INVALID_DOCUMENT')
    for key in ('projectCode','projectName','updatedAt'):
        require(isinstance(value[key],str) and bool(value[key].strip()),'INVALID_DOCUMENT')
    # The Java codec owns full business validation. This private boundary still
    # rejects nested/secret fields and nonfinite numeric representations.
    for key,item in value.items():
        require(item is None or type(item) in (str,int,decimal.Decimal),'INVALID_DOCUMENT')
        if isinstance(item,decimal.Decimal):require(item.is_finite(),'INVALID_DOCUMENT')
    return value

def parts(value):
    require(isinstance(value,str) and 0<len(value)<=16384 and '\x00' not in value)
    path=PurePosixPath(value)
    require(path.is_absolute() and str(path)==value and '..' not in path.parts and '.' not in path.parts)
    require(len(path.parts)<=129 and all(len(x.encode('utf-8','strict'))<=4096 for x in path.parts))
    return path.parts[1:]
def pair(metadata):return metadata.st_dev,metadata.st_ino

def stable_file(fd):
    meta=os.fstat(fd)
    require(stat.S_ISREG(meta.st_mode) and meta.st_nlink==1,'UNSAFE_EXISTING_FILE')
    require(meta.st_size<=MAX_DOCUMENT,'DOCUMENT_TOO_LARGE')
    return meta

def file_signature(meta):return meta.st_dev,meta.st_ino,meta.st_size,meta.st_mtime_ns,meta.st_ctime_ns,meta.st_nlink

def read_file(fd):
    before=stable_file(fd);os.lseek(fd,0,os.SEEK_SET);data=bytearray()
    while len(data)<=MAX_DOCUMENT:
        block=os.read(fd,min(4096,MAX_DOCUMENT+1-len(data)))
        if not block:break
        data.extend(block)
    require(len(data)<=MAX_DOCUMENT,'DOCUMENT_TOO_LARGE')
    after=stable_file(fd)
    require(file_signature(before)==file_signature(after) and len(data)==after.st_size,'SOURCE_CHANGED')
    return bytes(data),after

def execute(request,after_root_open=None,after_file_create=None,after_write=None):
    descriptors=[];file_fd=None;created=False;opening_metadata=False
    try:
        require(isinstance(request,dict) and set(request)==KEYS and type(request['protocolVersion']) is int and request['protocolVersion']==1)
        require(isinstance(request['operationId'],str) and re.fullmatch('[A-Za-z0-9][A-Za-z0-9._-]{0,95}',request['operationId']))
        require(request['operation'] in ('READ','CREATE_OR_VERIFY') and integer(request['projectId'],1))
        require(integer(request['timeoutSeconds'],1,30))
        require(all(integer(request[k],0,(1<<64)-1) for k in ('authorityDev','authorityIno','rootDev','rootIno')))
        authority_parts=parts(request['authority']);root_parts=parts(request['root'])
        require(len(root_parts)==len(authority_parts)+1 and root_parts[:-1]==authority_parts)
        expected=None
        if request['operation']=='CREATE_OR_VERIFY':
            require(isinstance(request['contentBase64'],str) and len(request['contentBase64'])<=4*((MAX_DOCUMENT+2)//3))
            expected=base64.b64decode(request['contentBase64'],validate=True)
            require(isinstance(request['contentSha256'],str) and hashlib.sha256(expected).hexdigest()==request['contentSha256'],'INVALID_DOCUMENT')
            document_identity(expected,request['projectId'])
        else:require(request['contentBase64'] is None and request['contentSha256'] is None)
        require(os.name=='posix' and hasattr(os,'O_DIRECTORY') and hasattr(os,'O_NOFOLLOW')
                and os.open in os.supports_dir_fd and os.stat in os.supports_dir_fd,'PINNING_UNSUPPORTED')
        flags=os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW|getattr(os,'O_CLOEXEC',0)
        current=os.open('/',flags);descriptors.append(current);bindings=[]
        for name in authority_parts:
            child=os.open(name,flags,dir_fd=current);descriptors.append(child);bindings.append((current,name,child));current=child
        authority=os.fstat(current)
        require(pair(authority)==(request['authorityDev'],request['authorityIno']),'SOURCE_CHANGED')
        root_fd=os.open(root_parts[-1],flags,dir_fd=current);descriptors.append(root_fd);bindings.append((current,root_parts[-1],root_fd))
        root=os.fstat(root_fd)
        require(pair(root)==(request['rootDev'],request['rootIno']),'SOURCE_CHANGED')
        require(root.st_dev==authority.st_dev,'CROSS_STORE')
        def require_bindings():
            for parent,name,fd in bindings:
                named=os.stat(name,dir_fd=parent,follow_symlinks=False);opened=os.fstat(fd)
                require(stat.S_ISDIR(named.st_mode) and pair(named)==pair(opened),'SOURCE_CHANGED')
        if after_root_open:after_root_open()
        require_bindings()
        opening_metadata=True
        read_flags=os.O_RDONLY|os.O_NOFOLLOW|getattr(os,'O_NONBLOCK',0)|getattr(os,'O_CLOEXEC',0)
        if expected is not None:
            try:
                file_fd=os.open(NAME,os.O_RDWR|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW|getattr(os,'O_CLOEXEC',0),0o600,dir_fd=root_fd)
                created=True
            except FileExistsError:file_fd=os.open(NAME,read_flags,dir_fd=root_fd)
        else:file_fd=os.open(NAME,read_flags,dir_fd=root_fd)
        if created:
            if after_file_create:after_file_create(file_fd)
            stable_file(file_fd)
            position=0
            while position<len(expected):
                written=os.write(file_fd,expected[position:]);require(written>0,'IO_FAILURE');position+=written
            os.fsync(file_fd)
            if after_write:after_write()
        opening_metadata=False
        actual,meta=read_file(file_fd)
        if expected is not None:require(actual==expected,'EXISTING_CONTENT_CONFLICT')
        document_identity(actual,request['projectId'],existing=True)
        require_bindings()
        named=os.stat(NAME,dir_fd=root_fd,follow_symlinks=False)
        require(stat.S_ISREG(named.st_mode) and file_signature(meta)==file_signature(named),'SOURCE_CHANGED')
        if expected is not None:
            # A retry of a complete file confirms content and flushes; it never
            # truncates or rewrites an existing file, even after an unknown ACK.
            os.fsync(file_fd);os.fsync(root_fd);require_bindings()
            require(file_signature(meta)==file_signature(os.stat(NAME,dir_fd=root_fd,follow_symlinks=False)),'SOURCE_CHANGED')
        return {'protocolVersion':1,'operationId':request['operationId'],
            'status':'CREATED' if created else 'ALREADY_PRESENT' if expected is not None else 'READ',
            'sha256':hashlib.sha256(actual).hexdigest(),'sizeBytes':len(actual),
            'fileIdentity':str(meta.st_dev)+':'+str(meta.st_ino),'contentBase64':base64.b64encode(actual).decode('ascii')}
    except Rejected as error:
        raise Rejected(error.reason,created or error.may_have_written) from None
    except FileNotFoundError:raise Rejected('METADATA_NOT_FOUND' if opening_metadata and request['operation']=='READ' else 'SOURCE_CHANGED',created) from None
    except OSError as error:
        import errno
        reason='UNSAFE_EXISTING_FILE' if error.errno in (errno.ELOOP,errno.ENOTDIR) else 'IO_FAILURE'
        raise Rejected(reason,created) from None
    except Exception:raise Rejected('INVALID_OPERATION',created) from None
    finally:
        if file_fd is not None:
            try:os.close(file_fd)
            except OSError:pass
        for fd in reversed(descriptors):
            try:os.close(fd)
            except OSError:pass

def main():
    operation_id=None
    try:
        data=sys.stdin.buffer.read(MAX_REQUEST+1);require(len(data)<=MAX_REQUEST)
        request=strict_json(data)
        if isinstance(request,dict) and isinstance(request.get('operationId'),str) and re.fullmatch('[A-Za-z0-9][A-Za-z0-9._-]{0,95}',request['operationId']):operation_id=request['operationId']
        require(isinstance(request,dict) and integer(request.get('timeoutSeconds'),1,30))
        def timed_out(signum,frame):raise Rejected('TIMEOUT')
        signal.signal(signal.SIGALRM,timed_out);signal.alarm(request['timeoutSeconds'])
        response=execute(request);signal.alarm(0);print(json.dumps(response,separators=(',',':')));return 0
    except Rejected as error:
        signal.alarm(0);print(json.dumps({'protocolVersion':1,'operationId':operation_id,'reason':error.reason,'mayHaveWritten':error.may_have_written},separators=(',',':')));return 1
    except Exception:
        signal.alarm(0);print(json.dumps({'protocolVersion':1,'operationId':operation_id,'reason':'IO_FAILURE','mayHaveWritten':True},separators=(',',':')));return 1
if __name__=='__main__':sys.exit(main())
