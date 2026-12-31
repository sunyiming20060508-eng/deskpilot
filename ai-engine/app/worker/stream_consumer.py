import asyncio
import json
import logging
import os
import socket
import time
import uuid
from contextlib import suppress
from typing import Any

import redis.asyncio as aioredis

from app.clients.java_client import JavaInternalClient, java_client
from app.config import get_settings
from app.graphs.l1_triage_graph import run_l1_triage
from app.graphs.post_close_graph import run_post_close
from app.rag.indexer import sync_kb_documents

logger = logging.getLogger("deskpilot.stream_consumer")

STREAM_KEY = "deskpilot:events:ticket"
DLQ_STREAM_KEY = "deskpilot:events:ticket:dlq"
CONSUMER_GROUP = "deskpilot-ai-workers"
CONSUMER_NAME = os.environ.get("AI_WORKER_CONSUMER_NAME") or f"worker-{socket.gethostname()}-{os.getpid()}"
PROCESSING_TTL_SECONDS = 120
DONE_TTL_SECONDS = 86400
RECLAIM_INTERVAL_SECONDS = 15.0
RECLAIM_MIN_IDLE_MS = 30000
MAX_DELIVERIES = 5


class TicketStreamConsumer:
    def __init__(
        self,
        redis_client: aioredis.Redis | None = None,
        client: JavaInternalClient | None = None,
        consumer_name: str | None = None,
    ) -> None:
        settings = get_settings()
        self._redis = redis_client or aioredis.from_url(settings.redis_url, decode_responses=True)
        self._java_client = client or java_client
        self._consumer_name = consumer_name or CONSUMER_NAME
        self._stop_event = asyncio.Event()
        self._max_concurrency = 4
        self._semaphore = asyncio.Semaphore(self._max_concurrency)
        self._ticket_locks: dict[str, asyncio.Lock] = {}
        self.acked_count = 0
        self.failed_count = 0
        self.dlq_count = 0
        self.group_ready = False
        self.running = False
        self.last_error: str | None = None
        self.last_poll_at: float | None = None

    async def ensure_group(self, stream_key: str = STREAM_KEY) -> None:
        try:
            await self._redis.xgroup_create(stream_key, CONSUMER_GROUP, id="0", mkstream=True)
        except aioredis.ResponseError as ex:
            if "BUSYGROUP" not in str(ex):
                raise
        self.group_ready = True
        self.last_error = None

    async def get_health_snapshot(self, stream_key: str = STREAM_KEY) -> dict[str, Any]:
        redis_ok = False
        stream_len = 0
        dlq_len = 0
        pending_count = 0
        try:
            await self._redis.ping()
            redis_ok = True
            stream_len = int(await self._redis.xlen(stream_key))
            dlq_len = int(await self._redis.xlen(DLQ_STREAM_KEY))
            if self.group_ready:
                summary = await self._redis.xpending(stream_key, CONSUMER_GROUP)
                if isinstance(summary, dict):
                    pending_count = int(summary.get("pending", 0))
        except Exception as ex:
            self.last_error = str(ex)
        return {
            "redis_ok": redis_ok,
            "running": self.running,
            "group_ready": self.group_ready,
            "stream_length": stream_len,
            "dlq_length": dlq_len,
            "pending_count": pending_count,
            "acked_count": self.acked_count,
            "failed_count": self.failed_count,
            "dlq_count": self.dlq_count,
            "last_error": self.last_error,
        }

    async def process_event(self, fields: dict[str, str]) -> bool:
        event_id = fields.get("event_id", "").strip()
        if event_id and await self._redis.get(f"deskpilot:ai:processed:{event_id}") is not None:
            return False
        return await self._process_event_outcome(fields) == "DONE"

    async def _renew_lease_once(self, key: str, value: str) -> bool:
        if callable(getattr(self._redis, "eval", None)):
            return bool(await self._redis.eval(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('EXPIRE', KEYS[1], ARGV[2]) else return 0 end",
                1, key, value, PROCESSING_TTL_SECONDS,
            ))
        # Only minimal test doubles lack Lua support.
        if await self._redis.get(key) != value:
            return False
        await self._redis.set(key, value, ex=PROCESSING_TTL_SECONDS)
        return True

    async def _renew_lease(self, key: str, value: str, work_task: asyncio.Task, lost: asyncio.Event) -> None:
        while True:
            await asyncio.sleep(max(10, PROCESSING_TTL_SECONDS // 3))
            try:
                if await self._renew_lease_once(key, value):
                    continue
            except Exception:
                logger.warning("Cannot confirm processing lease %s", key, exc_info=True)
            if not work_task.done():
                lost.set()
                work_task.cancel()
            return

    async def _finish_lease(self, key: str, value: str) -> None:
        if callable(getattr(self._redis, "eval", None)):
            finished = await self._redis.eval(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('SET', KEYS[1], 'DONE', 'EX', ARGV[2]) else return nil end",
                1, key, value, DONE_TTL_SECONDS,
            )
        else:
            finished = await self._redis.get(key) == value
            if finished:
                await self._redis.set(key, "DONE", ex=DONE_TTL_SECONDS)
        if not finished:
            raise RuntimeError("Processing lease lost before completion")

    async def _release_lease(self, key: str, value: str) -> None:
        if callable(getattr(self._redis, "eval", None)):
            await self._redis.eval(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
                1, key, value,
            )
        elif await self._redis.get(key) == value:
            await self._redis.delete(key)

    async def _process_event_outcome(self, fields: dict[str, str]) -> str:
        event_id = fields.get("event_id", "").strip()
        event_type = fields.get("event_type", "").strip()
        if not event_id or event_type not in ("TICKET_CREATED", "MESSAGE_CREATED", "TICKET_CLOSED", "KB_DOCUMENT_CHANGED"):
            return "SKIPPED"

        # For MESSAGE_CREATED, only react to CUSTOMER public messages
        payload: dict[str, Any] = {}
        try:
            payload = json.loads(fields.get("payload_json", "{}") or "{}")
        except json.JSONDecodeError:
            payload = {}

        if event_type == "MESSAGE_CREATED":
            if payload.get("senderType") != "CUSTOMER" or payload.get("visibility") != "PUBLIC":
                return "SKIPPED"

        # Two-phase idempotent lease: PROCESSING (120s) -> DONE (86400s), delete on exception
        dedup_key = f"deskpilot:ai:processed:{event_id}"
        owner_token = f"{self._consumer_name}:{uuid.uuid4().hex[:12]}"
        lease = f"PROCESSING:{owner_token}"
        acquired = await self._redis.set(dedup_key, lease, nx=True, ex=PROCESSING_TTL_SECONDS)
        if not acquired:
            return "ALREADY_DONE" if await self._redis.get(dedup_key) == "DONE" else "IN_FLIGHT"

        async def work() -> str:
            tenant_id = int(fields["tenant_id"])
            if event_type == "KB_DOCUMENT_CHANGED":
                doc_id = int(payload.get("docId") or fields["aggregate_id"])
                await sync_kb_documents(tenant_id=tenant_id, doc_id=doc_id)
                return "DONE"

            ticket_id = int(fields["aggregate_id"])

            if event_type == "TICKET_CLOSED":
                await run_post_close(
                    tenant_id=tenant_id,
                    ticket_id=ticket_id,
                    source="AUTO",
                    client=self._java_client,
                    enable_java_callback=True,
                )
                return "DONE"

            ctx = await self._java_client.get_ticket_context(tenant_id, ticket_id)
            if not ctx:
                return "SKIPPED"

            if ctx.get("ownerMode") != "AI_AUTO" or ctx.get("status") in ("RESOLVED", "CLOSED", "WAITING_APPROVAL"):
                return "SKIPPED"

            trigger_msg_seq = payload.get("triggerMsgSeq") or payload.get("msgSeq")
            pending_msg_seq = ctx.get("pendingCustomerMsgSeq")
            if pending_msg_seq is not None and trigger_msg_seq is not None:
                if int(trigger_msg_seq) < int(pending_msg_seq):
                    # Stale event superseded by a newer customer message turn; coalesce to latest turn
                    return "SKIPPED"

            recent = ctx.get("recentMessages") or []
            latest_customer_text = ""
            latest_customer_seq: int | None = None
            for msg in reversed(recent):
                if msg.get("senderType") == "CUSTOMER":
                    latest_customer_text = str(msg.get("content", ""))
                    if msg.get("msgSeq") is not None:
                        latest_customer_seq = int(msg["msgSeq"])
                    break
            effective_msg_seq = (
                int(pending_msg_seq)
                if pending_msg_seq is not None
                else (int(trigger_msg_seq) if trigger_msg_seq is not None else latest_customer_seq)
            )
            if effective_msg_seq is None:
                logger.warning("Skipping triage for ticket %s without expected_msg_seq (event %s)", ticket_id, event_id)
                return "SKIPPED"
            query_text = f"{ctx.get('title', '')}\n{latest_customer_text or ctx.get('description', '')}".strip()

            await run_l1_triage(
                tenant_id=tenant_id,
                ticket_id=ticket_id,
                expected_epoch=int(ctx.get("assignmentEpoch", 1)),
                expected_msg_seq=effective_msg_seq,
                raw_query=query_text,
                category=str(ctx.get("category", "")),
                client=self._java_client,
                enable_java_callback=True,
            )
            return "DONE"

        lost = asyncio.Event()
        work_task = asyncio.create_task(work())
        renew_task = asyncio.create_task(self._renew_lease(dedup_key, lease, work_task, lost))
        try:
            try:
                outcome = await work_task
            except asyncio.CancelledError:
                if not lost.is_set():
                    raise
                raise RuntimeError("Processing lease lost during execution") from None
            if lost.is_set():
                raise RuntimeError("Processing lease lost during execution")
            await self._finish_lease(dedup_key, lease)
            return outcome
        except BaseException:
            try:
                await self._release_lease(dedup_key, lease)
            except Exception:
                logger.warning("Failed to release lease %s", dedup_key, exc_info=True)
            raise
        finally:
            renew_task.cancel()
            with suppress(BaseException):
                await renew_task
            if not renew_task.cancelled() and renew_task.exception() is not None:
                logger.warning("Lease renewal task failed", exc_info=renew_task.exception())

    async def handle_message(self, msg_id: str, fields: dict[str, str], stream_key: str = STREAM_KEY) -> bool:
        try:
            event_id = fields.get("event_id", "").strip()
            if event_id:
                dedup_key = f"deskpilot:ai:processed:{event_id}"
                state = await self._redis.get(dedup_key)
                if state == "PROCESSING" or (isinstance(state, str) and state.startswith("PROCESSING:")):
                    # Another worker is actively processing; do not XACK yet
                    return False
                if state == "DONE":
                    await self._redis.xack(stream_key, CONSUMER_GROUP, msg_id)
                    return False

            outcome = await self._process_event_outcome(fields)
            if outcome == "IN_FLIGHT":
                return False
            await self._redis.xack(stream_key, CONSUMER_GROUP, msg_id)
            if outcome == "ALREADY_DONE":
                return False
            self.acked_count += 1
            return outcome == "DONE"
        except Exception as ex:
            self.failed_count += 1
            logger.warning("Failed processing stream msg %s (left in PEL for retry): %s", msg_id, ex)
            return False

    async def reclaim_pending(self, stream_key: str = STREAM_KEY) -> int:
        reclaimed_count = 0
        try:
            res = await self._redis.xautoclaim(
                stream_key,
                CONSUMER_GROUP,
                self._consumer_name,
                min_idle_time=RECLAIM_MIN_IDLE_MS,
                start_id="0-0",
                count=10,
            )
        except Exception as ex:
            logger.debug("xautoclaim skipped: %s", ex)
            return 0

        if not res or len(res) < 2:
            return 0
        messages = res[1] or []
        for msg_id, fields in messages:
            times_delivered = 1
            try:
                pending_info = await self._redis.xpending_range(
                    stream_key,
                    CONSUMER_GROUP,
                    min=msg_id,
                    max=msg_id,
                    count=1,
                )
                if pending_info:
                    times_delivered = int(pending_info[0].get("times_delivered", 1))
            except Exception:
                pass

            event_id = fields.get("event_id", "").strip()
            state = await self._redis.get(f"deskpilot:ai:processed:{event_id}") if event_id else None
            if state == "DONE":
                await self._redis.xack(stream_key, CONSUMER_GROUP, msg_id)
                continue
            if state == "PROCESSING" or (isinstance(state, str) and state.startswith("PROCESSING:")):
                logger.debug("Skipping active stream msg %s", msg_id)
                continue

            if times_delivered > MAX_DELIVERIES:
                dlq_fields = dict(fields)
                dlq_fields["original_msg_id"] = str(msg_id)
                dlq_fields["times_delivered"] = str(times_delivered)
                await self._redis.xadd(DLQ_STREAM_KEY, dlq_fields, maxlen=2000, approximate=True)
                await self._redis.xack(stream_key, CONSUMER_GROUP, msg_id)
                self.dlq_count += 1
                logger.error("Moved poison stream msg %s to DLQ after %s deliveries", msg_id, times_delivered)
                continue

            await self.handle_message(msg_id, fields, stream_key=stream_key)
            reclaimed_count += 1
        return reclaimed_count

    async def run_forever(self) -> None:
        self.running = True
        logger.info(
            "Stream consumer starting on %s (group=%s, consumer=%s)",
            STREAM_KEY,
            CONSUMER_GROUP,
            self._consumer_name,
        )
        last_reclaim = 0.0
        try:
            while not self._stop_event.is_set():
                try:
                    if not self.group_ready:
                        await self.ensure_group(STREAM_KEY)

                    now = time.monotonic()
                    if now - last_reclaim >= RECLAIM_INTERVAL_SECONDS:
                        await self.reclaim_pending()
                        last_reclaim = now

                    entries = await self._redis.xreadgroup(
                        groupname=CONSUMER_GROUP,
                        consumername=self._consumer_name,
                        streams={STREAM_KEY: ">"},
                        count=self._max_concurrency,
                        block=1000,
                    )
                    self.last_poll_at = time.time()
                    self.last_error = None
                    if not entries:
                        continue
                    async def handle_bounded(msg_id: str, fields: dict[str, str]) -> None:
                        key = f"{fields.get('aggregate_type', '')}:{fields.get('aggregate_id', '')}"
                        lock = self._ticket_locks.setdefault(key, asyncio.Lock())
                        async with lock:
                            async with self._semaphore:
                                await self.handle_message(msg_id, fields)

                    try:
                        results = await asyncio.gather(
                            *(handle_bounded(msg_id, fields)
                              for _stream_name, messages in entries for msg_id, fields in messages),
                            return_exceptions=True,
                        )
                        for result in results:
                            if isinstance(result, BaseException):
                                logger.warning("Unhandled stream task failure", exc_info=result)
                    finally:
                        self._ticket_locks.clear()
                except asyncio.CancelledError:
                    break
                except aioredis.ResponseError as ex:
                    self.last_error = str(ex)
                    if "NOGROUP" in str(ex):
                        self.group_ready = False
                        logger.warning("Consumer group missing on %s, will recreate on next tick", STREAM_KEY)
                    else:
                        logger.warning("Stream consumer Redis error: %s", ex)
                        await asyncio.sleep(1.0)
                except Exception as ex:
                    self.group_ready = False
                    self.last_error = str(ex)
                    logger.warning("Stream consumer poll/init error (retrying): %s", ex)
                    await asyncio.sleep(1.0)
        finally:
            self.running = False

    def stop(self) -> None:
        self._stop_event.set()

    async def close(self) -> None:
        self.stop()
        await self._redis.aclose()
