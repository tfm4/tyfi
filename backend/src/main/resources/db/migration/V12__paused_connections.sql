ALTER TABLE connection DROP CONSTRAINT connection_status_check;
ALTER TABLE connection ADD CONSTRAINT connection_status_check
    CHECK (status IN ('CONNECTED','ERROR','REAUTH_REQUIRED','PAUSED'));
