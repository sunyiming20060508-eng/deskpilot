"""D08. Exercise prebuilt production images in disposable Compose projects via Nginx."""
import json
import os
import re
import secrets
import shutil
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor

import httpx

from check_first_question import ROOT, api, login


COMPOSE = ["docker-compose"] if shutil.which("docker-compose") else ["docker", "compose"]
FILES = ["-f", "docker-compose.yml", "-f", "docker-compose.prod.yml"]
BUILD = "dpd08build"


def exercise(client, password, compose, assisted):
    def get(path, token):
        return api(client, path, token=token, method="GET")

    home = client.get(client.base_url.join("/admin"))
    assert home.status_code == 200 and "nginx" in home.headers["server"]
    scripts = re.findall(r'src="(/assets/[^"]+\.js)"', home.text)
    assert scripts
    for path in scripts:
        bundle = client.get(client.base_url.join(path)).raise_for_status().text
        assert not re.search(r"customer_lin|customer_song|demo-quick-accounts|DemoLoginPanel", bundle)
    tenant, = get("auth/tenants", None)
    assert tenant["name"] == "星桥图书馆"
    if chrome := os.getenv("PILOT_CHROME"):
        with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as profile:
            dom = subprocess.check_output([
                chrome, "--headless", "--no-first-run", "--disable-background-networking",
                "--user-data-dir="+profile, "--virtual-time-budget=6000", "--dump-dom",
                str(client.base_url.join("/login"))], timeout=35).decode()
            assert "星桥图书馆" in dom and "登录工作台" in dom
            assert dom.count("tenant-option-") == 1 and "演示角色快捷填充" not in dom
            print("Chrome login passed", flush=True)
    admin = login(client, password, "admin")
    caps = get("admin/capabilities", admin)
    assert caps["deploymentMode"] == ("AI_ASSIST" if assisted else "HUMAN_ONLY")
    assert not caps["autoAiAllowed"] and not caps["allowMockTools"]
    assert caps["copilotDraftAllowed"] == assisted
    assert get("admin/users", admin)["total"] == 1
    assert get("admin/analytics/report", admin)["totalCreated"] == 0
    assert len(get("admin/skill-groups", admin)) == 1

    def user(name, role):
        row = api(client, "admin/users", dict(username=name, email=name+"@example.org",
                  displayName=name, role=role, password=password,
                  maxConcurrentTickets=0 if role == "CUSTOMER" else 5), admin)
        return row["id"], login(client, password, name)

    _, supervisor = user("reviewer", "SUPERVISOR")
    groups, agents, customers = [], [], []
    categories = ["LOAN", "RETURN"]
    for i, category in enumerate(categories):
        name = ["借阅", "归还"][i]
        group = api(client, "admin/skill-groups", dict(groupCode=category, name=name, tier=1), admin)["id"]
        groups.append(group)
        uid, token = user("librarian"+str(i), "AGENT")
        agents.append((uid, token))
        customers.append(user("reader"+str(i), "CUSTOMER")[1])
        api(client, f"admin/skill-groups/{group}/members/{uid}", dict(priorityWeight=10), admin, "PUT")
        api(client, "admin/service-categories", dict(categoryCode=category, name=name,
            sortOrder=i+1, active=True), admin, "PUT")
        api(client, "admin/routing-rules", dict(name=name, category=category, keywords=[name],
            targetSkillGroupId=group, defaultPriority="P2", autoAiEnabled=False, ruleOrder=i+1), admin)
        api(client, "agent/status", dict(status="ONLINE"), token, "PATCH")
        api(client, "agent/heartbeat", {}, token)

    compose("stop", "ai-engine")

    def submit(i):
        question = ["如何延长图书借阅期限？", "如何在闭馆后归还图书？"][i]
        return api(client, "portal/tickets", dict(title=question, description=question,
                   category=categories[i], priority="P2", requestHuman=True), customers[i])["id"]

    with ThreadPoolExecutor(2) as pool:
        ids = list(pool.map(submit, range(2)))
    assert len(set(ids)) == 2
    first, second = ids
    a, b = [item[1] for item in agents]
    answers = ["您好，请登录读者中心，在当前借阅列表中选择图书，点击续借并确认新的到期日。",
               "您好，请将图书投入图书馆正门右侧的自助还书箱，次日可查看归还记录。"]
    for i, tid in enumerate(ids):
        path = f"agent/tickets/{tid}/"
        uid, token = agents[i]
        ticket = get(path[:-1], token)["ticket"]
        assert (ticket["assigneeId"], ticket["skillGroupId"]) == (uid, groups[i]), ticket
        api(client, path+"messages", dict(content=f"内部核对{i}", visibility="INTERNAL_NOTE"), token)
        api(client, path+"messages", dict(content=answers[i], visibility="PUBLIC"), token)

    path = f"agent/tickets/{first}/"
    api(client, path+"transfer", dict(expectedAssigneeId=agents[0][0], targetSkillGroupId=groups[1],
        targetAssigneeId=agents[1][0], reason="内部核对归还日期"), a)
    for tid in (first, second, first):
        assert get(f"agent/tickets/{tid}", b)["ticket"]["id"] == tid
    assert any(m["content"] == "内部核对0" for m in get(path+"messages", b))
    api(client, path+"resolve", {}, b)
    portal = f"portal/tickets/{first}/"
    api(client, portal+"messages", dict(content="续借成功后在哪里核对日期？"), customers[0])
    extra = "请在读者中心的借阅记录中查看更新后的应还日期。"
    api(client, path+"messages", dict(content=extra, visibility="PUBLIC"), b)
    api(client, path+"resolve", {}, b)
    api(client, portal+"close", {}, customers[0])
    api(client, portal+"csat", dict(score=5), customers[0])

    def check_messages():
        for i, tid in enumerate(ids):
            url = f"portal/tickets/{tid}/messages"
            rows = get(url, customers[i])
            assert not any("内部核对" in m["content"] for m in rows)
            assert [m["content"] for m in rows if m["senderType"] in ("AGENT", "AI")] == (
                [answers[0], extra] if i == 0 else [answers[1]])
            assert client.get(url, headers={"Authorization":"Bearer "+customers[1-i]}).status_code in (403, 404)

    check_messages()
    report = get("admin/analytics/report", supervisor)
    assert (report["totalCreated"], report["completedCount"], report["backlogCount"]) == (2, 1, 1)
    assert report["reopen"]["reopenedCount"] == report["reopen"]["everResolvedCount"] == 1
    assert report["csat"] == dict(sampleCount=1, averageScore=5)
    print(caps["deploymentMode"], "Nginx, routing, handoff, visibility, reopen and report passed", flush=True)
    compose("up", "-d", "--wait", "--wait-timeout", "100", "ai-engine")
    if assisted:
        trigger = f"admin/qa/tickets/{first}/trigger"
        result = api(client, trigger, {}, supervisor)
        assert result["triggered"], result
        audits = get("admin/qa/audits", supervisor)
        assert audits["total"] == 1 and audits["items"][0]["ticketId"] == first
        draft, = get("admin/kb/faq-drafts", admin)
        published = api(client, f"admin/kb/faq-drafts/{draft['id']}/approve", {}, admin)
        assert published["publishedDoc"]["status"] == "PUBLISHED" and published["vectorSynced"], published
        print("Mock QA and FAQ publication passed", flush=True)
    check_messages()


