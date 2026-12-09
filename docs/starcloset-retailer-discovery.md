# StarCloset: cost-aware retailer discovery

## Implemented in the draft branch
- Browser Fashionpedia/ONNX detection remains the first step; no paid image inference or external photo upload.
- Reuse previously published catalog links with matching item name and brand (and color when supplied), as unverified suggestions.
- Bounded in-process cache: 256 entries, six hours for successful results, ten minutes for empty results.
- Optional existing Google Custom Search JSON API account, followed by Brave Web Search only on no eligible results or provider failure. No new Google entitlement is assumed; skip Google if the legacy service is unavailable.
- Total default external search cap: 30 requests per UTC day per backend process, including failed attempts. This resets on process restart and is not a hard account-wide spending limit. Set provider-side billing/quota limits before production.
- Admin-only route; only item name, brand and color are sent to search providers; no automatic exact matches or publication.

## Configuration (server only)
- STAR_CLOSET_GOOGLE_SEARCH_API_KEY and STAR_CLOSET_GOOGLE_SEARCH_ENGINE_ID: optional existing eligible legacy Google account.
- STAR_CLOSET_BRAVE_SEARCH_API_KEY: optional Brave key.
- STAR_CLOSET_RETAILER_DAILY_REQUEST_LIMIT: defaults to 30; zero disables external requests.
- STAR_CLOSET_RETAILER_DOMAINS: comma-separated approved retailer domains.

Do not commit secrets. Do not activate paid services without operator approval. Search results are candidates, not evidence of live stock or authenticity.

## Next steps before deployment
1. Verify actual Google and OpenAI integrations and quotas; use a provider adapter for any supported replacement Google service. Do not assume ChatGPT subscription or connector access supplies production API entitlement.
2. Move cache and quota counters into existing PostgreSQL via a reviewed migration, with atomic quota reservations, expiration and per-provider counters; do not add a separate paid cache.
3. Reuse permitted ingestion source metadata and retailer product feeds where licensed; avoid repeatedly fetching sources or submitting duplicate event jobs.
4. Optional opt-in batched vision analysis using existing authorized AI API integration for unclear garments only; confirm processing rights before sending any crop to a third party. Use the smallest suitable model and set input/output budgets. Only rank URLs actually retrieved; do not invent URLs.
5. Track provider calls, cache hit rates, reviewed matches and estimated spend, with a configurable daily/monthly ceiling; default to manual review if exhausted.
6. Build frontend and backend; test cache expiry, quota exhaustion, URL allowlist, authorization, provider failures, no-key behavior, and existing manual publication before enabling live traffic.

No live provider calls, deployment, or database migration are performed by this draft.
