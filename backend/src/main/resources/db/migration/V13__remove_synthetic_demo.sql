-- Retire the old in-household demo. Match explicit provenance, never names or amounts.
SELECT pg_advisory_xact_lock(418204);
SELECT id FROM connection WHERE provider='mock' ORDER BY id FOR UPDATE;
CREATE TEMP TABLE hearth_demo_accounts ON COMMIT DROP AS SELECT id FROM account WHERE source='MOCK';
CREATE TEMP TABLE hearth_demo_transactions ON COMMIT DROP AS SELECT id FROM ledger_transaction WHERE source='MOCK';
CREATE INDEX ON hearth_demo_accounts(id);
CREATE INDEX ON hearth_demo_transactions(id);

-- Refuse ambiguous ownership instead of erasing manual/imported work on a sample account.
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM account WHERE id IN (SELECT id FROM hearth_demo_accounts) AND balance_source<>'MOCK')
    OR EXISTS (SELECT 1 FROM account WHERE source<>'MOCK' AND (balance_source='MOCK' OR connection_id IN (SELECT id FROM connection WHERE provider='mock')))
    OR EXISTS (SELECT 1 FROM ledger_transaction WHERE account_id IN (SELECT id FROM hearth_demo_accounts) AND source<>'MOCK')
    OR EXISTS (SELECT 1 FROM raw_transaction_revision WHERE account_id IN (SELECT id FROM hearth_demo_accounts) AND source<>'MOCK')
    OR EXISTS (SELECT 1 FROM balance_snapshot WHERE account_id IN (SELECT id FROM hearth_demo_accounts) AND source<>'MOCK')
    OR EXISTS (SELECT 1 FROM import_batch WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM holding_set WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM investment_activity WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM investment_contribution_plan WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM goal_allocation WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM debt_details WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM saved_report WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM forecast_plan WHERE account_id IN (SELECT id FROM hearth_demo_accounts))
    OR EXISTS (SELECT 1 FROM recurring_item WHERE account_id IN (SELECT id FROM hearth_demo_accounts) AND status<>'UNCERTAIN')
  THEN RAISE EXCEPTION 'Manual or imported records on synthetic accounts require review before demo removal'; END IF;

  IF EXISTS (SELECT 1 FROM ledger_transaction WHERE source<>'MOCK' AND duplicate_of IN (SELECT id FROM hearth_demo_transactions))
    OR EXISTS (SELECT 1 FROM transfer_candidate WHERE status='CONFIRMED' AND
      ((left_id IN (SELECT id FROM hearth_demo_transactions)) <> (right_id IN (SELECT id FROM hearth_demo_transactions))))
    OR EXISTS (SELECT 1 FROM duplicate_candidate WHERE status='CONFIRMED' AND
      ((left_id IN (SELECT id FROM hearth_demo_transactions)) <> (right_id IN (SELECT id FROM hearth_demo_transactions))))
    OR EXISTS (SELECT 1 FROM explicit_transfer WHERE
      ((left_id IN (SELECT id FROM hearth_demo_transactions)) <> (right_id IN (SELECT id FROM hearth_demo_transactions))))
    OR EXISTS (SELECT 1 FROM reimbursement_link WHERE
      ((expense_id IN (SELECT id FROM hearth_demo_transactions)) <> (reimbursement_id IN (SELECT id FROM hearth_demo_transactions))))
  THEN RAISE EXCEPTION 'Confirmed links between synthetic and real records require review before demo removal'; END IF;
END $$;

-- Remove only synthetic members from contaminated history. Keep each real member's frozen
-- amount, observation date and dated FX; never rebuild historical values from current accounts.
CREATE TEMP TABLE hearth_demo_history ON COMMIT DROP AS
SELECT s.*,
  (SELECT coalesce(jsonb_agg(
    CASE WHEN m->>'kind'='POLICY' THEN m || '{"syntheticDataRemoved":true}'::jsonb ELSE m END ORDER BY position),'[]'::jsonb)
   FROM jsonb_array_elements(s.membership) WITH ORDINALITY AS entry(m,position)
   WHERE coalesce(m->>'source','')<>'MOCK'
     AND NOT EXISTS (SELECT 1 FROM hearth_demo_accounts a WHERE a.id::text=m->>'accountId')) AS clean_membership
FROM net_worth_snapshot s
WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(s.membership) m
  WHERE m->>'source'='MOCK' OR EXISTS (SELECT 1 FROM hearth_demo_accounts a WHERE a.id::text=m->>'accountId'));

DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM hearth_demo_history WHERE reporting_currency<>'USD')
  THEN RAISE EXCEPTION 'Unsupported historical reporting currency requires review'; END IF;
END $$;

-- Match HistorySnapshotService's HALF_EVEN storage boundary, including exact halfway values.
CREATE FUNCTION pg_temp.hearth_demo_half_even(n numeric) RETURNS numeric LANGUAGE sql IMMUTABLE AS $$
  SELECT coalesce(CASE
    WHEN abs(n*1000000000000-trunc(n*1000000000000))=0.5
      AND mod(abs(trunc(n*1000000000000)),2)=0
    THEN trunc(n*1000000000000)/1000000000000 ELSE round(n,12) END,0)
