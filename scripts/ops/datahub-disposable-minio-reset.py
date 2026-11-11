#!/usr/bin/env python3
"""One-shot cleanup of the explicitly approved old DataHub bucket copies.

Default is a READ-ONLY, complete manifest comparison. --execute additionally
requires a new private journal directory; it never stops services or retries a
delete. A failed/ambiguous run requires a fresh inventory and a new reviewed
scope, not replay of an old journal. NAS paths and bucket administration are
never used. Credentials are read only from the pinned application configuration.

Scope JSON (private file, absolute paths):
  schemaVersion: 1
  endpoint: http://192.168.1.181:9000
  bucket: zy-datahub-assets-prod
  allowedProjectIds: [503, ...]
  allowedProjectPrefixes: ["projects/503/files/", "projects/3/uploads/", ...]
  allowedPrefixes: ["objects/", "derivatives/", "staging/"]
  allowedReadinessProbeKeys: ["smoke/readiness/<exact UUID>.txt"]  # optional, no wildcards
  lastModifiedCutoff: ISO UTC timestamp
  manifest: {path, sha256, rows, complete: true, afterDrain: true}
  plist: {path, sha256}
  configurationSources: [{path, sha256}, ...]  # exact additional-location order
  launchLabels: [backend label, gateway label]
  stopFile: absolute local path

Each manifest JSONL row contains type (Version/DeleteMarker), key, versionId,
size, lastModified. The literal string "null" is a version ID; missing/empty
versions are never accepted. Optional etag is compared when supplied.
"""

import argparse
import base64
import collections
import datetime as dt
import hashlib
import hmac
import json
import os
from pathlib import Path
import plistlib
import re
import socket
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

ENDPOINT = "http://192.168.1.181:9000"
BUCKET = "zy-datahub-assets-prod"
MAX_ROWS = 200_000
MAX_RESPONSE = 4 * 1024 * 1024
BATCH_SIZE = 500
NS = "http://s3.amazonaws.com/doc/2006-03-01/"


class Refused(RuntimeError):
    """Messages are fixed reason codes: never include credentials or object keys."""


def require(ok, code):
    if not ok:
        raise Refused(code)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def local_path(value):
    require(isinstance(value, str), "INVALID_LOCAL_PATH")
    p = Path(value)
    require(p.is_absolute() and not p.is_symlink(), "INVALID_LOCAL_PATH")
    require(not p.resolve().is_relative_to(Path("/Volumes")), "NAS_PATH_FORBIDDEN")
    return p


def timestamp(value):
    require(isinstance(value, str), "INVALID_TIMESTAMP")
    try:
        stamp = dt.datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        raise Refused("INVALID_TIMESTAMP") from None
    require(stamp.tzinfo is not None, "TIMESTAMP_WITHOUT_ZONE")
    return stamp


def read_pinned(entry):
    require(isinstance(entry, dict), "INVALID_PIN")
    raw = local_path(entry.get("path")).read_bytes()
    require(digest(raw) == entry.get("sha256"), "PINNED_FILE_CHANGED")
    return raw


def load_scope(path):
    path = local_path(str(path))
    raw = path.read_bytes()
    scope = json.loads(raw)
    validate_scope(scope)
    return scope, digest(raw)


