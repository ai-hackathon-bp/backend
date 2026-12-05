# Shopping Twin handoff — shopping-twin-02

Owner/integrator: Codex. Date: 2026-12-05. Branch: codex/shopping-twin-02 in all four sibling repositories. Status: implementation reviewed; final actual two-owner/restart demonstration and publication still in progress.

## What changed

- Backend: V15 priced-offer eligibility view and freshness policy, import rejection/quarantine, priced shortlist and owner/version/offer cache; real DeepSeek selection; durable semantic jobs and validated owner evidence; profile/association/brand/store controls; receipt correction and versioned confirmation; bounded HTTP/frontier/lease execution and interrupted-job recovery.
- Frontend: Shopping Twin branding, priced-product review before nearby comparison, price provenance/scope, lazy /profile with real procedural Three.js avatar, favorites/associations/privacy controls and non-WebGL fallback. Confirmed receipts can return to review; confirmation sends the saved receipt version.
- Database: portable Compose knobs, Windows backend port parameter, cloud/live instructions and SHOPPING_TWIN.md contract. ADR-0003 records decisions. ai-runtime retains the optional pinned local runtime; no model/weights changes.

V1–V15 are immutable (V15 applied on this Windows PC). Further schema work starts V16. No private env, credential, upload, screenshot or model weight is versioned. Existing backend/HELP.md and root docs/screenshots were preserved outside staging. Internal basket-twin identifiers and volumes remain unchanged.

## Verification so far

- Java 21 / MariaDB Testcontainers: full Maven verify 104 passed, zero failures/errors/skips; additional expired-execution recovery integration test passed (105 distinct tests total). Tests cover positive/fresh price requirements, missing/zero/negative/currency rejection, owner isolation, cache invalidation/invalid AI IDs, outside-transaction semantic calls, reset/duplicate/deletion, substitution evidence, budgets/access denial/rate limits/depth/cancellation, recovery and receipt correction/stale confirmations.
- Frontend TypeScript/Vite build passed; 13 unit tests passed. Six deterministic mock Playwright tests passed before the final correction control. Two profile/WebGL/fallback/responsive tests passed on cloud deployment; populated-profile mobile refinement is being checked by the actual workflow.
- Actual OpenRouter authentication and text completion passed for deepseek/deepseek-v4.1-flash. Actual image OCR, persisted semantic patterns and receipt-driven Coca-Cola recommendation have passed. Full two-owner/restart script is still running; do not claim that final proof until the completion addendum below.
- Real bounded collection demonstrated MAX_RUNTIME_REACHED (GVH, 150 pages/154 requests), MAX_PAGES_REACHED (Lidl/Penny), NO_NEW_PRODUCTS (Coop), and COMPLETED leaflet discovery (SPAR). Remaining source frontiers are incomplete; this is not full national/shop coverage.
- Independent read-only review approved price/ownership/crawl/learning and receipt version safety. Reviewer found and prompted fixes for exhausted retry recovery, stale confirmations after correction and interrupted execution state.

## Run and next step

Canonical startup: database/scripts/start-live-data.ps1 -BackendPort 8081 (Windows here), or sh scripts/start-live-data.sh. AI_PROVIDER=openrouter; model deepseek/deepseek-v4.1-flash, credential only ignored server .env. Local URLs: http://localhost:5173, /profile; backend http://localhost:8081. Port 8080 belongs to another project. Preserve database/uploads/models named volumes; never down -v. Private environment selects cloud+live Compose by default. Local Ollama is optional, not silently used as a fallback.

Actual E2E: from frontend set AI_PROVIDER=openrouter and optionally RESTART_BACKEND=1; run node scripts/verify-shopping-twin.mjs. Uses labelled synthetic receipt images, actual model calls and real retailer prices; owns and deletes only disposable test users. Baseline verification: npm test, npm run build, npx playwright test (mock stack for fixture tests); backend ./mvnw -B -ntp -Dapi.version=1.44 verify.

Integration order: backend and frontend together (receipt confirmation now requires version), then database deployment/docs and runtime docs. Recipient: next integrator. Finish actual script, redeploy final reviewed changes, record source quality/counts, commit/push each repo independently and add exact refs/results below. Linux deployment data from earlier handoffs is separate; never reuse those counts as Windows evidence.

Known limits: HUF only; source-specific identities may describe the same physical SKU; source categories/metadata can be imperfect, so model output and product review remain important. Online/chain minima do not prove physical shelf availability. An incomplete basket never receives a complete total. Model confidence is uncalibrated. Numeric spending/price ranges are observations, not claims about personal financial sensitivity. The original procedural avatar is not a licensed external character; optional GLB assets require their own provenance/license. Deferred HTTP conditional caching is not claimed; current crawler uses durable frontier, canonical URLs and response-content duplicate checks.
