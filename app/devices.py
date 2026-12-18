"""Local pairing authority. Only digests persist on disk."""
import argparse
import hashlib
import hmac
import secrets
import sqlite3
import time
from contextlib import contextmanager, closing
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / ".devices"


@contextmanager
def database():
    ROOT.mkdir(mode=0o700, exist_ok=True)
    with closing(sqlite3.connect(ROOT / "devices.db")) as db, db:
        db.execute("CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, digest TEXT UNIQUE, client TEXT, created INTEGER)")
        db.execute("CREATE TABLE IF NOT EXISTS pending (digest TEXT, expires INTEGER, attempts INTEGER)")
        yield db


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def issue():
    code = secrets.token_hex(6).upper()
    with database() as db:
        db.execute("DELETE FROM pending")
        db.execute("INSERT INTO pending VALUES (?, ?, 5)", (digest(code), int(time.time())+60))
    return code


def exchange(code, client):
    with database() as db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT * FROM pending").fetchone()
        if not row or row[1] <= time.time() or row[2] <= 0:
            return None
        if not hmac.compare_digest(row[0], digest(code.strip().upper())):
            db.execute("UPDATE pending SET attempts=attempts-1")
            return None
        db.execute("DELETE FROM pending")
        token = "md_" + secrets.token_urlsafe(32)
        device = secrets.token_hex(8)
        db.execute("INSERT INTO devices VALUES (?,?,?,?)", (device,digest(token),client,int(time.time())))
        return {"token": token, "id": device}


def identify(token):
    if not token.startswith("md_"):
        return None
    with database() as db:
        row = db.execute("SELECT id FROM devices WHERE digest=?", (digest(token),)).fetchone()
        return row[0] if row else None


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("pair")
    commands.add_parser("devices")
    commands.add_parser("revoke").add_argument("id")
    args = parser.parse_args()
    if args.action == "pair":
        print("Pairing code (60 seconds):", issue())
        return
    with database() as db:
        if args.action == "devices":
            for row in db.execute("SELECT id,client,datetime(created,'unixepoch') FROM devices"):
                print(*row, "UTC")
        elif db.execute("DELETE FROM devices WHERE id=?", (args.id,)).rowcount:
            print("Revoked", args.id)
        else:
            parser.error("Unknown device")


if __name__ == "__main__":
    main()
