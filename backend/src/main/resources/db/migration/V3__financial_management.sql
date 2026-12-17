CREATE TABLE transaction_split (
 id uuid PRIMARY KEY, transaction_id uuid NOT NULL REFERENCES ledger_transaction(id) ON DELETE CASCADE,
 amount numeric(24,8) NOT NULL, category_id varchar(60) NOT NULL REFERENCES category(id),
 kind varchar(20) NOT NULL CHECK(kind IN ('EXPENSE','INCOME','TRANSFER','REFUND')), CHECK(kind<>'REFUND' OR amount>0)
);
CREATE INDEX split_parent ON transaction_split(transaction_id);
CREATE TABLE transaction_tag (transaction_id uuid NOT NULL REFERENCES ledger_transaction(id) ON DELETE CASCADE,tag varchar(60) NOT NULL CHECK(length(tag)>0), PRIMARY KEY(transaction_id,tag));
CREATE TABLE reimbursement_link (reimbursement_id uuid PRIMARY KEY REFERENCES ledger_transaction(id) ON DELETE CASCADE,expense_id uuid NOT NULL REFERENCES ledger_transaction(id) ON DELETE CASCADE,CHECK(reimbursement_id<>expense_id));
CREATE TABLE explicit_transfer (id uuid PRIMARY KEY,left_id uuid NOT NULL UNIQUE REFERENCES ledger_transaction(id),right_id uuid NOT NULL UNIQUE REFERENCES ledger_transaction(id),actual_rate numeric(24,12) NOT NULL CHECK(actual_rate>0),confirmed_at timestamptz NOT NULL DEFAULT now(),CHECK(left_id<>right_id));
CREATE TABLE budget (
 id uuid PRIMARY KEY,category_id varchar(60) NOT NULL REFERENCES category(id),currency char(3) NOT NULL CHECK(currency IN ('USD','EUR')),
 frequency varchar(10) NOT NULL CHECK(frequency IN ('MONTHLY','ANNUAL')),period_start date NOT NULL CHECK(extract(day from period_start)=1),amount numeric(24,8) NOT NULL CHECK(amount>=0),rollover boolean NOT NULL DEFAULT false,
 UNIQUE(category_id,currency,frequency,period_start),CHECK(frequency<>'ANNUAL' OR (extract(month from period_start)=1 AND NOT rollover))
);
CREATE TABLE savings_goal (id uuid PRIMARY KEY,name varchar(160) NOT NULL,target numeric(24,8) NOT NULL CHECK(target>0),currency char(3) NOT NULL CHECK(currency IN ('USD','EUR')),target_date date NOT NULL);
CREATE TABLE goal_allocation (id uuid PRIMARY KEY,goal_id uuid NOT NULL REFERENCES savings_goal(id) ON DELETE CASCADE,account_id uuid NOT NULL REFERENCES account(id),amount numeric(24,8) NOT NULL CHECK(amount>0),UNIQUE(goal_id,account_id));
CREATE TABLE debt_details (account_id uuid PRIMARY KEY REFERENCES account(id),apr numeric(16,8) NOT NULL CHECK(apr>=0 AND apr<=1000),minimum_payment numeric(24,8) NOT NULL CHECK(minimum_payment>=0),due_day integer NOT NULL CHECK(due_day BETWEEN 1 AND 31),credit_limit numeric(24,8) CHECK(credit_limit>0));
CREATE TABLE net_worth_snapshot (snapshot_date date PRIMARY KEY,reporting_currency char(3) NOT NULL DEFAULT 'USD',assets numeric(32,12) NOT NULL,liabilities numeric(32,12) NOT NULL,complete boolean NOT NULL,membership jsonb NOT NULL,fx_used jsonb NOT NULL,created_at timestamptz NOT NULL DEFAULT now());
ALTER TABLE ledger_transaction ADD COLUMN needs_review boolean NOT NULL DEFAULT false;
CREATE VIEW ledger_component AS
 SELECT t.id as transaction_id,t.account_id,t.booked_on,t.description,t.merchant,t.currency,
 coalesce(s.amount,t.amount) as amount,
 CASE WHEN r.reimbursement_id IS NOT NULL THEN 'REFUND' ELSE coalesce(s.kind,t.kind) END as kind, Txt.category_id,t.status,t.duplicate_of,t.notes,t.source
 FROM ledger_transaction t LEFT JOIN transaction_split s ON s.transaction_id=t.id
 LEFT JOIN reimbursement_link r ON r.reimbursement_id=t.id LEFT JOIN ledger_transaction original ON original.id=r.expense_id
 CROSS JOIN LATERAL (SELECT CASE WHEN r.reimbursement_id IS NOT NULL THEN original.category_id ELSE coalesce(s.category_id,t.category_id) END as category_id) Txt;
CREATE FUNCTION enforce_split_total() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE parent uuid; total numeric; original numeric; count_rows integer;
BEGIN
 IF TG_TABLE_NAME='ledger_transaction' THEN parent=NEW.id; ELSE parent=coalesce(NEW.transaction_id,OLD.transaction_id); END IF;
 SELECT amount INTO original FROM ledger_transaction WHERE id=parent;
 SELECT count(*),sum(amount) INTO count_rows,total FROM transaction_split WHERE transaction_id=parent;
 IF count_rows>0 AND total<>original THEN RAISE EXCEPTION 'Split total must equal parent amount' USING ERRCODE='23514'; END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER split_total AFTER INSERT OR UPDATE OR DELETE ON transaction_split DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_split_total();
CREATE CONSTRAINT TRIGGER split_parent_change AFTER UPDATE ON ledger_transaction DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_split_total();
GRANT SELECT,INSERT,UPDATE,DELETE ON transaction_split,transaction_tag,reimbursement_link,explicit_transfer,budget,savings_goal,goal_allocation,debt_details,net_worth_snapshot TO finance_app;
GRANT SELECT ON ledger_component TO finance_app;

CREATE TABLE ledger_edit_revision(id uuid PRIMARY KEY,transaction_id uuid NOT NULL REFERENCES ledger_transaction(id) ON DELETE CASCADE,payload jsonb NOT NULL,reason varchar(80) NOT NULL,recorded_at timestamptz NOT NULL DEFAULT now());
GRANT SELECT,INSERT,UPDATE,DELETE ON ledger_edit_revision TO finance_app;

CREATE FUNCTION protect_net_worth_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Historical reporting snapshots are immutable' USING ERRCODE='23514'; END $$;
CREATE TRIGGER net_worth_immutable BEFORE UPDATE ON net_worth_snapshot FOR EACH ROW EXECUTE FUNCTION protect_net_worth_snapshot();
CREATE FUNCTION enforce_goal_capacity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE funds numeric; reserved numeric; account_currency text; goal_currency text; account_type text; is_archived boolean;
BEGIN
 SELECT balance,currency,type,archived INTO funds,account_currency,account_type,is_archived FROM account WHERE id=NEW.account_id FOR UPDATE;
 SELECT currency INTO goal_currency FROM savings_goal WHERE id=NEW.goal_id;
 SELECT coalesce(sum(amount),0) INTO reserved FROM goal_allocation WHERE account_id=NEW.account_id AND goal_id<>NEW.goal_id;
 IF account_currency<>goal_currency OR account_type NOT IN ('CHECKING','SAVINGS','CASH') OR is_archived OR reserved+NEW.amount>funds THEN RAISE EXCEPTION 'Goal allocation exceeds eligible available funds' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER goal_capacity BEFORE INSERT OR UPDATE ON goal_allocation FOR EACH ROW EXECUTE FUNCTION enforce_goal_capacity();
