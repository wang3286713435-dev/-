"""Create a single IP-only pilot certificate. Does not change any device's trust settings."""
import argparse
import ipaddress
import os
from pathlib import Path
import subprocess
import tempfile

from prepare import PRIVATE_NETWORKS


def openssl(*args, data=None):
    return subprocess.run(["openssl", *map(str, args)], input=data, check=True,
                          capture_output=True).stdout


def issue(ip, destination):
    if not any(ip in network for network in PRIVATE_NETWORKS):
        raise ValueError("Use the actual office IP address")
    if destination.exists():
        raise FileExistsError("Existing certificates and keys are never replaced")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".office-tls-", dir=destination.parent) as temp:
        work = Path(temp)
        result = work / "bundle"
        result.mkdir()
        ca_cert = result / "office-pilot-ca.pem"
        leaf = result / "fullchain.pem"
        key = result / "privkey.pem"
        # The one-use issuer key is supplied by pipe and never saved or distributed.
        signing_key = openssl("genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:3072")
        ca_config = work / "ca.conf"
        ca_config.write_text(
            f"[req]\nprompt=no\ndistinguished_name=name\nx509_extensions=ca\n"
            f"[name]\nCN=Zhuoyu Office File Pilot {ip}\n[ca]\n"
            "basicConstraints=critical,CA:TRUE,pathlen:0\n"
            "keyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n"
        )
        openssl("req", "-new", "-x509", "-days", "366", "-sha256", "-key", "/dev/stdin",
                "-config", ca_config, "-out", ca_cert, data=signing_key)
        openssl("genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", key)
        csr = work / "leaf.csr"
        openssl("req", "-new", "-sha256", "-key", key, "-subj", f"/CN={ip}", "-out", csr)
        leaf_config = work / "leaf.conf"
        leaf_config.write_text(
            f"subjectAltName=IP:{ip}\nbasicConstraints=critical,CA:FALSE\n"
            "keyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n"
            "subjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n"
        )
        openssl("x509", "-req", "-days", "365", "-sha256", "-in", csr, "-CA", ca_cert,
                "-CAkey", "/dev/stdin", "-set_serial", "0x" + os.urandom(16).hex(),
                "-extfile", leaf_config, "-out", leaf, data=signing_key)
        del signing_key
        openssl("verify", "-CAfile", ca_cert, "-purpose", "sslserver", leaf)
        if openssl("x509", "-in", leaf, "-pubkey", "-noout") != openssl("pkey", "-in", key, "-pubout"):
            raise ValueError("Certificate does not match the server key")
        openssl("x509", "-in", ca_cert, "-outform", "DER", "-out", result / "office-pilot-ca.cer")
        result.rename(destination)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ip", type=ipaddress.IPv4Address, required=True)
    parser.add_argument("--destination", type=Path, required=True)
    arguments = parser.parse_args()
    os.umask(0o077)
    issue(arguments.ip, arguments.destination)
