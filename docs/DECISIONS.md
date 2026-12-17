# Decisions and outstanding integration gates

Settled without blocking development: one household; USD reporting; native USD/EUR values; positive debt balances; signed ledger inflows/outflows; explicit transfer and duplicate confirmation; shared local sessions; protected Docker secret files; visibly synthetic mock data; no public webhooks; PostgreSQL as sole financial store; maintain Phase 2–4 scope separately.

Material open gates for a live provider:

1. Exact institution names, account types, countries and user eligibility.
2. Household-owned provider credentials and approved production products.
3. Actual production cost and acceptable recurring provider fees. Core local functionality remains free of subscriptions.
4. Provider-approved linking origin/loopback redirect, consent and reauthorization support without public ingress.
5. Institution-specific MFA/consent lifetime and refresh limits. TSP remains explicitly unverified.
6. Provider data convention: sign normalization, authoritative balance timestamps, pagination cursor scope, removals, pending identifiers and availability of holdings versus balances.
7. HTTP timeouts bounded below the synchronization lease, provider rate limits, and sandbox/live test evidence.

Operational decisions: default localhost HTTP with non-Secure HttpOnly/SameSite cookies; use local TLS if Secure cookies are required. Phase 2 adds AES-256-GCM encrypted backups, immutable daily historical account membership, opt-in ECB reference-rate ingestion, explicit bank CSV mapping, and atomic provider-token data-key rotation. Legacy .dump backups remain unencrypted and are never removed automatically. Root key recovery remains a host-side responsibility; see docs/PHASE2.md.
