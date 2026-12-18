#!/usr/bin/env bash
# Installs dependencies (python venv + yt-dlp + gallery-dl + ffmpeg).
set -euo pipefail
cd "$(dirname "$0")"

command -v ffmpeg >/dev/null 2>&1 || {
  echo "Installing ffmpeg..."
  apt-get update -qq && apt-get install -y --no-install-recommends ffmpeg
}

python3 -m venv .venv
.venv/bin/pip install --upgrade pip >/dev/null
.venv/bin/pip install -r requirements.txt

mkdir -p downloads cookies
echo "Setup complete. Start with: ./run.sh"
