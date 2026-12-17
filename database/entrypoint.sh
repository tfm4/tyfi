#!/bin/sh
set -eu
# Read bind-mounted mode-0600 secrets before the official entrypoint drops privileges.
FINANCE_APP_PASSWORD=$(cat /run/secrets/db_app_password)
export FINANCE_APP_PASSWORD
exec /usr/local/bin/docker-entrypoint.sh "$@"
