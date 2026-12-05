# Full catalogs and personalized local AI — integration handoff

Task `full-catalog-ai-02`, branch `codex/full-catalog-ai-02`, 2026-12-05, owner Codex.

## Delivered behavior

Full refresh follows every accessible catalog page/product sitemap without sample cutoffs. Durable source frontiers resume interrupted work, record unavailable/failed pages and reconcile distinct product IDs with reported pagination totals. Daily refresh is 06:15 Europe/Budapest while the backend runs. GVH catalogs all national shops; exact physical-store quotes are fetched for selected basket products and nearby shops. Webshop/leaflet listings retain separate scope and source URLs.

Local Ollama inference now processes typed Hungarian lists and chooses real catalog IDs with owner-only defaults/history, quantity and dietary/brand constraints. Defaults guide habitual brand/variant while adapting explicit package requests. No-history guesses are labeled. Explicit choices remain enforced. Inference and retailer I/O happen outside long database transactions; concurrent user edits and stale overlapping quote responses are guarded.

Developer `/dev` exposes catalog progress and errors, real source samples, manual/sample/full refresh, and feature test links. Image paste remains available on shopping and receipt upload screens. Live startup enables the pinned local model by default; `--mock` / `-Mock` is explicit test mode.

## Validation and observed data

- Backend: `./mvnw -B -ntp -Dapi.version=1.44 verify` in Java 21 Docker with Testcontainers: **81 tests, zero failures/errors/skips**, BUILD SUCCESS.
- Frontend: `npm test`: **13 passing tests**; `npm run build`: passed.
- Real local CPU inference: `node scripts/verify-personalized-ai.mjs`: passed for three disposable users on `tej, 2L kóla, fél kg kenyér`. Mizo/Pepsi Zero defaults yielded Mizo 1 L, Pepsi Zero 2 L and sliced 500 g bread; a different user received Coca-Cola 2 L; no-history outputs were labeled guesses. Measured 44.065 / 26.089 / 15.136 seconds. Every selection was a real supplied catalog ID. Test users were deleted.
- Live browser smoke: `node scripts/verify-live-data.mjs`: clipboard shopping/receipt transport, admin isolation, real product search and **10 source-backed complete shop baskets**, lowest observed one-item Riska milk basket 199 HUF. Not a claim of general OCR accuracy.
- Dev page visual check: 1,150 px desktop content, no document overflow at 1440 px or 390 px, bounded scrolling evidence tables. Screenshots remain ignored under frontend/test-results/live-data.
- Independent read-only review: final verdict **no remaining code-review blockers**, including V14 upgrade recovery and Coop fragment aliases.
- Deployed locally with existing data/model/upload volumes preserved. Migrations **V1–V14 are applied and immutable**.

Snapshot at 12:15 Budapest: GVH complete (16,201 products / 424 pages / 1,832 national shops), GRoby complete (7,467 / 75), Lidl complete (799 / 804 discovered pages, one source HTTP 404), Penny complete (925 / 927). Coop had 14,026 products and no failed pages after fragment recovery; Auchan had over 4,000 canonical SKU products. **Coop and Auchan first full passes are still running**; completion is not claimed. Current counts and exact status are authoritative at `/dev` or `python3 scripts/refresh-live-data.py --env-file .env --status`.

## Data migration and operating notes

Auchan's internal API product ID differs from its public SKU. Canonical external mappings use `sku:<public SKU>`. V12–V14 quarantine provisional catalog rows and clear replaceable listing caches while preserving receipts/preferences/history references. Legacy completed crawl recovery is covered by a test executing the actual V14 SQL. Do not edit applied migration files.

SPAR direct integration remains leaflet-link discovery only. Cashmap needs provider access; Kifli, Tesco Online and Aldi direct pages rejected automated access during verification. These are visible limitations, not successful scrapers. GVH supplies physical chain data separately. Public retailer interfaces can change; a parser/coverage failure prevents COMPLETE.

No secrets, model weights, downloaded catalogs or generated screenshots belong in Git. Private `.env` lives only in the database worktree. Single backend replica is the supported scheduler deployment. Keep the computer/backend running for daily updates. Existing previous-task worktrees under `baskettwin-live` remain untouched; active deployed worktrees are `baskettwin-complete`.

## Next owner

The integrator publishes all four repository changes, then watches backend/frontend/integration CI. For collection diagnosis, inspect exact failed/pending URLs in the durable frontier and source totals before changing parsers; preserve completed pages. Do not treat a running first full pass as complete. Runtime pins remain unchanged.
