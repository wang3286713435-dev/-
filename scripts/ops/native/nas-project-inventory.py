#!/usr/bin/env python3
"""One bounded, read-only directory page through pinned POSIX descriptors.

This private protocol accepts only a server-verified admission. The Java boundary
has already checked the F1 root digests and binds their file keys to dev/inode.
No path, credential, or metadata is printed on failure.
"""
import hashlib
import heapq
import json
import os
from pathlib import PurePosixPath
import signal
import stat
import sys

MAX_REQUEST_BYTES = 1024 * 1024
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
MAX_DEPTH = 128
MAX_PAGE = 500
MAX_CHILDREN = 1000000
REQUEST_KEYS = frozenset(('version', 'authority', 'root', 'authorityIdentity', 'rootIdentity',
                         'authorityDev', 'authorityIno', 'rootDev', 'rootIno', 'relativeDirectory',
                         'ancestors', 'afterName', 'limit', 'maxChildren', 'timeoutSeconds'))


class ReadRejected(Exception):
    def __init__(self, reason):
        self.reason = reason
        super().__init__(reason)


def require(condition, reason='INVALID_PAGE'):
    if not condition:
        raise ReadRejected(reason)


def integer(value, minimum, maximum):
    return type(value) is int and minimum <= value <= maximum


def digest_value(value):
    return isinstance(value, str) and len(value) == 64 and all(c in '0123456789abcdef' for c in value)


def valid_name(value):
    if not isinstance(value, str) or not value or value in ('.', '..') or '/' in value or '\x00' in value:
        return False
    try:
        return len(value.encode('utf-8', 'strict')) <= 4096
    except UnicodeError:
        return False


def path_parts(value, absolute):
    require(isinstance(value, str) and len(value) <= 16384 and '\x00' not in value)
    path = PurePosixPath(value)
    require(path.is_absolute() == absolute)
    if not absolute and value == '':
        return ()
    require(str(path) == value and '..' not in path.parts and '.' not in path.parts)
    parts = path.parts[1:] if absolute else path.parts
    require(all(valid_name(part) for part in parts) and len(parts) <= MAX_DEPTH)
    return parts


def sort_key(name):
    # Matches Java String.compareTo, including supplementary Unicode characters.
    return name.encode('utf-16-be', 'strict')


def node_identity(root_identity, metadata):
    value = 'nas-intake-node-v1\0%s\0%d\0%d' % (root_identity, metadata.st_dev, metadata.st_ino)
    return hashlib.sha256(value.encode('utf-8')).hexdigest()


def timestamp(metadata):
    seconds, nanos = divmod(metadata.st_mtime_ns, 1000000000)
    return dict(epochSecond=seconds, nano=nanos)


def stamp(root_identity, metadata):
    return dict(identity=node_identity(root_identity, metadata), modifiedAt=timestamp(metadata))


def metadata_signature(metadata):
    return (metadata.st_dev, metadata.st_ino, metadata.st_mode, metadata.st_mtime_ns, metadata.st_ctime_ns)


def kind(metadata):
    if stat.S_ISREG(metadata.st_mode):
        return 'FILE'
    if stat.S_ISDIR(metadata.st_mode):
        return 'DIRECTORY'
    if stat.S_ISLNK(metadata.st_mode):
        return 'SYMBOLIC_LINK'
    return 'SPECIAL'


class Retained:
    def __init__(self, node):
        self.node = node
        self.key = sort_key(node['name'])

    def __lt__(self, other):
        return self.key > other.key  # A bounded max-heap, retaining the smallest page.


