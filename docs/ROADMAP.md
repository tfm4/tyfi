# Tyfi roadmap

## Current preview

Tyfi supports manual accounts and transactions, CSV imports, budgets, bills, savings goals, debt planning, investment records and reporting. The Mac app also supports bank linking with an approved Plaid production project. See the [README](../README.md) for platform setup and the [desktop test results](DESKTOP_TEST_RESULTS.md) for the validation performed.

## Next work

| Priority | Work | Acceptance |
| --- | --- | --- |
| Distribution | Package and sign the desktop apps | Validate Authenticode and macOS notarization for the desktop packages. The native Windows installer lifecycle has passed automated checks. |
| Onboarding | Validate a first-use walkthrough | An independent tester can create a household, import transactions, compare balances and create a recoverable encrypted backup. |
| Bank linking | Broaden setup and verify supported coverage | Document institution and product scope, timestamp provenance and developer-project requirements. Preserve authorization and revocation when deleting local data. |
| Daily use | Improve transaction review and corrections | Show effective split categories, preserve raw revisions for manual corrections, and make dialog focus and draft behavior consistent. |
| Import | Guide CSV mapping | Preview column choices, currency, dates and amount signs before committing. Keep source IDs and atomic imports. |
| Recovery | Surface runtime and backup status | Report failures and recovery progress, verify recovery across interruption scenarios, and document backup capacity and retention. |

See the [architecture](ARCHITECTURE.md) for accounting rules and storage boundaries, the [connection contract](PHASE5_CONNECTIONS.md) for bank linking, and the [packaging guide](PACKAGING.md) for release gates.
