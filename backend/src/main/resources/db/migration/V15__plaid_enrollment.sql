-- Temporary enrollment material is encrypted by TokenVault and never included in JSON exports.
CREATE TABLE plaid_link_session (
 id uuid PRIMARY KEY,
 encrypted_state text,
 state varchar(20) NOT NULL CHECK(state IN ('CREATING','WAITING','CONNECTED','EXPIRED','FAILED')),
 expires_at timestamptz NOT NULL,
 poll_after timestamptz NOT NULL DEFAULT now(),
 lease_owner uuid,
 lease_until timestamptz,
 connection_id uuid REFERENCES connection(id) ON DELETE CASCADE,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX plaid_one_enrollment ON plaid_link_session((true)) WHERE state IN ('CREATING','WAITING');
-- One item per institution prevents repeated linking from counting the same bank balances twice.
ALTER TABLE connection ADD COLUMN provider_institution_id varchar(160);
ALTER TABLE connection ADD COLUMN provider_item_id varchar(200);
CREATE UNIQUE INDEX connection_plaid_institution ON connection(provider_institution_id) WHERE provider='plaid';
CREATE UNIQUE INDEX connection_plaid_item ON connection(provider_item_id) WHERE provider='plaid';
GRANT SELECT,INSERT,UPDATE,DELETE ON plaid_link_session TO finance_app;
