# Default search location — 2026-12-06

Task 1: fresh searches use 47.49999785810986, 19.058308471078377 and 1 km. Central frontend DEFAULT_LOCATION covers preferences, legacy resolution and the reset-location action. Backend SearchDefaults covers new users/admins and unqualified nearby-store requests; synthetic demo stores surround the new centre. Saved user/list settings and real store locations are untouched. No migration or ingestion-radius change.

Validation: frontend production build and fresh preferences browser/API query checked exact coordinates and radius. Backend Maven verify: 149 tests, zero failures/errors. Branch codex/demo-flow-08 in baskettwin-map frontend/backend worktrees. Publish backend and frontend; later tasks will rebuild the local stack together. Private env and named volumes remain unchanged.
