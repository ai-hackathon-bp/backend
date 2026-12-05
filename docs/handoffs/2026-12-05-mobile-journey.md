# Mobile-first journey — 2026-12-05
Owner: Codex. Branch: codex/mobile-journey in frontend and backend. Changes are local and uncommitted; no push.
Base commits: frontend 3b89589, backend cfa2f68, database da82179 (unchanged).

## Implemented
- Root opens image/camera/manual list entry, without login or onboarding. Automatic guest bootstrap retains CSRF and owner checks.
- Guest recovery uses a server-generated 256-bit bearer cookie (HttpOnly, SameSite=Lax, Secure according to deployment cookie setting), SHA-256 hash in MariaDB, 180-day expiry. No raw bearer in localStorage or DB.
- Registration upgrades the current guest row, preserving owned data and revoking recovery tokens. Signing into an existing account does not merge unrelated guest records; query caches are cleared.
- New guests have no fabricated purchase history. Demo profile allows explicit fixed examples and demo receipts; production guests cannot invoke fixtures.
- Compact header, native modal hamburger drawer (focus trap, Escape, focus restoration), no sidebar or persistent nav.
- Upload preview, automatic processing, retained file/text on recoverable errors, drag/drop, validated 8 MB image formats; arbitrary images honestly require manual correction.
- Basket editing: add/remove, quantity steppers, units, brand/dietary and catalog product selection. Versioned draft stored in sessionStorage for back/refresh recovery.
- Separate preferences: user-triggered geolocation, permission/error handling, explicit demo address choices, coordinate fallback, 0.5–10 km slider, available chain selection, best-price/nearest/balance.
- Search preferences persist per owned list. Backend filters and ranks real calculated baskets, always complete before incomplete; balance normalizes price and distance with equal weights.
- Map/list selection, price markers, responsive resizing, native details sheet, item alternatives with backend recalculation, honest totals and coverage.
- Persistent shopping checklist, snapshotted nullable estimated total, finish -> optional receipt, reviewed confirmation and durable learning. Shopping history resumes sessions and lists.
- Optional account/settings/preferences/receipt screens kept behind menu; technical language reduced.
- Shared journey controls and consumer stylesheet; changed TypeScript files formatted.

## Schema/API additions
Backend authoritative migrations: V4__guest_sessions.sql (users.guest, guest_sessions, shopping_preferences), V5__shopping_session_estimate.sql (nullable estimated_total). Already applied locally: never edit these migrations after integration.
POST /auth/guest; GET/PUT /shopping-lists/{id}/preferences; GET /shopping-lists/{id}/comparison; GET /shopping-sessions.
Existing contracts retained; session estimatedTotal and identity guest are additive. CORS allows PUT.
Deploy backend/migrations before frontend. Local database repo remains unchanged.

## Verification
- Maven wrapper: ./mvnw.cmd -B -ntp '-Dapi.version=1.44' verify: 39 tests, no failures/errors/skips, MariaDB Testcontainers included. An initial stale H2 artifact from the original scaffold was cleared with Maven clean; subsequent runs passed.
- npm run build and npm test: successful production build and 8 unit tests.
- npm run test:e2e: 4 passed against Docker. Covers full image/list/pricing/receipt/learning journey, unknown-image behavior, duplicate receipts, durable guest recovery, account upgrade, cross-user access denial, menu focus/Escape, edits, geolocation, chains and sorting.
- Responsive overflow checks at 360/390/430/768/1280/1440 on upload, review, preferences, results and details. 390/1440 screenshots in root docs/screenshots/mobile-journey-*.png; upload/review/results/details inspected.
- Map tiles deliberately blocked during tests to verify offline list fallback; tiles use existing OSM provider in normal browsing.
- Docker frontend/backend builds successful; all three services healthy.

## Running locally
Frontend http://localhost:5173; backend http://localhost:8081/actuator/health; MariaDB 3306.
From database: docker compose up -d --build --wait. Existing ignored .env and .tools/compose.local.yaml map backend 8081 because another project owns 8080.
Do not delete volumes. Other project's containers untouched. backend/HELP.md is a preserved old untracked generator file.
Root docs are local coordination only. Copy/share this handoff with the task branch before integrating.

## Honest limits and deliberate trade-offs
- All five AI providers remain mocks; no external OCR/model, real retail prices, inventory guarantee or routes.
- Address lookup is explicitly a small Budapest demo-area picker plus manual coordinates; no general geocoding service.
- Per-product catalog alternatives work. Automatic cheapest-substitution optimization, loyalty eligibility, budget/favorite-only filters are not added; unsupported controls are not shown.
- Guest recovery lasts 180 days on this browser. Clearing cookies loses anonymous access; optional registration preserves an account. No existing-account guest merge. Expired token-row housekeeping remains future operational work.
- Native bottom sheet expands by scrolling, not drag gestures. Ordinary workflow routes are narrow; map results expand on desktop.
- Product brand/package preferences remain catalog-product choices; no new model inference beyond the existing evidence logic.

Actual restart check passed: after docker compose restart backend and health recovery, the same browser recovered its guest identity, saved list, confirmed receipt and learned preference.
