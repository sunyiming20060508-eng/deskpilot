"""D08: exercise a coordinated backup on disposable local Docker instances only."""
import json
import secrets
import subprocess
import time
from contextlib import ExitStack, contextmanager

import psycopg
import redis

from check_first_question import HOST, api, application_env, engine, login, server, verify

DATABASE = "deskpilot_first_question"
STREAM = "deskpilot:events:ticket"
KEYS = (STREAM, STREAM + ":dlq", "deskpilot:sla:warn", "deskpilot:sla:breach")
TABLES = ("sys_tenant", "sys_user", "tkt_ticket", "tkt_message", "tkt_event_log",
          "tool_approval_request", "kb_document", "outbox_event")


def docker(*args, data=None):
    return subprocess.run(["docker", *args], input=data, stdout=subprocess.PIPE,
                          check=True, timeout=60).stdout


def wait_for(check, description, timeout=35):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if check():
            return
        time.sleep(0.25)
    raise RuntimeError("Timed out: " + description)


@contextmanager
def container(image, port, *options):
    cid = docker("run", "--rm", "-d", "--label", "deskpilot.check=recovery",
                 "-p", f"{HOST}::{port}", *options, image).decode().strip()
    try:
        yield cid, int(docker("port", cid, str(port)).decode().split(":")[-1])
    finally:
        docker("stop", cid)


class Site:
    def __init__(self, stack, password):
        pg_password = secrets.token_hex(16)
        self.pg, pg_port = stack.enter_context(container(
            "pgvector/pgvector:pg16", 5432, "-e", "POSTGRES_USER=deskpilot",
            "-e", f"POSTGRES_DB={DATABASE}", "-e", f"POSTGRES_PASSWORD={pg_password}"))
        _, redis_port = stack.enter_context(container("redis:7-alpine", 6379))
        self.cache = stack.enter_context(redis.Redis(host=HOST, port=redis_port, socket_timeout=5))
        self.env = application_env(pg_port, redis_port, pg_password, password)

        def ready():
            try:
                with self.connect():
                    return self.cache.ping()
            except (psycopg.OperationalError, redis.ConnectionError):
                return False
        wait_for(ready, "database startup")

    def connect(self):
        return psycopg.connect(host=HOST, port=self.env["POSTGRES_PORT"], dbname=DATABASE,
                               user="deskpilot", password=self.env["POSTGRES_PASSWORD"],
                               autocommit=True, connect_timeout=3)

    def snapshot(self):
        with self.connect() as db:
            return {table: db.execute(f"SELECT to_jsonb(t) FROM {table} t ORDER BY id").fetchall()
                    for table in TABLES}

    def backlog(self):
        group, = self.cache.xinfo_groups(STREAM)
        return group["lag"], group["pending"]


def submit(client, customer, human=False):
    return api(client, "portal/tickets", dict(title="打印机如何设置双面打印",
               description="打印机如何设置双面打印", category="PRINT",
               priority="P2", requestHuman=human), customer)["id"]


def prepare(site, password):
    with server(site.env) as client, site.connect() as db:
        with engine(site.env):
            first = verify(client, db, password)
            wait_for(lambda: site.backlog() == (0, 0), "first ticket acknowledged")

        customer = login(client, password, "firstuser")
        admin = login(client, password, "admin")

        manual = submit(client, customer, human=True)
        api(client, f"agent/tickets/{manual}/messages",
            dict(visibility="PUBLIC", content="人工已接单"), admin)
        # Synthetic approval history only. Do not call external tools during this drill.
        db.execute("""
            INSERT INTO tool_approval_request
                (tenant_id, ticket_id, thread_id, tool_name, args_json, risk_level,
                 status, idempotency_key, requested_by)
            SELECT tenant_id, id, 'recovery-' || stage, 'upgrade_qps', '{"qps":200}'::jsonb,
                   'MEDIUM', stage, 'drill-' || stage, 'AI'
            FROM tkt_ticket CROSS JOIN (VALUES ('PENDING'), ('REJECTED')) a(stage)
            WHERE id = %s
        """, (manual,))
        queued = [submit(client, customer) for _ in range(2)]
        wait_for(lambda: not db.execute(
            "SELECT 1 FROM outbox_event WHERE status <> 'PUBLISHED'").fetchone(), "outbox relay")
        lag, pending = site.backlog()
        if pending or lag < len(queued):
            raise RuntimeError("Expected unconsumed events with worker stopped")
        print(f"Source stream lag={lag}, pending={pending}", flush=True)
        return first, manual, queued


