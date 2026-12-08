"""Read-only checks using the same HTTPS authority a browser will use, without user credentials."""
import argparse
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.parse import urlsplit


def probe(origin, ca, dist, connect_to=None, check_stability=False, project_id=1):
    url = urlsplit(origin)
    if project_id < 1:
        raise ValueError("Project ID must be positive")
    files = f"/api/collaboration/projects/{project_id}/files-v2"
    nas_preview = f"{files}/files/pilot-check/nas-preview"
    status = f"/api/collaboration/temporary-workspaces/{project_id}/objectification-status"
    results = []
    with tempfile.TemporaryDirectory(prefix="office-probe-") as directory:
        body = Path(directory) / "response"

        def request(check, path, expected, *options):
            args = ["curl", "--silent", "--show-error", "--noproxy", "*", "--cacert", str(ca),
                    "--connect-timeout", "4", "--max-time", "15", "--output", str(body),
                    "--write-out", "%{http_code} %{remote_ip} %{ssl_verify_result}"]
            if connect_to:
                args.extend(["--connect-to", f"{url.hostname}:{url.port or 443}:{connect_to}"])
            args.extend(options)
            run = subprocess.run([*args, origin + path], capture_output=True, check=True)
            code, peer, verified = run.stdout.decode().split()
            result = {"check": check, "http": int(code), "peer": peer, "tls": int(verified)}
            results.append(result)
            if int(code) not in expected or verified != "0":
                raise RuntimeError(f"{check}: {result}")
            return body.read_bytes()

        html = request("login_page", "/login", {200})
        if html.count(b'name="zhuoyu-file-transport" content="office-lan"') != 1:
            raise RuntimeError("LAN download mode was not selected")
        script = re.search(rb'<script[^>]*\bsrc="(/assets/[a-zA-Z0-9._-]+\.js)"', html).group(1).decode()
        bundle = request("matching_client", script, {200})
        if hashlib.sha256(bundle).digest() != hashlib.sha256((dist / script.lstrip("/")).read_bytes()).digest():
            raise RuntimeError("The published entry script differs from the verified LAN build")
        empty_login = request("login_form_requires_account_and_password",
                              "/api/collaboration/auth/password-login", {400},
                              "-H", "Origin: " + origin, "-H", "Content-Type: application/json",
                              "-H", "Accept: application/json", "--data", "{}")
        if json.loads(empty_login).get("code") != "CORE_REQUEST_INVALID":
            raise RuntimeError("Empty sign-in form did not reach the expected validator")
        request("protected_projects", "/api/collaboration/me/projects", {401})
        request("own_origin_session_required", "/api/collaboration/auth/csrf:bootstrap",
                {401}, "-X", "POST", "-H", "Origin: " + origin)
        request("private_preview_requires_session", nas_preview, {401})
        request("same_origin_preview_requires_session", nas_preview, {401}, "-H", "Origin: " + origin)
        request("same_origin_workspace_requires_session", status, {401}, "-H", "Origin: " + origin)
        request("no_file_grant", "/api/collaboration/asset-content/pilot-check", {401, 403, 404})
        request("no_zip_grant", files + "/zip-content/pilot-check", {401, 403, 404})
        request("separate_origin", "/api/collaboration/auth/csrf:bootstrap", {403}, "-X", "POST",
                "-H", "Origin: https://collab.zhuoyusmart.top")
        request("no_management_endpoint", "/actuator/health", {404})
        probes = list(results)
        if check_stability:
            routes = [
                ("account", "/api/collaboration/auth/me"),
                ("NAS", nas_preview),
                ("workspace", status),
            ]
            # Span a Docker DNS cache refresh to catch intermittent upstream failures.
            for i in range(48):
                label, path = routes[i % len(routes)]
                request(label, path, {401}, "-H", "Origin: " + origin)
                time.sleep(0.72)
    return {"checked": datetime.now().astimezone().isoformat(timespec="seconds"),
            "origin": origin, "probes": probes, "stability": results[len(probes):],
            "employeeSessionTested": False}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", required=True)
    parser.add_argument("--ca", type=Path, required=True)
    parser.add_argument("--dist", type=Path, required=True)
    parser.add_argument("--connect-to")
    parser.add_argument("--check-stability", action="store_true")
    parser.add_argument("--project-id", type=int, default=1)
    parser.add_argument("--receipt", type=Path)
    options = parser.parse_args()
    receipt = probe(options.origin, options.ca, options.dist, options.connect_to, options.check_stability,
                    options.project_id)
    serialized = json.dumps(receipt, ensure_ascii=False, indent=2) + "\n"
    if options.receipt:
        options.receipt.write_text(serialized)
    print(serialized, end="")
