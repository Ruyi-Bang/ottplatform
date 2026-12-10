# Optional retailer click analytics

The feature is staged with `STAR_CLOSET_RETAILER_ANALYTICS_ENABLED=false` by default. No database write or report query runs while it is disabled. The public status endpoint reflects the flag; it does not provision or test the database.

## Before activation

1. Review and test `docs/sql/starcloset-retailer-clicks.sql` in a nonproduction database. Provision through the authorized database owner; do not grant DDL to the application.
2. Arrange daily retention maintenance (latest 90 UTC dates) using a separate authorized maintenance role. Confirm backups and infrastructure logging retention.
3. Review the published privacy notice, contact details and applicable privacy requirements. Confirm hosting logging, including request paths and IP/header processing.
4. Deploy the compatible frontend and backend, validate disabled-state behavior, and test opted-in clicks, opt-out, browser privacy signals, authorization, and retailer navigation in a nonproduction environment.
5. Only after these checks, explicitly set the flag in Render. Do not expose it as a public writable configuration setting. Disable again to stop future counts; previously recorded aggregates remain subject to retention.

## Scope

The interactive frontend sends only a published item ID in a nonblocking, credential-free request when opted in. The backend checks the origin, privacy headers, current published item and eligible retailer match, then increments the daily brand/match aggregate. The application stores no individual click records, visitor identifier, IP, user agent, URL or referrer in the aggregate table. Infrastructure may independently log requests. The global per-instance budget and two concurrency slots bound accepted traffic; origin and browser checks are not fraud prevention. Static no-JavaScript navigation is not counted. Repeat clicks, automated requests, service failures, consent and privacy controls limit interpretation.

The admin report returns current UTC day-inclusive 7/28/90-day totals and up to 25 brand labels. These are recorded outbound clicks, not unique people, affiliate conversions, commissions or revenue. No affiliate-network or payment API is connected.
