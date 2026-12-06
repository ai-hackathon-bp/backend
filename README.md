# Shopping Twin backend

Java 21, Spring Boot, Maven, MariaDB and Flyway. Owns the shopping calculation, authenticated receipt feedback loop, private uploads and persistent Digital Twin. Five provider interfaces support OpenRouter DeepSeek cloud and optional local Ollama extraction/matching and deterministic evidence/pricing rules; explicit mock mode remains available for tests.

Follow [the full setup and demo guide](https://github.com/ai-hackathon-bp/database) to clone all four repositories side by side and run Docker Compose. Compose applies the authoritative migrations in `src/main/resources/db/migration` automatically.

For local development, start MariaDB from the sibling `database` checkout, then run `SPRING_PROFILES_ACTIVE=demo COOKIE_SECURE=false ./mvnw spring-boot:run` here. Configure database environment variables when using non-default credentials. A Java 21 JDK is required. Test with `./mvnw -Dapi.version=1.44 verify`; Docker must be running for MariaDB Testcontainers.

[REST API](https://github.com/ai-hackathon-bp/database/blob/main/docs/API.md) · [AI integration](https://github.com/ai-hackathon-bp/database/blob/main/docs/AI_INTEGRATION.md) · [Architecture](https://github.com/ai-hackathon-bp/database/blob/main/docs/ARCHITECTURE.md)

## Guest shopping and preferences
Apply Flyway V4 and V5 before the mobile frontend. POST /api/v1/auth/guest creates/restores an owner-scoped guest. Recovery cookies are HttpOnly and hashed in MariaDB. Keep COOKIE_SECURE=true for HTTPS deployment; local demo uses false. See docs/handoffs/2026-12-05-mobile-journey.md for API additions and trade-offs.

## Local AI
Use AI_PROVIDER=ollama through the database local-AI startup script. Actual owner-authorized images go to private Ollama; explicit examples remain synthetic. Backend owns prompts, schemas, range validation and deterministic constraints. See database/docs/AI_INTEGRATION.md and the local-ai-01 handoff.

## Live retail data
Use the database `compose.live.yaml` overlay or `scripts/start-live-data.sh`. Flyway V7 adds scoped retailer listings, durable refresh jobs, leaflet links and proportional weight pricing. GVH exact-shop observations feed live comparisons. Developer endpoints under `/api/v1/admin/dev` require ADMIN and CSRF. See [live-data setup and source contracts](https://github.com/ai-hackathon-bp/database/blob/main/docs/LIVE_DATA.md).


## Complete catalogs and personalized matching
Full live refresh now follows all public API pages and product sitemaps with durable resume and coverage counts; `/dev` exposes completion and failures. The live startup script in database enables DeepSeek cloud AI for typed lists and images by default. Hungarian quantities and per-user saved defaults/confirmed history guide real catalog suggestions; no-history matches are labeled guesses. See [live data](https://github.com/ai-hackathon-bp/database/blob/main/docs/LIVE_DATA.md) and [AI contracts](https://github.com/ai-hackathon-bp/database/blob/main/docs/AI_INTEGRATION.md). Run `frontend/scripts/verify-personalized-ai.mjs` against the live AI stack for actual inference checks.

## Default cloud provider
Use the database cloud overlay with server-only `OPENROUTER_API_KEY`. DeepSeek V4.1 Flash handles images, text and owner-context matching through shared validated providers; the older Ollama-prefixed provider class names are internal compatibility names. See database/docs/CLOUD_AI.md. No schema migration is required.

## Shopping Twin upgrade

The current personal profile, priced matching, durable semantic learning and bounded ingestion contract is in [database/docs/SHOPPING_TWIN.md](https://github.com/ai-hackathon-bp/database/blob/main/docs/SHOPPING_TWIN.md). Read [the task](docs/tasks/2026-12-05-shopping-twin-02.md) and [handoff](docs/handoffs/2026-12-05-shopping-twin-02.md) before further agent work. The default live deployment uses server-side `deepseek/deepseek-v4.1-flash` through OpenRouter; the local Ollama runtime remains optional.

## Canonical catalog and store baskets

V16–V18 add audited canonical identity, independent assortment evidence and contextual substitution learning. Preferred products are resolved once per reviewed list/Twin context; each store receives its own compatible basket, evidence-based estimates and configurable ranking. DeepSeek semantic requests are deduplicated and bounded; prices remain deterministic. See [canonical basket operations and API](https://github.com/ai-hackathon-bp/database/blob/main/docs/CANONICAL_BASKETS.md) and [ADR-0004](https://github.com/ai-hackathon-bp/database/blob/main/docs/decisions/ADR-0004-canonical-store-baskets.md).

V19 improves Hungarian broad-list recommendations and preserves explicit product types/flavors. The live overlay enables a separate planning-price fallback (`PLANNING_ESTIMATES_ENABLED`): eligible exact-product retailer medians with bounded chain calibration, clearly marked estimates and unconfirmed assortment/deposits. It never writes invented observations. See [ADR-0005](https://github.com/ai-hackathon-bp/database/blob/main/docs/decisions/ADR-0005-planning-recommendations.md).

Progressive map searches use owner-scoped background jobs. API, deployment order, limits and validation: [progressive comparison handoff](docs/handoffs/2026-12-06-progressive-comparison-08.md).

Receipt uploads now save automatically via `/receipts/ingest`; V20 records machine acceptance separately from manual review. Deployment and API details: [automatic receipt handoff](docs/handoffs/2026-12-06-automatic-receipts-08.md).
