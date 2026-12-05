Latest 2026-12-05 (Linux): unified-baskets-01 is implemented, deployed, published on all four main branches and verified by all four GitHub workflows. Canonical products: 69,725; audited duplicates: 11,693; current physical offers: 1,933; multi-retailer catalog products: 4,952. DeepSeek live smoke generated 51 complete verified baskets across 168 nearby stores. Active worktrees: `/home/adytm/github/baskettwin-unified`; V16–V18 are applied and immutable. See [release handoff](handoffs/2026-12-05-unified-baskets-01.md) for tests, provenance, source limitations and operations. This deployment is separate from the Windows snapshot below.

Latest 2026-12-05 (Windows): Shopping Twin implementation on codex/shopping-twin-02. Read [the current handoff](handoffs/2026-12-05-shopping-twin-02.md) and [task](tasks/2026-12-05-shopping-twin-02.md). V15 is applied/immutable; real cloud/live deployment at localhost:5173 and backend:8081. Complete: actual two-owner receipt/semantic/restart proof and integrated CI passed; all four main branches published. Snapshot: 8,299 real priced products, 231 excluded without an eligible offer. Incomplete source frontiers resume on the next bounded refresh. Older Linux catalog counts below are not this machine.

# backend context

2026-12-05: BasketTwin implementation integrated with the previously published bootstrap history. See [the publishing task](tasks/2026-12-05-baskettwin-publish.md) and [full setup/documentation](https://github.com/ai-hackathon-bp/database). The database repository hosts cross-repository Compose configuration; the backend owns the authoritative Flyway migrations.

2026-12-05 mobile refactor: local codex/mobile-journey branch. Guest sessions, persistent search preferences and mobile upload-to-receipt flow implemented. Read docs/handoffs/2026-12-05-mobile-journey.md before continuing. These changes are not pushed.

2026-12-05 local-ai-01: actual local Ollama integration; ai-runtime is the fourth sibling repo. Read the local-ai-01 task and latest handoff; canonical setup is database/README.md and contracts database/docs/AI_INTEGRATION.md.

Final local-ai-01 state: implemented, published to main, deployed and verified on Windows NVIDIA. See docs/handoffs/2026-12-05-local-ai-01-0729.md for exact commits, tests, timings, startup, limitations and next owner.

2026-12-05 live-data-01: real GVH shop/catalog/price ingestion, official retailer listings and leaflet discovery, daily refresh and admin developer tools, plus clipboard image upload. Read [the handoff](handoffs/2026-12-05-live-data-01.md) and database/docs/LIVE_DATA.md. Four upstream repositories were pulled; ai-runtime needs no changes.


2026-12-05 full-catalog-ai-02: complete/resumable public catalog traversal, coverage reconciliation and owner-context local AI are implemented on `codex/full-catalog-ai-02`. Read the task and handoff before continuing. Backend owns immutable V8–V14 migrations, source frontiers and AI matching; database owns daily/startup orchestration; frontend owns coverage UI and real-inference smoke. Runtime/model pins are unchanged. Existing worktrees under baskettwin-live belong to the previous task; current task worktrees are baskettwin-complete.

Published full-catalog-ai-02 implementation: backend bf026bb, frontend c7a74c5, database c994534, ai-runtime 83a9458. All GitHub checks passed. At wrap-up (12:42 Budapest), five product catalogs are complete; Auchan continues in the background (17,000 products, no failures). Full evidence and next operational check: `handoffs/2026-12-05-full-catalog-ai-02.md`.

2026-12-05 deepseek-cloud-01: default live inference is now server-side OpenRouter DeepSeek V4.1 Flash for text/images and owner-context matching. Local Ollama is optional and stopped in the current deployment; no model download is needed for users. Secrets remain private backend configuration. Read `handoffs/2026-12-05-deepseek-cloud-01.md` and database/docs/CLOUD_AI.md. Active deployed worktrees: baskettwin-deepseek. No schema changes.

DeepSeek cloud switch complete: backend 871e204, frontend fb39bf9, database 14bd969, ai-runtime dab759f published and all CI passed. Real cloud vision, three-user personalization, receipt learning and cloud processing notices verified. See the deepseek-cloud-01 handoff for exact evidence.
