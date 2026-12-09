"""Private direct-to-COS delivery for independent Viewer models."""
from __future__ import annotations

import gzip
import hashlib
import json
import os
import re
import stat
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from urllib.parse import parse_qs, urlsplit


CORE_FILES = {
    'model.frag', 'component-index.json', 'relations.json', 'properties.json',
    'model-metadata.json', 'quality-report.json', 'preview.png', 'thumbnail.png',
}
SHARD = re.compile(r'properties/component-[1-9][0-9]{0,15}\.json')
MODEL_ID = re.compile(r'[a-f0-9]{32}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}')
INVENTORY = '_inventory.json'


def artifact_name(name):
    return isinstance(name, str) and (name == 'manifest.json' or name in CORE_FILES or bool(SHARD.fullmatch(name)))


def model_prefix(model_id):
    if not isinstance(model_id, str) or not MODEL_ID.fullmatch(model_id):
        raise ValueError('模型标识无效')
    return 'viewer-preview/panel/' + model_id + '/'


class CosStorage:
    def __init__(self, client, bucket, region):
        self.client = client
        self.bucket = bucket
        self.region = region

    @classmethod
    def from_env(cls):
        values = {}
        config = os.environ.get('VIEWER_COS_CREDENTIALS_FILE')
        if config:
            path = Path(config).expanduser()
            info = path.lstat()
            if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077 or info.st_uid != os.getuid():
                raise ValueError('COS 配置必须是当前用户独占读取的普通文件')
            for line in path.read_text().splitlines():
                k, sep, v = line.partition('=')
                if sep:
                    values[k.strip()] = v.strip()
        prefix = 'delivery.file-delivery.cos.'
        bucket = os.environ.get('VIEWER_COS_BUCKET') or values.get(prefix+'bucket')
        region = os.environ.get('VIEWER_COS_REGION') or values.get(prefix+'region')
        secret_id = os.environ.get('TENCENTCLOUD_SECRET_ID') or values.get(prefix+'secret-id')
        secret_key = os.environ.get('TENCENTCLOUD_SECRET_KEY') or values.get(prefix+'secret-key')
        if not all((bucket, region, secret_id, secret_key)):
            raise ValueError('请配置面板的私有 COS 存储桶、地域和服务凭据')
        if not re.fullmatch(r'[a-z0-9-]+-[0-9]+',bucket) or not re.fullmatch(r'[a-z0-9-]+',region):
            raise ValueError('COS 存储桶或地域无效')
        from qcloud_cos import CosConfig, CosS3Client
        auth = CosConfig(Region=region, SecretId=secret_id, SecretKey=secret_key,
                         Token=os.environ.get('TENCENTCLOUD_SESSION_TOKEN'), Scheme='https', Timeout=60)
        return cls(CosS3Client(auth), bucket, region)

    def _inventory(self, prefix):
        try:
            result = self.client.get_object(Bucket=self.bucket, Key=prefix+INVENTORY)
        except Exception as exc:
            if getattr(exc,'get_status_code',lambda: None)() == 404:
                return []
            raise
        with closing(result['Body'].get_raw_stream()) as body:
            names = json.load(body)
        if not isinstance(names,list) or not names or not all(artifact_name(name) for name in names):
            raise ValueError('模型清理清单无效')
        return names

    def _unversioned(self):
        # Deleting a versioned key would leave charged historical bytes in COS.
        if self.client.get_bucket_versioning(Bucket=self.bucket).get('Status'):
            raise ValueError('独立预览需要使用未启用版本控制的私有 COS 缓存桶')

    def upload_package(self, model_id: str, directory: Path) -> list[str]:
        prefix = model_prefix(model_id)
        directory = Path(directory).resolve(strict=True)
        manifest_file = directory / 'manifest.json'
        if manifest_file.is_symlink():
            raise ValueError('产物清单路径无效')
        manifest_bytes = manifest_file.read_bytes()
        manifest = json.loads(manifest_bytes)
        rows = manifest['artifacts']
        shards = manifest.get('localPreview',{}).get('properties',{}).get('shards',[])
        names = [row['path'] for row in rows + shards]
        if ({row['path'] for row in rows} != CORE_FILES
                or len(set(names)) != len(names)
                or any(not SHARD.fullmatch(row['path']) for row in shards)):
            raise ValueError('轻量化结果文件集不符合 Viewer 清单')
        entries = rows + shards + [{'path':'manifest.json','sizeBytes':len(manifest_bytes),
                                   'checksum':hashlib.sha256(manifest_bytes).hexdigest()}]
        names = sorted(row['path'] for row in entries)
        self._unversioned()
        old = self._inventory(prefix)
        if old and old != names:
            raise ValueError('当前模型已有不同的缓存清单，请先清理旧任务')
        # Write the deletion inventory FIRST. An interrupted upload can then be
        # cleaned up without listing other objects or retaining any local files.
        self.client.put_object(Bucket=self.bucket, Key=prefix+INVENTORY, Body=json.dumps(names).encode(),
                               EnableMD5=True, ContentType='application/json')

        def upload(row):
            name = row['path']
            path = directory / name
            if path.resolve(strict=True) != path or path.stat().st_size != row['sizeBytes']:
                raise ValueError('轻量化文件与转换清单不符')
            compress = row['sizeBytes'] >= 512 and not name.endswith('.png')
            mime = ('application/vnd.zhuoyu.bim.fragments' if name == 'model.frag' else
                    'image/png' if name.endswith('.png') else 'application/json')
            options = {'ContentEncoding':'gzip'} if compress else {}
            digest = hashlib.sha256()
            # Spill large compressed artifacts to ephemeral disk. No full-model
            # in-memory copy is required, and the temporary stream closes on error.
            with path.open('rb') as source, tempfile.SpooledTemporaryFile(max_size=1<<20) as stored:
                compressed = gzip.GzipFile(fileobj=stored, mode='wb', compresslevel=4, mtime=0) if compress else None
                try:
                    for block in iter(lambda:source.read(1<<20), b''):
                        digest.update(block)
                        (compressed or stored).write(block)
                finally:
                    if compressed is not None:
                        compressed.close()
                if digest.hexdigest() != row['checksum']:
                    raise ValueError('轻量化文件校验和不一致')
                stored.seek(0)
                self.client.put_object(Bucket=self.bucket, Key=prefix+name, Body=stored, EnableMD5=True,
                                       ContentType=mime, CacheControl='private, no-store',
                                       Metadata={'x-cos-meta-source-sha256':digest.hexdigest()}, **options)

        with ThreadPoolExecutor(max_workers=6) as pool:
            for start in range(0, len(entries), 128):
                list(pool.map(upload, entries[start:start + 128]))
        return names

    def signed_get(self, model_id: str, name: str, expires_at_unix: int, *, method='GET') -> str:
        prefix = model_prefix(model_id)
        if method not in ('GET', 'HEAD') or not artifact_name(name):
            raise ValueError('不支持的 Viewer 资源读取请求')
        ttl = min(600, int(expires_at_unix) - int(time.time()))
        if ttl <= 0:
            raise ValueError('模型授权已到期')
        url = self.client.get_presigned_url(Bucket=self.bucket, Key=prefix+name, Method=method, Expired=ttl)
        parsed = urlsplit(url)
        host = f'{self.bucket}.cos.{self.region}.myqcloud.com'
        signed_until = int(parse_qs(parsed.query)['q-sign-time'][0].split(';')[-1])
        if parsed.scheme != 'https' or parsed.netloc != host or parsed.path != '/'+prefix+name or signed_until > expires_at_unix:
            raise ValueError('COS 签名超出模型授权范围')
        return url

    def delete_package(self, model_id: str):
        prefix = model_prefix(model_id)
        names = self._inventory(prefix)
        if not names:
            return
        self._unversioned()
        # Individual DeleteObject retains compatibility with the existing scoped
        # CAM grant. Keep the inventory until every deletion has succeeded.
        def delete(name):
            self.client.delete_object(Bucket=self.bucket, Key=prefix+name)
        with ThreadPoolExecutor(max_workers=6) as pool:
            for start in range(0, len(names), 128):
                list(pool.map(delete, names[start:start + 128]))
        delete(INVENTORY)
