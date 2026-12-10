# Separate AI testing budget

The local monthly testing ceiling defaults to 500 US cents ($5), independent of normal free-only routes. An administrator may reduce it to 0–500 cents through the encrypted configuration editor. All seven registered providers have editable daily/monthly local request caps; these never exceed their separately verified operator ceilings. Anthropic's paid adapter is not implemented. Changing a cap never enables any provider.

Paid testing is disabled by default. The sole staged paid test is an explicitly selected OpenAI text-only event-research request, not a search, vision, image-generation, or normal fallback route. It uses the existing source metadata and editorial review, permissions, cooldown and attempt limit. A qualified authorized account operator must review eligibility, terms, exact model and worst-case cost, provision the monthly reservation ledger, verify actual billing restrictions and explicitly authorize activation. The application requires independent protected activation/cost verification settings and nonexpired verification, positive request limits and a configured credential. No test runs without a committed reservation in the usage and budget ledgers; failed/uncertain calls are not refunded.

## Operational prerequisites

- Review and apply the updated `docs/sql/starcloset-local-allowance-write-view.sql` and new `docs/sql/starcloset-ai-test-budget.sql` in a nonproduction database before explicitly authorized production changes. Preserve restricted grants; the ledger requires only SELECT/INSERT/UPDATE for the existing application role.
- Confirm the configuration dashboard write readiness and restart requirements. No changes to actual billing, provider credits or existing usage counters result from this feature.
- Test using synthetic fixtures; do not activate external paid calls merely to verify the dashboard.

The $5 limit is a local ceiling on conservative pre-call reservations, not a guaranteed provider-side charge limit, balance or invoice. Actual charges could differ if the independently verified cost assumptions are wrong, provider pricing changes, or other clients use the account. No actual billing integration exists. The global service and free-provider guards remain in force for normal operations.
