#!/bin/sh
set -eu
case "$FINANCE_APP_PASSWORD" in *[!a-f0-9]*|'') echo 'Invalid app password format' >&2; exit 1;; esac
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set=app_password="$FINANCE_APP_PASSWORD" <<'SQL'
CREATE ROLE finance_app LOGIN PASSWORD :'app_password';
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SQL
