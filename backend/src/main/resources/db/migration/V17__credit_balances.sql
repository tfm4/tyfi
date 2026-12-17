ALTER TABLE account ADD COLUMN credit_balance numeric(24,8) NOT NULL DEFAULT 0;
ALTER TABLE account ADD CONSTRAINT account_credit_balance_check CHECK (
  credit_balance >= 0 AND
  (credit_balance = 0 OR
    (type IN ('CREDIT_CARD','PERSONAL_LOAN','AUTO_LOAN','MORTGAGE','OTHER_DEBT') AND balance = 0))
);

ALTER TABLE balance_snapshot ADD COLUMN credit_balance numeric(24,8) NOT NULL DEFAULT 0;
ALTER TABLE balance_snapshot ADD CONSTRAINT snapshot_credit_balance_check CHECK (
  credit_balance >= 0 AND (credit_balance = 0 OR amount = 0)
);
