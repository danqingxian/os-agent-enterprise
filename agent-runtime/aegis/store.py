"""Small synchronous transactions on the single runtime event loop. No await inside a transaction."""

import json
import sqlite3
from datetime import UTC, datetime, timedelta
from pathlib import Path


def now(seconds=0):
    return (
        (datetime.now(UTC) + timedelta(seconds=seconds))
        .isoformat(timespec="milliseconds")
        .replace("+00:00", "Z")
    )


def dump(obj):
    return json.dumps(obj, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


class Store:
    def __init__(self, folder: Path):
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.db = sqlite3.connect(folder / "runtime.sqlite3", timeout=3)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            PRAGMA foreign_keys=ON;
            CREATE TABLE IF NOT EXISTS runs(
                id TEXT PRIMARY KEY, owner TEXT NOT NULL, status TEXT NOT NULL,
                created TEXT NOT NULL, updated TEXT NOT NULL, body TEXT NOT NULL);
            CREATE INDEX IF NOT EXISTS runs_owner ON runs(owner, updated DESC);
            CREATE TABLE IF NOT EXISTS events(
                run_id TEXT NOT NULL REFERENCES runs(id), seq INTEGER NOT NULL, json TEXT NOT NULL,
                PRIMARY KEY(run_id, seq));
            CREATE TABLE IF NOT EXISTS workflow(id TEXT PRIMARY KEY, json TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS enabled(id TEXT PRIMARY KEY, active INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS audit(at TEXT, actor TEXT, action TEXT, target TEXT);
        """)

    def close(self):
        self.db.close()

    def get(self, key):
        row = self.db.execute("SELECT body FROM runs WHERE id=?", (key,)).fetchone()
        return json.loads(row[0]) if row else None

    def ids(self, status):
        return [r[0] for r in self.db.execute("SELECT id FROM runs WHERE status=?", (status,))]

    def recent(self, user, all_runs=False, approver=False):
        return [
            json.loads(r[0])
            for r in self.db.execute(
                """WITH recent AS (
                       SELECT body, updated FROM runs
                       WHERE (owner=? OR ?) AND status!='WAITING_APPROVAL'
                       ORDER BY updated DESC LIMIT 80
                   )
                   SELECT body,updated FROM recent UNION ALL
                   SELECT body,updated FROM runs
                   WHERE status='WAITING_APPROVAL' AND (owner=? OR ? OR ?)
                   ORDER BY updated DESC""",
                (user, all_runs, user, all_runs, approver),
            )
        ]

    def events(self, key, after=0):
        return [
            json.loads(r[0])
            for r in self.db.execute(
                "SELECT json FROM events WHERE run_id=? AND seq>? ORDER BY seq", (key, after)
            )
        ]

    def save(self, run, kind, message, data=None, expected=None):
        """Persist state and its event atomically. Conditional transitions win only once."""
        key = run["id"]
        run["updatedAt"] = now()
        run["_seq"] = run.get("_seq", 0) + 1
        event = {
            "seq": run["_seq"],
            "at": run["updatedAt"],
            "kind": kind,
            "message": message,
            "data": data or {},
        }
        with self.db:
            if expected is None:
                self.db.execute(
                    "INSERT INTO runs VALUES(?,?,?,?,?,?)",
                    (key, run["_owner"], run["status"], run["createdAt"], run["updatedAt"], dump(run)),
                )
            else:
                n = self.db.execute(
                    "UPDATE runs SET status=?,updated=?,body=? WHERE id=? AND status=? AND json_extract(body,'$._seq')=?",
                    (run["status"], run["updatedAt"], dump(run), key, expected, run["_seq"] - 1),
                ).rowcount
                if n != 1:
                    raise Conflict("任务已更新，请刷新")
            self.db.execute("INSERT INTO events VALUES(?,?,?)", (key, run["_seq"], dump(event)))

    def enabled(self, key, default):
        row = self.db.execute("SELECT active FROM enabled WHERE id=?", (key,)).fetchone()
        return bool(row[0]) if row else default

    def toggle(self, key, on, actor):
        with self.db:
            self.db.execute("INSERT OR REPLACE INTO enabled VALUES(?,?)", (key, int(on)))
            self.audit(actor, "enable" if on else "disable", key)

    def audit(self, actor, action, key):
        self.db.execute("INSERT INTO audit VALUES(?,?,?,?)", (now(), actor, action, key))

    def workflows(self):
        return [json.loads(r[0]) for r in self.db.execute("SELECT json FROM workflow ORDER BY id")]

    def add(self, item, actor):
        with self.db:
            if not self.db.execute(
                "INSERT OR IGNORE INTO workflow VALUES(?,?)", (item["id"], dump(item))
            ).rowcount:
                raise Conflict("工作流标识已存在")
            self.audit(actor, "register", item["id"])

    def delete(self, key, actor):
        with self.db:
            if not self.db.execute("DELETE FROM workflow WHERE id=?", (key,)).rowcount:
                raise KeyError(key)
            self.audit(actor, "delete", key)


class Conflict(Exception):
    pass
