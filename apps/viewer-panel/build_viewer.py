"""Assemble the pinned shared 0.4.0 renderer and standalone share host, offline."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent
BUILD = 'viewer-0.4.0-a970f786a7007ddf'
ARCHIVE_SHA = '85814db55ed1ad462981cbb0f5536c4bbc6cdbccf36cf159d03102b87c7777c6'
RECEIPT_SHA = '8ed9ee930ef51f98b31e1448f67c6a43c1e1e4a8a424aa7f0adf78c73faa55f6'
REVIEW_MODULES = ('viewer-review-bridge-auth', 'viewer-review-store', 'viewer-review-contract',
                  'viewer-review-profile', 'viewer-viewpoint-state', 'viewer-colors')


def build():
    archive = ROOT / 'vendor' / (BUILD + '.zip')
    if hashlib.sha256(archive.read_bytes()).hexdigest() != ARCHIVE_SHA:
        raise ValueError('Viewer 归档校验失败')
    target = ROOT / 'viewer-dist'
    with zipfile.ZipFile(archive) as z, tempfile.TemporaryDirectory(dir=ROOT) as tmp:
        stage = Path(tmp)
        raw = z.read('static-digests.json')
        if hashlib.sha256(raw).hexdigest() != RECEIPT_SHA:
            raise ValueError('Viewer 发布回执校验失败')
        receipt = json.loads(raw)
        for row in receipt['assets']:
            payload = z.read('dist/'+row['path'])
            if len(payload) != row['sizeBytes'] or hashlib.sha256(payload).hexdigest() != row['sha256']:
                raise ValueError('Viewer 静态资源与发布回执不符')
            path = stage / row['path']
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(payload)
        (stage / 'review').mkdir()
        for name in REVIEW_MODULES:
            (stage / 'review' / (name+'.mjs')).write_bytes(z.read('source/src/'+name+'.mjs'))
        shutil.copyfile(ROOT/'viewer'/'panel-viewer.mjs', stage/'panel-viewer.mjs')
        page = (ROOT/'viewer'/'index.html').read_text().replace('VIEWER_STYLESHEET', receipt['entry']['stylesheet'])
        (stage/'index.html').write_text(page)
        target.mkdir(exist_ok=True)
        # Publish the entry last so a running instance sees complete JS/CSS.
        for entry in sorted(stage.rglob('*'), key=lambda p: (p.name == 'index.html', str(p))):
            if entry.is_file():
                dest = target / entry.relative_to(stage)
                dest.parent.mkdir(parents=True,exist_ok=True)
                os.replace(entry,dest)
    return target


if __name__ == '__main__':
    print(build())
