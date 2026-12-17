ALTER TABLE workspace_preference ADD COLUMN theme varchar(10) NOT NULL DEFAULT 'system'
    CHECK (theme IN ('system','light','dark'));