def validate_scope(scope):
    require(scope.get("schemaVersion") == 1, "UNSUPPORTED_SCOPE")
    require(scope.get("endpoint") == ENDPOINT, "ENDPOINT_OUT_OF_SCOPE")
    require(scope.get("bucket") == BUCKET, "BUCKET_OUT_OF_SCOPE")
    ids = scope.get("allowedProjectIds")
    require(isinstance(ids, list) and len(ids) == len(set(ids)) and
            all(type(x) is int and x > 0 for x in ids), "INVALID_PROJECT_ALLOWLIST")
    project_prefixes = scope.get("allowedProjectPrefixes")
    require(isinstance(project_prefixes, list) and
            len(project_prefixes) == len(set(project_prefixes)), "INVALID_PROJECT_PREFIXES")
    for prefix in project_prefixes:
        require(isinstance(prefix, str), "INVALID_PROJECT_PREFIXES")
        match = re.fullmatch(r"projects/([1-9][0-9]*)/(files|uploads)/", prefix)
        require(match and int(match[1]) in ids, "INVALID_PROJECT_PREFIXES")
    prefixes = scope.get("allowedPrefixes")
    require(isinstance(prefixes, list) and len(prefixes) == len(set(prefixes)) and
            set(prefixes) <= {"objects/", "derivatives/", "staging/"},
            "INVALID_PREFIX_ALLOWLIST")
    probes = scope.get("allowedReadinessProbeKeys", [])
    require(isinstance(probes, list) and len(probes) <= 100 and
            all(isinstance(k, str) and re.fullmatch(
                r"smoke/readiness/[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.txt", k)
                for k in probes) and len(probes) == len(set(probes)),
            "INVALID_PROBE_ALLOWLIST")
    timestamp(scope.get("lastModifiedCutoff"))
    m = scope.get("manifest", {})
    require(m.get("complete") is True and m.get("afterDrain") is True,
            "MANIFEST_NOT_FROZEN_COMPLETE")
    require(type(m.get("rows")) is int and 0 <= m["rows"] <= MAX_ROWS,
            "MANIFEST_ROW_BUDGET")
    labels = scope.get("launchLabels")
    require(isinstance(labels, list) and len(labels) == 2 and
            re.fullmatch(r"com\.zhuoyu\.datahub\.backend\.[A-Za-z0-9_.-]+", labels[0]) and
            re.fullmatch(r"com\.zhuoyu\.bim\.worker\.gateway\.[A-Za-z0-9_.-]+", labels[1]),
            "INVALID_LAUNCH_LABELS")
    local_path(scope.get("stopFile"))


def normalize_row(row, scope):
    require(isinstance(row, dict), "INVALID_MANIFEST_ROW")
    kind, key, version = row.get("type"), row.get("key"), row.get("versionId")
    require(kind in ("Version", "DeleteMarker"), "UNKNOWN_OBJECT_TYPE")
    require(isinstance(key, str) and 0 < len(key.encode()) <= 1024 and
            all(ord(c) >= 32 for c in key), "INVALID_OBJECT_KEY")
    require(isinstance(version, str) and 0 < len(version) <= 1024 and
            all(ord(c) >= 32 for c in version), "EXPLICIT_VERSION_REQUIRED")
    match = re.fullmatch(r"projects/([1-9][0-9]*)/(files|uploads)/.+", key)
    allowed = bool(match and int(match[1]) in scope["allowedProjectIds"] and
                   any(key.startswith(p) for p in scope["allowedProjectPrefixes"]))
    allowed |= any(key.startswith(prefix) and len(key) > len(prefix)
                   for prefix in scope["allowedPrefixes"])
    allowed |= key in scope.get("allowedReadinessProbeKeys", [])
    require(allowed, "OBJECT_KEY_OUT_OF_SCOPE")
    require(timestamp(row.get("lastModified")) <= timestamp(scope["lastModifiedCutoff"]),
            "OBJECT_NEWER_THAN_SCOPE")
    size = row.get("size", 0)
    require(type(size) is int and size >= 0, "INVALID_OBJECT_SIZE")
    result = {"type": kind, "key": key, "versionId": version, "size": size,
              "lastModified": timestamp(row["lastModified"]).isoformat()}
    if "etag" in row:
        require(kind == "Version" and isinstance(row["etag"], str), "INVALID_ETAG")
        result["etag"] = row["etag"].strip('"')
    return result


def load_manifest(scope):
    raw = read_pinned(scope["manifest"])
    require(len(raw) <= 256 * 1024 * 1024, "MANIFEST_BYTE_BUDGET")
    rows = [normalize_row(json.loads(line), scope) for line in raw.splitlines() if line]
    require(len(rows) == scope["manifest"]["rows"], "MANIFEST_COUNT_MISMATCH")
    identities = [(r["key"], r["versionId"]) for r in rows]
    require(len(identities) == len(set(identities)), "DUPLICATE_MANIFEST_VERSION")
    return rows


