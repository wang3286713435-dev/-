"""Stage a separate office Collab entry from a scheduler-disabled standby. Never activate services."""
import argparse
import hashlib
import ipaddress
import os
from pathlib import Path
import plistlib
import re
import shutil
import tempfile
from urllib.parse import urlsplit


HERE = Path(__file__).resolve().parent
LABEL = "com.zhuoyu.collab.office-files.api"
STATUS_LABEL = "com.zhuoyu.collab.office-files.status"
PRIVATE_NETWORKS = [ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]
REQUIRED_OFF = (
    "spring.flyway.enabled", "delivery.runtime.scheduled-work.enabled",
    "delivery.nas.initialization.worker.enabled", "delivery.nas.initialization.sync.enabled",
    "delivery.asset.nas-auto-mount.enabled", "delivery.file-task.worker-enabled",
    "delivery.file-delivery.worker-enabled", "delivery.storage.objectification.autopilot.enabled",
    "delivery.storage.objectification.queue-worker.enabled", "delivery.bim-lw.worker.enabled",
)


def entrance(origin, bind_ip):
    ip = ipaddress.IPv4Address(bind_ip)
    if not any(ip in network for network in PRIVATE_NETWORKS):
        raise ValueError("Bind to the office's private IPv4 interface")
    url = urlsplit(origin)
    if url.scheme != "https" or url.path or url.query or url.fragment or url.username or url.password:
        raise ValueError("Supply a dedicated HTTPS origin with no credentials, path or query")
    host = url.hostname or ""
    if host != str(ip) and not re.fullmatch(r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,63}", host):
        raise ValueError("Use the office IP or its dedicated DNS name")
    if host in ("collab.zhuoyusmart.top", "datahub.zhuoyusmart.top"):
        raise ValueError("The standalone entry must have its own origin")
    port = url.port or 443
    authority = host if port == 443 else f"{host}:{port}"
    if origin != "https://" + authority:
        raise ValueError("Use the canonical origin including any non-default port")
    return host, authority, port


def office_agent(standby_plist, release, origin, api_port, expected_jar_sha256, *, status_reader=False):
    agent = plistlib.loads(standby_plist.read_bytes())
    args = agent["ProgramArguments"]
    flags = dict(a[2:].split("=", 1) for a in args if a.startswith("--") and "=" in a)
    if not all(flags.get(key) == "false" for key in REQUIRED_OFF):
        raise ValueError("The standby must explicitly disable scheduling, workers and migrations")
    if status_reader:
        required = ("delivery.collaboration.temporary-storage-status.enabled",
                    "delivery.collaboration.temporary-storage-status.reader-only",
                    "spring.datasource.hikari.read-only")
        if not all(flags.get(key) == "true" for key in required):
            raise ValueError("The dedicated status reader requires its production read-only fence")
    jar = Path(args[args.index("-jar") + 1])
    if hashlib.sha256(jar.read_bytes()).hexdigest() != expected_jar_sha256:
        raise ValueError("Standby JAR differs from the verified release")
    runtime = release / ("status-runtime" if status_reader else "runtime")
    overrides = {
        "server.address": "127.0.0.1",
        "server.port": str(api_port),
        "server.forward-headers-strategy": "framework",
        "delivery.collaboration.public-base-url": origin,
        "delivery.collaboration.viewer-cookie-secure": "true",
        "delivery.cors.allowed-origins": origin,
        "delivery.office-preview.work-root": str(runtime / "preview"),
        "spring.sql.init.mode": "never",
        "spring.datasource.hikari.maximum-pool-size": "2" if status_reader else "5",
        "spring.datasource.hikari.minimum-idle": "0",
        "spring.datasource.hikari.pool-name": "OfficeStatus" if status_reader else "OfficeFiles",
    }
    retained = [a for a in args[1:] if a.split("=", 1)[0].removeprefix("--") not in overrides
                and not a.startswith(("-Xms", "-Xmx", "-Djava.io.tmpdir=", "-XX:ActiveProcessorCount="))]
    agent["ProgramArguments"] = [
        args[0], "-Xms64m" if status_reader else "-Xms96m", "-Xmx256m" if status_reader else "-Xmx512m",
        "-XX:ActiveProcessorCount=2",
        "-Djava.io.tmpdir=" + str(runtime / "tmp"), *retained,
        *["--" + key + "=" + value for key, value in overrides.items()],
    ]
    agent.update(Label=STATUS_LABEL if status_reader else LABEL, WorkingDirectory=str(runtime),
                 StandardOutPath=str(runtime / "api.log"),
                 StandardErrorPath=str(runtime / "api.err.log"), Umask=0o077)
    return agent


