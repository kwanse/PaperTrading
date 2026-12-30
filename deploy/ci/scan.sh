#!/usr/bin/env bash
set -euo pipefail

tools=$(mktemp -d)
trap 'rm -rf "$tools"' EXIT
archive=trivy_0.77.0_Linux-64bit.tar.gz
digest=c9504e6ff8184b91e8e7266c84ad8538f76347f1e5488e07cb083855883cd9a6
curl -fsSL --retry 3 "https://github.com/aquasecurity/trivy/releases/download/v0.77.0/$archive" \
  -o "$tools/trivy.tgz"
echo "$digest  $tools/trivy.tgz" | sha256sum -c -
tar xzf "$tools/trivy.tgz" -C "$tools" trivy

case "$1" in
  source)
    if git ls-files | grep -Ei '(^|/)\.env($|\.)|\.(key|pem|p12|pfx|env)$' | grep -vE '/?\.env\.example$'; then
      echo '::error::Remove private keys and local environment files from Git'
      exit 1
    fi
    "$tools/trivy" fs --scanners secret --exit-code 1 --no-progress --skip-dirs .git .
    ;;
  server)
    "$tools/trivy" rootfs --scanners vuln --list-all-pkgs --severity HIGH,CRITICAL \
      --no-progress --format json --output "$tools/report.json" backend
    python3 deploy/ci/check_jar.py "$tools/report.json"
    ;;
  *) exit 2 ;;
esac
