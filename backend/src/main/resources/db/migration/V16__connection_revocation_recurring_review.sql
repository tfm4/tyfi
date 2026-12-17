ALTER TABLE recurring_item DROP CONSTRAINT recurring_item_status_check;
ALTER TABLE recurring_item ADD CONSTRAINT recurring_item_status_check
 CHECK(status IN ('ACTIVE','CANCELED','UNCERTAIN','DISMISSED'));
ALTER TABLE connection DROP CONSTRAINT connection_status_check;
ALTER TABLE connection ADD CONSTRAINT connection_status_check
 CHECK(status IN ('CONNECTED','ERROR','REAUTH_REQUIRED','PAUSED','DISCONNECTING','DISCONNECTED'));
