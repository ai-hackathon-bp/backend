# Shopping Twin final handoff — shopping-twin-02

Owner/integrator: Codex. Date: 2026-12-05, Europe/Budapest. Status: complete, published to all four main branches, deployed and verified on this Windows PC. Working branch: codex/shopping-twin-02. Local root coordination is separately committed; it has no published remote.

## Implementation and fixes

Backend adds V15 priced-offer eligibility/freshness, rejection/quarantine, 10–30 priced candidates, owner/version/offer-aware caching, actual DeepSeek ranking, durable semantic jobs with validated owner receipt evidence, profile APIs and editable associations/products/brands/stores. Confirmation creates idempotent evidence; correction withdraws it and requires versioned reconfirmation; deletion/reset invalidate stale model responses. Accepted substitutions do not become habitual-product evidence. Monetary totals, frequencies, recency and paid-price ranges are computed deterministically; semantic associations come from the model outside the confirmation transaction.

Frontend now uses Shopping Twin branding and the tagline “Your shopping list. Your preferences. Your best prices.” The review journey has a priced-product step before nearby shops. /profile shows priced favorites, unavailable history, associations, evidence, store preferences and privacy controls. A real, lazy Three.js/R3F procedural human avatar supports drag, gentle motion, color, reduced motion/offscreen pause and an accessible WebGL fallback. It has no third-party character asset; see frontend/docs/AVATAR.md for license/replacement. Mobile resizing was verified with the canvas already rendered.

Database owns portable Compose limits/docs and Windows -BackendPort support. Backend owns V15; V1–V15 are now immutable. Future schema changes start V16. ai-runtime remains the optional pinned local Ollama runtime, unchanged in behavior. Internal package/container/database identifiers and volumes remain intact.

## Exact published application commits