$$;
CREATE TEMP TABLE hearth_demo_corrected_history ON COMMIT DROP AS
SELECT s.snapshot_date,s.reporting_currency,
  pg_temp.hearth_demo_half_even(t.assets) AS assets,pg_temp.hearth_demo_half_even(t.liabilities) AS liabilities,
  t.complete,s.clean_membership AS membership,
  s.fx_used || jsonb_build_object(
    'rates',(SELECT coalesce(jsonb_agg(r ORDER BY position),'[]'::jsonb)
      FROM jsonb_array_elements(s.fx_used->'rates') WITH ORDINALITY AS entry(r,position)
      WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(s.clean_membership) m WHERE m->>'accountId'=r->>'accountId')),
    'missing',(SELECT coalesce(jsonb_agg(r ORDER BY position),'[]'::jsonb)
      FROM jsonb_array_elements(s.fx_used->'missing') WITH ORDINALITY AS entry(r,position)
      WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(s.clean_membership) m WHERE m->>'accountId'=r->>'accountId'))
  ) AS fx_used,s.created_at
FROM hearth_demo_history s
CROSS JOIN LATERAL (
  SELECT count(*) AS members,
    sum(value) FILTER (WHERE NOT liability) AS assets,
    sum(value) FILTER (WHERE liability) AS liabilities,
    bool_and(amount IS NOT NULL AND rate IS NOT NULL AND NOT excluded) AS complete
  FROM (
    SELECT frozen.*,
      CASE WHEN amount IS NOT NULL AND rate IS NOT NULL AND NOT excluded THEN amount*rate ELSE 0 END AS value
    FROM (
      SELECT (m->>'nativeAmount')::numeric AS amount,
        CASE WHEN m->>'currency'='USD' THEN 1::numeric ELSE
          (SELECT (r->>'rate')::numeric FROM jsonb_array_elements(s.fx_used->'rates') r
           WHERE r->>'accountId'=m->>'accountId' AND r->>'quote'='USD' LIMIT 1) END AS rate,
        coalesce((m->>'excludedFromTotals')::boolean,false) AS excluded,
        m->>'type' IN ('CREDIT_CARD','PERSONAL_LOAN','AUTO_LOAN','MORTGAGE','OTHER_DEBT') AS liability
      FROM jsonb_array_elements(s.clean_membership) m WHERE m->>'kind'='ACCOUNT'
    ) frozen
  ) valued
) t WHERE t.members>0;
DROP FUNCTION pg_temp.hearth_demo_half_even(numeric);

-- Ordinary snapshots stay immutable. This explicit provenance cleanup replaces only contaminated
-- observations; demo-only dates disappear, mixed dates retain the real historical observations.
DELETE FROM net_worth_snapshot WHERE snapshot_date IN (SELECT snapshot_date FROM hearth_demo_history);
INSERT INTO net_worth_snapshot(snapshot_date,reporting_currency,assets,liabilities,complete,membership,fx_used,created_at)
SELECT snapshot_date,reporting_currency,assets,liabilities,complete,membership,fx_used,created_at FROM hearth_demo_corrected_history;

DELETE FROM transfer_candidate WHERE left_id IN (SELECT id FROM hearth_demo_transactions) OR right_id IN (SELECT id FROM hearth_demo_transactions);
DELETE FROM duplicate_candidate WHERE left_id IN (SELECT id FROM hearth_demo_transactions) OR right_id IN (SELECT id FROM hearth_demo_transactions);
DELETE FROM explicit_transfer WHERE left_id IN (SELECT id FROM hearth_demo_transactions) OR right_id IN (SELECT id FROM hearth_demo_transactions);
DELETE FROM reimbursement_link WHERE expense_id IN (SELECT id FROM hearth_demo_transactions) OR reimbursement_id IN (SELECT id FROM hearth_demo_transactions);
DELETE FROM recurring_price_history WHERE transaction_id IN (SELECT id FROM hearth_demo_transactions);
DELETE FROM recurring_item WHERE account_id IN (SELECT id FROM hearth_demo_accounts);
DELETE FROM ledger_transaction WHERE id IN (SELECT id FROM hearth_demo_transactions);
DELETE FROM raw_transaction_revision WHERE source='MOCK';
DELETE FROM balance_snapshot WHERE source='MOCK';
DELETE FROM sync_history WHERE connection_id IN (SELECT id FROM connection WHERE provider='mock');
DELETE FROM audit_event WHERE action='DEMO_DISABLED' OR entity_id IN (SELECT id FROM hearth_demo_accounts)
  OR entity_id IN (SELECT id FROM hearth_demo_transactions) OR entity_id IN (SELECT id FROM connection WHERE provider='mock');
DELETE FROM account WHERE id IN (SELECT id FROM hearth_demo_accounts);
DELETE FROM connection WHERE provider='mock';
