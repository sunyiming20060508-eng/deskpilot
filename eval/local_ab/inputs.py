"""Read the repository's synthetic seed only. No application database or remote API."""
import hashlib
import json
import re
import sys
import time
from pathlib import Path

import httpx

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "ai-engine"))
from app.rag.chunker import build_tsv_text, chunk_document

SEED = ROOT / "server/src/main/resources/db/migration/V3__seed_business_and_kb.sql"
API = "http://127.0.0.1:11434/api/"
EMBED = "qwen3-embedding:4b"
CHAT = "qwen2.5:7b"
client = httpx.Client(trust_env=False, timeout=120)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def model_ids():
    models = client.get(API + "tags").raise_for_status().json()["models"]
    return {name: next(m["digest"] for m in models if m["name"] == name) for name in (EMBED, CHAT)}


def corpus():
    # Parse only known literal VALUES rows. Never run migration SQL.
    literal = r"'((?:[^']|'')*)'"
    pattern = r"^\(([12]), " + r",\s*".join([literal] * 6) + r"::jsonb, 'PUBLISHED', 1, 'MANUAL',"
    rows = re.findall(pattern, SEED.read_text(encoding="utf8"), re.M)
    assert len(rows) == len({r[1] for r in rows}) == 70
    docs = []
    for tenant, code, title, _, summary, body, tags in rows:
        title, summary, body, tags = [s.replace("''", "'") for s in (title, summary, body, tags)]
        tags = json.dumps(json.loads(tags), ensure_ascii=False)
        for chunk in chunk_document(title, summary, body):
            text = f"{code} {title} {tags} {chunk}"
            docs.append(dict(tenant=int(tenant), doc_code=code, doc_title=title, content=chunk,
                             text=text, tsv=build_tsv_text(text), status="PUBLISHED", version=1, current=1))
    return docs


def embed(texts):
    start = time.perf_counter()
    res = client.post(API + "embed", json=dict(model=EMBED, input=texts, truncate=False)).raise_for_status().json()
    vectors = res["embeddings"]
    assert len(vectors) == len(texts) and all(len(v) == 2560 for v in vectors)
    return vectors, dict(ms=round((time.perf_counter()-start)*1000, 2), tokens=res.get("prompt_eval_count"))


def index(work):
    docs = corpus()
    key = digest((model_ids()[EMBED] + json.dumps(docs)).encode())
    cache = work / (key + ".json")
    if cache.exists():
        return json.loads(cache.read_text(encoding="utf8"))
    timings = []
    for i in range(0, len(docs), 4):
        batch = docs[i:i+4]
        vecs, meta = embed([d["text"] for d in batch])
        timings.append(meta)
        for doc, vec in zip(batch, vecs):
            doc["vec"] = vec
    data = dict(docs=docs, key=key, index_calls=timings)
    cache.write_text(json.dumps(data), encoding="utf8")
    return data


if __name__ == "__main__":
    print(len(index(Path(sys.argv[1]))["docs"]), "chunks")
