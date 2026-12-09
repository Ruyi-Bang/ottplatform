# StarCloset static cache refresh

The public Angular site serves a deployment-versioned copy of the published catalog and approved JPEG assets. Private drafts, credentials and unpublished media are not included.

## Enable automatic refresh

1. In Render, open the existing StarCloset static site (service `srv-dcac21uk1f9s739flmmg`), then Settings > Deploy > Deploy Hook.
2. Copy its secret deploy hook URL directly into the existing OTTPlatform backend's environment variable `STAR_CLOSET_STATIC_DEPLOY_HOOK_URL`. Do not put the URL in Git, frontend configuration, logs or chat.
3. Save the backend environment configuration. Confirm the application log reports that static cache automatic refresh is enabled.

The backend compares the authoritative public revision with the deployed `https://starcloset.online/catalog-revision.json` after startup and every two minutes while running. It requests a static deployment only if both revisions are valid and differ. A ten-minute minimum interval, thirty-minute retry interval for the same revision and three attempts per rolling 24 hours per running backend instance limit repeated builds. These guards reset on process restart and are not a persistent or workspace-wide budget. Monitor Render build usage; use a manual static deployment when needed. The secret is restricted to the exact existing static site's Render deploy endpoint; redirects are disabled.

A failed/incomplete snapshot build retains the preceding successful static deployment. A sleeping backend cannot reconcile changes until it next starts. A published item that is edited or removed may therefore remain in a previously generated cache until the next successful deployment. For urgent takedowns, immediately request and verify a replacement static deployment; if it cannot complete, restrict the affected public site until the cached material is removed. Previously downloaded copies cannot be recalled.

No new infrastructure is required. Without the configured hook the scheduler remains disabled. This does not guarantee zero usage charges or 24/7 backend uptime. Do not enable automatic rebuilds without verifying available build and bandwidth allowance.

## Verification

Check the public revision endpoint and static revision file, then compare after a reviewed publication change. Confirm the deployment succeeds, the new snapshot matches the authoritative revision, and the public page renders while the backend is unavailable. Test the hook against the static site only. Never publish test content without editorial approval.
