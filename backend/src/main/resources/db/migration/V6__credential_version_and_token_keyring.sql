ALTER TABLE household ADD COLUMN credential_version bigint NOT NULL DEFAULT 0 CHECK (credential_version >= 0);
CREATE TABLE token_keyring (
 id uuid PRIMARY KEY,
 wrapped_key text NOT NULL,
 active boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX token_keyring_one_active ON token_keyring(active) WHERE active;
GRANT SELECT,INSERT,UPDATE ON token_keyring TO finance_app;
