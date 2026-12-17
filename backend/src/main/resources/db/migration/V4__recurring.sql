CREATE TABLE recurring_item (
 id uuid PRIMARY KEY,
 merchant varchar(200) NOT NULL CHECK(length(trim(merchant))>0),
 merchant_key varchar(200) NOT NULL CHECK(length(merchant_key)>0),
 account_id uuid REFERENCES account(id) ON DELETE CASCADE,
 amount numeric(24,8) NOT NULL CHECK(amount>0),
 currency char(3) NOT NULL CHECK(currency ~ '^[A-Z]{3}$'),
 frequency varchar(20) NOT NULL CHECK(frequency IN ('WEEKLY','MONTHLY','QUARTERLY','ANNUAL')),
 next_date date NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','CANCELED','UNCERTAIN')),
 is_subscription boolean NOT NULL DEFAULT false,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE NULLS NOT DISTINCT (merchant_key,account_id,currency)
);
CREATE TABLE recurring_price_history (
 recurring_id uuid NOT NULL REFERENCES recurring_item(id) ON DELETE CASCADE,
 transaction_id uuid NOT NULL REFERENCES ledger_transaction(id) ON DELETE CASCADE,
 booked_on date NOT NULL,
 amount numeric(24,8) NOT NULL CHECK(amount>0),
 PRIMARY KEY(recurring_id,transaction_id)
);
CREATE INDEX recurring_price_history_date ON recurring_price_history(recurring_id,booked_on,transaction_id);
GRANT SELECT,INSERT,UPDATE,DELETE ON recurring_item,recurring_price_history TO finance_app;
