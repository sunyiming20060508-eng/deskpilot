"""Run before sample tests/evaluation, against disposable CI PostgreSQL and Redis."""
import json
import os
import secrets
import socket
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path

import httpx
import psycopg

ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"


def free_port():
    with socket.socket() as sock:
        sock.bind((HOST, 0))
        return sock.getsockname()[1]


@contextmanager
def service(command, env, health):
    with subprocess.Popen(command, env=env, cwd=ROOT / "ai-engine") as proc:
        try:
            deadline = time.monotonic() + 60
            with httpx.Client(trust_env=False, timeout=2) as client:
                while proc.poll() is None and time.monotonic() < deadline:
                    try:
                        response = client.get(health)
                    except httpx.TransportError:
                        response = None
                    if response is not None and response.is_success:
                        yield response.json()
                        return
                    time.sleep(0.3)
            raise RuntimeError(f"Service failed to start: {health}, exit={proc.poll()}")
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()


def api(client, path, data=None, token=None, method="POST"):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    res = client.request(method, path, json=data, headers=headers)
    if not res.is_success:
        raise RuntimeError(f"{path}: {res.status_code} {res.json().get('message')}")
    return res.json()["data"]


def login(client, password, name):
    return api(client, "auth/login", dict(tenantCode="firstcheck", identifier=name, password=password))["accessToken"]


def verify(client, db, password):
    group, = db.execute("SELECT id FROM sys_skill_group").fetchone()
    if db.execute("SELECT count(*) FROM sys_tenant").fetchone()[0] != 1:
        raise RuntimeError("Expected only the bootstrapped tenant")
    for table in ("kb_document", "ai_kb_chunks", "tkt_ticket"):
        if db.execute(f"SELECT 1 FROM {table} LIMIT 1").fetchone():
            raise RuntimeError(f"Expected empty {table}")

    admin = login(client, password, "admin")
    api(client, "admin/users", dict(username="firstuser", email="first@example.org", displayName="首问客户",
                            role="CUSTOMER", password=password, maxConcurrentTickets=0), admin)
    api(client, "admin/service-categories", dict(categoryCode="PRINT", name="打印服务", sortOrder=1,
                                         active=True), admin, "PUT")
    api(client, "admin/routing-rules", dict(name="打印服务", category="PRINT", keywords=["打印"],
                                    targetSkillGroupId=group, defaultPriority="P2",
                                    autoAiEnabled=True, ruleOrder=1), admin)
    customer = login(client, password, "firstuser")
    question = "打印机如何设置双面打印"
    marker = "蓝杉双面预设"
    article = api(client, "admin/kb/documents", dict(
        docCode="FIRST-PRINT", title=question, category="PRINT", status="PUBLISHED",
        content=f"{question}？打开打印机设置，选择打印首选项，选择{marker}，确认保存后即可双面打印。"), admin)
    if not article["vectorSynced"]:
        raise RuntimeError("First publish did not sync: " + article["syncMessage"])
    doc = article["document"]
    if not db.execute("SELECT 1 FROM ai_kb_chunks WHERE doc_id = %s", (doc["id"],)).fetchone():
        raise RuntimeError("Publish reported success without an indexed chunk")

    ticket = api(client, "portal/tickets", dict(title=question, description=question, category="PRINT",
                                        priority="P2", requestHuman=False), customer)
    if ticket["ownerMode"] != "AI_AUTO":
        raise RuntimeError("First question did not enter AI routing")
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        messages = api(client, f"portal/tickets/{ticket['id']}/messages", token=customer, method="GET")
        for msg in messages:
            if msg["senderType"] != "AI":
                continue
            citations = json.loads(msg["citationsJson"] or "[]")
            if marker not in msg["content"] or not citations or citations[0]["docCode"] != doc["docCode"]:
                raise RuntimeError("First AI reply missing the article text or citation")
            print("FIRST QUESTION PASSED: empty DB -> publish -> customer ticket -> cited AI reply")
            return ticket["id"]
        time.sleep(0.5)
    raise RuntimeError("No customer-visible AI reply to first ticket within 35 seconds")


def application_env(pg_port, redis_port, pg_password, password):
    java_port, ai_port = free_port(), free_port()
    while ai_port == java_port:
        ai_port = free_port()
    java = f"http://{HOST}:{java_port}"
    ai = f"http://{HOST}:{ai_port}"
    return dict(os.environ, POSTGRES_HOST=HOST, POSTGRES_PORT=str(pg_port),
               POSTGRES_USER="deskpilot", POSTGRES_PASSWORD=pg_password,
               REDIS_HOST=HOST, REDIS_PORT=str(redis_port), POSTGRES_DB="deskpilot_first_question", SERVER_PORT=str(java_port),
               SPRING_PROFILES_ACTIVE="prod", FLYWAY_LOCATIONS="classpath:db/prod,classpath:db/common",
               DESKPILOT_DEPLOYMENT_MODE="FULL_AI", DESKPILOT_BOOTSTRAP_TENANT_CODE="firstcheck",
               DESKPILOT_BOOTSTRAP_ADMIN_USERNAME="admin", DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD=password,
               JWT_SECRET=secrets.token_hex(32), INTERNAL_HMAC_SECRET=secrets.token_hex(32),
               LLM_MOCK_MODE="true", ENABLE_STREAM_WORKER="true", AI_ENGINE_BASE_URL=ai,
               JAVA_SERVER_BASE_URL=java, NO_PROXY=HOST, REDIS_PASSWORD="", PYTHONUTF8="1")


@contextmanager
def server(env):
    jar, = (ROOT / "server/target").glob("deskpilot-server-*.jar")
    url = env["JAVA_SERVER_BASE_URL"]
    with service(["java", "-jar", str(jar), "--logging.level.root=WARN"], env, url + "/actuator/health"):
        with httpx.Client(base_url=url + "/api/v1/", trust_env=False, timeout=20) as client:
            yield client


@contextmanager
def engine(env):
    with service([sys.executable, "-m", "uvicorn", "app.main:app", "--host", HOST,
                  "--port", env["AI_ENGINE_BASE_URL"].split(":")[-1], "--no-access-log"],
                 env, env["AI_ENGINE_BASE_URL"] + "/ready") as ready:
        if not ready["mock_mode"] or ready["index_sync"]["status"] != "OK":
            raise RuntimeError("Expected offline AI with successful index initialization")
        yield ready["index_sync"]


def main():
    if os.environ.get("POSTGRES_HOST") != HOST or os.environ.get("REDIS_HOST") != HOST:
        raise RuntimeError("Use disposable local CI services")
    pg = dict(host=HOST, port=os.environ["POSTGRES_PORT"], user=os.environ["POSTGRES_USER"],
              password=os.environ["POSTGRES_PASSWORD"], autocommit=True)
    with psycopg.connect(**pg, dbname="postgres") as conn:
        conn.execute("CREATE DATABASE deskpilot_first_question")

    password = "Test9!" + secrets.token_hex(12)
    env = application_env(pg["port"], os.environ["REDIS_PORT"], pg["password"], password)
    with server(env) as client, engine(env), psycopg.connect(**pg, dbname=env["POSTGRES_DB"]) as db:
        verify(client, db, password)


if __name__ == "__main__":
    main()
