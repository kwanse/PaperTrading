"""Trusted EC2-side release handler. Installed separately from application artifacts."""
import fcntl
import hashlib
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen

SERVER = Path("/opt/papertrading")
WEB = Path("/var/www/papertrading")
CONFIG = Path("/etc/papertrading.env")
UNIT = Path("/etc/systemd/system/papertrading.service")
RELEASE = re.compile(r"[0-9a-f]{40}-[0-9]{1,20}-[0-9]{1,10}")
DIGEST = re.compile(r"[0-9a-f]{64}")
WEB_LIMIT = 64 * 1024 * 1024
JAR_LIMIT = 256 * 1024 * 1024


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)


def prepare_service():
    metadata = CONFIG.lstat()
    if metadata.st_uid or metadata.st_mode != (stat.S_IFREG | 0o600):
        raise ValueError("Expected a root-owned regular file with mode 0600")
    values = dict(line.split("=", 1) for line in CONFIG.read_text().splitlines() if "=" in line)
    required = ("DATABASE_USER", "DATABASE_PASSWORD", "MARKET_SYMBOLS", "MARKET_ALLOWED_ORIGINS")
    if not all(values.get(key) for key in required) or values["DATABASE_PASSWORD"] == "papertrading":
        raise ValueError("Missing settings or unsafe database password")
    if values.get("DATABASE_URL") != "jdbc:postgresql://127.0.0.1:5432/papertrading":
        raise ValueError("Expected the local database")
    if values.get("MARKET_DAILY_ARCHIVE") not in ("true", "false"):
        raise ValueError("Choose a storage mode explicitly")
    if values["MARKET_ALLOWED_ORIGINS"] != "http://localhost:8088":
        if not values["MARKET_ALLOWED_ORIGINS"].startswith("https://"):
            raise ValueError("An HTTPS origin is required")
        if values.get("SERVER_SERVLET_SESSION_COOKIE_SECURE") != "true":
            raise ValueError("Secure session cookies are required")
    run("install", "-m", "644", Path(__file__).with_name(UNIT.name), UNIT)
    run("systemctl", "daemon-reload")
    run("systemctl", "enable", "papertrading")


def download(bucket, key, path, digest):
    limit = WEB_LIMIT if path.name == "web.tar" else JAR_LIMIT
    size = subprocess.check_output([
        "aws", "s3api", "head-object", "--bucket", bucket, "--key", key,
        "--query", "ContentLength", "--output", "text",
    ])
    if not 0 < int(size) <= limit:
        raise ValueError("Invalid release size")
    run("aws", "s3api", "get-object", "--bucket", bucket, "--key", key, path)
    checksum = hashlib.sha256()
    with path.open("rb") as payload:
        for block in iter(lambda: payload.read(1024 * 1024), b""):
            checksum.update(block)
    if checksum.hexdigest() != digest:
        raise ValueError("Release checksum mismatch")


def unpack_web(archive, destination):
    # Never restore archive ownership, modes, links, devices or absolute paths as root.
    with tarfile.open(archive, "r:") as files:
        for member in files:
            name = Path(member.name)
            if name.is_absolute() or any(p.startswith(".") for p in name.parts):
                raise ValueError("Unsafe web path")
            if member.isdir():
                continue
            if not member.isfile() or not 0 <= member.size <= WEB_LIMIT or member.issparse():
                raise ValueError("Only regular web files are supported")
            target = destination / name
            target.parent.mkdir(parents=True, exist_ok=True)
            with files.extractfile(member) as source, target.open("xb") as output:
                shutil.copyfileobj(source, output)
    if not (destination / "index.html").is_file():
        raise ValueError("Missing index.html")


def stage(bucket, release, root, digest):
    filename = "web.tar" if root == WEB else "app.jar"
    releases = root / "releases"
    final = releases / release
    if final.exists():
        raise ValueError("Release already exists")
    with tempfile.TemporaryDirectory(dir=releases) as folder:
        archive = Path(folder) / filename
        download(bucket, f"releases/{release}/{filename}", archive, digest)
        content = Path(folder) / "content"
        content.mkdir()
        if root == WEB:
            unpack_web(archive, content)
        else:
            archive.rename(content / filename)
            (content / filename).chmod(0o644)
        content.rename(final)
    return final


def activate(root, target):
    current = root / "current"
    if target is None:
        current.unlink(missing_ok=True)
        return
    with tempfile.TemporaryDirectory(dir=root) as folder:
        link = Path(folder) / "next"
        link.symlink_to(target)
        link.replace(current)


def check_health():
    for _ in range(30):
        try:
            with urlopen("http://127.0.0.1:8080/actuator/health", timeout=2) as response:
                if json.load(response).get("status") == "UP":
                    return
        except (URLError, TimeoutError, ValueError):
            pass
        time.sleep(2)
    raise RuntimeError("Application failed to become healthy")


def switch(releases):
    previous = {}
    try:
        for root, target in releases.items():
            current = root / "current"
            previous[root] = current.resolve(strict=True) if current.is_symlink() else None
            if root == SERVER:
                run("systemctl", "stop", "papertrading")
            activate(root, target)
            if root == SERVER:
                run("systemctl", "start", "papertrading")
                check_health()
            elif not (current / "index.html").stat().st_size:
                raise RuntimeError("Empty web entry point")
    except Exception:
        for root, old in reversed(list(previous.items())):
            if root == SERVER:
                run("systemctl", "stop", "papertrading")
            activate(root, old)
            if root == SERVER and old:
                run("systemctl", "start", "papertrading")
                check_health()
        raise


def prune(root):
    releases = [p for p in (root / "releases").iterdir() if RELEASE.fullmatch(p.name)]
    current = (root / "current").resolve(strict=True)
    inactive = [p for p in releases if p != current]
    for path in sorted(inactive, key=lambda p: p.stat().st_mtime_ns, reverse=True)[2:]:
        shutil.rmtree(path)


def deploy(bucket, release, server, web):
    if not RELEASE.fullmatch(release) or not re.fullmatch(r"[a-z0-9-]{3,63}", bucket):
        raise ValueError("Invalid release or bucket")
    targets = {root: value for root, value in [(SERVER, server), (WEB, web)] if value != "skip"}
    if not targets or not all(DIGEST.fullmatch(value) for value in targets.values()):
        raise ValueError("Invalid artifact selection")
    if SERVER in targets:
        prepare_service()
    releases = {}
    try:
        for root, digest in targets.items():
            releases[root] = stage(bucket, release, root, digest)
        switch(releases)
    except Exception:
        for root, path in releases.items():
            if (root / "current").resolve() != path:
                shutil.rmtree(path)
        raise
    for root in releases:
        prune(root)


if __name__ == "__main__":
    os.umask(0o022)
    with open("/run/papertrading-deploy.lock", "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        deploy(*sys.argv[1:])