def credentials(scope):
    pl = plistlib.loads(read_pinned(scope["plist"]))
    require(pl.get("Label") == scope["launchLabels"][0], "PLIST_LABEL_MISMATCH")
    args = pl.get("ProgramArguments", [])
    require(isinstance(args, list), "INVALID_PROGRAM_ARGUMENTS")
    locations = [a.split("=", 1)[1] for a in args
                 if a.startswith("--spring.config.additional-location=")]
    require(len(locations) == 1, "AMBIGUOUS_CONFIG_CHAIN")
    expected = ["file:" + s["path"] for s in scope["configurationSources"]]
    require(locations[0].split(",") == expected, "CONFIG_CHAIN_MISMATCH")
    props = {}
    for source in scope["configurationSources"]:
        for line in read_pinned(source).decode().splitlines():
            if not line.strip().startswith(("#", "!")) and "=" in line:
                key, value = line.split("=", 1)
                props[key.strip()] = value.strip()
    env = pl.get("EnvironmentVariables", {})
    require(not env.get("SPRING_APPLICATION_JSON"), "UNREVIEWED_JSON_CONFIG")
    require(not any("delivery.storage.minio" in env.get(k, "")
                    for k in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS")),
            "UNREVIEWED_JVM_CONFIG")
    require(not any(a.startswith("-Ddelivery.storage.minio.") for a in args),
            "UNREVIEWED_JVM_CONFIG")
    require(not props.get("spring.config.import"), "UNREVIEWED_CONFIG_IMPORT")
    for suffix in ("ENABLED", "ENDPOINT", "ACCESS_KEY", "SECRET_KEY", "DEFAULT_BUCKET"):
        k = "DELIVERY_STORAGE_MINIO_" + suffix
        if k in env:
            props["delivery.storage.minio." + suffix.lower().replace("_", "-")] = env[k]
    for arg in args:
        if arg.startswith("--delivery.storage.minio.") and "=" in arg:
            k, value = arg[2:].split("=", 1)
            props[k] = value
    get = lambda k: props.get("delivery.storage.minio." + k)
    require(get("enabled") == "true" and get("endpoint") == ENDPOINT and
            get("default-bucket") == BUCKET, "CONFIG_STORAGE_BINDING_MISMATCH")
    access, secret = get("access-key"), get("secret-key")
    require(all(isinstance(x, str) and x and "${" not in x for x in (access, secret)),
            "UNRESOLVED_CREDENTIALS")
    return access, secret


def runtime_gate(scope):
    require(not local_path(scope["stopFile"]).exists(), "STOP_REQUESTED")
    for label in scope["launchLabels"]:
        p = subprocess.run(["/bin/launchctl", "list", label], capture_output=True,
                           text=True, timeout=5)
        require(p.returncode == 113 and "Could not find service" in p.stderr + p.stdout,
                "LAUNCH_SERVICE_NOT_PROVEN_UNLOADED")
    for port in (8080, 18443):
        p = subprocess.run(["/usr/sbin/lsof", "-nP", f"-iTCP:{port}", "-sTCP:LISTEN", "-t"],
                           capture_output=True, text=True, timeout=5)
        require(p.returncode == 1 and not p.stdout.strip() and not p.stderr.strip(),
                "LISTENING_PORT_NOT_PROVEN_EMPTY")
        for host in ("127.0.0.1", "::1"):
            try:
                with socket.create_connection((host, port), timeout=0.5):
                    raise Refused("LISTENING_PORT_ACTIVE")
            except ConnectionRefusedError:
                pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_args, **_kwargs):
        return None


def parse_xml(raw):
    require(len(raw) <= MAX_RESPONSE and b"<!DOCTYPE" not in raw.upper() and
            b"<!ENTITY" not in raw.upper(), "INVALID_XML_RESPONSE")
    try:
        return ET.fromstring(raw)
    except ET.ParseError:
        raise Refused("INVALID_XML_RESPONSE") from None


def value(el, name):
    return el.findtext("{*}" + name)


def decode_url_key(encoded):
    # MinIO SDKs decode encoding-type=url with form semantics. Decode once:
    # '+' is a space; '%2B' is a literal plus; '%252B' remains the text '%2B'.
    require(isinstance(encoded, str) and not re.search(r"%(?![0-9A-Fa-f]{2})", encoded),
            "INVALID_URL_ENCODED_KEY")
    try:
        return urllib.parse.unquote_plus(encoded, encoding="utf-8", errors="strict")
    except UnicodeDecodeError:
        raise Refused("INVALID_URL_ENCODED_KEY") from None