def run(assisted):
    project = "d08"+secrets.token_hex(6)
    password = "Pilot9!"+secrets.token_hex(14)
    env = {k:v for k,v in os.environ.items() if not k.startswith((
        "COMPOSE_", "POSTGRES_", "REDIS_", "DESKPILOT_", "LLM_", "EMBEDDING_", "ENABLE_STREAM_"))}
    env.update(POSTGRES_PASSWORD=secrets.token_hex(24), JWT_SECRET=secrets.token_hex(32),
               INTERNAL_HMAC_SECRET=secrets.token_hex(32), DESKPILOT_BOOTSTRAP_ENABLED="true",
               DESKPILOT_BOOTSTRAP_TENANT_CODE="firstcheck", DESKPILOT_BOOTSTRAP_TENANT_NAME="星桥图书馆",
               DESKPILOT_BOOTSTRAP_INDUSTRY="Library", DESKPILOT_BOOTSTRAP_ADMIN_USERNAME="admin",
               DESKPILOT_BOOTSTRAP_ADMIN_EMAIL="admin@example.org", DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD=password)
    prefix = COMPOSE + ["--env-file", ".env.example", "-p", project]
    config = json.loads(subprocess.check_output(prefix+FILES+["config","--format","json"], cwd=ROOT, env=env))
    for section in ("volumes", "networks"):
        for item in config[section].values():
            item.pop("name", None)
    for name, service in config["services"].items():
        service.pop("container_name", None)
        service.pop("ports", None)
        if service.pop("build", None):
            service["image"] = BUILD+"-"+name
    web = config["services"]["web"]
    web["ports"] = ["127.0.0.1::80"]
    ai = config["services"]["ai-engine"]["environment"]
    assert config["services"]["ai-engine"]["depends_on"]["server"]["condition"] == "service_healthy"
    assert ai["LLM_MOCK_MODE"] == ai["ENABLE_STREAM_WORKER"] == "false"
    ai.update(LLM_API_KEY="", EMBEDDING_API_KEY="")
    if assisted:
        config["services"]["server"]["environment"]["DESKPILOT_DEPLOYMENT_MODE"] = "AI_ASSIST"
        ai["LLM_MOCK_MODE"] = "true"

    def compose(*args):
        return subprocess.check_output(prefix+["-f","-",*args], input=json.dumps(config).encode(),
                                       cwd=ROOT, env=env).decode().strip()

    try:
        compose("up", "-d", "--wait", "--wait-timeout", "120")
        address = compose("port", "web", "80")
        with httpx.Client(base_url="http://"+address+"/api/v1/", trust_env=False, timeout=30) as client:
            exercise(client, password, compose, assisted)
    finally:
        compose("down", "-v")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run without -O")
    for mode in (False, True):
        run(mode)
    print("D08 PASSED")