- [backend f97de39](https://github.com/ai-hackathon-bp/backend/commit/f97de39e5b8d6f2212e122af60184f2dddd0f49c)
- [frontend 12c83ed](https://github.com/ai-hackathon-bp/frontend/commit/12c83ed0ae987f0466010973bf2afa0837bf6b57)
- [database 5e31aa5](https://github.com/ai-hackathon-bp/database/commit/5e31aa52f7778dc59a314f6ad51a3626441f7f78)
- [ai-runtime 5e3a31a](https://github.com/ai-hackathon-bp/ai-runtime/commit/5e3a31a0d2bbcc4a4b39716b55f45510877a41e0)

These are the tested implementation commits. A subsequent documentation-only commit in each repository records this final evidence; Git history identifies those commits. Integrate backend and frontend together because POST /receipts/{id}/confirm now requires {confirmed:true, version:<PATCH response version>}. Remaining endpoints and details: database/docs/SHOPPING_TWIN.md and ADR-0003.

## Actual AI and persistent learning evidence

AI_PROVIDER=openrouter; exact supplied model deepseek/deepseek-v4.1-flash. Credentials stay in ignored backend-only database/.env; no hidden mock fallback. The optional local Ollama container was stopped after verification, retaining its model volume.

The reproducible frontend/scripts/verify-shopping-twin.mjs passed against actual cloud inference and real source prices, using explicitly labelled synthetic receipt images and disposable test owners:

- User A confirmed three Coca-Cola 0.33 L receipts. A new “cola” list selected that actual product, 379 HUF, with CLOUD_AI_PERSONALIZED.
- User B confirmed three Pepsi Cola Zero 1.5 L receipts. The identical “cola” list selected that different product, 629 HUF, with CLOUD_AI_PERSONALIZED.
- Both owners received validated persisted semantic patterns from the real model. Evidence IDs belonged only to their own receipts. Explicit Coca-Cola Zero overrode ordinary-cola history.
- Re-upload/confirmation did not add evidence twice; another owner could not read the receipts. Backend restart restored both guest identities, exact Twin versions, semantic profiles and subsequent personalized recommendations.
- The UI reopened a confirmed receipt for correction. An old confirmation was rejected with 409; reviewed reconfirmation succeeded. Deleting a receipt reduced the observed count to two and rebuilt semantic state. All disposable test owners were deleted afterward.
- Populated desktop/mobile profile screenshots were visually inspected locally, including the actual WebGL model; screenshots/private session state are not published.

A separate real-provider three-user test on “tej, 2L kóla, fél kg kenyér” passed saved Mizo/Pepsi/sliced-bread preferences, Coca-Cola preferences and honest cold-start guesses, including Hungarian quantities. These checks used actual network inference, not mock providers.

## Prices and current Windows data

Snapshot 2026-12-05T14:43:45.140Z (15:43 Budapest): **8,299 real products with an eligible current price**, plus 108 preserved synthetic demo products (excluded from live searches/new recommendations); 8,638 total catalog identities. **231 products have no eligible current offer and are excluded from purchasable recommendations.** Invalid quarantined observations: 0; rejected production imports: 0; duplicate source identities: 0; remaining activation issues: 0. Invalid/zero/missing/currency rejection was tested in isolated fixtures, not fabricated as a production cleanup count. Counts naturally change with refresh and expiry.

Real physical comparison: Mizo ESL 2.8% milk 1 L, 168 nearby shops examined, **48 complete priced baskets**, lowest **389 HUF**, source GVH. All complete lines had actual GVH provenance. Incomplete baskets retained total=null.

The cola proof used **GRoby online prices**, not physical shop quotes: all 168 physical comparisons stayed incomplete instead of inventing a cheapest complete basket. Online, chain, regional and exact-shop scopes stay distinct; a price does not prove stock availability. Source-scoped identities may describe the same physical SKU; no unverified global merging was performed.

## Bounded crawl evidence

Defaults per execution: 150 pages, 200 actual requests (including robots/seeds/retries/redirects), 600 seconds, discovery depth 3, 3 consecutive no-progress pages. Maximum two HTTP retries; 403/429 stop with explicit reason/cooldown. URL/content deduplication, source leases, persistent frontiers and partial-status reporting prevent silent infinite runs. Failed pages get a new attempt budget only in a new bounded execution; DONE pages remain done. Expired abandoned executions become CANCELLED, without touching another active source lease.

Observed on this PC:

| Source | Last recorded execution result | Evidence |
| --- | --- | --- |
| GVH | MAX_RUNTIME_REACHED; later continuation CANCELLED during restart test | 150 pages / 154 requests in the first bounded run; persisted continuation processed more products |
| Lidl | MAX_PAGES_REACHED | 150 pages / 152 requests |
| Penny | MAX_PAGES_REACHED | 150 pages / 152 requests |
| Coop Online | NO_NEW_PRODUCTS | 5 pages / 6 requests; pending frontier preserved |
| GRoby | CANCELLED during restart verification | 22 pages / 23 requests / 2,100 source products retained |
| Auchan | CANCELLED during restart verification | 19 pages / 22 requests / 1,401 source products retained |
| SPAR | COMPLETED | Public leaflet-link discovery only; no claimed product prices |

Catalog coverage is intentionally reported incomplete. The next daily/manual execution resumes; no loop immediately launches repeated full runs. Existing valid prices survive interruption. Current local LIVE_SYNC_ON_STARTUP=false; daily 06:15 Budapest refresh remains enabled while the backend runs. The portable example defaults startup refresh to true. Use /dev or the documented authenticated refresh script for manual continuation. This Windows database is separate from the earlier Linux deployment; do not reuse Linux counts.

## Builds, tests and review

- Backend: local full Maven verify **104 passed**, then the added abandoned-execution regression passed separately; **105 distinct tests**. The final implementation's full GitHub backend CI passed: [run](https://github.com/ai-hackathon-bp/backend/actions/runs/47531998195).
- Frontend: **13 unit tests**, TypeScript/Vite build passed; latest frontend CI passed: [run](https://github.com/ai-hackathon-bp/frontend/actions/runs/47532005370).
- Six deterministic browser tests passed locally in mock mode, and the final integrated Docker/main build passed its browser suite in GitHub: [run](https://github.com/ai-hackathon-bp/database/actions/runs/47532011864). Two profile/WebGL/fallback/resizing checks also passed on the final cloud deployment.
- Actual two-owner OCR/learning/restart/correction/deletion E2E and separate three-owner Hungarian matching test passed. Physical-price provenance test passed. Actual source stop reasons were inspected.
- Cloud/live Compose and optional CPU/NVIDIA runtime configurations validate. Application services are healthy. Final credential scans of tracked files and frontend build assets passed; no private .env is tracked.
- Independent read-only review approved price/ownership/learning, crawl leases/recovery, and confirmation concurrency. Findings fixed included retry exhaustion, pause/lease ordering, stale confirmations after correction, and hard-restart execution recovery.

## Startup, files and next owner

Open http://localhost:5173 or http://localhost:5173/profile. Backend health: http://localhost:8081/actuator/health. From database on this PC: ./scripts/start-live-data.ps1 -BackendPort 8081. Linux: sh scripts/start-live-data.sh. Configure the private OpenRouter key and admin credentials in .env on another machine; clone all four repositories side by side. The default live path downloads no local model and requires no GPU. Local-only mode remains explicitly selectable through the local-AI scripts.

Preserve database/uploads/models named volumes; never down -v for an update. Port 8080 and other projects' containers were left untouched. backend/HELP.md and existing root docs/screenshots remain untracked and unstaged. The current task and CONTEXT files are copied into all four repositories; every new agent should read them before changing shared contracts.

No known implementation/deployment blocker remains. Operational limitations: incomplete public catalog coverage, mutable retailer interfaces, HUF only, imperfect source brand/category/package metadata, unknown stock, uncalibrated model confidence and paid cloud availability. Paid-price ranges are observations, not inferred financial sensitivity. Conditional ETag HTTP caching is not implemented; persistent frontier and response-content checks are. The initial avatar is procedural rather than a commissioned external character. Next concrete owner action is optional continuation/inspection of the bounded source frontiers, not schema rewriting or repeating completed implementation work.
