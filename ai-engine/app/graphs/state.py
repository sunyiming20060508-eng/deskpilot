from typing import Any, TypedDict


class L1TriageState(TypedDict, total=False):
    trace_id: str
    tenant_id: int
    ticket_id: int
    expected_epoch: int
    expected_msg_seq: int | None
    category: str
    raw_query: str
    sanitized_query: str
    redacted_pii: list[str]
    blocked_reason: str | None
    handoff_reason: str | None
    sentiment: str
    intent: str
    suggested_skill_group_code: str
    tool_plan: dict[str, Any] | None
    tool_result: dict[str, Any]
    thread_id: str | None
    approval_request_id: int | None
    chunks: list[dict[str, Any]]
    top_score: float
    draft_answer: str
    citations: list[dict[str, Any]]
    citation_verified: bool
    knowledge_gap: str
    final_action: str  # REPLIED | HANDOFF | WAITING_APPROVAL
    java_result: dict[str, Any]
