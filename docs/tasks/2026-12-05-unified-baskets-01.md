# Unified catalog and store-specific baskets
Owner: Codex integrator. Branch codex/unified-baskets-01. Status: implementation and deployment validation complete.
User specification: shared canonical products, verified identity deduplication with dry-run maintenance, reusable scoped offers, per-store exact/substitute resolution, observed-data estimates with independent listing evidence, normalized ranking, substitution controls and contextual purchase learning. Preserve stack, DeepSeek integration, live crawler safeguards, mobile map journey and all existing user/history data.
Ownership: backend identity/schema/ingestion/maintenance/basket/estimate/semantic-cache/learning contracts; frontend intent controls/store-specific map/detail/evidence; database operational scripts and architecture docs; ai-runtime compatibility docs only if needed. No edits to prior applied migrations V1–V15; add new migrations. No secrets in Git. Independent review required before publication.
Acceptance: execute requested A–E synthetic fixture without production hardcoding; meaningful canonical merge/history, per-store alternatives/hard constraints, price evidence/quantity, substitution-learning and bounded-AI/query tests; backend/frontend builds; real workflow; report canonical counts/offers/merges/multi-retailer products and limitations. Implement directly, not just design.


- Backend: 137 tests passing across the full Maven verification and final focused type regression, with zero failures/errors/skips; JDK 21 Docker build passed. GitHub CI runs the entire suite on publication.
- Frontend: 16 tests and TypeScript/Vite build passed. Existing lazy-loaded avatar bundle size warning remains.
- Browser: six Playwright tests passed on final images with MariaDB V18 (21.6 seconds), covering mobile, upload/shopping/receipt learning, duplicate confirmation, profile and WebGL fallback.
- A–E synthetic fixture totals: 1198, 1048, 948, approximately 1098, partial 299. Store A best match, Store C best verified price; no production fixture hardcoding. The live smoke did not require an estimated price; estimation provenance and ranking are covered by fixtures.
- Production backup restored into an isolated rehearsal. One thousand merge transactions preserved receipts/items/purchases/observations/offers/preference evidence/listings. Activity recovery was exercised against the copy and chained redirects in tests.
- Independent API/schema review completed. Regression coverage includes stale IDs, mixed identity proofs, barcode variants, source aliases, activity recovery, packaged GVH units, restricted-circulation barcodes, soft-vs-hard AI attributes and incorrectly categorized coffee. Applied migrations V16–V18 are immutable.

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

Publication target: all four `ai-hackathon-bp` repositories on `main`, backend/frontend before database integration. This release retains the existing AI runtime pins. The release handoff documents validation and operational boundaries; the integrator checks GitHub workflows after publishing.