def validate(client, site, password, first, manual, queued):
    customer = login(client, password, "firstuser")
    admin = login(client, password, "admin")
    page = api(client, "agent/approvals/page?status=PENDING&page=1&size=10", token=admin, method="GET")
    if page["pendingCount"] != 1 or page["items"][0]["ticketId"] != manual:
        raise RuntimeError("Pending approval not available after restore")

    def messages(ticket):
        return api(client, f"portal/tickets/{ticket}/messages", token=customer, method="GET")

    wait_for(lambda: site.backlog() == (0, 0), "drain stream")
    if site.cache.xlen(STREAM + ":dlq"):
        raise RuntimeError("Dead-letter stream is not empty")
    for ticket in [first, *queued]:
        replies = [m for m in messages(ticket) if m["senderType"] == "AI"]
        if len(replies) != 1 or "蓝杉双面预设" not in replies[0]["content"] or (
                json.loads(replies[0]["citationsJson"])[0]["docCode"] != "FIRST-PRINT"):
            raise RuntimeError(f"Incorrect reply count or evidence for ticket {ticket}: {len(replies)}")
    if [m["content"] for m in messages(manual) if m["senderType"] in ("AGENT", "AI")] != ["人工已接单"]:
        raise RuntimeError("Manual reply missing or duplicated")


def main():
    password = "Test9!" + secrets.token_hex(12)
    with ExitStack() as stack:
        source = Site(stack, password)
        target = Site(stack, password)
        first, manual, queued = prepare(source, password)
        # All writers are stopped. Copy operational keys only, never a whole Redis database.
        before = source.snapshot()
        if not all(before.values()):
            raise RuntimeError("Empty business fixture")
        print("Rows:", {k: len(v) for k, v in before.items()}, flush=True)
        start = time.monotonic()
        dump = docker("exec", source.pg, "pg_dump", "-U", "deskpilot", "-Fc",
                      "--exclude-table-data=public.ai_kb_chunks", DATABASE)
        keys = {key: source.cache.dump(key) for key in KEYS}
        backup = time.monotonic()
        docker("exec", "-i", target.pg, "pg_restore", "--exit-on-error", "--single-transaction",
               "--no-owner", "-U", "deskpilot", "-d", DATABASE, data=dump)
        for key, blob in keys.items():
            if blob is not None:
                target.cache.restore(key, 0, blob)
        restored = time.monotonic()
        if target.cache.xrange(STREAM) != source.cache.xrange(STREAM):
            raise RuntimeError("Restored stream differs from source")
        for key in KEYS[2:]:
            if target.cache.zrange(key, 0, -1, withscores=True) != source.cache.zrange(key, 0, -1, withscores=True):
                raise RuntimeError(f"Restored SLA schedule differs: {key}")
        if target.snapshot() != before or target.backlog() != source.backlog():
            raise RuntimeError("Restored data or stream position mismatch")
        with target.connect() as db:
            if db.execute("SELECT COUNT(*) FROM ai_kb_chunks").fetchone()[0]:
                raise RuntimeError("Expected no index data in restore")
        print(f"Backup {backup-start:.2f}s, restore {restored-backup:.2f}s, rows identical", flush=True)
        for attempt in (1, 2):
            with server(target.env) as client, engine(target.env) as sync:
                if sync["synced_docs"] != (1 if attempt == 1 else 0):
                    raise RuntimeError(f"Unexpected index initialization: {sync}")
                if attempt == 2:
                    customer = login(client, password, "firstuser")
                    new_id = submit(client, customer)
                    if new_id <= max(queued):
                        raise RuntimeError("Ticket sequence not restored")
                    queued.append(new_id)
                    with target.connect() as db:
                        wait_for(lambda: db.execute(
                            "SELECT 1 FROM tkt_message WHERE ticket_id = %s AND sender_type = 'AI'",
                            (new_id,)).fetchone(), "new ticket after restart")
                validate(client, target, password, first, manual, queued)
                print(f"Start {attempt}: rebuilt={sync['synced_docs']}, lag/pending/DLQ=0, "
                      f"replies verified, elapsed={time.monotonic()-start:.2f}s", flush=True)
    print("RECOVERY PASSED")


if __name__ == "__main__":
    main()