def prepare(args):
    host, authority, port = entrance(args.origin, args.bind_ip)
    if (not all(1024 <= p <= 65535 for p in (args.api_port, args.status_port)) or
            len({args.api_port, args.status_port, port}) != 3):
        raise ValueError("Choose distinct listener and backend ports")
    base = args.release.resolve()
    dist = args.collab_dist.resolve(strict=True)
    tls = args.tls_dir.resolve()
    if not (dist / "index.html").is_file() or not (dist / "assets").is_dir():
        raise ValueError("Collab production build missing")
    if base.exists():
        raise FileExistsError(f"Release already exists at {base}")
    if any(re.search(r"[\r\n$#'\"\\]", str(path)) for path in (base, dist, tls)):
        raise ValueError("Use simple absolute paths for Compose settings")
    agent = office_agent(args.standby, base, args.origin, args.api_port, args.jar_sha256)
    status_agent = office_agent(args.status_standby, base, args.origin, args.status_port,
                                args.status_jar_sha256, status_reader=True)
    replacements = {"__HOST__": host, "__AUTHORITY__": authority, "__HTTPS_PORT__": str(port),
                    "__ORIGIN__": args.origin, "__API_PORT__": str(args.api_port),
                    "__STATUS_PORT__": str(args.status_port)}
    config = (HERE / "nginx.conf.in").read_text()
    for token, value in replacements.items():
        config = config.replace(token, value)
    base.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base.parent, prefix=".office-files-") as staging:
        source = Path(staging) / "release"
        source.mkdir()
        for path in ("nginx", "runtime/tmp", "runtime/preview", "status-runtime/tmp", "status-runtime/preview"):
            (source / path).mkdir(parents=True)
        (source / "nginx/nginx.conf").write_text(config)
        shutil.copytree(dist, source / "collab")
        shutil.copyfile(HERE / "private-stream.conf", source / "nginx/private-stream.conf")
        shutil.copyfile(HERE.parent / "nginx/refresh-client.conf", source / "nginx/refresh-client.conf")
        shutil.copyfile(HERE / "compose.yaml", source / "compose.yaml")
        (source / (LABEL + ".plist")).write_bytes(plistlib.dumps(agent))
        (source / (STATUS_LABEL + ".plist")).write_bytes(plistlib.dumps(status_agent))
        settings = dict(OFFICE_LISTEN_IP=args.bind_ip, OFFICE_HTTPS_PORT=port, OFFICE_TLS_DIR=tls,
                        OFFICE_CONFIG_DIR=base / "nginx", OFFICE_COLLAB_DIST=base / "collab")
        (source / "gateway.env").write_text("".join(f"{k}={v}\n" for k, v in settings.items()))
        source.rename(base)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("release", "standby", "status-standby", "collab-dist", "tls-dir"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--origin", required=True)
    parser.add_argument("--bind-ip", required=True)
    parser.add_argument("--api-port", type=int, required=True)
    parser.add_argument("--status-port", type=int, required=True)
    parser.add_argument("--jar-sha256", required=True)
    parser.add_argument("--status-jar-sha256", required=True)
    os.umask(0o077)
    prepare(parser.parse_args())
