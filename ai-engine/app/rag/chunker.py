import re

EN_TOKEN_RE = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_\-]{1,40}")
CJK_RUN_RE = re.compile(r"[\u4e00-\u9fff]+")

QUERY_STOPWORDS = {
    "请问", "怎么", "如何", "什么", "一下", "我们", "你们", "这个", "那个", "可以",
    "是否", "需要", "帮忙", "看看", "为什么", "能否", "一下", "出现", "一直", "总是",
}


SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？；;!?\.\n])\s*")


def _split_long_paragraph(para: str, limit: int, overlap: int = 60) -> list[str]:
    if len(para) <= limit:
        return [para]
    sentences = [s.strip() for s in SENTENCE_SPLIT_RE.split(para) if s.strip()]
    parts: list[str] = []
    buf = ""
    for sent in sentences:
        if len(sent) > limit:
            if buf:
                parts.append(buf)
                buf = ""
            step = max(1, limit - overlap)
            for i in range(0, len(sent), step):
                piece = sent[i : i + limit].strip()
                if piece:
                    parts.append(piece)
            continue
        if not buf:
            buf = sent
        elif len(buf) + len(sent) + 1 <= limit:
            buf = f"{buf} {sent}"
        else:
            parts.append(buf)
            tail = buf[-overlap:] if overlap > 0 and len(buf) > overlap else ""
            buf = f"{tail}{sent}".strip()
    if buf:
        parts.append(buf)
    return parts or [para[:limit]]


def chunk_document(title: str, summary: str, content: str, max_chars: int = 380) -> list[str]:
    raw_paragraphs = [p.strip() for p in content.replace("\\n", "\n").split("\n") if p.strip()]
    header = f"{title}\n摘要：{summary}".strip()
    if not raw_paragraphs:
        return [header]

    body_limit = max(120, max_chars - len(title) - 4)
    paragraphs: list[str] = []
    for p in raw_paragraphs:
        paragraphs.extend(_split_long_paragraph(p, body_limit, overlap=60))

    chunks: list[str] = []
    current = header
    for para in paragraphs:
        if len(current) + len(para) + 1 <= max_chars:
            current = f"{current}\n{para}"
        else:
            chunks.append(current)
            current = f"{title}\n{para}"
    if current:
        chunks.append(current)
    return chunks


def build_tsv_text(text: str) -> str:
    """
    为 PostgreSQL to_tsvector('simple', ...) 生成空格分隔的英文/数字词元 + 中文 2-gram。
    """
    if not text:
        return ""
    lowered = text.lower()
    tokens: list[str] = []

    for tok in EN_TOKEN_RE.findall(lowered):
        tokens.append(tok)
        if "_" in tok or "-" in tok:
            for part in re.split(r"[_\-]", tok):
                if len(part) >= 2:
                    tokens.append(part)

    for run in CJK_RUN_RE.findall(lowered):
        if len(run) == 1:
            tokens.append(run)
        else:
            for i in range(len(run) - 1):
                tokens.append(run[i : i + 2])

    return " ".join(tokens)


def build_tsquery_str(query: str, max_terms: int = 14) -> str:
    """
    为 PostgreSQL to_tsquery('simple', ...) 构造安全的 OR 组合查询。
    """
    if not query:
        return ""
    lowered = query.lower()
    terms: list[str] = []
    seen: set[str] = set()

    def _add(t: str) -> None:
        clean = re.sub(r"[^a-z0-9\u4e00-\u9fff]", "", t)
        if len(clean) >= 2 and clean not in QUERY_STOPWORDS and clean not in seen:
            seen.add(clean)
            terms.append(clean)

    for tok in EN_TOKEN_RE.findall(lowered):
        _add(tok)
        if "_" in tok or "-" in tok:
            for part in re.split(r"[_\-]", tok):
                _add(part)

    for run in CJK_RUN_RE.findall(lowered):
        for i in range(len(run) - 1):
            _add(run[i : i + 2])

    return " | ".join(terms[:max_terms])