class S3:
    def __init__(self, access, secret):
        self.access, self.secret = access, secret
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def request(self, method, params, body=b""):
        require((method == "GET" and "versions" in params) or
                (method == "POST" and params == {"delete": ""} and body),
                "HTTP_OPERATION_FORBIDDEN")
        now = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        day = now[:8]
        quote = lambda s: urllib.parse.quote(str(s), safe="-_.~")
        query = "&".join(quote(k) + "=" + quote(v) for k, v in sorted(params.items()))
        path = "/" + BUCKET
        payload = digest(body)
        headers = {"host": urllib.parse.urlsplit(ENDPOINT).netloc,
                   "x-amz-content-sha256": payload, "x-amz-date": now}
        if method == "POST":
            headers["content-md5"] = base64.b64encode(hashlib.md5(body).digest()).decode()
            headers["content-type"] = "application/xml"
        signed = ";".join(sorted(headers))
        canonical = (method + "\n" + path + "\n" + query + "\n" +
                     "".join(k + ":" + headers[k] + "\n" for k in sorted(headers)) +
                     "\n" + signed + "\n" + payload)
        scope = day + "/us-east-1/s3/aws4_request"
        to_sign = "AWS4-HMAC-SHA256\n" + now + "\n" + scope + "\n" + digest(canonical.encode())
        signing_key = ("AWS4" + self.secret).encode()
        for part in (day, "us-east-1", "s3", "aws4_request"):
            signing_key = hmac.new(signing_key, part.encode(), hashlib.sha256).digest()
        signature = hmac.new(signing_key, to_sign.encode(), hashlib.sha256).hexdigest()
        headers["Authorization"] = ("AWS4-HMAC-SHA256 Credential=" + self.access + "/" + scope +
                                    ", SignedHeaders=" + signed + ", Signature=" + signature)
        req = urllib.request.Request(ENDPOINT + path + "?" + query, method=method,
                                     headers=headers, data=body if method == "POST" else None)
        try:
            with self.opener.open(req, timeout=30) as response:
                require(response.status == 200, "UNEXPECTED_HTTP_STATUS")
                return parse_xml(response.read(MAX_RESPONSE + 1))
        except urllib.error.HTTPError as exc:
            raise Refused("S3_HTTP_" + str(exc.code)) from None


def list_versions(client, gate):
    result, seen, cursors, cursor = [], set(), set(), {}
    while True:
        gate()
        root = client.request("GET", {"versions": "", "max-keys": "1000",
                                     "encoding-type": "url", **cursor})
        require(root.tag.split("}")[-1] == "ListVersionsResult" and
                value(root, "Name") == BUCKET and value(root, "EncodingType") == "url",
                "UNEXPECTED_LIST_RESPONSE")
        for el in root:
            kind = el.tag.split("}")[-1]
            if kind not in ("Version", "DeleteMarker"):
                continue
            key, version = decode_url_key(value(el, "Key") or ""), value(el, "VersionId")
            require(key and version and (key, version) not in seen, "INVALID_LIST_VERSION")
            seen.add((key, version))
            row = {"type": kind, "key": key, "versionId": version,
                   "size": int(value(el, "Size") or 0), "lastModified": value(el, "LastModified")}
            if kind == "Version" and value(el, "ETag") is not None:
                row["etag"] = value(el, "ETag").strip('"')
            result.append(row)
            require(len(result) <= MAX_ROWS, "LIST_ROW_BUDGET")
        truncated = value(root, "IsTruncated")
        require(truncated in ("true", "false"), "MISSING_LIST_COMPLETENESS")
        if truncated == "false":
            gate()
            return result
        key_marker, version_marker = value(root, "NextKeyMarker"), value(root, "NextVersionIdMarker")
        require(key_marker is not None and version_marker is not None, "MISSING_LIST_CURSOR")
        pair = (decode_url_key(key_marker), version_marker)
        require(pair not in cursors, "REPEATED_LIST_CURSOR")
        cursors.add(pair)
        cursor = {"key-marker": pair[0], "version-id-marker": pair[1]}


def compare_inventory(expected, actual, scope):
    require(len(expected) == len(actual), "LIVE_MANIFEST_COUNT_DRIFT")
    indexed = {(r["key"], r["versionId"]): normalize_row(r, scope) for r in actual}
    require(len(indexed) == len(actual), "DUPLICATE_LIVE_VERSION")
    for row in expected:
        observed = indexed.get((row["key"], row["versionId"]))
        require(observed is not None, "LIVE_MANIFEST_VERSION_DRIFT")
        require(all(observed.get(k) == v for k, v in row.items()), "LIVE_MANIFEST_METADATA_DRIFT")


