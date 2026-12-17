# Architecture and feasibility — 2026-11-16

## Current architecture

Tyfi is a single-household React and Spring Boot app backed by PostgreSQL and Flyway. The standalone desktop supervisor owns private PostgreSQL and application processes, with data and encryption keys stored outside the app. Compose remains available for running from source and development. Both paths use loopback for local access. The current standalone macOS preview can optionally use an approved Plaid project through protected local credential files. See [packaging](PACKAGING.md) and [the roadmap](ROADMAP.md) for platform evidence and release gates.

## Initial Compose design — 2026-11-16
Three containers: a static nginx frontend with same-origin /api proxy, one Spring Boot modular monolith, and PostgreSQL. Only nginx publishes 127.0.0.1:8080. No webhooks requiring public ingress: poll providers, with cached records accessible offline. External linking may need internet and a provider-approved loopback redirect; that is a provider onboarding gate, not permission to expose this application. PostgreSQL owns durable data and constraints; no broker or background service is needed. Use Java 25 and Spring Boot 4, JPA for account persistence and JDBC for explicit ledger upserts/reporting. No cloud integration is required for startup.

## Provider feasibility and costs
Primary sources reviewed before code:

- [Plaid pricing](https://plaid.com/pricing/): production plans/product charges require account-specific verification. Sandbox access is not a guarantee of free production use. Do not quote a fabricated per-household cost.
- [Plaid institution coverage](https://plaid.com/docs/institutions/) and [Investments](https://plaid.com/docs/investments/): brokerage data is a separate product; verify institution/product combinations in the provider dashboard. TSP coverage and authorization have NOT been established. TSP remains CSV/manual until confirmed.
- [Plaid European coverage](https://plaid.com/docs/institutions/europe/) and [country/product matrix](https://support.plaid.com/hc/en-us/articles/27895826947735-What-Plaid-products-are-supported-in-each-country-and-region): Germany is listed, but US and European product access/coverage are separate checks. Confirm the actual German bank and consent flow before enabling.
- [Teller](https://teller.io/) advertises free independent developer/prototyping access. [Institution API](https://teller.io/docs/api/institutions/) permits coverage checks; this does not establish free supported production access for brokerage or TSP.
- [finAPI prices](https://www.finapi.io/en/prices/) list Access B2C base licensing at EUR 60/month for up to 200 users, before applicable extras/tax. This is unattractive for one household. [Coverage](https://www.finapi.io/en/products/country-coverage/) includes Germany; institution and own-user terms still need confirmation.
- [GoCardless January 2026 terms](https://assets.ctfassets.net/40w0m41bmydz/3NuGGxoeVyKUEHQOZECAMf/4cb997a8f07eb5f8a063095f3a505fe7/Bank_Account_Data_Service_Terms_-_January_2026_.pdf) require requesting portal access. Do not assume new self-service free access.
- [Spring system requirements](https://docs.spring.io/spring-boot/system-requirements.html) support Java 25 on Boot 4.

Production Plaid credentials and Transactions Hosted Link creation were verified on 2026-11-20 using protected local configuration. The adapter and browser enrollment flow are described in PHASE5_CONNECTIONS.md; no real institution consent/ingestion or project-specific cost has been verified yet. Core use has no subscription; automatic aggregation may incur fees.

## Domain invariants
1. Amounts are numeric(24,8), rates numeric(24,12); accept at most eight decimal places and render at currency precision. Original currency and amount never change through conversion.
2. Asset balances are signed. Liabilities store nonnegative amounts owed. A provider-reported overpayment is stored separately as a credit on the liability account and contributes to assets and net worth. Available cash includes only checking, savings and cash balances. Net worth = included assets minus included liabilities. Archived accounts retain history and are excluded from current totals.
3. Native balances are authoritative dated observations, independent of the transaction ledger. Never add imported transactions to a provider balance. Missing FX excludes that currency from converted totals and marks the report incomplete.
4. Posted expense outflows minus refunds define spending. Transfers, pending and removed transactions do not contribute; category corrections do not alter source data. Positive income is separate from refunds. Credit card payments and investment contributions require transfer classification.
5. Provider identity is unique within a connection/account. Pending-to-posted uses provider references across the COMPLETE delta, preserving the normalized record and user category. Modifications append raw revisions. Removed records are tombstoned. A cursor advances only after successful atomic application.
6. CSV rows need a stable external_id per account; repeated imports are idempotent. Fuzzy date/merchant/amount matches generate review candidates, not destructive merges. Cross-source matches require explicit confirmation to avoid deleting legitimate repeat purchases.
7. Cross-account transfer candidates require opposite native amounts, same currency, distinct accounts and nearby dates; confirmation updates both sides atomically. Cross-currency transfers need explicit linking and actual exchanged amounts. No guessed exchange rate.
8. Splits must sum exactly to their parent; loan interest is expense and principal is transfer. Goal allocations must not exceed eligible account funds under lock. These Phase 2 features must not enter reports before those invariants exist.

## Initial relational schema
Flyway V1 defines household, institution, connection, account, balance_snapshot, category, categorization_rule, duplicate_candidate, ledger_transaction, raw_transaction_revision, import_batch, sync_history, exchange_rate, audit_event, and transfer_candidate. Keys are UUIDs; source uniqueness uses (account_id, source, external_id). Connections have encrypted token, cursor, next_run_at, lease_until, failure_count and status. Raw revisions retain JSONB independently of normalized fields. Balance snapshots are unique on account/as_of/source. FX is unique per pair/day/source; reporting uses latest rate on or before report date with its date visible. Index transactions by account/date and status, connections by next run, snapshots by date. Household is constrained to one row; no multi-tenancy or arbitrary user provisioning.

V3–V6 add financial management, frozen snapshots, recurring charges, FX settings and credential/token-key controls. V7 adds presentation preferences; V8 adds holding observations/revisions, investment activity/revisions, contribution plans and saved retirement assumptions. Credit scores are excluded from the MVP.

## Synchronization contract
FinancialProvider exposes id, supported capabilities and fetch(connection, cursor), returning a fully collected Delta of accounts, balances, added/modified transactions, removals and next cursor. Provider adapters own HTTP pagination, normalized sign conversion, institution error mapping and pagination-mutation restarts. The runner owns durable lease, throttling, retry scheduling, encrypted token access, status history and transactional application. A lease prevents competing runs; a bounded provider timeout must finish within the lease. Failure never advances cursor or successful timestamp. Authentication failures mark REAUTH_REQUIRED, rate limits/backoff defer next attempt, offline errors keep stored records intact. Bank cadence 12h; investment-only connections 24h; configurable per connection. Manual sync respects next allowed provider call, with a short cooldown after success.

## Security and failure scenarios
One-time household password comes from a protected Docker secret and is BCrypt-hashed in the database; subsequent startup cannot reset it. Sessions expire after 30m; rotate on login; CSRF token required for logout and mutations. Login throttling is bounded for this loopback app. HTTP cookies cannot have Secure on the default HTTP origin; enable it behind locally configured TLS. XSS still threatens unlocked sessions: restrictive CSP, no remote assets and text rendering only. Local malware/admin access remains outside the app's trust boundary.

Encryption key loss makes provider tokens unrecoverable; reconnect rather than bypassing encryption. Key rotation needs re-encryption before removing the old key. Database failure rolls back updates. Retry exhaustion is visible and remains recoverable. Import errors roll back the entire batch. Backups include history, credentials hashes and encrypted tokens: encrypt before retention, restrictive permissions, keep encryption key separately, verify restore in an isolated database before replacing live data. Runtime role cannot migrate or create roles; migration owner runs separately through Flyway credentials.

## Unresolved gates
Which institutions and brokerage/TSP accounts? Which provider approves personal use and loopback linking, at what recurring cost? What host OS and backup destination/retention? Is local HTTPS desired? What is the household timezone for reporting (default Europe/Berlin), and earliest historical data? No answers are needed for mock/manual/CSV progress. Real institution linking remains gated. Optional public ECB reference-rate retrieval is implemented; recovery procedures must still be verified periodically by the household.

## Verified implementation notes
The initial implementation uses Spring Boot 4.0.9 (available maintenance release checked through Maven metadata). A fenced lease owner and a 90-second provider timeout prevent stale workers from applying updates after lease expiration. PagedSync collects complete updates and restarts mutated pagination from the original cursor. Phase 2 freezes daily household membership/balance/FX snapshots; legacy history is reconstructed once with an explicit policy, and incomplete observations are excluded from the chart. Manual balance provenance is separate from account connection source. Phase 3 adds separate native holdings/activity records, contribution-adjusted gain and clearly labeled Modified Dietz estimates after explicit cash-flow completeness confirmation. Holdings never add a second asset balance.

A fourth, lightweight PostgreSQL-client container writes daily local backups; it adds no hosted infrastructure. The frontend joins an ordinary bridge as well as the internal network because Docker Desktop did not publish ports on an internal-only network. Host bindings remain 127.0.0.1.

## macOS desktop shell
Tyfi.app is an optional native Cocoa/WKWebView window over the same localhost frontend. It starts Docker and the existing Compose stack, exposes no JavaScript/native command bridge, and restricts in-window navigation to the existing loopback origin. The bundle contains compiled UI code, its launcher and project path; secrets and financial records remain in the original local deployment. Quitting the shell leaves background services running. See desktop/macos/README.md for installation and verification.


## Optional workspace modules
V7 preferences select navigation and dashboard presentation; they never act as authorization or mutate financial records. New households see starter presets; existing households keep Phase 2 views. Investment and retirement modules are opt-in. See [Phase 3 policies](PHASE3.md) for accounting boundaries and projection methods.

## Retired demo — 2026-11-20

The synthetic provider is now test-only and absent from the shipped JAR. The household UI and API no longer offer demo creation, pause/resume or reauthorization. V13 transactionally removes explicit MOCK data, deletes demo-only historical observations, and retains frozen real membership/FX on mixed dates. Ambiguous ownership or confirmed cross-links abort cleanup for review. This explicit user-requested synthetic cleanup does not change retention rules for real financial records.

## Session activity and automatic refresh — 2026-11-21

SessionDeadline stores and enforces a 30-minute inactivity deadline independently of the servlet container's last-access tracking. Authenticated API activity renews it; requests marked X-Tyfi-Background and session-status reads do not. Login rotates the server session and initializes a new deadline; expired sessions cannot be extended. Public CSRF generation remains available for a fresh login after expiry. Response headers advertise server time/deadline, and the frontend compensates for clock skew and request duration, ignores older concurrent deadlines, warns during the final two minutes and hides private views at expiry. The explicit extension endpoint is authenticated and CSRF-protected. No periodic keepalive is introduced.

## Standalone local setup and connection lifecycle — 2026-11-22

The current standalone Mac app owns its bundled Java/PostgreSQL services and private data directory; the earlier Docker shell description is historical. Optional production Plaid setup is native-only through the private control listener, never a renderer-to-native credential bridge. Atomic owner-only credential-pair installation restarts the backend and refuses changes while active provider connections/enrollment exist. Credentials remain outside program files and exports. A different household must use its own approved access or manual/CSV; no shared hosted service is introduced.

Disconnect is a durable connection state machine in the existing connection row. DISCONNECTING excludes regular sync, shares its fenced lease, retains the encrypted token for provider removal retries, and respects the runner's backoff/Retry-After principles. DISCONNECTED follows successful removal and clears the token/cursor while retaining all financial observations/history and presentation/inclusion choices. Existing institution identity guards prevent accidental balance duplication after revocation; fresh re-linking of a revoked institution is deliberately blocked pending explicit identity reconciliation. V16 also adds persistent recurring-suggestion dismissal without new financial tables. See PHASE2.md and PHASE5_CONNECTIONS.md for exact policies and limits.
