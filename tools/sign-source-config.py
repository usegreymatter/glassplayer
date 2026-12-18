#!/usr/bin/env python3
"""Sign a glassplayer-sources-v1 config (detached ECDSA P-256 / SHA-256 signature).

  sign-source-config.py --gen-keypair OUT_DIR     # writes private key OUTSIDE the repo
  sign-source-config.py CONFIG.json [-o OUT.sig]  # key path from env GP_SOURCE_CONFIG_PRIVKEY

The signature is base64 of the DER ECDSA signature over the exact bytes of CONFIG.json.
Publish CONFIG.json at the source-config URL and the signature at the same URL + ".sig".
The private key is never read from or written into the repository. Requires: pip install cryptography
"""
import argparse
import base64
import json
import os
import subprocess
import sys
from pathlib import Path
from urllib.parse import urlparse

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

SCHEMA = "glassplayer-sources-v1"
PLACEHOLDER = "{rd_key}"


def repo_root():
    try:
        out = subprocess.run(["git", "rev-parse", "--show-toplevel"], capture_output=True, text=True,
                             cwd=Path(__file__).resolve().parent, check=True).stdout.strip()
        return Path(out).resolve()
    except Exception:
        return Path(__file__).resolve().parent.parent


def inside_repo(path: Path) -> bool:
    root = repo_root()
    p = path.resolve()
    return p == root or root in p.parents


def validate(body: bytes):
    doc = json.loads(body)
    if doc.get("schema") != SCHEMA:
        raise SystemExit(f"schema must be {SCHEMA}")
    if not isinstance(doc.get("minVersion", 0), int):
        raise SystemExit("minVersion must be an integer")
    sources = doc.get("sources")
    if not isinstance(sources, list) or not sources:
        raise SystemExit("sources must be a non-empty list")
    for s in sources:
        t = s.get("template", "")
        if not s.get("name") or urlparse(t.replace(PLACEHOLDER, "x")).scheme != "https" or PLACEHOLDER not in t:
            raise SystemExit("every source needs a name and an https template containing {rd_key}")


def gen_keypair(out_dir: str):
    out = Path(out_dir).expanduser()
    if inside_repo(out):
        raise SystemExit("refusing to write a private key inside the repository")
    out.mkdir(parents=True, exist_ok=True)
    priv_path = out / "source-config-private.pem"
    if priv_path.exists():
        raise SystemExit(f"{priv_path} already exists; not overwriting")
    key = ec.generate_private_key(ec.SECP256R1())
    fd = os.open(priv_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                  serialization.NoEncryption()))
    pub = base64.b64encode(key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
    (out / "source-config-public.b64").write_text(pub + "\n")
    print(f"private key: {priv_path} (keep secret; set GP_SOURCE_CONFIG_PRIVKEY to this path)")
    print(f"public key (GP_SOURCE_CONFIG_PUBKEY): {pub}")


def sign(config: str, out_sig):
    keyfile = os.environ.get("GP_SOURCE_CONFIG_PRIVKEY")
    if not keyfile:
        raise SystemExit("set GP_SOURCE_CONFIG_PRIVKEY to the private key path")
    kp = Path(keyfile).expanduser()
    if inside_repo(kp):
        raise SystemExit("private key must live outside the repository")
    body = Path(config).read_bytes()
    validate(body)
    key = serialization.load_pem_private_key(kp.read_bytes(), password=None)
    sig = base64.b64encode(key.sign(body, ec.ECDSA(hashes.SHA256()))).decode()
    dest = Path(out_sig) if out_sig else Path(config + ".sig")
    dest.write_text(sig + "\n")
    print(f"wrote {dest}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("config", nargs="?", help="config JSON to sign")
    ap.add_argument("-o", "--out", help="signature output path (default CONFIG.json.sig)")
    ap.add_argument("--gen-keypair", metavar="OUT_DIR", help="generate a keypair into OUT_DIR (outside the repo)")
    a = ap.parse_args()
    if a.gen_keypair:
        gen_keypair(a.gen_keypair)
    elif a.config:
        sign(a.config, a.out)
    else:
        ap.print_help()
        sys.exit(2)


if __name__ == "__main__":
    main()
