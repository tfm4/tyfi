-- Keep candidate discovery selective on household histories with many repeated purchases.
CREATE INDEX ledger_transfer_outflow_match ON ledger_transaction(currency,amount,booked_on)
 WHERE status='POSTED' AND duplicate_of IS NULL AND kind<>'TRANSFER' AND amount<0;
CREATE INDEX ledger_transfer_inflows ON ledger_transaction(currency,amount,booked_on)
 WHERE status='POSTED' AND duplicate_of IS NULL AND kind<>'TRANSFER' AND amount>0;
CREATE INDEX ledger_duplicate_source_match ON ledger_transaction(source,account_id,currency,amount,merchant,booked_on)
 WHERE status='POSTED' AND duplicate_of IS NULL;
