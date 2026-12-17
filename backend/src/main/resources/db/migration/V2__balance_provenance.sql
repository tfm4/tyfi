ALTER TABLE account ADD COLUMN IF NOT EXISTS balance_source varchar(20) NOT NULL DEFAULT 'MANUAL' CHECK(balance_source IN ('MANUAL','CSV','MOCK','API'));
UPDATE account SET balance_source=source;
