#!/usr/bin/env bash
# Run once from a reviewed checkout as the EC2 administrator, never as part of a release.
set -euo pipefail
cd "$(dirname "$0")"
[[ $EUID == 0 ]] || { echo 'Run with sudo'; exit 1; }
command -v aws python3 java nginx
if ! id papertrading >/dev/null 2>&1; then
  useradd --system --user-group --home-dir /var/lib/papertrading --shell /sbin/nologin papertrading
fi
install -d -o papertrading -g papertrading -m 750 /var/lib/papertrading
for root in /opt/papertrading /var/www/papertrading; do
  [[ ! -L $root && ! -L $root/releases ]]
  install -d -o root -g root -m 755 "$root" "$root/releases"
done
install -d -m 755 /usr/local/lib/papertrading
install -m 644 papertrading.service release.py /usr/local/lib/papertrading/
if [[ ! -e /etc/papertrading.env ]]; then
  install -o root -g root -m 600 /dev/null /etc/papertrading.env
fi
echo 'Check /etc/papertrading.env and the Nginx document root before enabling deployments.'
