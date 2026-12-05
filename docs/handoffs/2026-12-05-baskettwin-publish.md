# BasketTwin publication handoff

2026-12-05, Europe/Budapest. Codex integrator to the project team.

- Repository: https://github.com/ai-hackathon-bp/backend; branch `codex/baskettwin-publish`, target `main`.
- The merge preserves the completed application commit `767490593111c89d3073572ee8fa2b1f089037b1` and published bootstrap commit `90447cac6db007e204e2773628d8b991ea8e8676`. No force push or history rewrite is needed.
- Scope: completed application plus current README/context, retained collaboration history, per-repository CI, and shared deployment/docs in the database repository.
- The remote backend skeleton entry point and overriding properties were superseded by the tested BasketTwin application. The historical database baseline remains unchanged and is not applied by the new stack.
- Validation: Java 21 Maven wrapper `verify` passed (38 tests, 0 failures/errors/skips); frontend clean install, 8 Vitest tests and production build passed; Compose configuration and sibling build paths validated. Existing production-container Playwright and restart checks are documented in the implementation status.
- A separate integration review found no runtime, CI, history or secret-inclusion blockers. The stale implementation-status publication paragraph was corrected.
- No real credentials, private uploads, dependencies or build products are included.
- Prepared for publication after this commit. Next: normal push to `main`, verify remote IDs and inspect GitHub Actions. The delivery chat records publication outcome.

## Publication attempt

Normal `git push origin HEAD:main` was attempted for all three repositories and rejected with HTTP 403: permission denied to AdyStudios. GitHub API confirms READ repository access, despite the account being an active organization member. No remote branch was changed and no force push was attempted. Grant this GitHub account repository Write access (or authenticate an account that already has it), then run `git push origin main` from each checkout. Local main contains the reviewed integration commits. GitHub Actions cannot run until publication succeeds.

## Publication completed

2026-12-05: GitHub now reports ADMIN access for the authenticated account. Retried `git push origin main` successfully for all three repositories. Verified this repository's remote main at `25e358b4a3d0afcdb0d8e559bf7d503a0c041643`, matching local main. The previous access blocker is resolved. GitHub Actions started; their results were pending at this publication checkpoint.
