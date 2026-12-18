#!/usr/bin/env python3
"""Command-line interface.

Examples:
    python cli.py "https://youtu.be/XXXX"
    python cli.py --audio "https://www.instagram.com/reel/XXXX/"
    python cli.py --quality 720 --list urls.txt
"""

from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

from app import core


def bar(pct: float, width: int = 28) -> str:
    filled = int(width * max(0.0, min(100.0, pct)) / 100)
    return "█" * filled + "░" * (width - filled)


def main() -> int:
    ap = argparse.ArgumentParser(description="YouTube / Instagram / X media downloader")
    ap.add_argument("url", nargs="*", help="URL(s) to download")
    ap.add_argument("--list", "-l", dest="url_file", help="File with one URL per line")
    ap.add_argument("--audio", "-a", action="store_true", help="Audio only (mp3)")
    ap.add_argument("--quality", "-q", default="1080", help="1080, 720, 480... or best")
    ap.add_argument("--output", "-o", help="Download folder (default: ./downloads)")
    args = ap.parse_args()

    if args.output:
        core.DOWNLOAD_DIR = Path(args.output).expanduser().resolve()
        core.DOWNLOAD_DIR.mkdir(parents=True, exist_ok=True)

    urls = list(args.url)
    if args.url_file:
        for line in Path(args.url_file).read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line and not line.startswith("#"):
                urls.append(line)

    if not urls:
        ap.print_help()
        return 1

    try:
        jobs = core.downloader.submit(
            urls, mode="audio" if args.audio else "video", quality=args.quality
        )
    except core.QueueFull as exc:
        print(f"Error: {exc}")
        return 1
    if not jobs:
        print("No valid URL found.")
        return 1

    print(f"\n{len(jobs)} download(s) queued -> {core.DOWNLOAD_DIR}\n")
    try:
        while True:
            rows = []
            for j in jobs:
                d = core.downloader.get(j.id)
                if not d:
                    continue
                state = {
                    "done": "✓",
                    "error": "✗",
                    "cancelled": "-",
                    "running": "↓",
                    "queued": "…",
                }.get(d["status"], "?")
                name = (d["title"] or d["url"])[:52]
                extra = ""
                if d["status"] == "running":
                    sp = core.human_size(d["speed"]) + "/s" if d["speed"] else ""
                    extra = f"{sp:>11}"
                rows.append(
                    f"  {state} [{bar(d['progress']):<28}] {d['progress']:5.1f}%  {name} {extra}"
                )
            sys.stdout.write("\x1b[H\x1b[2J")
            sys.stdout.write("\n  media-dl\n\n" + "\n".join(rows) + "\n")
            if all(
                core.downloader.get(j.id)["status"] in ("done", "error", "cancelled")
                for j in jobs
            ):
                break
            time.sleep(0.6)
    except KeyboardInterrupt:
        for j in jobs:
            core.downloader.cancel(j.id)
        print("\nCancelled.")
        return 130

    ok = 0
    for j in jobs:
        d = core.downloader.get(j.id) or {}
        if d.get("status") == "done":
            ok += 1
            print(f"\n  ✓ {d.get('title') or d['url']}")
            for f in d["files"]:
                print(f"      {core.DOWNLOAD_DIR / f}")
        else:
            print(f"\n  ✗ {d.get('url')}\n      {d.get('error', 'unknown error')}")
    print(f"\n  {ok}/{len(jobs)} completed.\n")
    return 0 if ok == len(jobs) else 2


if __name__ == "__main__":
    raise SystemExit(main())
