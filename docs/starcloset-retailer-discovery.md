# StarCloset: zero-additional-spend orchestration

## Policy
The default is local/manual processing. No outbound request is authorized by a key alone. No paid fallback is supported in this draft. Existing OTTPlatform OpenAI usage outside StarCloset is unaffected.

Use browser Fashionpedia/ONNX first, reuse reviewed published catalog links, optionally analyze an authorized compressed event photo with a verified free vision model, and use Brave for missing retailer URLs and on-demand public event research. All suggested matches remain subject to editorial review. Raw provider results are not cached pending storage-rights review.

## Provider configuration
The shared OTTPlatform AI service in RuyiBang.ottPlatform.ai registers GEMINI, GROQ, OPENROUTER, OPENAI, ANTHROPIC, BRAVE and CLOUDFLARE. Cloudflare FLUX.1 schnell text-to-image is implemented and can be enabled only for an eligible verified Workers Free account. OpenAI vision transport is implemented but blocked by the strict zero-spend policy. Gemini, Groq and pinned OpenRouter :free models have vision adapters; Brave has a search adapter. OpenAI and Anthropic are explicitly blocked under the zero-spend policy; their normal APIs are metered. TEXT routes are implemented for verified eligible Gemini, Groq and pinned OpenRouter :free models; metered OpenAI and Anthropic remain blocked. IMAGE routes support only pinned Cloudflare FLUX.1 schnell on a verified Workers Free account. Google Custom Search is removed because no existing account is available; Gemini API is separate.

All providers are disabled by default. AI_SERVICE_ENABLED defaults to false. Use AI_P_* as the preferred prefix for the settings below (legacy STAR_CLOSET_P_* accepted). Standard provider credential names such as OPENAI_API_KEY, GEMINI_API_KEY, GROQ_API_KEY, OPENROUTER_API_KEY, BRAVE_SEARCH_API_KEY and CLOUDFLARE_API_TOKEN are recognized. For each eligible provider P, configure only server-side:
- STAR_CLOSET_P_API_KEY (legacy STAR_CLOSET_BRAVE_SEARCH_API_KEY and OPENAI_API_KEY also recognized).
- STAR_CLOSET_P_ENABLED=true only after verifying terms, account and model eligibility.
- STAR_CLOSET_P_NO_OVERAGE_VERIFIED=true only if provider/account settings prevent all paid overage; never set this for an account with automatic paid overage or uncertain billing.
- STAR_CLOSET_P_VERIFIED_UNTIL=YYYY-MM-DD, the UTC date when the verified entitlement expires or must be rechecked.
- STAR_CLOSET_P_DAILY_LIMIT and STAR_CLOSET_P_MONTHLY_LIMIT: positive conservative request caps, within actual remaining quota, accounting for other consumers of the account and provider reset times. Zero/unset disables requests.
- STAR_CLOSET_P_VISION_MODEL: exact image-capable model ID verified on that account. OpenRouter requires a pinned :free model. Do not use automatic model routing.
- STAR_CLOSET_P_TEXT_MODEL (or AI_P_TEXT_MODEL): pinned, verified eligible text model.
- STAR_CLOSET_RETAILER_DOMAINS: approved retailer hostnames.

P is a provider enum name (e.g. GEMINI). Do not commit secrets. Do not activate paid accounts or purchase credits. The service cannot independently verify provider billing contracts, quota or changes in pricing. A provider with no hard zero-overage control must remain disabled. The free tier of some providers may use input data to improve their products; verify permitted commercial processing and data-use terms before enabling them. Require explicit permission for external image processing, including any configured fallback provider.

Official references:
- https://ai.google.dev/gemini-api/docs/pricing
- https://console.groq.com/docs/rate-limits
- https://openrouter.ai/collections/free-models
- https://platform.openai.com/pricing/
- https://platform.claude.com/docs/en/about-claude/pricing
- https://brave.com/search/api/

## Persistent cost gate
Review and provision docs/sql/starcloset-ai-usage.sql in a nonproduction database first. Use the existing restricted application role. Each outbound attempt reserves both a UTC daily and monthly counter in one independent committed transaction before sending. Failed attempts count. The database primary key and conditional updates enforce per-provider limits across backend restarts and replicas sharing the ledger. Missing or unavailable ledger fails closed. No raw images, keys or search results are stored by the ledger.

These are request ceilings, not dollar estimates or a guarantee about third-party billing. Keep provider-side hard zero-spend controls, dedicated keys/accounts where possible, and conservative quotas. No automatic retries or paid model escalation. At most two vision attempts per request, with bounded compressed JPEG and output length. Provider failure or exhaustion returns manual review. Brave requests are gated individually. No provider web-search/agent tools are enabled in vision requests.

