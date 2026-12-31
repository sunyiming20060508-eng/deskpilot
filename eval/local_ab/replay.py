"""Replay archived answers against current guards. No inference or DB writes."""
import csv
import json
from collections import Counter

from inputs import HERE, ROOT, corpus, digest
from app.graphs.guardrails import verify_citations


def summarize_split(name, data):
    path = HERE / f"{name}.tsv"
    hashes = {k.replace("\\", "/"): v for k, v in data["meta"]["hashes"].items()}
    original = path.read_bytes()
    raw = original.replace(b"\r\n", b"\n")
    # Initial PowerShell here-strings used LF internally and CRLF at EOF.
    assert hashes[f"eval/local_ab/{name}.tsv"] in {
        digest(original), digest(raw), digest(raw.replace(b"\n", b"\r\n")),
        digest(raw.removesuffix(b"\n") + b"\r\n")
    }, "Question set changed"
    with path.open(encoding="utf8") as f:
        labels = {c["id"]: c for c in csv.DictReader(f, delimiter="|")}
    assert labels.keys() == data["results"].keys()
    golden = json.loads((ROOT / "eval/golden_dataset.json").read_text(encoding="utf8"))
    extra = json.loads((HERE / "results/extra8.json").read_text(encoding="utf8"))["cases"]
    assert not {c["query"] for c in labels.values()}.intersection(c["query"] for c in golden + extra)
    counts = Counter()
    for key, label in labels.items():
        row = data["results"][key]
        assert not row["invalid_candidates"]
        expected = label["expect"]
        counts[expected] += 1
        counts[expected + "_matched"] += row["with_gate"] == expected
        if expected == "REPLY":
            counts["first"] += row["arms"]["C"]["codes"][0] == label["docs_or_tool"]
    print(name, "archived", dict(counts))


def replay():
    docs = corpus()
    twin = dict(docs[0], tenant=2, doc_code="XH-TWIN", content="星河演示租户的同名占位文档。")
    results = HERE / "results"
    for name in ("round5_dev", "round5_hold", "extra8", "fresh", "blind"):
        data = json.loads((results / (name + ".json")).read_text(encoding="utf8"))
        if name in ("fresh", "blind"):
            summarize_split(name, data)
        if name == "extra8":
            rows = [(x["id"], x["expect"], x["arm"], x) for x in data["cases"]]
            candidates = docs
        else:
            rows = [(key, "REPLY" if key.startswith("R") else "HANDOFF", x["arms"]["C"], x)
                    for key, x in data["results"].items() if "generation" in x]
            candidates = docs + [None, None, twin]
        matched = Counter()
        for key, expected, arm, row in rows:
            chunks = [candidates[i] for i in arm["ids"]]
            assert [c["doc_code"] for c in chunks] == arm["codes"]
            g = row["generation"]
            ok, _, reason = verify_citations(g["answer"], chunks)
            reply = ok and g["stop"] == "stop" and row["top"] >= 0.35
            if reply == (expected == "REPLY"):
                matched[expected] += 1
            else:
                print(name, key, expected, reason)
        print(name, "checked", len(rows), "current matched", dict(matched))


if __name__ == "__main__":
    replay()
