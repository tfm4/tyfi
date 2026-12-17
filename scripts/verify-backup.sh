#!/bin/sh
# ONLY the disposable e2e Compose project: never use the household database.
set -eu
cd "$(dirname "$0")/.."
umask 077
c() { docker compose -p household-finance-e2e -f compose.yaml -f compose.e2e.yaml "$@"; }
mkdir -p .tools
# Keep this encrypted test artifact for inspection; never overwrite a previous backup.
artifact=$(mktemp .tools/e2e-restore-check.XXXXXXXX)
original=$(c exec -T db psql -U postgres -d finance -Atc "select concat_ws(',',(select count(*) from ledger_transaction),(select count(*) from investment_holding),(select count(*) from holding_revision),(select count(*) from investment_activity),(select count(*) from investment_activity_revision),(select count(*) from investment_contribution_plan),(select count(*) from retirement_scenario),(select count(*) from workspace_preference),(select count(*) from saved_report),(select count(*) from forecast_plan),(select count(*) from anomaly_review))")
c run --rm --no-deps -T backup dump > "$artifact"
# Fail if a previous verification database exists; never replace an existing database.
c exec -T db createdb -U postgres finance_restore_check
c run --rm --no-deps -T backup restore --database finance_restore_check < "$artifact"
restored=$(c exec -T db psql -U postgres -d finance_restore_check -Atc "select concat_ws(',',(select count(*) from ledger_transaction),(select count(*) from investment_holding),(select count(*) from holding_revision),(select count(*) from investment_activity),(select count(*) from investment_activity_revision),(select count(*) from investment_contribution_plan),(select count(*) from retirement_scenario),(select count(*) from workspace_preference),(select count(*) from saved_report),(select count(*) from forecast_plan),(select count(*) from anomaly_review))")
current=$(c exec -T db psql -U postgres -d finance -Atc "select concat_ws(',',(select count(*) from ledger_transaction),(select count(*) from investment_holding),(select count(*) from holding_revision),(select count(*) from investment_activity),(select count(*) from investment_activity_revision),(select count(*) from investment_contribution_plan),(select count(*) from retirement_scenario),(select count(*) from workspace_preference),(select count(*) from saved_report),(select count(*) from forecast_plan),(select count(*) from anomaly_review))")
[ "$original" = "$restored" ] && [ "$original" = "$current" ] || {
 echo 'E2E financial/preferences counts differ; verification database retained for inspection.' >&2
 exit 1
}
c exec -T db dropdb -U postgres finance_restore_check
echo 'Encrypted backup verified on the disposable e2e stack; isolated restore ledger, investment, scenario, preference and Phase 4 counts match.'
