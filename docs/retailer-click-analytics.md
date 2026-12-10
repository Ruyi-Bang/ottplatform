# Optional retailer click analytics

The feature is staged with `STAR_CLOSET_RETAILER_ANALYTICS_ENABLED=false` by default. No collection writes or click reports run while it is disabled. An administrator can separately inspect read-only retention status. The public status endpoint reflects the flag; it does not provision or test the database.

## Before activation

1. Review and test `docs/sql/starcloset-retailer-clicks.sql` in a nonproduction database. Provision through the authorized database owner; do not grant DDL to the application.
2. Arrange daily retention maintenance (latest 90 UTC dates) using a separate authorized maintenance role. Confirm backups and infrastructure logging retention.
3. Review the published privacy notice, contact details and applicable privacy requirements. Confirm hosting logging, including request paths and IP/header processing.
4. Deploy the compatible frontend and backend, validate disabled-state behavior, and test opted-in clicks, opt-out, browser privacy signals, authorization, and retailer navigation in a nonproduction environment.
5. Only after these checks, explicitly set the flag in Render. Do not expose it as a public writable configuration setting. Disable again to stop future counts; previously recorded aggregates remain subject to retention.

## Scope

The interactive frontend sends only a published item ID in a nonblocking, credential-free request when opted in. The backend checks the origin, privacy headers, current published item and eligible retailer match, then increments the daily brand/match aggregate. The application stores no individual click records, visitor identifier, IP, user agent, URL or referrer in the aggregate table. Infrastructure may independently log requests. The global per-instance budget and two concurrency slots bound accepted traffic; origin and browser checks are not fraud prevention. Static no-JavaScript navigation is not counted. Repeat clicks, automated requests, service failures, consent and privacy controls limit interpretation.

The admin report returns current UTC day-inclusive 7/28/90-day totals and up to 25 brand labels. These are recorded outbound clicks, not unique people, affiliate conversions, commissions or revenue. No affiliate-network or payment API is connected.

## Retention readiness

The administrator-only `GET /api/starcloset/manual/analytics/retention-status` reports the earliest aggregate date and number of aggregate rows older than the latest 90 UTC dates. It never deletes data or schedules a job. Unavailable checks return null rather than zero; an empty table is not evidence that daily maintenance is configured. Confirm a separately authorized maintenance schedule, restricted role, successful executions, and host/backup retention before collection activation. Do not use the application runtime role to grant itself deletion rights.

## Maintenance implementation

The staged SQL file `docs/sql/starcloset-retailer-retention.sql` creates a private no-argument cleanup function that removes only aggregate rows outside the most recent 90 UTC calendar dates. It does not schedule or run the function. The isolated PostgreSQL workflow checks the cutoff, rejects direct deletion by the restricted maintenance role and rejects cleanup execution by the application role. The production scheduler must use a separate approved maintenance identity; grant only schema USAGE and EXECUTE on that function. Check scheduler compatibility with database compute suspension and potential hosting cost. Do not install an extension, create a paid service, or schedule production deletion without explicit authorization for that target. Validate the first successful run and ongoing schedule before enabling collection.
