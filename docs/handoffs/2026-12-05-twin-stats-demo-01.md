# Digital Twin statistics and showcase readiness — 2026-12-05

Owner: Codex integrator, task twin-stats-demo-01, branch codex/twin-stats-demo-01. Isolated worktrees: /home/adytm/github/baskettwin-showcase. User-required order respected: analytics completed/reviewed before the app audit started. Investor/data-partner copy is compact; real account metrics are separated from labeled sample charts.

## Implementation
- Frontend d0a6787: preference graph, category signal/spend charts, observed/declared composition, intent associations, learning pipeline; real owner-scoped metrics; explicit sample dataset toggle. Both /profile and /twin; keyboard/reduced-motion/mobile supported. No new dependency or API needed for analytics.
- Frontend ae279f5: background catalog-job polling/reload recovery; product-choice retries retain successful save versions, reapply failed saves against fresh versions and stable item IDs, and retry matching alone after successful saves. Added live capture/catalog verification. Existing smoke handles Hungarian zéró and valid estimated-complete totals; restart target configurable.
- Backend 97ff2eb: admin-only HTTP 202 catalog job submission/polling (legacy synchronous CLI retained), bounded to one job per process; latest status is in memory, merge audit/transactions remain durable. Planning-price join uses namespace-guarded listing primary-key lookup instead of a function on l.id. No schema migration: V1–V19 remain immutable.
- Database documentation: API/maintenance contract and docs/SHOWCASE.md. Runtime b9eb106 unchanged. Compatible publication order: backend, frontend, database.

## Evidence
- Frontend production build; 27 unit tests; 8 complete Playwright tests passed. Desktop/mobile screenshots inspected; no horizontal overflow or browser errors.
- Backend 149 tests passed; 7 focused planning regression tests passed after indexed-join correction. Independent reviews of analytics, retry logic, job contract and SQL join found no remaining blockers.
- Duplicate preview on 69,725 canonical products: synchronous 17.1s; background job accepted 75 ms, full scan 18.1 s, page-reload recovery passed, zero merges applied.
- Database EXPLAIN: old listing join ALL/BNL over 74,440 rows; fixed PRIMARY/eq_ref one row. Six-item test initially timed out returning from basket to map; full fixed journey passed.
- Real OpenRouter/DeepSeek: pasted synthetic Hungarian list correctly retained 2 L cola/.5kg bread and resolved all 3 products; six-item list resolved all 6, 168/168 complete planning baskets, 312 CURRENT lines / 696 planning lines, no browser errors/overflow. Estimates are not verified stock.
- Two disposable personas each confirmed 3 synthetic receipt images using actual OCR/catalog prices. Distinct learned favorites, explicit Zero override, semantic learning, cross-owner 404, duplicate idempotency, correction/stale 409, deletion rebuild and backend restart persistence passed. Test owners were deleted. No synthetic evidence entered real users' accounts.
- Local test projects baskettwin-showcase-test and baskettwin-showcase-live are isolated; live DB was a copy of the stopped Linux catalog volume. Original volumes/private env were not changed. Windows has a separate catalog snapshot; local numbers are not Windows counts.

## Public hosting and operation
At audit time shoppingt.win returned HTTP 530 with Cloudflare 1033, meaning no healthy tunnel connector. Windows host/operator must keep the laptop awake and its configured cloudflared connector connected. Code publication cannot repair an offline tunnel. BasketTwin-Deploy watches main/private env and rebuilds; no extra migration/reset/model download needed. No Windows/public end-to-end pass is claimed. See docs/SHOWCASE.md in database and Cloudflare's official troubleshooting guide.

## Verification commands / next owner
Run frontend npm test and npm run build; with mock stack run npm run test:e2e. Live checks: scripts/verify-showcase-capture.mjs, verify-recommendations.mjs, verify-shopping-twin.mjs and verify-catalog-maintenance.mjs (read-only preview). BASE_URL selects the deployment; BASKETTWIN_ENV_FILE selects private admin config. RESTART_BACKEND is opt-in and accepts BACKEND_CONTAINER/BACKEND_HEALTH_URL. Do not copy test secrets or overwrite named volumes.

Implementation is locally complete. GitHub CI is checked by the publishing turn after these documentation commits. Remaining external action: restore the Windows Cloudflare connector and verify the public deployment. No follow-up source crawl or destructive catalog merge is required for this release.
