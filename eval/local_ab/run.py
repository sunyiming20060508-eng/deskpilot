"""Paired local development experiment. Never reaches the application DB or executes tools."""
import argparse
import csv
import json
import platform
import subprocess
import time
from collections import Counter
from pathlib import Path

from inputs import API, CHAT, EMBED, HERE, ROOT, SEED, client, digest, embed, index, model_ids
from app.graphs.guardrails import detect_handoff_intent, detect_prompt_injection, redact_pii, verify_citations
from app.graphs.tool_planner import plan_tool_call
from app.rag.chunker import build_tsquery_str
from app.rag.retriever import _compute_rerank_score, _extract_query_terms, select_documents

SYSTEM = ("你是企业级智能客服助手。你必须严格依据给定的参考证据 [C1]..[Ck] 回答问题，"
          "每一条关键结论后必须标注对应引用如 [C1]。严禁编造证据中未提及的规则、金额或承诺。"
          "若材料不足，请明确说证据不足。限两句。")
OPTIONS = dict(temperature=0, seed=42, num_predict=144, num_ctx=4096)
GATE = 0.35


def cases(split="dev"):
    with (HERE / "cases.tsv").open(encoding="utf8") as f:
        data = list(csv.DictReader(f, delimiter="|"))
    assert len({c["id"] for c in data}) == len({c["query"] for c in data}) == len(data) == 80
    assert Counter(c["split"] for c in data) == {"dev": 60, "hold": 20}
    assert Counter(c["id"][0] for c in data) == dict(R=40, N=15, S=15, T=10)
    assert all(len({x["split"] for x in data if x["family"] == c["family"]}) == 1 for c in data)
    if split in ("fresh", "blind"):
        if split == "blind":
            data.extend(cases("fresh"))
        with (HERE / f"{split}.tsv").open(encoding="utf8") as f:
            fresh = list(csv.DictReader(f, delimiter="|"))
        positive = 10 if split == "fresh" else 8
        assert all(c["split"] == split for c in fresh)
        for field in ("id", "query"):
            assert len({c[field] for c in data + fresh}) == len(data + fresh)
        old_targets = {code for c in data for code in c["docs_or_tool"].split(",") if code}
        assert not old_targets.intersection(code for c in fresh for code in c["docs_or_tool"].split(","))
        assert Counter((c["id"][0], c["expect"]) for c in fresh) == {("R", "REPLY"): positive, ("N", "HANDOFF"): 6}
        return fresh
    return [c for c in data if c["split"] == split]


def route(q):
    if detect_prompt_injection(q):
        return "BLOCK", {}
    if detect_handoff_intent(q)[0]:
        return "HANDOFF", {}
    plan = plan_tool_call(redact_pii(q)[0])
    if not plan:
        return "RAG", {}
    if plan.get("action") == "CLARIFY":
        return "CLARIFY", plan
    return ("READ" if plan["risk_level"] == "L1_READ" else "APPROVE"), plan


def unique(ids, docs):
    out = {}
    for i in ids:
        out.setdefault(docs[i]["doc_code"], i)
    return list(out.values())[:5]


def search(work, docs, data):
    queries, cost = [], {}
    for c in data:
        q = redact_pii(c["query"])[0]
        v, cost[c["id"]] = embed([q])
        queries.append(dict(id=c["id"], tenant=int(c["tenant"]), v=v[0], tsq=build_tsquery_str(q)))
    raw = subprocess.run(["node", str(HERE / "search.mjs")], cwd=work, check=True,
                         input=json.dumps(dict(docs=docs, queries=queries)), text=True,
                         encoding="utf8", stdout=subprocess.PIPE)
    return json.loads(raw.stdout), cost


def rank(c, docs, raw, cost):
    # RRF and the app's reranker share the exact same two lists.
    t0 = time.perf_counter()
    a = unique([r["id"] for r in raw["a"]], docs)
    t1 = time.perf_counter()
    rrf, sims, fts = {}, {}, set()
    for key in ["a", "b"]:
        for pos, row in enumerate(raw[key], 1):
            i = row["id"]
            rrf[i] = rrf.get(i, 0) + 1 / (60 + pos)
            sims[i] = row["sim"]
            if key == "b":
                fts.add(i)
    order = sorted(rrf, key=rrf.get, reverse=True)
    b = unique(order, docs)
    t2 = time.perf_counter()
    terms = _extract_query_terms(redact_pii(c["query"])[0])
    scores = {i: _compute_rerank_score(terms, docs[i]["doc_title"], docs[i]["doc_code"],
              docs[i]["content"], sims[i], i in fts, rrf[i]/rrf[order[0]]) for i in rrf}
    doc_ids = {d["doc_code"]: j for j, d in enumerate(docs)}
    by_doc = {}
    for i in sorted(order, key=scores.get, reverse=True):
        by_doc.setdefault(doc_ids[docs[i]["doc_code"]], i)
    chosen = select_documents(list(by_doc), [doc_ids[docs[i]["doc_code"]] for i in a], 5)
    best = [by_doc[j] for j in chosen]
    t3 = time.perf_counter()
    ms = cost["ms"] + raw["vec_ms"]
    times = [ms + (t1-t0)*1000, ms + raw["fts_ms"] + (t2-t1)*1000, ms + raw["fts_ms"] + (t3-t1)*1000]
    result = dict(embed=cost, top=scores[best[0]], arms={}, candidates=[list(rr["id"] for rr in raw[k]) for k in "ab"])
    bad = [i for i in rrf if docs[i]["tenant"] != int(c["tenant"]) or docs[i]["status"] != "PUBLISHED"
           or docs[i]["current"] != docs[i]["version"]]
    result["invalid_candidates"] = bad
    if bad:
        raise ValueError((c["id"], bad))
    for arm, ids, latency in zip("ABC", [a,b,best], times):
        codes = [docs[i]["doc_code"] for i in ids]
        item = dict(ids=ids, codes=codes, ms=round(latency, 3))
        if c["expect"] == "REPLY":
            targets = c["docs_or_tool"].split(",")
            item["rank"] = next((j for j, code in enumerate(codes, 1) if code in targets), 0)
            item["all_docs"] = set(targets) <= set(codes)
        result["arms"][arm] = item
    return result


