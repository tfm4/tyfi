# Phase 4 direction — 2026-11-17

Bank/brokerage connections remain deferred at the household's request. Phase 4 covers advanced reports, explainable spending anomalies and cash-flow forecasts. Credit-score tracking is excluded from the MVP after the deeper free-API feasibility review. Local AI insights remain optional later work. This document records design/research, not completed features.

## Credit-score scope decision

Credit-score tracking, manual history and score-provider interfaces are outside the MVP. The user's condition was a viable free API; no suitable ongoing-free production consumer-score API for this local desktop app was verified. Paid bureau/aggregator products, static sandboxes, alternative bank-behavior scores and financial-institution partnership programs do not satisfy that requirement. See [the provider-by-provider research](CREDIT_API_RESEARCH.md).

Existing debt balances, credit limits and utilization remain in scope, without claiming to calculate an official score. Do not add score screens, empty toggles, schemas or manual-entry workarounds for this MVP. Reopen the decision only with suitable verified production access and user direction.

## Friend-friendly desktop distribution

The installed macOS shell currently launches Docker Compose from a source project directory. It is a working developer/local installation, not a standalone consumer installer.

Recommended distribution architecture preserves React, Java/Spring and PostgreSQL. Bundle the frontend, a redistributable Java runtime and platform-specific PostgreSQL binaries with the application. A desktop supervisor owns initialization, health checks, process startup/shutdown, private credentials and loopback-only connections. The end user should not install Docker, Java, PostgreSQL or developer tools. Docker Compose remains useful for development/testing.

Acceptance experience: download a signed installer, install/open Tyfi, choose a household password and workspace preset, add accounts/import data. Store financial records separately from program files in the OS application-data directory. Backups, export/restore, migrations, crash recovery, process ownership/port conflicts and upgrades must work without Terminal commands. Provide a tested migration from the existing Docker database. Normal core use remains offline and needs no hosted database or hosted application backend. Background operation after closing the window must be explicit and configurable.

Build/test per target OS and architecture; Windows and macOS require separate packages and distribution/signing work. Targets are Mac and Windows. Standalone Mac and Windows portable preview builds now exist. Native Windows validation, public signing/notarization and automatic updates are not complete; see PACKAGING.md.

Packaging references:
- Java jpackage: https://docs.oracle.com/en/java/javase/25/jpackage/packaging-overview.html — platform-specific installable packages with a runtime; builds run on the target platform.
- PostgreSQL redistribution license: https://www.postgresql.org/about/licence/ — retain required notices and review bundled runtime/binary licenses as part of release engineering.

## Implementation sequence

1. Advanced saved/date-range reports and complete exports using the same effective ledger/accounting rules.
2. Explainable anomaly suggestions and cash-flow scenarios based on stored transactions, confirmed recurring schedules and explicit assumptions. Forecasts never alter reported balances or silently create transactions.
3. Consumer installer prototype preserving PostgreSQL, followed by lifecycle/recovery/update testing on the agreed target platforms before sharing with nontechnical users.

## Phase 4 implementation contract

V9 adds saved report filters, forecast-only cash-flow plans and anomaly dismissals. Reports use ledger_component so splits, refunds, reimbursements, transfer exclusions, pending/removed states and duplicate suppression remain consistent with existing analytics. Select one native currency per report; never add USD to EUR. Date ranges are inclusive and at most ten years. Account observation histories and frozen household net-worth snapshots remain actual records; savings/subscriptions are explicitly current-state sections. CSV exports protect textual spreadsheet fields. Saved reports store filters, not stale totals.

Anomalies are explainable review suggestions, not fraud detection: posted effective expense totals by transaction, compared with at least three preceding purchases at that merchant on the same account/currency in the previous 180 days. Flag at least 3x the median and at least 25 native currency units above it. Median/thresholds use BigDecimal. Evaluate recent 90 days. Reviews are keyed to the observed transaction/baseline signature, so financial changes can reopen a suggestion. Bounded baseline input must disclose truncation rather than claim complete analysis. No ledger mutation.

Forecasts start from selected unarchived checking/savings/cash account observations, in one native currency, with observation timestamps and goal allocations visible. Project tomorrow through a bounded 365-day horizon. Include only ACTIVE confirmed bills assigned to selected cash accounts and enabled manual income/outflow plans. Show exclusion counts and overdue schedules; same-day events are excluded from the future window. Credit-card purchase schedules are not cash-account payments. Unknown variable spending is not silently predicted. Plans are estimates only and never create transactions, update real balances or count as recorded income/spending. Preserve monthly anchors and leap dates; support one-time/weekly/biweekly/monthly/quarterly/annual manual plans. Warn about overlapping manual plans and Bills. No fake credit score or AI dependency.

Build separate Mac and Windows packages. Preserve the existing Docker installation until a separately tested standalone application is ready. Bundled PostgreSQL is built from verified official source with system-only runtime dependencies; bundle an OpenJDK runtime and frontend/backend. Store user data outside the bundle. Native first-run password entry, supervised local processes, loopback bindings, automatic encrypted backups, native backup/restore controls and migration from encrypted Docker backups are release requirements. Signing/notarization require an available Developer ID identity and must never be represented as complete without it. No release upload or messaging is authorized by local packaging work.

Platform preference confirmed: Mac and Windows. Mac packages are built/tested on this host. Windows needs its own native WebView2 shell, bundled runtime/PostgreSQL and a Windows test runner; cross-compilation alone is not runtime verification. Any unavailable signing credentials or Windows runner remain explicitly reported release gates.
