-- NULL denotes an active group. Retired groups retain their names and membership history.
ALTER TABLE sys_skill_group ADD COLUMN replacement_group_id BIGINT REFERENCES sys_skill_group(id),
    ADD CONSTRAINT skill_group_no_self_replacement CHECK (replacement_group_id <> id);

-- Reopened tickets and writes racing a retirement must never strand work in an inactive queue.
CREATE FUNCTION route_reopened_skill_group() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    replacement BIGINT;
BEGIN
    IF NEW.skill_group_id IS NULL OR NEW.status IN ('RESOLVED', 'CLOSED') THEN
        RETURN NEW;
    END IF;
    IF TG_OP = 'UPDATE' AND OLD.skill_group_id = NEW.skill_group_id
        AND OLD.status NOT IN ('RESOLVED', 'CLOSED') THEN
        RETURN NEW;
    END IF;
    SELECT replacement_group_id INTO replacement FROM sys_skill_group
        WHERE tenant_id = NEW.tenant_id AND id = NEW.skill_group_id FOR SHARE;
    NEW.skill_group_id := COALESCE(replacement, NEW.skill_group_id);
    RETURN NEW;
END;
$$;

CREATE TRIGGER route_reopened_skill_group
    BEFORE INSERT OR UPDATE OF skill_group_id, status ON tkt_ticket
    FOR EACH ROW EXECUTE FUNCTION route_reopened_skill_group();
