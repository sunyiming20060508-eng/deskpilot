"""Disposable Docker dependencies, local JAR and actual AI worker with mock inference."""
import json
import math
import secrets
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from threading import Barrier

import psycopg

from check_first_question import HOST, api, application_env, engine, login, server, verify


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def container(stack, image, port, *options):
    cid = docker("run", "--rm", "-d", "-p", f"{HOST}::{port}", *options, image)
    stack.callback(docker, "rm", "-f", cid)
    return int(docker("port", cid, str(port)).split(":")[-1])


def wait_for(check, timeout=40):
    start = time.perf_counter()
    while time.perf_counter() - start < timeout:
        if check():
            return round(time.perf_counter() - start, 2)
        time.sleep(0.25)
    raise TimeoutError(check)


def exercise(client, db, env, password):
    with engine(env):
        verify(client, db, password)
    admin = login(client, password, "admin")
    tokens = []
    for i in range(8):
        name = f"reader{i}"
        api(client, "admin/users", dict(username=name, email=f"{name}@example.org", displayName=name,
            role="CUSTOMER", password=password, maxConcurrentTickets=0), admin)
        tokens.append(login(client, password, name))

    def submit(token):
        question = "打印机如何设置双面打印"
        ticket = api(client, "portal/tickets", dict(title=question, description=question,
            category="PRINT", priority="P2", requestHuman=False), token)
        assert ticket["ownerMode"] == "AI_AUTO"
        return ticket["id"]

    ids = [submit(token) for token in tokens]

    def degraded():
        return all(api(client, f"portal/tickets/{key}", token=token, method="GET")["status"] == "QUEUED"
                   for key, token in zip(ids, tokens))

    report = dict(users=len(ids), offline_queue_wait_s=wait_for(degraded))
    assert db.execute("SELECT count(DISTINCT ticket_id) FROM tkt_event_log WHERE ticket_id=ANY(%s) "
                      "AND event_type='AI_DEGRADED_TO_HUMAN'", (ids,)).fetchone()[0] == len(ids)

    def replies(key, token):
        messages = api(client, f"portal/tickets/{key}/messages", token=token, method="GET")
        return [m for m in messages if m["senderType"] == "AI"]

    with engine(env):
        key = submit(tokens[0])
        report["new_reply_wait_s"] = wait_for(lambda: replies(key, tokens[0]))
        reply, = replies(key, tokens[0])
        assert json.loads(reply["citationsJson"])[0]["docCode"] == "FIRST-PRINT"
        barrier = Barrier(len(ids))
        duration = 120

        def reader(pair):
            ticket, token = pair
            samples = []
            barrier.wait(timeout=10)
            end = time.perf_counter() + duration
            while time.perf_counter() < end:
                start = time.perf_counter()
                data = api(client, f"portal/tickets/{ticket}", token=token, method="GET")
                assert data["id"] == ticket and data["status"] == "QUEUED"
                samples.append((time.perf_counter() - start) * 1000)
                time.sleep(0.1)
            return samples

        with ThreadPoolExecutor(len(ids)) as pool:
            series = list(pool.map(reader, zip(ids, tokens)))
        values = sorted(v for row in series for v in row)
        assert all(not replies(ticket, token) for ticket, token in zip(ids, tokens))
        assert len(replies(key, tokens[0])) == 1
        report.update(seconds=duration, requests=len(values), by_user=list(map(len, series)),
                      errors=0, stale_public_replies=0, recovered_cited_replies=1,
                      ms={f"p{p}": round(values[math.ceil(len(values)*p/100)-1], 2) for p in (50, 95, 99, 100)})
        return report


def main():
    with ExitStack() as stack:
        pwd = secrets.token_hex(16)
        pg = container(stack, "pgvector/pgvector:pg16", 5432, "-e", "POSTGRES_USER=deskpilot",
                       "-e", "POSTGRES_DB=deskpilot_first_question", "-e", f"POSTGRES_PASSWORD={pwd}")
        redis = container(stack, "redis:7-alpine", 6379)
        password = "Test9!" + secrets.token_hex(12)
        env = application_env(pg, redis, pwd, password)
        env.update(AI_TRIAGE_TIMEOUT_SECONDS="10", SERVER_ADDRESS=HOST)
        with server(env) as client, psycopg.connect(host=HOST, port=pg, user="deskpilot",
                password=pwd, dbname=env["POSTGRES_DB"], autocommit=True) as db:
            report = exercise(client, db, env, password)
    print(json.dumps(report))


if __name__ == "__main__":
    main()
