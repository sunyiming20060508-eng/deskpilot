import hashlib
import json
import logging
import math
import re
from typing import Any

from openai import APITimeoutError, AsyncOpenAI, RateLimitError

from app.config import get_settings

logger = logging.getLogger("deskpilot.llm")

EN_NUM_TOKEN_RE = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_\-\.]{1,40}")
CJK_RUN_RE = re.compile(r"[\u4e00-\u9fff]+")

STOP_TOKENS = {
    "请问", "怎么", "如何", "什么", "一下", "我们", "你们", "这个", "那个", "可以",
    "是否", "需要", "问题", "排查", "帮忙", "看看", "出现", "提示", "报错",
    "配置", "使用", "说明", "指南", "规则", "处理", "流程",
}


def extract_weighted_features(text: str) -> list[tuple[str, float]]:
    if not text:
        return []
    lowered = text.lower()
    features: list[tuple[str, float]] = []

    for match in EN_NUM_TOKEN_RE.findall(lowered):
        features.append((f"en:{match}", 3.0))
        if "_" in match or "-" in match:
            for part in re.split(r"[_\-\.]", match):
                if len(part) >= 2:
                    features.append((f"enp:{part}", 1.8))

    for run in CJK_RUN_RE.findall(lowered):
        n = len(run)
        for ch in run:
            features.append((f"c1:{ch}", 0.45))
        for i in range(n - 1):
            bg = run[i : i + 2]
            weight = 0.6 if bg in STOP_TOKENS else 2.2
            features.append((f"c2:{bg}", weight))
        for i in range(n - 2):
            tg = run[i : i + 3]
            features.append((f"c3:{tg}", 1.6))

    return features


def mock_embed_1024(text: str, dim: int = 1024) -> list[float]:
    vec = [0.0] * dim
    features = extract_weighted_features(text)
    if not features:
        vec[0] = 1.0
        return vec

    for token, weight in features:
        digest = hashlib.blake2b(token.encode("utf-8"), digest_size=8).digest()
        h = int.from_bytes(digest, "big")
        idx = h % dim
        sign = 1.0 if ((h >> 16) & 1) == 0 else -1.0
        vec[idx] += sign * weight

    norm = math.sqrt(sum(v * v for v in vec))
    if norm <= 1e-12:
        vec[0] = 1.0
        return vec
    return [v / norm for v in vec]


