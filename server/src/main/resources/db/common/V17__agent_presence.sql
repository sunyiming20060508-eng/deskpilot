ALTER TABLE sys_user ADD COLUMN agent_seen_at timestamptz;

-- All tabs renew the same lease. Never reset manual availability on timeout.
CREATE FUNCTION effective_agent_status(manual_status varchar, seen_at timestamptz)
RETURNS varchar LANGUAGE sql STABLE AS $$
    SELECT CASE WHEN seen_at > statement_timestamp() - interval '90 seconds'
                THEN manual_status ELSE 'OFFLINE' END
$$;
