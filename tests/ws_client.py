"""Example WebSocket client: starts a download and prints events until it finishes.

Usage: .venv/bin/python tests/ws_client.py "URL" [ws://127.0.0.1:8765/api/ws]
"""
import asyncio
import json
import sys

import websockets


async def main(url: str, ws_url: str) -> int:
    async with websockets.connect(ws_url) as ws:
        print("<-", json.loads(await ws.recv())["type"])  # first message: snapshot
        await ws.send(json.dumps({"action": "download", "url": url, "ref": "r1"}))
        mine: set[str] = set()
        while True:
            msg = json.loads(await asyncio.wait_for(ws.recv(), 120))
            if msg["type"] == "submitted":
                mine = {j["id"] for j in msg["jobs"]}
                print("<- submitted", mine)
            elif msg["type"] == "job" and msg["job"]["id"] in mine:
                j = msg["job"]
                print(f"<- job {j['id']} {j['status']:<10} {j['progress']:5.1f}% {j['stage']}")
                if j["status"] in ("done", "error", "cancelled"):
                    print("   files:", j["links"] or j["error"])
                    return 0 if j["status"] == "done" else 1
            elif msg["type"] == "error":
                print("<- error", msg)
                return 1


if __name__ == "__main__":
    ws = sys.argv[2] if len(sys.argv) > 2 else "ws://127.0.0.1:8765/api/ws"
    sys.exit(asyncio.run(main(sys.argv[1], ws)))
