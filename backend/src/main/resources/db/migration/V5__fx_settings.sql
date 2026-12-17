CREATE TABLE integration_setting (
 key text PRIMARY KEY,
 value text NOT NULL,
 CHECK (key <> 'fx.polling.enabled' OR value IN ('true','false'))
);
INSERT INTO integration_setting(key,value) VALUES ('fx.polling.enabled','false');
GRANT SELECT,INSERT,UPDATE,DELETE ON integration_setting TO finance_app;
