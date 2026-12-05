# Unified catalog and store baskets — release handoff

Owner: Codex integrator. Branch: `codex/unified-baskets-01`. Active sibling checkouts: `/home/adytm/github/baskettwin-unified`. Preserve other worktrees and the separately documented Windows deployment.

## Implementation

Backend owns canonical identity/source redirects, conservative audited maintenance, V16–V18 migrations, independent store presence, exact/same-brand/equivalent/relaxed substitutions, deterministic evidence-based estimates, normalized ranking, bounded owner-scoped DeepSeek semantic caching, and preferred-vs-selected receipt learning. Frontend preserves upload/map/profile journeys and adds substitution controls, actual-vs-usual products, evidence details and approximate totals/ranges. Database owns deployment configuration, authenticated dry-run/apply script, operational guide and ADR-0004. AI runtime/model pins are unchanged; DeepSeek remains server-side and Ollama optional.

See [the task](../tasks/2026-12-05-unified-baskets-01.md) and [operating guide](https://github.com/ai-hackathon-bp/database/blob/main/docs/CANONICAL_BASKETS.md).

## Verification

- Backend: 137 tests passed in the full GitHub Maven verification, with zero failures/errors/skips; local full verification, focused regressions and JDK 21 Docker build also passed.
- Frontend: 16 tests and TypeScript/Vite build passed. Existing lazy-loaded avatar bundle size warning remains.
- Browser: six Playwright tests passed on final images with MariaDB V18 (21.6 seconds), covering mobile, upload/shopping/receipt learning, duplicate confirmation, profile and WebGL fallback.
- A–E synthetic fixture totals: 1198, 1048, 948, approximately 1098, partial 299. Store A best match, Store C best verified price; no production fixture hardcoding. The live smoke did not require an estimated price; estimation provenance and ranking are covered by fixtures.
- Production backup restored into an isolated rehearsal. One thousand merge transactions preserved receipts/items/purchases/observations/offers/preference evidence/listings. Activity recovery was exercised against the copy and chained redirects in tests.
- Independent API/schema review completed. Regression coverage includes stale IDs, mixed identity proofs, barcode variants, source aliases, activity recovery, packaged GVH units, restricted-circulation barcodes, soft-vs-hard AI attributes and incorrectly categorized coffee. Applied migrations V16–V18 are immutable.

## Operations and boundaries

Production Compose project: `baskettwin`; preserve its `database` and `uploads` volumes. Live frontend is `http://localhost:5173`, backend `http://localhost:8080`. Private key/admin/database credentials stay in ignored `database/.env`; never commit or print it. Daily refresh remains enabled at 06:15 Europe/Budapest; startup refresh is disabled to keep restarts predictable during maintenance. Backup and audit batch outputs are private under `/home/adytm/.codex/backups/unified-baskets-01`.

Incomplete/ambiguous identities and conflicting GTIN claims remain separate. Restricted-circulation numbers are scoped source metadata, not global identity proof. Online/regional/chain-minimum prices never become physical-shop prices without independent applicability evidence. Public shelf stock generally remains unknown. Candidate/semantic/quote bounds are explicit, not claims of exhaustive shelf availability. GET comparisons recheck evidence locally and do not call DeepSeek or retailer APIs.

## Final release evidence

Production snapshot at 2026-12-05 18:23 Europe/Budapest:

| Metric | Count |
| --- | ---: |
| Canonical real products, including inactive history | 69,725 |
| Active real canonical products | 64,341 |
| Current physical-store offers | 1,933 |
| Scoped retailer listings | 76,701 |
| Audited duplicate redirects | 11,693 |
| Products associated with multiple retailers in catalog evidence | 4,952 |
| Products with current physical offers in multiple chains | 16 |
| Physical stores | 1,832 |

The 81,418 original real product records include inactive history; 66,507 were originally active. The final maintenance apply was idempotent with zero remaining eligible groups. All 25 receipts, 73 receipt items, 22 purchase events and 22 preference evidence references survived. All original 2,850 price observations/current pointers and 76,701 scoped listings survived maintenance; subsequent live quote collection naturally adds observations and reconciles current pointers. Ambiguous identities and 159 conflicting barcode groups remain deferred.

Real OpenRouter DeepSeek V4.1 Flash smoke: saved real milk and frankfurter preferences, entered `tej`/`virsli`, preserved both preferred products, compared 168 nearby Budapest stores, generated 51 complete verified baskets and store-specific substitutes at 91 stores using 9 selected products, and preserved preferred-vs-selected session context. Run time: 17.3 seconds. A dietary-labeled usual product did not impose dietary requirements on the broad request. The 48-pair semantic safety bound was reported; unreviewed ambiguous candidates remained excluded. A preceding broad-preference run produced 63 verified complete baskets with no warnings. No synthetic prices were inserted. Desktop/mobile layouts and unavailable-map-tile fallback were inspected; wholly unpriced baskets display “Price unknown.” Disposable test owners were deleted.

Six source frontiers are complete within their accessible scope; SPAR's direct source is leaflet discovery, not a full online product feed. Auchan remains honestly INCOMPLETE: 25,510 of 25,514 discovered pages completed, 26,824 source products, four pages without parseable product metadata after a retry. Daily collection resumes these failures. Complete traversal does not claim that public sources expose every physical-store product, current price, or shelf-stock status.

## Published release and checks

All four implementation commits are published on `main`; all corresponding GitHub checks passed:

| Repository | Implementation commit | Successful CI |
| --- | --- | --- |
| backend | [70a27ae](https://github.com/ai-hackathon-bp/backend/commit/70a27aedde52fa89395bc20a176e5b8a4b04c678) | [run 47547676474](https://github.com/ai-hackathon-bp/backend/actions/runs/47547676474) |
| frontend | [6b52d3d](https://github.com/ai-hackathon-bp/frontend/commit/6b52d3d14a27228b086c5ff4e866cdae96e77ada) | [run 47547677000](https://github.com/ai-hackathon-bp/frontend/actions/runs/47547677000) |
| database | [55ba17a](https://github.com/ai-hackathon-bp/database/commit/55ba17af7f152690d061ff6f0324b45e51f6f203) | [run 47547693543](https://github.com/ai-hackathon-bp/database/actions/runs/47547693543) |
| ai-runtime | [69faf5d](https://github.com/ai-hackathon-bp/ai-runtime/commit/69faf5dedb21284137dc340f0280bad91728c532) | [run 47547775417](https://github.com/ai-hackathon-bp/ai-runtime/actions/runs/47547775417) |

GitHub backend verification ran all 137 tests with zero failures/errors/skips; frontend tests/build, database full-stack browser integration, and runtime Compose checks passed. Runtime validation was dispatched explicitly against its published commit. The final follow-up commit only records this release evidence and skips redundant CI.

Both disposable Compose projects (`baskettwin-unified-test` and `baskettwin-unified-rehearsal`) and their volumes were removed. The production `baskettwin` containers remain healthy; database/upload volumes and the private pre-migration backup/audit files are preserved. No implementation blocker remains. Next operational work is normal daily collection, retrying the four incomplete Auchan pages, and reviewing deferred identity conflicts when additional source evidence becomes available.