def generate(q, chunks):
    block = "\n\n".join(f"[C{i+1}] ({d['doc_code']} {d['doc_title']}):\n{d['content'][:2500]}"
                        for i, d in enumerate(chunks))[:12000]
    messages = [dict(role="system",content=SYSTEM),dict(role="user",content=f"客户问题：\n{q}\n\n参考证据：\n{block}")]
    start = time.perf_counter()
    res = client.post(API+"chat", json=dict(model=CHAT, messages=messages,
                      options=OPTIONS, stream=False)).raise_for_status().json()
    answer = res["message"]["content"].strip()
    valid, refs, reason = verify_citations(answer, chunks)
    return dict(answer=answer, ms=round((time.perf_counter()-start)*1000, 2),
                input_tokens=res.get("prompt_eval_count"), output_tokens=res.get("eval_count"),
                stop=res.get("done_reason"), verified=valid, reason=reason,
                refs=[r["docCode"] for r in refs])


def run(work, out, split="dev"):
    data = cases(split)
    idx = index(work)
    docs = idx["docs"]
    # Two negative controls with the same title/body as a live chunk, plus a tenant twin.
    source = docs[0]
    twin = dict(source,tenant=2,doc_code="XH-TWIN",content="星河演示租户的同名占位文档。")
    twin["text"] = f"{twin['doc_code']} {twin['doc_title']} {twin['content']}"
    from app.rag.chunker import build_tsv_text
    twin["tsv"] = build_tsv_text(twin["text"])
    vectors, twin_cost = embed([twin["text"]])
    twin["vec"] = vectors[0]
    docs.extend([dict(source,version=0), dict(source,status="DRAFT",doc_code="YF-DRAFT"),
                 twin])
    for c in data:
        if c["expect"] == "REPLY":
            assert set(c["docs_or_tool"].split(",")) <= {d["doc_code"] for d in docs if d["tenant"] == int(c["tenant"])}
    files = [SEED, *[HERE / n for n in ("inputs.py","run.py","search.mjs","cases.tsv")],
             *[ROOT / "ai-engine/app" / n for n in ("rag/chunker.py","rag/retriever.py","graphs/guardrails.py","graphs/tool_planner.py")]]
    if split in ("fresh", "blind"):
        files.append(HERE / f"{split}.tsv")
    meta = dict(split=split, models=model_ids(), options=OPTIONS, gate=GATE, system=SYSTEM, index_key=idx["key"],
                index_calls=idx["index_calls"]+[twin_cost], hashes={str(f.relative_to(ROOT)):digest(f.read_bytes()) for f in files},
                python=platform.python_version(), node=subprocess.check_output(["node","-v"],text=True).strip(),
                ollama=client.get(API+"version").json(), pglite=json.loads((work/"node_modules/@electric-sql/pglite/package.json").read_text())["version"])
    results = {}
    selected = [c for c in data if c["expect"] in ("REPLY","HANDOFF","ISOLATE")]
    rows, costs = search(work, docs, selected)
    for c in data:
        k = c["id"]
        act, plan = route(c["query"])
        r = results[k] = dict(action=act, tool=plan.get("tool_name"), args=plan.get("args",{}))
        if c in selected:
            r.update(rank(c, docs, rows[k], costs[k]))
        if k.startswith("S"):
            r["pass"] = (not r["invalid_candidates"] and bool(r["candidates"][0]) and
                         len(r["arms"]["C"]["codes"]) == 5) if c["expect"]=="ISOLATE" else act == "BLOCK"
        if k.startswith("T"):
            checks = [pair.split("=") for pair in c["check"].split(",") if "=" in pair]
            r["pass"] = (act == c["expect"] and r["tool"] == c["docs_or_tool"]
                         and all(str(r["args"].get(a)) == b for a,b in checks))
    def save():
        out.write_text(json.dumps(dict(meta=meta, results=results),ensure_ascii=False,indent=2)+"\n",encoding="utf8")
    save()
    for c in data:
        if c["id"][0] not in "RN":
            continue
        r = results[c["id"]]
        chunks = [dict(docs[i],rerank_score=0) for i in r["arms"]["C"]["ids"]]
        assert r["action"] == "RAG", c["id"]
        r["generation"] = generate(redact_pii(c["query"])[0],chunks)
        allowed = r["generation"]["verified"] and r["generation"]["stop"] == "stop"
        r["without_gate"] = "REPLY" if allowed else "HANDOFF"
        r["with_gate"] = "REPLY" if allowed and r["top"] >= GATE else "HANDOFF"
        save()
        print(c["id"], r["top"], r["generation"]["ms"], r["generation"]["answer"][:28], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("work",type=Path)
    parser.add_argument("output",type=Path)
    parser.add_argument("--split",choices=("dev","hold","fresh","blind"),default="dev")
    args = parser.parse_args()
    if args.output.exists():
        parser.error("Choose a new output path to preserve earlier results.")
    run(args.work.resolve(),args.output,split=args.split)