def read_page(request, after_open=None, after_scan=None):
    require(isinstance(request, dict) and set(request) == REQUEST_KEYS and request['version'] == 1)
    require(digest_value(request['authorityIdentity']) and digest_value(request['rootIdentity']))
    require(all(integer(request[key], 0, (1 << 64) - 1)
                for key in ('authorityDev', 'authorityIno', 'rootDev', 'rootIno')))
    require(integer(request['limit'], 1, MAX_PAGE) and integer(request['maxChildren'], 1, MAX_CHILDREN))
    require(integer(request['timeoutSeconds'], 1, 60))
    require(request['afterName'] is None or valid_name(request['afterName']))
    authority_parts = path_parts(request['authority'], True)
    root_parts = path_parts(request['root'], True)
    relative_parts = path_parts(request['relativeDirectory'], False)
    require(len(root_parts) > len(authority_parts) and root_parts[:len(authority_parts)] == authority_parts)
    root_relative = root_parts[len(authority_parts):]
    require(isinstance(request['ancestors'], list) and len(request['ancestors']) <= MAX_DEPTH)
    ancestor_stamps = {}
    for ancestor in request['ancestors']:
        require(isinstance(ancestor, dict) and set(ancestor) == {'relativeDirectory', 'stamp'})
        parts = path_parts(ancestor['relativeDirectory'], False)
        require(len(parts) <= len(relative_parts) and relative_parts[:len(parts)] == parts)
        require(ancestor['relativeDirectory'] not in ancestor_stamps)
        value = ancestor['stamp']
        require(isinstance(value, dict) and set(value) == {'identity', 'modifiedAt'} and digest_value(value['identity']))
        require(isinstance(value['modifiedAt'], dict) and set(value['modifiedAt']) == {'epochSecond', 'nano'})
        require(integer(value['modifiedAt']['epochSecond'], -(1 << 62), 1 << 62)
                and integer(value['modifiedAt']['nano'], 0, 999999999))
        ancestor_stamps[ancestor['relativeDirectory']] = value
    require(os.name == 'posix' and hasattr(os, 'O_DIRECTORY') and hasattr(os, 'O_NOFOLLOW')
            and os.open in os.supports_dir_fd and os.scandir in os.supports_fd
            and os.stat in os.supports_follow_symlinks, 'PINNING_UNSUPPORTED')
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | getattr(os, 'O_CLOEXEC', 0)
    descriptors = []
    bindings = []
    observed = []
    try:
        current = os.open('/', flags)
        descriptors.append(current)
        for name in authority_parts:
            child = os.open(name, flags, dir_fd=current)
            descriptors.append(child)
            bindings.append((current, name, child))
            current = child
        authority_fd = current
        authority_stat = os.fstat(current)
        require((authority_stat.st_dev, authority_stat.st_ino) ==
                (request['authorityDev'], request['authorityIno']), 'SOURCE_CHANGED')
        observed.append((current, authority_stat, 'SOURCE_CHANGED'))
        for name in root_relative:
            child = os.open(name, flags, dir_fd=current)
            descriptors.append(child)
            bindings.append((current, name, child))
            current = child
            meta = os.fstat(current)
            require(meta.st_dev == authority_stat.st_dev, 'CROSS_STORE')
            observed.append((current, meta, 'SOURCE_CHANGED'))
        root_stat = os.fstat(current)
        require((root_stat.st_dev, root_stat.st_ino) == (request['rootDev'], request['rootIno']), 'SOURCE_CHANGED')
        root_fd = current
        if '' in ancestor_stamps:
            require(stamp(request['rootIdentity'], root_stat) == ancestor_stamps[''], 'DIRECTORY_CHANGED')
        traversed = []
        for name in relative_parts:
            child = os.open(name, flags, dir_fd=current)
            descriptors.append(child)
            bindings.append((current, name, child))
            current = child
            meta = os.fstat(current)
            require(meta.st_dev == root_stat.st_dev, 'CROSS_STORE')
            traversed.append(name)
            relative = '/'.join(traversed)
            if relative in ancestor_stamps:
                require(stamp(request['rootIdentity'], meta) == ancestor_stamps[relative], 'DIRECTORY_CHANGED')
            observed.append((current, meta, 'DIRECTORY_CHANGED'))
        before = os.fstat(current)
        if after_open is not None:
            after_open()
        retained = []
        count, eligible, summed = 0, 0, 0
        after_key = sort_key(request['afterName']) if request['afterName'] is not None else None
        with os.scandir(current) as iterator:
            for entry in iterator:
                count += 1
                require(count <= request['maxChildren'], 'DIRECTORY_LIMIT')
                require(valid_name(entry.name))
                meta = os.stat(entry.name, dir_fd=current, follow_symlinks=False)
                node_kind = kind(meta)
                node = dict(name=entry.name, kind=node_kind,
                            sizeBytes=meta.st_size if node_kind == 'FILE' else 0,
                            modifiedAt=timestamp(meta),
                            identity=node_identity(request['rootIdentity'], meta) if node_kind in ('FILE', 'DIRECTORY') else None,
                            sameStore=meta.st_dev == root_stat.st_dev)
                require(integer(node['sizeBytes'], 0, (1 << 63) - 1), 'COUNTER_OVERFLOW')
                evidence = [entry.name, node_kind, meta.st_dev, meta.st_ino, meta.st_mode,
                            meta.st_size, meta.st_mtime_ns, meta.st_ctime_ns]
                item_digest = hashlib.sha256(json.dumps(evidence, ensure_ascii=True, separators=(',', ':')).encode('ascii')).digest()
                summed = (summed + int.from_bytes(item_digest, 'big')) % (1 << 256)
                key = sort_key(entry.name)
                if after_key is not None and key <= after_key:
                    continue
                eligible += 1
                item = Retained(node)
                if len(retained) < request['limit']:
                    heapq.heappush(retained, item)
                elif key < retained[0].key:
                    heapq.heapreplace(retained, item)
        if after_scan is not None:
            after_scan()
        require(metadata_signature(os.fstat(current)) == metadata_signature(before), 'DIRECTORY_CHANGED')
        # Retained descriptors cannot be redirected. Bindings additionally reject a rename
        # or replacement during the operation instead of silently scanning a detached tree.
        for parent, name, child in bindings:
            linked, pinned = os.stat(name, dir_fd=parent, follow_symlinks=False), os.fstat(child)
            require(stat.S_ISDIR(linked.st_mode) and (linked.st_dev, linked.st_ino) ==
                    (pinned.st_dev, pinned.st_ino), 'SOURCE_CHANGED')
        for descriptor, original, reason in observed:
            require(metadata_signature(os.fstat(descriptor)) == metadata_signature(original), reason)
        require((os.fstat(authority_fd).st_dev, os.fstat(authority_fd).st_ino) ==
                (request['authorityDev'], request['authorityIno']), 'SOURCE_CHANGED')
        require((os.fstat(root_fd).st_dev, os.fstat(root_fd).st_ino) ==
                (request['rootDev'], request['rootIno']), 'SOURCE_CHANGED')
        listing = hashlib.sha256(('nas-inventory-listing-v1\0%d\0%064x' % (count, summed)).encode('ascii')).hexdigest()
        return dict(authorityIdentity=request['authorityIdentity'], rootIdentity=request['rootIdentity'],
                    stamp=stamp(request['rootIdentity'], before), listingDigest=listing, childCount=count,
                    entries=[item.node for item in sorted(retained, key=lambda item: item.key)],
                    exhausted=eligible <= request['limit'])
    except OSError:
        raise ReadRejected('SOURCE_UNAVAILABLE') from None
    finally:
        for descriptor in reversed(descriptors):
            os.close(descriptor)


def main():
    signal.alarm(60)
    payload = sys.stdin.buffer.read(MAX_REQUEST_BYTES + 1)
    require(len(payload) <= MAX_REQUEST_BYTES)
    request = json.loads(payload)
    require(isinstance(request, dict) and integer(request.get('timeoutSeconds'), 1, 60))
    signal.alarm(request['timeoutSeconds'])
    page = read_page(request)
    response = json.dumps(dict(ok=True, page=page), ensure_ascii=True, separators=(',', ':')).encode('ascii')
    require(len(response) <= MAX_RESPONSE_BYTES, 'DIRECTORY_LIMIT')
    sys.stdout.buffer.write(response)
    sys.stdout.buffer.flush()


if __name__ == '__main__':
    try:
        main()
    except Exception as failure:
        reason = failure.reason if isinstance(failure, ReadRejected) else 'INVALID_PAGE'
        sys.stdout.write(json.dumps(dict(ok=False, reason=reason), separators=(',', ':')))
        sys.stdout.flush()
        sys.exit(2)