class LlmProvider:
    def __init__(self) -> None:
        self._settings = get_settings()
        self._chat_client: AsyncOpenAI | None = None
        self._embed_client: AsyncOpenAI | None = None

    @property
    def mock_mode(self) -> bool:
        return self._settings.llm_mock_mode

    @property
    def has_real_llm(self) -> bool:
        return (not self._settings.llm_mock_mode) and bool(self._settings.llm_api_key)

    def _get_chat_client(self) -> AsyncOpenAI:
        if self._chat_client is None:
            self._chat_client = AsyncOpenAI(
                base_url=self._settings.llm_base_url,
                api_key=self._settings.llm_api_key,
                timeout=self._settings.llm_timeout_seconds,
                max_retries=self._settings.llm_max_retries,
            )
        return self._chat_client

    def _get_embed_client(self) -> AsyncOpenAI:
        if self._embed_client is None:
            self._embed_client = AsyncOpenAI(
                base_url=self._settings.embedding_base_url,
                api_key=self._settings.embedding_api_key,
                timeout=self._settings.embedding_timeout_seconds,
                max_retries=self._settings.llm_max_retries,
            )
        return self._embed_client

    async def aclose(self) -> None:
        if self._chat_client is not None:
            await self._chat_client.close()
            self._chat_client = None
        if self._embed_client is not None:
            await self._embed_client.close()
            self._embed_client = None

    async def embed(self, text: str) -> list[float]:
        if self._settings.llm_mock_mode:
            return mock_embed_1024(text, self._settings.embedding_dim)
        if not self._settings.embedding_api_key:
            raise RuntimeError("Embedding API 未配置（EMBEDDING_API_KEY 为空且已关闭模拟模式）")

        client = self._get_embed_client()
        resp = await client.embeddings.create(
            model=self._settings.embedding_model,
            input=text[:4000],
            dimensions=self._settings.embedding_dim,
        )
        return self._validate_embedding(resp.data[0].embedding)

    def _validate_embedding(self, embedding: Any) -> list[float]:
        vec = list(embedding)
        if len(vec) != self._settings.embedding_dim:
            raise ValueError(f"Embedding dimension {len(vec)} does not match {self._settings.embedding_dim}")
        return vec

    async def embed_batch(self, texts: list[str], batch_size: int = 10) -> list[list[float]]:
        if batch_size < 1:
            raise ValueError("batch_size must be positive")
        if self.mock_mode or len(texts) <= 1:
            return [await self.embed(text) for text in texts]
        if not self._settings.embedding_api_key:
            raise RuntimeError("Embedding API key is not configured")
        vectors = []
        for start in range(0, len(texts), batch_size):
            chunk = texts[start:start + batch_size]
            resp = await self._get_embed_client().embeddings.create(
                model=self._settings.embedding_model, input=[text[:4000] for text in chunk],
                dimensions=self._settings.embedding_dim,
            )
            data = sorted(resp.data, key=lambda item: item.index)
            if [item.index for item in data] != list(range(len(chunk))):
                raise ValueError("Embedding response has missing or duplicate indices")
            vectors.extend(self._validate_embedding(item.embedding) for item in data)
        return vectors

    async def generate_json(
        self,
        system_prompt: str,
        user_prompt: str,
        *,
        fast: bool = False,
        temperature: float = 0.1,
    ) -> dict[str, Any] | None:
        if not self.has_real_llm:
            return None
        model = self._settings.llm_fast_model if fast else self._settings.llm_model
        try:
            client = self._get_chat_client()
            resp = await client.chat.completions.create(
                model=model,
                temperature=temperature,
                response_format={"type": "json_object"},
                max_tokens=2048,
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_prompt[:16000]},
                ],
            )
            raw = (resp.choices[0].message.content or "").strip()
            if not raw:
                return None
            parsed = json.loads(raw)
            return parsed if isinstance(parsed, dict) else None
        except (RateLimitError, APITimeoutError, json.JSONDecodeError) as ex:
            logger.warning("LLM model %s failed: %s", model, type(ex).__name__)
            return None
        except Exception as ex:
            logger.warning("LLM model %s failed: %s", model, type(ex).__name__)
            return None

    async def generate_grounded_reply(
        self,
        query: str,
        chunks: list[dict[str, Any]],
    ) -> tuple[str, int, int]:
        query = query[:4000]
        if not chunks:
            return ("", 0, 0)

        if self._settings.llm_mock_mode:
            top1 = chunks[0]
            snippet1 = str(top1.get("content", "")).strip().replace("\n", " ")
            if len(snippet1) > 220:
                snippet1 = snippet1[:220] + "..."
            lines = [
                f"根据知识库文档《{top1['doc_title']}》（{top1['doc_code']}）[C1]，处理建议如下：",
                f"1. {snippet1} [C1]",
            ]
            if len(chunks) >= 2 and float(chunks[1].get("rerank_score", 0.0)) >= 0.35:
                top2 = chunks[1]
                snippet2 = str(top2.get("content", "")).strip().replace("\n", " ")
                if len(snippet2) > 140:
                    snippet2 = snippet2[:140] + "..."
                lines.append(f"2. 补充参考《{top2['doc_title']}》（{top2['doc_code']}）：{snippet2} [C2]")
            lines.append("如按上述步骤排查后仍未解决，请回复「转人工」由值班专家进一步介入。")
            answer = "\n".join(lines)
            return (answer, max(32, len(query)), max(48, len(answer)))

        if not self._settings.llm_api_key:
            raise RuntimeError("LLM API 未配置（LLM_API_KEY 为空且已关闭模拟模式）")

        evidence_block = "\n\n".join(
            f"[C{i + 1}] ({c['doc_code']} {c['doc_title']}):\n{str(c['content'])[:2500]}"
            for i, c in enumerate(chunks[:5])
        )[:12000]
        system_prompt = (
            "你是企业级智能客服助手。你必须严格依据给定的参考证据 [C1]..[Ck] 回答问题，"
            "每一条关键结论后必须标注对应引用如 [C1]。严禁编造证据中未提及的规则、金额或承诺。"
        )
        client = self._get_chat_client()
        resp = await client.chat.completions.create(
            model=self._settings.llm_model,
            temperature=0.1,
            max_tokens=1500,
            messages=[
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": f"客户问题：\n{query}\n\n参考证据：\n{evidence_block}"},
            ],
        )
        content = resp.choices[0].message.content or ""
        usage = resp.usage
        in_tok = usage.prompt_tokens if usage else len(query)
        out_tok = usage.completion_tokens if usage else len(content)
        return (content, in_tok, out_tok)


llm_provider = LlmProvider()
