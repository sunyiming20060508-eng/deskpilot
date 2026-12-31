-- B02: Track pending customer message sequence and AI turn start timestamp per ticket.
-- Separates first-response statistics (first_responded_at) from per-turn AI timeout and dedup.

ALTER TABLE tkt_ticket
    ADD COLUMN IF NOT EXISTS pending_customer_msg_seq BIGINT,
    ADD COLUMN IF NOT EXISTS ai_turn_started_at TIMESTAMPTZ;

UPDATE tkt_ticket t
SET pending_customer_msg_seq = sub.max_seq,
    ai_turn_started_at = COALESCE(t.ai_turn_started_at, t.updated_at)
FROM (
    SELECT ticket_id, MAX(msg_seq) AS max_seq
    FROM tkt_message
    WHERE sender_type = 'CUSTOMER' AND visibility = 'PUBLIC'
    GROUP BY ticket_id
) sub
WHERE t.id = sub.ticket_id
  AND t.owner_mode = 'AI_AUTO'
  AND t.status = 'AI_HANDLING'
  AND t.pending_customer_msg_seq IS NULL;
