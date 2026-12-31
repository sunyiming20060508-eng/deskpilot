ALTER TABLE sys_user
    ADD COLUMN invitation_hash VARCHAR(64),
    ADD COLUMN invitation_expires_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_staff_invitation CHECK (
        (invitation_hash IS NULL AND invitation_expires_at IS NULL)
        OR (NOT active AND role <> 'CUSTOMER' AND invitation_expires_at IS NOT NULL)
    );

CREATE UNIQUE INDEX uk_staff_invitation ON sys_user (invitation_hash)
    WHERE invitation_hash IS NOT NULL;
