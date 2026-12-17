CREATE TABLE workspace_preference (
 id smallint PRIMARY KEY CHECK(id=1), revision bigint NOT NULL DEFAULT 0,
 configured boolean NOT NULL DEFAULT false, features jsonb NOT NULL CHECK(jsonb_typeof(features)='array'),
 widgets jsonb NOT NULL CHECK(jsonb_typeof(widgets)='array'), updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO workspace_preference(id,configured,features,widgets)
 VALUES(1,EXISTS(select 1 from account),'["budgets","goals","debt","bills","insights"]',
 '["netWorth","monthly","spending","groceries","connections","budgets","goals","bills","recent"]');
GRANT SELECT,INSERT,UPDATE,DELETE ON workspace_preference TO finance_app;
