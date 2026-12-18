#!/usr/bin/env bash
# Starts media-dl.
set -euo pipefail
cd "$(dirname "$0")"

if [ ! -d .venv ]; then
  echo "Running first-time setup..."
  ./setup.sh
fi

export HOST="${HOST:-127.0.0.1}"
export PORT="${PORT:-8765}"

exec .venv/bin/python -m app.server
