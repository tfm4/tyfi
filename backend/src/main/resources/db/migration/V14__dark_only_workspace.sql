UPDATE workspace_preference SET theme='dark',revision=revision+1,updated_at=now() WHERE theme<>'dark';
ALTER TABLE workspace_preference ALTER COLUMN theme SET DEFAULT 'dark';
ALTER TABLE workspace_preference DROP CONSTRAINT workspace_preference_theme_check;
ALTER TABLE workspace_preference ADD CONSTRAINT workspace_preference_theme_check CHECK(theme='dark');
UPDATE integration_setting SET value='false' WHERE key='fx.polling.enabled';
