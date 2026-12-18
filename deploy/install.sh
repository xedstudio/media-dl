#!/usr/bin/env bash
# Installs and starts media-dl as a systemd service.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -d .venv ] || ./setup.sh
install -m 644 deploy/media-dl.service /etc/systemd/system/media-dl.service
[ -f /etc/media-dl.env ] || install -m 600 deploy/media-dl.env.example /etc/media-dl.env
systemctl daemon-reload
systemctl enable --now media-dl
sleep 2
systemctl --no-pager --lines=5 status media-dl || true