## Initial endpoints
- GET /api/starcloset/manual/ai/overview: admin-only provider readiness and reserved UTC daily/monthly counters; unavailable ledger is reported explicitly. No external requests.
- GET /api/starcloset/manual/ai/routes: eligible configured routes, no keys; not a live quota check.
- POST /api/starcloset/manual/ai/vision: multipart image plus externalProcessingPermissionConfirmed=true. Admin only; returns unverified fashion hints and search queries, or MANUAL_REVIEW.
- POST /api/starcloset/manual/retailer-discovery: reviewed catalog reuse, then gated Brave search. Admin only.

## Remaining work
- Admin frontend has opt-in photo analysis; the AI Control Center dashboard has been retired; suggestions can be added as metadata-only items without crops. Existing retailer lookup is separate. Standalone thumbnail storage and approval are implemented, including a gated text-to-image preview; on-demand event research and source-linked metadata review are implemented. Location, description and SEO suggestions remain research references pending event schema extensions.
- Add text ranking only if needed and under the same gate; no autonomous loops.
- Test provider response contracts and exact model eligibility with operator-approved test keys and no paid overage.
- Run frontend/backend builds, unit tests, database integration tests (concurrent reservations, restarts, exhausted quotas, rollback), and verify authorization. No live calls, deployment, or database migration have been performed.
- Add admin usage display and provider quota monitoring before production. Retain only reviewed catalog data under applicable terms.

## Product illustration generation
- POST /api/starcloset/manual/drafts/items/{id}/display-thumbnail/generate: admin-only, unpublished item, explicit permission, existing thumbnail storage required. Sends only item category, name and color; no event photograph. Returns a normalized JPEG preview, not a published asset.
- Review the illustration and verify rights, then approve through the existing display-thumbnail upload endpoint. Generated visuals are not verified product photos.
- Uses Cloudflare `@cf/black-forest-labs/flux-1-schnell` with four steps. Text-to-image is not reference-image reconstruction. No automatic retry, no paid fallback. OpenAI image generation remains blocked under strict zero-spend policy.
- Required server-side settings in addition to the shared quota schema: CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID, AI_SERVICE_ENABLED=true, AI_CLOUDFLARE_ENABLED=true, AI_CLOUDFLARE_ACCOUNT_PLAN=WORKERS_FREE, AI_CLOUDFLARE_NO_OVERAGE_VERIFIED=true, AI_CLOUDFLARE_VERIFIED_UNTIL=YYYY-MM-DD, AI_CLOUDFLARE_IMAGE_MODEL=@cf/black-forest-labs/flux-1-schnell, AI_CLOUDFLARE_DAILY_LIMIT and AI_CLOUDFLARE_MONTHLY_LIMIT. No numeric quota is presumed; request caps must conservatively account for actual neuron allowances and other account consumers.
- Review and provision docs/sql/starcloset-ai-usage.sql and docs/sql/starcloset-display-thumbnail.sql before activation. Do not enable a paid plan or mark unverified settings true.
- Reference: https://developers.cloudflare.com/workers-ai/models/flux-1-schnell/ and https://developers.cloudflare.com/workers-ai/platform/pricing/.
- Generated thumbnails are preferred in Angular catalog, static SEO output and Reel exports, with public AI illustration labels. No existing image is overwritten.

## On-demand event research
- POST /api/starcloset/manual/ingestion/{key}/research, admin-only; body {"externalProcessingPermissionConfirmed":true}.
- Reads existing source metadata, makes at most one gated Brave request and one gated text-model request. No background jobs, retries, paid fallback, image uploads or source-page crawling.
- Configure AI_GEMINI_TEXT_MODEL, AI_GROQ_TEXT_MODEL or AI_OPENROUTER_TEXT_MODEL with a verified eligible pinned model and the existing provider caps; AI_BRAVE_ALLOW_TEXT_PROVIDER_TRANSFER defaults to false. Set it true only after confirming that onward transfer of search excerpts to configured text providers is permitted. Otherwise the model receives original recorded source metadata only.
- Suggestions cite numbered evidence with a verbatim excerpt; proposed dates require a literal date match and must be valid past/present dates. This is a conservative validation check, not independent fact verification. The original record is never modified automatically.
- Review source links and individually select event name/date/type suggestions in the inbox; existing event fields and photo rights are preserved. Location/description/SEO suggestions are displayed as references only until corresponding persistence is designed.
- No raw provider responses or search excerpts are persisted by this endpoint. No publication happens automatically. Verify account rights, quotas, schema, build and staging before enabling providers.
