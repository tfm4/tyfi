CREATE TABLE holding_set (
 id uuid PRIMARY KEY, account_id uuid NOT NULL REFERENCES account(id), as_of date NOT NULL,
 source varchar(12) NOT NULL CHECK(source IN ('MANUAL','CSV')), UNIQUE(account_id,as_of)
);
CREATE TABLE investment_holding (
 id uuid PRIMARY KEY, set_id uuid NOT NULL REFERENCES holding_set(id) ON DELETE CASCADE,
 symbol varchar(60) NOT NULL CHECK(length(symbol)>0), name varchar(160) NOT NULL,
 asset_class varchar(20) NOT NULL CHECK(asset_class IN ('STOCK','BOND','CASH','REAL_ESTATE','MIXED','OTHER')),
 quantity numeric(24,8) NOT NULL CHECK(quantity>=0), market_value numeric(24,8) NOT NULL CHECK(market_value>=0),
 cost_basis numeric(24,8) CHECK(cost_basis>=0), UNIQUE(set_id,symbol)
);
CREATE TABLE holding_revision (
 id uuid PRIMARY KEY,set_id uuid NOT NULL REFERENCES holding_set(id) ON DELETE CASCADE,
 raw_payload jsonb NOT NULL, recorded_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE investment_activity (
 id uuid PRIMARY KEY,account_id uuid NOT NULL REFERENCES account(id),external_id varchar(200) NOT NULL,
 booked_on date NOT NULL, kind varchar(20) NOT NULL CHECK(kind IN ('CONTRIBUTION','WITHDRAWAL','DIVIDEND','INTEREST','FEE','BUY','SELL')),
 amount numeric(24,8) NOT NULL CHECK(amount>0), description varchar(500) NOT NULL,
 source varchar(12) NOT NULL CHECK(source IN ('MANUAL','CSV')), removed boolean NOT NULL DEFAULT false,
 UNIQUE(account_id,external_id)
);
CREATE INDEX investment_activity_period ON investment_activity(account_id,booked_on);
CREATE TABLE investment_activity_revision (
 id uuid PRIMARY KEY,activity_id uuid NOT NULL REFERENCES investment_activity(id) ON DELETE CASCADE,
 raw_payload jsonb NOT NULL,recorded_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE investment_contribution_plan (
 account_id uuid PRIMARY KEY REFERENCES account(id),monthly_amount numeric(24,8) NOT NULL CHECK(monthly_amount>=0),
 description varchar(200) NOT NULL DEFAULT '',updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE retirement_scenario (
 id uuid PRIMARY KEY,name varchar(160) NOT NULL,assumptions jsonb NOT NULL,
 updated_at timestamptz NOT NULL DEFAULT now()
);
GRANT SELECT,INSERT,UPDATE,DELETE ON holding_set,investment_holding,holding_revision,investment_activity,investment_activity_revision,investment_contribution_plan,retirement_scenario TO finance_app;
