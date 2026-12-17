CREATE TABLE household (
 id smallint PRIMARY KEY CHECK (id=1), username varchar(80) NOT NULL UNIQUE,
 password_hash varchar(100) NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE institution (id uuid PRIMARY KEY, name varchar(160) NOT NULL UNIQUE);
CREATE TABLE connection (
 id uuid PRIMARY KEY, provider varchar(40) NOT NULL, label varchar(160) NOT NULL,
 status varchar(30) NOT NULL DEFAULT 'CONNECTED' CHECK(status IN ('CONNECTED','ERROR','REAUTH_REQUIRED')),
 encrypted_token text, cursor text, cadence_hours integer NOT NULL DEFAULT 12 CHECK(cadence_hours BETWEEN 1 AND 168),
 next_run_at timestamptz NOT NULL DEFAULT now(), manual_after timestamptz NOT NULL DEFAULT now(),
 lease_until timestamptz, lease_owner uuid, last_success_at timestamptz, failure_count integer NOT NULL DEFAULT 0,
 last_error varchar(240), created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX connection_due ON connection(next_run_at);
CREATE TABLE account (
 id uuid PRIMARY KEY, institution_id uuid REFERENCES institution(id), connection_id uuid REFERENCES connection(id),
 provider_account_id varchar(160), name varchar(160) NOT NULL, owner_label varchar(80),
 type varchar(30) NOT NULL CHECK(type IN ('CHECKING','SAVINGS','CREDIT_CARD','TSP','BROKERAGE','RETIREMENT','PERSONAL_LOAN','AUTO_LOAN','MORTGAGE','OTHER_DEBT','CASH','MANUAL_ASSET')),
 currency char(3) NOT NULL CHECK(currency IN ('USD','EUR')),
 balance numeric(24,8) NOT NULL DEFAULT 0, available_balance numeric(24,8),
 source varchar(20) NOT NULL CHECK(source IN ('MANUAL','CSV','MOCK','API')),
 included boolean NOT NULL DEFAULT true, archived boolean NOT NULL DEFAULT false,
 balance_as_of timestamptz NOT NULL, version bigint NOT NULL DEFAULT 0,
 UNIQUE(connection_id,provider_account_id),
 CHECK(type NOT IN ('CREDIT_CARD','PERSONAL_LOAN','AUTO_LOAN','MORTGAGE','OTHER_DEBT') OR balance>=0)
);
CREATE TABLE balance_snapshot (
 id uuid PRIMARY KEY, account_id uuid NOT NULL REFERENCES account(id), amount numeric(24,8) NOT NULL,
 as_of timestamptz NOT NULL, source varchar(20) NOT NULL, UNIQUE(account_id,as_of,source)
);
CREATE INDEX balance_history ON balance_snapshot(account_id,as_of DESC);
CREATE TABLE category (id varchar(60) PRIMARY KEY, name varchar(100) NOT NULL, parent_id varchar(60) REFERENCES category(id));
INSERT INTO category(id,name) VALUES
 ('uncategorized','Uncategorized'),('housing','Housing'),('utilities','Utilities'),('groceries','Groceries'),('restaurants','Restaurants'),('transportation','Transportation'),('fuel','Fuel'),('automotive','Automotive'),('insurance','Insurance'),('healthcare','Healthcare'),('pets','Pets'),('shopping','Shopping'),('entertainment','Entertainment'),('travel','Travel'),('subscriptions','Subscriptions'),('education','Education'),('childcare','Childcare'),('savings','Savings'),('investments','Investments'),('debt-payments','Debt payments'),('taxes','Taxes'),('miscellaneous','Miscellaneous');
CREATE TABLE import_batch (
 id uuid PRIMARY KEY, account_id uuid NOT NULL REFERENCES account(id), file_hash char(64) NOT NULL,
 imported_at timestamptz NOT NULL DEFAULT now(), row_count integer NOT NULL, UNIQUE(account_id,file_hash)
);
CREATE TABLE ledger_transaction (
 id uuid PRIMARY KEY, account_id uuid NOT NULL REFERENCES account(id), source varchar(20) NOT NULL,
 external_id varchar(200) NOT NULL, pending_external_id varchar(200), booked_on date NOT NULL,
 description varchar(500) NOT NULL, merchant varchar(200) NOT NULL,
 amount numeric(24,8) NOT NULL, currency char(3) NOT NULL CHECK(currency IN ('USD','EUR')),
 status varchar(20) NOT NULL CHECK(status IN ('PENDING','POSTED','REMOVED')),
 kind varchar(20) NOT NULL CHECK(kind IN ('EXPENSE','INCOME','TRANSFER','REFUND')),
 category_id varchar(60) NOT NULL REFERENCES category(id), category_manual boolean NOT NULL DEFAULT false,
 original_kind varchar(20) NOT NULL CHECK(original_kind IN ('EXPENSE','INCOME','TRANSFER','REFUND')),
 duplicate_of uuid REFERENCES ledger_transaction(id), CHECK(duplicate_of IS NULL OR duplicate_of<>id),
 notes varchar(2000), import_batch_id uuid REFERENCES import_batch(id),
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(account_id,source,external_id), CHECK(kind <> 'REFUND' OR amount>0)
);
CREATE INDEX ledger_date ON ledger_transaction(booked_on DESC,account_id);
CREATE INDEX ledger_state ON ledger_transaction(status,kind);
CREATE TABLE raw_transaction_revision (
 id uuid PRIMARY KEY, account_id uuid NOT NULL REFERENCES account(id), source varchar(20) NOT NULL,
 external_id varchar(200) NOT NULL, payload jsonb NOT NULL, recorded_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE transfer_candidate (
 id uuid PRIMARY KEY, left_id uuid NOT NULL REFERENCES ledger_transaction(id), right_id uuid NOT NULL REFERENCES ledger_transaction(id),
 status varchar(20) NOT NULL DEFAULT 'SUGGESTED' CHECK(status IN ('SUGGESTED','CONFIRMED','REJECTED')),
 CHECK(left_id<right_id), UNIQUE(left_id,right_id)
);
CREATE UNIQUE INDEX transfer_confirmed_left ON transfer_candidate(left_id) WHERE status='CONFIRMED';
CREATE UNIQUE INDEX transfer_confirmed_right ON transfer_candidate(right_id) WHERE status='CONFIRMED';
CREATE TABLE sync_history (
 id uuid PRIMARY KEY, connection_id uuid NOT NULL REFERENCES connection(id), started_at timestamptz NOT NULL DEFAULT now(),
 finished_at timestamptz, status varchar(20) NOT NULL CHECK(status IN ('RUNNING','SUCCESS','FAILED')),
 changed_count integer NOT NULL DEFAULT 0, message varchar(240)
);
CREATE INDEX sync_history_connection ON sync_history(connection_id,started_at DESC);
CREATE TABLE exchange_rate (
 base char(3) NOT NULL, quote char(3) NOT NULL, rate_date date NOT NULL,
 rate numeric(24,12) NOT NULL CHECK(rate>0), source varchar(80) NOT NULL,
 PRIMARY KEY(base,quote,rate_date,source), CHECK(base<>quote)
);
CREATE TABLE audit_event (id uuid PRIMARY KEY, action varchar(80) NOT NULL, entity_id uuid, occurred_at timestamptz NOT NULL DEFAULT now());
GRANT USAGE ON SCHEMA public TO finance_app;
GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA public TO finance_app;
REVOKE ALL ON TABLE flyway_schema_history FROM finance_app;

CREATE TABLE categorization_rule (
 id uuid PRIMARY KEY, contains_text varchar(200) NOT NULL CHECK(length(contains_text)>0),
 category_id varchar(60) NOT NULL REFERENCES category(id), priority integer NOT NULL DEFAULT 100,
 enabled boolean NOT NULL DEFAULT true
);
CREATE TABLE duplicate_candidate (
 id uuid PRIMARY KEY, left_id uuid NOT NULL REFERENCES ledger_transaction(id), right_id uuid NOT NULL REFERENCES ledger_transaction(id),
 status varchar(20) NOT NULL DEFAULT 'SUGGESTED' CHECK(status IN ('SUGGESTED','CONFIRMED','REJECTED')),
 CHECK(left_id<right_id), UNIQUE(left_id,right_id)
);
GRANT SELECT,INSERT,UPDATE,DELETE ON categorization_rule,duplicate_candidate TO finance_app;