def delete_body(rows):
    require(0 < len(rows) <= BATCH_SIZE, "DELETE_BATCH_BUDGET")
    root = ET.Element("Delete", xmlns=NS)
    for row in rows:
        require(isinstance(row.get("versionId"), str) and row["versionId"],
                "EXPLICIT_VERSION_REQUIRED")
        obj = ET.SubElement(root, "Object")
        ET.SubElement(obj, "Key").text = row["key"]
        ET.SubElement(obj, "VersionId").text = row["versionId"]
    ET.SubElement(root, "Quiet").text = "false"
    return ET.tostring(root, encoding="utf-8", xml_declaration=True)


def check_delete_ack(root, rows):
    require(root.tag.split("}")[-1] == "DeleteResult", "UNEXPECTED_DELETE_RESPONSE")
    seen = []
    expected_types = {(r["key"], r["versionId"]): r["type"] for r in rows}
    for el in root:
        require(el.tag.split("}")[-1] == "Deleted", "DELETE_ERROR_OR_UNKNOWN_RESULT")
        identity = (value(el, "Key"), value(el, "VersionId"))
        if value(el, "DeleteMarker") == "true" or value(el, "DeleteMarkerVersionId"):
            require(expected_types.get(identity) == "DeleteMarker" and
                    value(el, "DeleteMarkerVersionId") in (None, identity[1]),
                    "UNEXPECTED_DELETE_MARKER_CREATION")
        seen.append(identity)
    expected = [(r["key"], r["versionId"]) for r in rows]
    require(collections.Counter(seen) == collections.Counter(expected), "DELETE_ACK_MISMATCH")


def save_new(path, obj):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as stream:
        json.dump(obj, stream, ensure_ascii=False, separators=(",", ":"))
        stream.write("\n")
        stream.flush()
        os.fsync(stream.fileno())


def run(scope_path, journal_path=None, execute=False):
    scope_path = local_path(str(scope_path))
    scope, scope_hash = load_scope(scope_path)
    expected = load_manifest(scope)
    access, secret = credentials(scope)

    def gate():
        require(digest(scope_path.read_bytes()) == scope_hash, "SCOPE_CHANGED")
        runtime_gate(scope)
        require(credentials(scope) == (access, secret), "CREDENTIALS_CHANGED")

    gate()
    client = S3(access, secret)
    compare_inventory(expected, list_versions(client, gate), scope)
    if not execute:
        return {"status": "DRY_RUN_MATCHED", "versions": len(expected), "writes": False}
    require(journal_path is not None, "JOURNAL_REQUIRED")
    journal = local_path(str(journal_path))
    journal.mkdir(mode=0o700, parents=False, exist_ok=False)
    save_new(journal / "scope.json", scope)
    save_new(journal / "start.json", {"scopeSha256": scope_hash, "versions": len(expected),
                                    "atUtc": dt.datetime.now(dt.timezone.utc).isoformat()})
    acknowledged = 0
    try:
        for offset in range(0, len(expected), BATCH_SIZE):
            gate()
            batch = expected[offset:offset + BATCH_SIZE]
            number = offset // BATCH_SIZE + 1
            body = delete_body(batch)
            save_new(journal / f"{number:04d}-intent.json",
                     {"requestSha256": digest(body), "versions": batch})
            root = client.request("POST", {"delete": ""}, body)
            save_new(journal / f"{number:04d}-response.json",
                     {"xml": ET.tostring(root, encoding="unicode")})
            check_delete_ack(root, batch)
            acknowledged += len(batch)
            save_new(journal / f"{number:04d}-ack.json", {"acknowledged": len(batch)})
        remaining = list_versions(client, gate)
        save_new(journal / "remaining.json", remaining)
        require(not remaining, "BUCKET_NOT_EMPTY_AFTER_DELETE")
        result = {"status": "COMPLETE_VERIFIED_EMPTY", "acknowledged": acknowledged,
                  "remainingVersions": 0, "writes": True}
        save_new(journal / "complete.json", result)
        return result
    except Exception as exc:
        code = str(exc) if isinstance(exc, Refused) else type(exc).__name__
        save_new(journal / "stopped.json", {"status": "STOPPED_REINVENTORY_REQUIRED",
                                           "reason": code, "acknowledged": acknowledged})
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--scope", required=True)
    parser.add_argument("--journal")
    parser.add_argument("--execute", action="store_true")
    args = parser.parse_args()
    try:
        print(json.dumps(run(args.scope, args.journal, args.execute)))
    except Exception as exc:
        print(json.dumps({"status": "REFUSED_OR_STOPPED",
                          "reason": str(exc) if isinstance(exc, Refused) else type(exc).__name__}))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
