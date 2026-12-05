# DeepSeek cloud provider handoff

Task `deepseek-cloud-01`, 2026-12-05, owner Codex integrator, branch `codex/deepseek-cloud-01`.

## Result

The user explicitly requested server-side DeepSeek V4.1 Flash through their supplied OpenRouter credential for image recognition and the personalized Digital Twin. The live deployment now uses `AI_PROVIDER=openrouter`, model `deepseek/deepseek-v4.1-flash`. Shopping-list text/images, receipt images and owner-context product selection use actual cloud inference. Confirmed purchase evidence/ranking and price arithmetic remain deterministic and owner-scoped. No schema migration was needed. Optional Ollama mode and explicit mock CI mode remain supported.

`ModelClient` shares existing validated extraction/matching prompts; `OpenRouterClient` fixes the HTTPS destination, sends bearer authentication only server-side, disables redirects, bounds response bytes and request time, enforces strict schema/enum/type validation, limits concurrency to four and sanitizes errors. No request/response logging, public image URLs, tools or silent local/mock outage fallback. Uploaded image metadata is stripped; relevant owner defaults/history and compatible candidates are bounded. Cloud provenance is stored as `openrouter/...`, `CLOUD_AI_PERSONALIZED` / `CLOUD_AI_GUESS` and displayed accurately, including historical receipt provider labels.

Database `compose.cloud.yaml` and the live startup scripts default to cloud mode, without Ollama/model-init/GPU dependencies. The private key is in ignored 0600 server configuration; canonical database private settings were updated as well. Never print, commit, copy into a browser variable or include that key in handoffs. A credential scan of versionable files and built frontend assets passed. No credential value is recorded here.

The deployed stack is under `/home/adytm/github/baskettwin-deepseek`; all existing database/upload/model volumes were preserved. `baskettwin-ollama-1` was stopped after real cloud verification; its model volume was preserved. The durable retail collection continues independently. No claim is made that the remaining Auchan crawl is complete.

## Verification

- Official model API verified native text/image input and structured JSON support; supplied credential authenticated successfully.
- Java 21 / Docker Testcontainers: `./mvnw -B -ntp -Dapi.version=1.44 verify`: **88 tests passed**, no failures/errors/skips. New HTTP-stub tests cover request schema/routing, image re-encoding, candidate and field rejection, incomplete output, error redaction, response size, redirects and missing key configuration.
- Frontend: **13 tests passed**, TypeScript/Vite build passed, final privacy UI build passed.
- Real DeepSeek: `AI_PROVIDER=openrouter node scripts/verify-personalized-ai.mjs` passed three disposable users on `tej, 2L kóla, fél kg kenyér`, including Mizo 1 L / Pepsi Zero 2 L / sliced 500 g bread defaults, different Coca-Cola defaults, and no-history guesses. Measured 3.443 / 5.052 / 2.596 seconds. All selections are supplied real catalog IDs; no prices invented.
- Real image/receipt smoke: `AI_PROVIDER=openrouter node scripts/verify-local-ai.mjs` passed synthetic Hungarian images, quantity extraction, real matching, comparison, 1397 HUF two-line receipt, duplicate receipt detection and confirmed learning. Initial measured list OCR 1.916 seconds, receipt OCR 0.764 seconds, matching 3.706 seconds. Test users are deleted. The historical script filename supports both real providers via AI_PROVIDER.
- Cloud notice browser assertions cover receipt privacy disclosure, settings and account. The first notice assertion failed because the disclosure was collapsed; the script was corrected to open it before checking visible text. No recognition/learning failure occurred in that attempt.
- Both cloud and legacy local Compose configurations validate; shell startup syntax passes.
- Independent read-only review: **no remaining blockers** after fixing old external-AI privacy denials. Provider processing and retention boundaries are documented in database/docs/CLOUD_AI.md.

## Publication and operation

Backend, frontend, database integration and runtime documentation are published to canonical main branches without history rewrite. All GitHub checks passed (links below). No API key is needed in GitHub CI because it uses explicit mocks and isolated HTTP stubs. Real cloud smoke requires the private server key and incurs normal provider usage.

Use `sh scripts/start-live-data.sh` or `./scripts/start-live-data.ps1` from database. `/dev` shows provider and catalog progress. Cloud authentication, credit, model or rate-limit failures are surfaced safely; manual corrections remain available. No further implementation blocker remains. Runtime pin changes are not needed for this cloud deployment.

## Published and verified

All four canonical main branches were fast-forwarded and pushed. Application deployment is healthy with `aiProvider=openrouter`; Ollama is stopped and existing volumes retained. All GitHub checks passed:

| Repository | Implementation | Check |
| --- | --- | --- |
| backend | [871e204](https://github.com/ai-hackathon-bp/backend/commit/871e204e1ba6335df0116f8f8079003004247561) | [88 tests / build](https://github.com/ai-hackathon-bp/backend/actions/runs/47518019495) |
| frontend | [fb39bf9](https://github.com/ai-hackathon-bp/frontend/commit/fb39bf9b30f85538119d54d01c4aeb039360918f) | [13 tests / build](https://github.com/ai-hackathon-bp/frontend/actions/runs/47518022104) |
| database | [14bd969](https://github.com/ai-hackathon-bp/database/commit/14bd969ab80b61c7c30c1ff99b0f0687a5ff660d) | [4 full-stack browser tests](https://github.com/ai-hackathon-bp/database/actions/runs/47518025590) |
| ai-runtime | [dab759f](https://github.com/ai-hackathon-bp/ai-runtime/commit/dab759fc184ff0a7147f2000dfc1b3063974d513) | [CPU/NVIDIA configuration](https://github.com/ai-hackathon-bp/ai-runtime/actions/runs/47518061889) |

Final cloud browser smoke also passed with Ollama stopped: recognition, confirmed learning, deduplication and visible receipt/settings/account processing notices. Test users were deleted. No further work is required for this provider switch. Final handoff-only commits do not change the tested implementation.
