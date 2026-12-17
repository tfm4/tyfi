CREATE TABLE saved_report (
 id uuid PRIMARY KEY,name varchar(160) NOT NULL CHECK(length(trim(name))>0),
 from_date date NOT NULL,to_date date NOT NULL CHECK(to_date>=from_date),
 currency char(3) NOT NULL CHECK(currency IN ('USD','EUR')),account_id uuid REFERENCES account(id),
 CHECK(to_date-from_date<=3660),created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE forecast_plan (
 id uuid PRIMARY KEY,account_id uuid NOT NULL REFERENCES account(id),name varchar(160) NOT NULL CHECK(length(trim(name))>0),
 amount numeric(24,8) NOT NULL CHECK(amount<>0),
 cadence varchar(20) NOT NULL CHECK(cadence IN ('ONCE','WEEKLY','BIWEEKLY','MONTHLY','QUARTERLY','ANNUAL')),
 next_date date NOT NULL,enabled boolean NOT NULL DEFAULT true,updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX forecast_plan_account ON forecast_plan(account_id);
CREATE TABLE anomaly_review (
 transaction_id uuid NOT NULL REFERENCES ledger_transaction(id) ON DELETE CASCADE,signature char(64) NOT NULL,
 reviewed_at timestamptz NOT NULL DEFAULT now(),PRIMARY KEY(transaction_id,signature)
);
GRANT SELECT,INSERT,UPDATE,DELETE ON saved_report,forecast_plan,anomaly_review TO finance_app;
