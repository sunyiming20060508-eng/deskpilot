-- A06: Track FRT and TTR warning/breach flags separately while keeping legacy aggregate flags.
-- Existing tickets with aggregate sla_warned=FALSE / sla_breached=FALSE are initialized to FALSE;
-- historical tickets with sla_warned=TRUE or sla_breached=TRUE stay NULL (unknown breakdown) rather than fabricating details.

ALTER TABLE tkt_ticket
    ADD COLUMN IF NOT EXISTS frt_warned BOOLEAN,
    ADD COLUMN IF NOT EXISTS frt_breached BOOLEAN,
    ADD COLUMN IF NOT EXISTS ttr_warned BOOLEAN,
    ADD COLUMN IF NOT EXISTS ttr_breached BOOLEAN;

UPDATE tkt_ticket
SET frt_warned = FALSE,
    ttr_warned = FALSE
WHERE sla_warned = FALSE
  AND frt_warned IS NULL
  AND ttr_warned IS NULL;

UPDATE tkt_ticket
SET frt_breached = FALSE,
    ttr_breached = FALSE
WHERE sla_breached = FALSE
  AND frt_breached IS NULL
  AND ttr_breached IS NULL;
