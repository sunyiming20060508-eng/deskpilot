"""D06 cross-service acceptance. Run only against the disposable CI services."""
import os
import secrets
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier

import psycopg
from psycopg import sql

from check_first_question import HOST, api, application_env, engine, login, server


def verify(client, db, env, password):
    admin = login(client, password, "admin")
    for name, role in (("customerqa", "CUSTOMER"), ("reviewer", "SUPERVISOR")):
        api(client, "admin/users", dict(username=name, email=name + "@example.org", displayName=name,
            role=role, password=password, maxConcurrentTickets=0 if role == "CUSTOMER" else 5), admin)
    reviewer = login(client, password, "reviewer")
    customer = login(client, password, "customerqa")
    api(client, "admin/service-categories", dict(categoryCode="PRINT", name="打印服务", sortOrder=1,
                                               active=True), admin, "PUT")
    api(client, "agent/heartbeat", {}, admin)

    def ticket():
        return api(client, "portal/tickets", dict(title="如何设置双面打印", description="请问如何设置双面打印并保存为默认选项？",
                   category="PRINT", priority="P2", requestHuman=True), customer)["id"]

    def get(path):
        return api(client, path, token=reviewer, method="GET")

    pending = ticket()
    approval, = db.execute("""
        INSERT INTO tool_approval_request(tenant_id,ticket_id,thread_id,tool_name,args_json,risk_level,
                                          status,idempotency_key,requested_by)
        SELECT tenant_id,id,'check-d06','upgrade_api_quota','{}','HIGH','PENDING','check-d06','AI'
        FROM tkt_ticket WHERE id=%s RETURNING id
    """, (pending,)).fetchone()
    queue = "agent/approvals/page?status="
    assert get(queue + "PENDING")["items"][0]["id"] == approval
    gate = Barrier(2)

    def decide(token, action):
        gate.wait(timeout=5)
        return client.post(f"agent/approvals/{approval}/{action}",
                           headers={"Authorization": "Bearer " + token}, json={}).status_code

    with ThreadPoolExecutor(2) as pool:
        futures = [pool.submit(decide, admin, "approve"), pool.submit(decide, reviewer, "reject")]
        assert sorted(f.result() for f in futures) == [200, 409]
    assert db.execute("""
        SELECT count(*) FROM tkt_event_log WHERE ticket_id=%s
        AND event_type IN ('APPROVAL_APPROVED','APPROVAL_REJECTED')
    """, (pending,)).fetchone() == (1,)
    assert get(queue + "PENDING")["total"] == 0
    assert get(queue + "APPROVED")["total"] + get(queue + "COMPLETED")["total"] == 1
    print("D06 concurrent approve/reject: 200 + 409, one decision")

    tid = ticket()
    path = f"agent/tickets/{tid}/"
    api(client, path + "messages", dict(visibility="PUBLIC",
        content="您好，请在打印偏好设置中选择长边翻转，勾选双面打印，再点击保存为默认预设即可。"), admin)
    for action in ("resolve", "close"):
        api(client, path + action, {}, admin)
    trigger = f"admin/qa/tickets/{tid}/trigger"
    todo = "admin/qa/unaudited"
    assert get(todo)["items"][0]["qaStatus"] == "NOT_RUN"
    assert not api(client, trigger, {}, reviewer)["triggered"]
    assert get(todo)["items"][0]["qaStatus"] == "FAILED"
    assert get("admin/qa/audits")["total"] == 0
    with engine(env):
        for _ in range(2):
            result = api(client, trigger, {}, reviewer)
            assert result["triggered"], result["message"]
            assert get(todo)["total"] == 0
            audits = get("admin/qa/audits")
            assert audits["total"] == 1 and audits["items"][0]["ticketId"] == tid
            assert db.execute("SELECT count(*) FROM kb_faq_draft WHERE source_ticket_id=%s", (tid,)).fetchone() == (1,)
    assert db.execute("SELECT status FROM ai_qa_run WHERE ticket_id=%s ORDER BY id", (tid,)).fetchall() == [
        ("FAILED",), ("SUCCEEDED",), ("SUCCEEDED",)]
    print("D06 offline -> retry -> repeat: 3 attempts, 1 audit, 1 FAQ, 0 unaudited")


def main():
    if os.environ.get("POSTGRES_HOST") != HOST or os.environ.get("REDIS_HOST") != HOST:
        raise RuntimeError("Use disposable local CI services")
    pg = dict(host=HOST, port=os.environ["POSTGRES_PORT"], user=os.environ["POSTGRES_USER"],
              password=os.environ["POSTGRES_PASSWORD"], autocommit=True)
    password = "Test9!" + secrets.token_hex(12)
    env = application_env(pg["port"], os.environ["REDIS_PORT"], pg["password"], password)
    # Keep the automatic consumer off so it cannot race the manual recovery test.
    env.update(POSTGRES_DB="deskpilot_d06_" + secrets.token_hex(5), ENABLE_STREAM_WORKER="false")
    with psycopg.connect(**pg, dbname="postgres") as conn:
        conn.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(env["POSTGRES_DB"])))
    with server(env) as client, psycopg.connect(**pg, dbname=env["POSTGRES_DB"]) as db:
        verify(client, db, env, password)


if __name__ == "__main__":
    main()
