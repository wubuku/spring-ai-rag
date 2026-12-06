# Verification Baseline Overview

> One line: which gate proves each conclusion, which layer it runs in, roughly how
> long it takes, and where to look first when it turns red. The data comes from
> [gate-registry.mjs](../scripts/gate-registry.mjs),
> [ci.yml](../.github/workflows/ci.yml), [nightly.yml](../.github/workflows/nightly.yml),
> and local measurements, not from memory.

## 1. How To Read This And The Evidence Bar

- **Measurement environment**: macOS arm64, JDK 21, Node 24.21.0, npm 11,
  Vite 8.3.5, Playwright Chromium. Times are one real run including process startup.
- **CI is slower**: on GitHub runners the same command is usually 1.5–3x the
  local value. Use the tables to judge order of magnitude, not as an SLA.
- **Time labels**: `measured` means one local run; `not measured` means the gate
  needs Docker, a real model, or external secrets that are unavailable locally —
  no number is invented.
- **Gate registry**: `scripts/gate-registry.mjs` is the machine-readable source of
  truth. A new script must be registered, wired into CI or marked manual, and
  `verify-gate-wiring.mjs` enforces the three-way consistency.
- **Failure artifacts**: CI logs land in `.verification/ci/` and
  `.verification/nightly/`. For local runs, read the last 40 lines and the
  diagnostic path printed by the script.

## 2. Layer Overview

| Layer | Trigger | Entry | Main proof | Local measurement |
|-------|---------|-------|------------|-------------------|
| PR fast | push `main`/`develop`, PR | `.github/workflows/ci.yml` | compile, unit/contract tests, static gates, docs gates, WebUI type/lint/unit/build/mock E2E | see details below; Mock E2E about 9.6 minutes |
| Long run | daily 18:00 UTC and manual | `.github/workflows/nightly.yml` | gated PostgreSQL, PG 15/17/18 matrix, failure modes, crash consistency, release artifacts, real model and goldenset, performance/slow SQL, soak, security regressions, container delivery, real WebUI | see details below; the longest failure mode is about 8 minutes |
| Supply chain | push `main` and Monday 03:00 UTC | `.github/workflows/codeql.yml` | Java/JS static security scanning | not measured (CI only) |
| Manual release | before a release | `./scripts/verify-release.sh` | artifact integrity, embedded WebUI, inventory and signatures | not measured (needs a full release environment) |
| Local optional | on demand | `scripts/verify-*.py`, `scripts/verify-*.sh` | deep acceptance with real processes, browsers, and fault injection | see section 6 |

## 3. PR Fast Layer

| Gate/entry | Proposition | Measured | Dependencies | First place to look |
|------------|------------|----------|--------------|---------------------|
| `mvn test` | all module unit and contract tests pass; OpenAPI shape and WebUI route contracts do not drift | 111.2s | JDK 21; no database (contract tests disable Flyway) | `.verification/ci/mvn-test.log`, `target/surefire-reports/` |
| `mvn -f demos/demo-basic-rag/pom.xml test` | demo configuration binding does not shadow core settings; env vars do not silently stop working | 2.6s | JDK 21 | demo `application.yml` and `RagProperties` binding |
| `./scripts/verify-project-tests.sh` | 76 repository gates pass (visibility, wiring, static contracts, WebUI policy, self-tests) | 45.6s | Node, `rg`, Maven surefire reports | the first `FAIL` in the log; section 4 for each gate |
| `./scripts/verify-project-docs.sh` | 24 documentation gates pass (links, bilingual structure, translation, docs-code truth, script registration, secrets, whitespace, and multi-tenancy static gates) | 4.2s | Node, `rg`, git | the failing `verify-*` documentation item and file name |
| Flyway migration inventory | migration file names, version continuity, and no duplicates | <1s | shell, `find` | `spring-ai-rag-core/src/main/resources/db/migration/` |
| OpenAPI breaking change | starts the demo and compares the real `/v3/api-docs`; new optional fields are not breaking | not measured | JDK 21, PostgreSQL, demo jar | `/tmp/openapi-app.log`, baseline diff under `target/openapi-baseline` |
| `npx tsc -b` | WebUI type checking passes | not measured separately | Node, installed dependencies | the reported `tsc` file and line |
| `npm run lint` | ESLint, horizontal alignment, design tokens, shared primitives pass | 28.3s | Node, `npm ci` | the matching `spring-ai-rag-webui/scripts/check-*.mjs` |
| `npm run test:run` | all WebUI unit tests pass | 13.8s | Node, jsdom | the failing Vitest case and component diff |
| `npm run test:coverage` | coverage thresholds do not regress | not measured separately | Node | `coverage/` and threshold config |
| `npm run build` | production build succeeds and static assets are produced | 2.5s | Node, Vite 8 | build log and `dist/` |
| Static build matches repository | a fresh rebuild is byte-identical to `spring-ai-rag-core/src/main/resources/static/webui/` | 2.5s rebuild plus compare | Node, Vite 8 | the files listed by `diff -r`, then check whether a rebuilt asset was not committed |
| `npm run check:performance-budget` | bundle size budget is not exceeded | 18.2s | Node, `dist/` | the over-budget chunk in the report |
| `npm run test:e2e:mock` | 312 mock E2E tests pass (Chromium/Firefox/WebKit, including responsive) | 579.4s | Playwright browsers, no backend | `playwright-report/` and failing traces |
| `verify-visual-regression.sh` | visual regression baselines are not changed accidentally | not measured | Docker, Playwright | visual diffs and the baseline commit |

## 4. Static Gate Details (inside `verify-project-tests.sh`)

The 56 automated gates below (57 are registered; `verify-container-image.sh` needs a real Docker image, has no self-test, and appears in §5) all carry self-tests; times are one local run in seconds.

### 4.1 Backend And Repository Contracts

| Script | Proposition | Measured | First place to look |
|--------|-------------|----------|---------------------|
| `verify-architecture-boundaries.mjs` | module dependency direction and layering boundaries are intact | 0.52 | the reported cross-layer import |
| `verify-capability-protocol-pinning.mjs` | capability protocol constants match between client and server | 0.21 | the drifted constant name |
| `verify-controller-constructor-count.mjs` | controller constructor injection stays within the testability limit | 0.28 | the over-limit controller |
| `verify-dependency-versions.mjs` | third-party versions are declared only in the root `pom.xml`; modules carry no manual versions | 2.79 | the reported module and version |
| `verify-docs-code-truth.mjs` | migration range, ports, and configuration in docs match the code | 0.40 | the mismatched documentation item |
| `verify-e2e-run-paths.mjs` | E2E script paths and real entry points exist | 0.23 | the missing path |
| `verify-embedding-state-generation.mjs` | embedding state machine generation fields are consistent | 0.23 | the mismatched state/generation |
| `verify-endpoint-behavior-matrix.mjs` | the endpoint behavior matrix covers every route | 0.23 | the uncovered route |
| `verify-env-example-consumers.mjs` | every variable in `.env.example` has a consumer | 2.30 | the variable without a consumer |
| `verify-error-code-catalog.mjs` | the error-code catalog is complete, unique, and fully used | 0.30 | catalog versus enum differences |
| `verify-error-response-contract.mjs` | error response envelopes match the contract | 0.29 | the controller that violates the envelope |
| `verify-external-db-safety.mjs` | external database safety switches have correct defaults | 0.37 | the unsafe default |
| `verify-false-optional-wiring.mjs` | beans marked optional are actually wired | 0.35 | the falsely optional bean |
| `verify-flyway-version-pinning.mjs` | migration versions are continuous, unique, and published scripts are not rewritten | 0.24 | the version and file |
| `verify-gate-entry-points.mjs` | gate entry scripts are reachable and executable | 0.19 | the missing entry point |
| `verify-gate-wiring.mjs` | registry, docs, and CI wiring are consistent | 0.32 | `undocumented-gate`/`orphan-gate`/`stale-ci-reason` |
| `verify-helm-env-consumers.mjs` | every env var injected by Helm has an application consumer | 2.76 | the variable without a consumer |
| `verify-helm-helper-liveness.mjs` | Helm helper templates are referenced and renderable | 0.20 | the unreferenced helper |
| `verify-integration-test-switches.mjs` | integration test switches default off and can be explicitly enabled | 0.40 | the switch default |
| `verify-interrupt-handling.mjs` | thread interrupts are propagated, not swallowed | 0.51 | the code location that swallows interrupts |
| `verify-json-assertions.mjs` | JSON assertions in tests are not vacuous | 0.22 | the vacuous assertion file |
| `verify-lifecycle-truth-source-wiring.mjs` | lifecycle truth has a single wiring source | 0.44 | the multiple truth-source paths |
| `verify-list-endpoint-pagination.mjs` | list endpoints declare pagination and stable ordering | 0.19 | the endpoint missing the contract |
| `verify-null-request-forwarding.mjs` | null request fields are forwarded, not silently dropped | 6.45 | the controller/DTO that drops fields |
| `verify-playwright-suite-selection.mjs` | Playwright suite selection and naming match | 0.22 | the suite mapping |
| `verify-port-probe-authority.mjs` | port probing has a single authoritative source | 0.23 | the duplicate probing logic |
| `verify-slo-endpoint-coverage.mjs` | SLOs cover every public endpoint | 0.37 | the uncovered endpoint |
| `verify-surefire-method-selection.mjs` | surefire method selection syntax is valid | 0.20 | the invalid selector |
| `verify-tautological-assertions.mjs` | no tautological, always-true assertions | 0.53 | the always-true assertion |
| `verify-test-expectations.mjs` | test expectations and coverage baseline are not lost | 1.36 | the item where the expectation count dropped |
| `verify-test-visibility.mjs` | every test class is visible and executed, with no orphans | 1.07 | the unexecuted test class |
| `verify-tracked-env-files.mjs` | only safe env files are tracked; secrets are not committed | 0.28 | the tracked sensitive file |
| `verify-write-endpoint-idempotency.mjs` | write endpoints declare and implement idempotency contracts | 0.32 | the endpoint missing idempotency |
| `verify-zh-translation.mjs` | Chinese docs contain no untranslated English prose; bilingual heading structure matches | 0.19 | the reported document and line |
| `verify-client-consumer-contract.sh` | external consumer contract samples compile | 0.41 | the contract sample diff |
| `verify-no-pessimistic-locks.sh` | no explicit pessimistic locks, `SKIP LOCKED`, or advisory locks | 0.19 | the reported SQL/code location |

### 4.2 WebUI Policy

| Script | Proposition | Measured | First place to look |
|--------|-------------|----------|---------------------|
| `check-a11y-forms.mjs` | form labels are correctly associated with inputs | 0.30 | the control missing a label |
| `check-alignment-policy.mjs` | body content defaults to `text-align: start`; centering is only for explicit semantics | 0.19 | the violating selector |
| `check-clipboard-calls.mjs` | clipboard behavior always goes through the shared wrapper | 0.20 | the direct clipboard call |
| `check-decorative-graphics.mjs` | decorative graphics are marked `aria-hidden` | 0.20 | the unmarked graphic |
| `check-design-system.mjs` | design tokens, icons, and shared primitive rules hold | 0.27 | the violation category and file |
| `check-destructive-confirm.mjs` | destructive actions require confirmation | 0.21 | the entry without confirmation |
| `check-double-submit.mjs` | submit buttons prevent double submission | 0.21 | the unguarded submit |
| `check-hardcoded-copy.mjs` | no hard-coded user-facing copy | 2.57 | the hard-coded string |
| `check-heading-levels.mjs` | heading levels do not skip | 0.20 | the page with a skipped level |
| `check-i18n-keys.mjs` | i18n keys are complete with no missing entries | 0.24 | the missing key |
| `check-mutation-errors.mjs` | mutation error handling is consistent | 0.21 | the unhandled mutation error |
| `check-number-formatting.mjs` | number formatting is consistent | 0.19 | the direct formatting call |
| `check-page-shell.mjs` | page shell structure is consistent | 0.20 | the page that deviates from the shell |
| `check-performance-budget.mjs` | the production bundle stays inside the size budget | 9.17 | the over-budget chunk |
| `check-query-errors.mjs` | query error handling is consistent | 0.26 | the unhandled query error |
| `check-reduced-motion.mjs` | `prefers-reduced-motion` is respected | 0.18 | the animation without a fallback |
| `check-single-api-base.mjs` | the API base has exactly one source | 0.20 | the hard-coded base |
| `check-text-truncation.mjs` | text truncation policy is consistent | 0.20 | the direct truncation |
| `check-time-formatting.mjs` | time formatting is consistent and timezone-explicit | 0.31 | the direct `toLocaleString` call |
| `check-timing-constants.mjs` | timing constants are centralized | 0.21 | the scattered magic number |

## 5. Long Run Layer (nightly)

| Entry | Proposition | Measured | Dependencies | First place to look |
|-------|-------------|----------|--------------|---------------------|
| `verify-gated-it.sh` | 31 gated PostgreSQL integration suites pass (real migrations, transactions, leases) | not measured | Docker/Testcontainers, JDK 21 | `.verification/nightly/gated-it.log` |
| `verify-postgres-version-matrix.sh --versions 15/17/18` | the full V1..latest migration probe applies on pgvector pg15/17/18, and the core gated subset passes on the same version | not measured | Docker, Node, JDK 21 | the migration version and failing suite in `postgres-matrix-<pg>.log` |
| `verify-upstream-recovery-e2e.py` | upstream retries, `Retry-After`, and post-recovery availability | 83.4s | isolated PostgreSQL, mock provider | the three-stage failure point and recovery assertions |
| `verify-embedding-failure-e2e.py` | embedding failure recovers to `SYNC` and becomes searchable | 490.0s | isolated PostgreSQL, mock provider | the failure state and recovery polling |
| `verify-crash-consistency-e2e.py` | real `SIGKILL` leaves consistent data with no half-writes | not measured | isolated PostgreSQL, demo jar | the crash point and post-recovery SQL assertions |
| `verify-endpoint-behavior-e2e.py` | the runtime endpoint behavior matrix matches the contract (195 endpoints + 21 success probes) | not measured | isolated PostgreSQL, mock provider | the differing matrix row |
| `verify-release-artifact.py --blackbox` | fat-jar zip CRC, manifest, embedded WebUI, dependency convergence, checksums; packaged-jar black-box startup, Flyway V1..latest, static content types, graceful shutdown | not measured | Docker/isolated PostgreSQL, mock provider, demo jar | the first contract failure in `release-artifact.log` |
| `real-llm-e2e-smoke.sh` + `run-retrieval-goldenset.sh` + `run-retrieval-regression.sh` | real MiniMax + BGE-M3 smoke, the 48-query goldenset, and versioned retrieval regression | not measured | real model secrets, external network | model call logs and goldenset/regression diff |
| `verify-real-llm-failure-e2e.py --run --providers openai` | real LongCat 429/5xx/timeout/stream-cut/client-disconnect behavior, budget diagnostics, and base-url joining | not measured | real model secrets, local fault proxy | the failure-classification assertion in `longcat-failure-e2e.log` |
| `run-real-embedding-goldenset.py --ack-paid-models` | vector-only, hybrid, and weight comparisons on real SiliconFlow BGE-M3 with 32 documents / 48 queries | not measured (paid, manual) | real embedding secrets, isolated database | the generated manifest and grouped metrics |
| `run-bounded-soak.py --minutes 10 --concurrency 4` | fixed-duration mixed load has no leaks or lock contention, and first/last resource and latency values do not keep climbing | not measured | isolated PostgreSQL, real process | drift and resource curves under `.verification/soak/nightly/` |
| `verify-performance-baseline.py --run --profile quick` | retrieval/create/upload-parse/embedding/export at concurrency 1/8/32 stay within baseline ratios (p95≤2.5×, p99≤3×, throughput≥0.3×) | not measured | isolated PostgreSQL, mock provider | the workload above limits in `performance/baseline.json` |
| `verify-query-plans.py --docker` | with 1200 documents × 8 chunks, top SQL and EXPLAIN show HNSW for vectors and no full table scans on key queries | not measured | Docker, `pg_stat_statements` | Seq Scan/index assertions in `query-plans.json` |
| `verify-security-boundary.py` | a restricted key cannot cross Collections or principals; path traversal is rejected | 14.0s | isolated PostgreSQL, mock provider | the specific privilege-escalation assertion |
| `verify-security-upgrade-path.py` | V70→V71 upgrade fails closed and ownership backfill is correct | 34.7s | isolated PostgreSQL, V70 data construction | the pre/post visibility assertions |
| `verify-security-deployment-posture.py` | deployment security switch defaults are correct | 32.2s | isolated PostgreSQL, demo jar | the unsafe default |
| `verify-log-secrecy-e2e.py` | sensitive canaries stay out of logs/metrics/error bodies/exports; diagnostic actuator endpoints are closed | 24.0s | isolated PostgreSQL, mock provider | leaked canary name and scanned location |
| `verify-container-image.sh` | the image builds, starts, passes health checks, and honors authentication and a read-only filesystem | not measured | Docker, Buildx | build log and container health output |
| Real WebUI specs (`api-key-real`/`chat-real`/`files-real`) | page flows work against a real backend and real model; `alerts-real`/`rerank-document-diversity-real` need manual fixtures and do not run automatically in nightly | not measured | dev stack, real model, Playwright | Playwright traces and backend logs |
| Packaged WebUI (`webui-real-packaged`) | the browser loads the artifact packaged on the backend classpath; `/webui/` statics, stale-tab lazy-chunk refresh banner, unlock page, and 401 expiry prompts | not measured | packaged backend on 18081, real model | traces and 404/401 assertions in `nightly-webui-real-packaged` |
| CodeQL | Java/JS static security scanning has no new high-confidence alerts | not measured | GitHub Actions | the CodeQL alert location |

### 5.1 Nightly Job Inventory And What Each Guards

| Job | Entry script | What it guards |
|-----|--------------|----------------|
| `gated-postgres` | `verify-gated-it.sh` | 31 gated integration suites over real migrations, transactions, and leases |
| `postgres-version-matrix` | `verify-postgres-version-matrix.sh` + core gated subset | pgvector pg15/17/18 migration and critical-path compatibility |
| `failure-modes` | `verify-upstream-recovery-e2e.py`, `verify-embedding-failure-e2e.py` | chat/embedding degradation and recovery on 5xx/429/timeout/stream cut |
| `resilience` | `verify-release-artifact.py --blackbox`, `verify-crash-consistency-e2e.py`, `verify-endpoint-behavior-e2e.py` | release contract, `SIGKILL` convergence, runtime endpoint matrix |
| `real-llm-longcat` | `real-llm-e2e-smoke.sh`, `verify-real-llm-failure-e2e.py` | provider neutrality and real failure semantics; missing secrets are an explicit skip, not a pass |
| `real-llm` | `real-llm-e2e-smoke.sh`, `run-retrieval-goldenset.sh`, `run-retrieval-regression.sh` | real MiniMax/BGE-M3, goldenset, retrieval regression; hard cap of 600 requests |
| `soak` | `run-bounded-soak.py`, `verify-performance-baseline.py`, `verify-query-plans.py`, four security regressions | stability, performance, query plans, and security boundaries |
| `container-smoke` | `verify-container-image.sh --skip-build` | image build, health, authentication, and read-only filesystem |
| `webui-real` | `dev.sh` + three real WebUI specs | page flows under a real model |
| `webui-real-packaged` | `start-real-e2e-server.sh` + `playwright.real.config.ts` | real browser behavior of the classpath-packaged WebUI |
| `report` | `.github/scripts/nightly-issue.mjs` | failure visibility: create/update/close tracking issues; makes no model calls |

## 6. Manual Release And Local Optional

| Script | Proposition | Dependencies |
|--------|-------------|--------------|
| `verify-release.sh` | 1.0 release gate: artifacts, embedded WebUI, resource existence, Git trackability | full build environment |
| `verify-clean-clone.sh` | a clean clone builds and tests without local leftovers | network, Maven |
| `verify-baseline.sh` | baseline capability set and default configuration do not drift | local service |
| `verify-api-compatibility.sh` | external API compatibility | service process |
| `verify-business-client-readiness.sh` | external business-client onboarding readiness | service process, sample client |
| `verify-client-api-e2e.sh` | client API end to end | service process |
| `verify-client-contract-governance.sh` | client contract governance flow | samples and contracts |
| `verify-client-sdk-quickstart.sh` | SDK quickstart runs | service process, SDK |
| `verify-openai-compatibility.sh` | OpenAI-compatible endpoint behavior | service process |
| `verify-openai-sdk-e2e.sh` | OpenAI SDK end to end | service process, SDK |
| `verify-chat-capability.sh` | chat capability switches and routing | service process |
| `verify-chunking-quality.sh` | chunking quality thresholds | isolated database |
| `verify-collection-provisioning.sh` | Collection creation/version/alias | isolated database |
| `verify-collection-coverage.sh` | Collection coverage and ownership | isolated database |
| `verify-collection-purge.sh` | purge semantics and idempotency | isolated database |
| `verify-derivation-integrity.sh` | derived data integrity | isolated database |
| `verify-document-lifecycle.sh` | document lifecycle state machine | isolated database |
| `verify-document-relocation.sh` | document relocation/migration | isolated database |
| `verify-document-sync-runs.sh` | external document idempotent synchronization | isolated database |
| `verify-embedding-jobs.sh` | embedding job queue and retries | isolated database |
| `verify-embedding-operations.sh` | embedding operational actions | isolated database |
| `verify-jsonb-records.sh` | JSONB record read/write consistency | isolated database |
| `verify-keyword-vector-decoupling.sh` | keyword and vector retrieval are decoupled | isolated database |
| `verify-llm-usage-ledger.sh` | LLM usage ledger accuracy | service process |
| `verify-managed-api-principals.sh` | managed API principal lifecycle | isolated database |
| `verify-managed-quality.sh` | managed quality evaluation flow | isolated database |
| `verify-retrieval-diagnostics.sh` | retrieval diagnostic fields and output | isolated database |
| `verify-retrieval-filters.sh` | retrieval filter conditions are correct | isolated database |
| `verify-rerank-document-diversity.sh` | rerank document diversity | isolated database, rerank fixture |
| `verify-quality-regression.sh` | quality regression thresholds | goldenset |
| `verify-recovery-readiness.sh` | backup/recovery readiness | backup artifacts |
| `verify-api-key-expiry-alerts.sh` | API key expiry alerting | alert delivery configuration |
| `verify-alert-notification-delivery.sh` | alert delivery chain | alert delivery configuration |
| `verify-flyway-schema-paths.sh` | Flyway schema paths are correct | isolated database |
| `verify-openapi-breaking-change.mjs` | OpenAPI baseline diff | service process |
| `verify-next-high-value-feature.sh` | next-feature checklist completeness | repository state |
| `verify-next-high-value-features.sh` | multi-feature checklist completeness | repository state |

### 6.1 Locally Reproducible Deep Acceptance (newly added recently)

| Script | Proposition | Measured | Dependencies |
|--------|-------------|----------|--------------|
| `verify-timezone-consistency-e2e.py` | storage/return/parsing/cron/TTL/logging agree across three timezones | 36.5s (22 checks) | isolated PostgreSQL, mock provider |
| `verify-collection-export-roundtrip-e2e.py` | export→rebuild keeps documents/chunks/vectors/retrieval equivalent | 12.5s (7 checks) | isolated PostgreSQL, mock provider |
| `verify-browser-security-headers-e2e.py` | security headers, CSP does not break features, injections are rejected | 19.5s | isolated PostgreSQL, Chromium, mock provider |
| `verify-webui-credential-security-e2e.py` | API key lives in memory only; refresh/logout/multi-tab/injected scripts cannot read it | 22.0s | isolated PostgreSQL, Chromium, mock provider |
| `verify-upload-boundaries-e2e.py` | 413/503, pre-read rejection, concurrency and interrupt cleanup | not measured | isolated PostgreSQL, mock provider |
| `verify-resource-saturation-e2e.py` | pool exhaustion/slow query/DB unreachable produce 503/504 and recover | not measured | isolated PostgreSQL, mock provider |
| `verify-concurrency-idempotency.py` | concurrent write idempotency and lease semantics | not measured | isolated PostgreSQL, mock provider |
| `verify-backup-restore-drill.py` | pg_dump → purge → isolated restore drill; vectors, documents, and retrieval work after restore | not measured | Docker, isolated PostgreSQL |
| `verify-deletion-integrity.py` | per-family deletion leaves no orphans; same-id rebuild and batch rollback stay consistent | not measured | isolated PostgreSQL, mock provider |
| `verify-multi-instance-e2e.py` | two processes: shared idempotency/lease/rate limiting; keyed SSE resumes, unkeyed SSE only replays the whole turn and does not resume across instances | not measured | isolated PostgreSQL, two service processes, mock provider |
| `verify-quality-real-e2e.py` | deterministic comparison of multi-turn real-model QA, diagnostic fields, and quality gates | not measured (paid, manual) | real model secrets, isolated PostgreSQL |

## 7. WebUI Static Artifacts: Commit Decision And Reproducibility

### 7.1 Conclusion

Static artifacts **remain committed**, and a CI check now guarantees "rebuild result
equals committed result". The host jar must run directly, so users should not be
forced to install Node. With the dependency lockfile, artifacts are byte-reproducible,
so diff noise appears only when the build toolchain changes, not on every build.

### 7.2 Measured evidence (local)

- Same commit, same Node 24.21.0, two consecutive builds: the `sha256` manifest is
identical.
- Node 22.15.1 versus Node 24.21.0 builds: the manifest is identical.
- Different absolute paths (inside the repo versus `/tmp`): the manifest is identical.
- `TZ=Asia/Shanghai`, `LANG=zh_CN.UTF-8` builds: the manifest is identical.
- Only file mtimes change; Git compares content, so no diff is produced.
- No build timestamp, absolute path, parallel ordering, or locale leakage was found;
  Vite config has no time `define`, no sourcemaps, and chunk names are content hashes.

### 7.3 Scope and boundaries

- Reproducibility is promised only with versions pinned by `package-lock.json`.
  Upgrading Vite/Rolldown or a major Node version may change all artifacts; that is
  an expected change and must be regenerated and committed.
- Cross-operating-system identity is not promised (locally only macOS arm64 was
  verified). The CI check runs on Linux runners, so if a platform difference appears,
  the CI `diff -r` result is authoritative.
- `dist/` is not committed; only `spring-ai-rag-core/src/main/resources/static/webui/`
  is committed.

### 7.4 Local and CI check

```bash
cd spring-ai-rag-webui
npm ci
npm run build
diff -r dist ../spring-ai-rag-core/src/main/resources/static/webui
```

CI runs the same rebuild and directory comparison in the WebUI job step
`Committed static build matches a fresh build`; any uncommitted rebuild turns the PR red.

## 8. Where To Look First When It Turns Red

| Symptom | Look first |
|---------|------------|
| PR backend gate fails | the first `FAIL` in `.verification/ci/repo-test-gates.log`, then locate the script in section 4 |
| PR docs gate fails | the reported file and the specific diff from `verify-zh-translation`/`verify-docs-code-truth` |
| WebUI policy fails | the violation category and file/line from the matching `check-*.mjs` |
| Mock E2E fails | traces and screenshots under `playwright-report/`; first check whether it is flaky |
| nightly gated fails | migration version, transaction, or lease assertions in the gated IT log |
| security regression fails | the specific privilege or default-value assertion in `security-boundary`/`upgrade-path`/`posture` |
| static artifact gate fails | the files listed by `diff -r`; confirm whether a frontend change skipped the rebuild commit |
| real-model nightly fails | secrets, network, model quota, and goldenset diffs |
| real WebUI fails | backend logs, `playwright-report/` traces, and whether the packaged artifact (not the dev server) was under test |

## 9. Current Verification Conclusions (2026-11-05)

- **Real retrieval baseline** (32 documents / 48 queries, real BGE-M3):
  - Vector-only: R@5 / R@10 / MRR / chunk MRR / nDCG@10 = `0.917 / 0.938 / 0.822 / 0.812 / 0.846`
  - Hybrid 55/45: `0.917 / 0.938 / 0.871 / 0.864 / 0.884`
  - Keyword-only (sortable OR): `0.823 / 0.823 / 0.802 / 0.802 / 0.802`
  - Group details, significance intervals, and failure types are in
    [quality-defaults.md](quality-defaults.md#real-embedding-retrieval-baseline-human-labeled-goldenset).
- **Deterministic quality gate**: 40 cases / 28 documents under hash embedding,
  MRR `0.9583`, nDCG@5 `0.9710`; it guards the pipeline, not real semantic quality.
- **Keyword channel**: changed from pure AND to sortable OR (OR terms +
  `ts_rank_cd` + title/identifier weighting), fixing the “only 0–2 candidates”
  channel failure; EXPLAIN evidence lives in
  [quality-defaults.md](quality-defaults.md).
- **Migrations**: now **V1..latest**. V74 changes
  `rag_embeddings.document_id` and `rag_derivation_repair_items.document_id`
  from `NO ACTION` to `ON DELETE CASCADE`, so controlled permanent deletion
  cannot fail on ordering or leave orphans; other references keep their semantics.
- **WebUI**: mock E2E, design-system/alignment/reproducible-static-artifact gates,
  and real-backend specs are mapped in sections 4 and 5; green status follows the
  latest corresponding CI/nightly run.
- “Not measured” in these tables means this round did not re-run it locally and
  **does not mean pass**. A nightly “green” means the latest successful run.

### 9.1 Multi-Tenancy Conclusions (2026-11-14)

- **Implementation status**: direction C (single repository, single schema,
  tenant-aware tables from day one) is implemented. `rag.tenant.mode` defaults to
  `SINGLE` (fixed `default`, N=1 compatibility base); `STRICT` is the real
  isolation mode. Migrations V75-V85; WP1-WP12 completed and merged to `main`
  (`1ad305c7`, V85 correction `cc181480`). Authoritative design and red/green
  evidence: [progress ledger](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md),
  [implementation plan](drafts/MULTI_TENANCY_IMPLEMENTATION_PLAN.md),
  [table catalog](drafts/MULTI_TENANCY_TABLE_CATALOG.md), and
  [upgrade rehearsal](drafts/MULTI_TENANCY_UPGRADE_REHEARSAL.md); behavior
  contracts: [multi-tenancy configuration](configuration.md#multi-tenancy-configuration-wp5)
  and [architecture section 9](architecture.md#9-multi-tenancy-isolation-architecture-wp2wp10).
- **Measured locally**: eight `verify-multi-tenancy-*.sh` static gates plus
  `verify-project-docs.sh` **24/24**; nine groups of STRICT real-PostgreSQL
  integration tests **44/44**; SINGLE full `mvn clean test` **8595/0/0**;
  V74-to-latest dual-path upgrade produces byte-identical normalized schema;
  HNSW+RLS benchmark `rlsQueryMs=8 / noRls=5`, overhead `1.6x` within the `3x` gate.
- **Isolation boundary**: turning RLS off under `SINGLE` **does not** make a
  deployment multi-tenant. Row-level isolation exists only under `STRICT`, after
  `TenantRlsVerifier` startup checks pass and the application role is
  `NOSUPERUSER NOBYPASSRLS`. Missing tenant context always fails closed.
- **Known unverified items**: see the multi-tenancy rows in section 10; nothing
  unverified is claimed as passing.

### 9.2 Full real-HTTP contract remediation (2026-11-29)

- **BPP/GUC wiring**: the `AsyncConfig` BeanPostProcessor is now a static
  infrastructure bean; constructor and task callbacks resolve dependencies lazily
  through `ObjectProvider`. `TenantDataSourceBeanPostProcessor` runs at
  `HIGHEST_PRECEDENCE`, and `TenantModeGuard.verify(STRICT)` fails closed on an
  unwrapped `DataSource`.
- **Measured evidence**: a real PostgreSQL STRICT HTTP test with a
  `NOSUPERUSER NOBYPASSRLS` application role verified `/auth/me=200`, an exact
  three-Collection ACL, zero rows without GUC and visible rows after binding.
  A stale explicit `expectedSourceRevision` returns `409` on upsert, batch upsert
  and tombstone paths, while a legal replay stays `200 UNCHANGED`.
- **Details**: see the [full contract remediation progress ledger](drafts/SCENEMILL_FULL_CONTRACT_REMEDIATION_PROGRESS_2026-11-29.md);
  the ledger is the current batch evidence entry, while the business-client guide
  above remains the stable contract source.

### 9.3 Multi-tenant production MVP (2026-12-03)

- **Three-role closure**: operator (environment root), tenant administrator
  (tenant `ADMIN`), and tenant user (tenant `NORMAL`) now have API and WebUI main
  paths. The operator console creates tenants, issues `ADMIN`/`NORMAL` keys,
  updates quotas, suspends/resumes tenants, and queries audit history. The
  customer WebUI narrows navigation by role; `TENANT_USER` lands on `/chat` and
  can access only business routes.
- **Single-tenant compatibility**: `rag.tenant.mode` still defaults to `SINGLE`.
  The original `docker/docker-compose.yml`, `scripts/dev.sh`, and
  `scripts/start-real-e2e-server.sh` are unchanged. For `ROOT`, the customer
  WebUI still lands on `/dashboard`, preserves all 13 menu items in order, and
  keeps `data-testid="root-api-key"`. Quota cards render only when the policy is
  enabled.
- **Measured STRICT flow**: a disposable PostgreSQL 16 + pgvector database and a
  real `rag_app NOSUPERUSER NOBYPASSRLS` role created `acme` and `beta`, issued
  an operator-created `ADMIN`, then an acme-admin-created `NORMAL`, and proved
  strict Collection isolation. After suspension, `/collections`, the
  OpenAI-compatible chat route, and `/auth/me` all return
  `403 TENANT_SUSPENDED`; resume restores `200`. Operator Real Playwright passed
  `2/2` and customer WebUI Real Playwright passed `3/3`.
- **Security boundary**: tenant admins manage API keys only in their own tenant,
  receive `404` across tenants, cannot create/promote `ADMIN`, cannot revoke
  themselves, and cannot revoke the last usable `ADMIN`. Tenant users receive
  `403` from `/api-keys` and `/operator/**`. API keys remain memory-only.
  Disabling or soft-deleting `default` returns
  `409 DEFAULT_TENANT_PROTECTED`.
- **Single-tenant regression**: `BUSINESS_CLIENT_VERIFY_PHASE=real
  scripts/verify-business-client-readiness.sh` passed six phases, 261 HTTP
  contract assertions, and real WebUI `1/1` on isolated ports. Shared-collection
  ASYNC create→update→tombstone→restore converged to fresh.
- **Evidence entry**: [multi-tenant production MVP progress ledger](drafts/MULTI_TENANT_PRODUCTION_MVP_PROGRESS.md).
  `scripts/verify-multi-tenant-mvp-e2e.sh` is the disposable end-to-end entry;
  the single-tenant readiness gate remains independent.

### 9.4 Host-layer OIDC SSO bridge (2026-12-06)

- **Current status**: V89 adds three platform-global tables; the host-layer OIDC 1.0 BFF
  (PKCE `S256`, RSA JWKS verification with a 30-second unknown-`kid` cooldown, and
  Back-Channel Logout 1.0 with `nonce` forbidden) and the composite delegating
  `OidcSessionTenantResolver` are implemented. The feature is off by default; when enabled,
  a valid `rag_session` uses SSO and everything else falls back to the existing
  `PrincipalTenantResolver` / `SingleTenantResolver`, leaving API and MCP credentials intact.
- **Verification evidence**: `node scripts/verify-dependency-versions.mjs`, `./mvnw test`
  (whole reactor), and `bash scripts/verify-project-docs.sh` (24 checks) all pass. A core
  zero-pollution test covers file names, type declarations, imports, and dependency
  coordinates; no third-party Maven dependency was added.
- **Frontend integration**: the WebUI probes `GET /api/auth/sso/session` at startup; when SSO is
  disabled, the original API-key unlock flow is unchanged. When enabled, it offers login, subject
  and tenant status, tenant switching, and logout. The CSRF token lives only in React memory and no
  token is written to browser storage. The operator console keeps its root-credential flow and is
  deliberately excluded. `npm run typecheck`, `npm run test:run`, `npm run build`, and
  `npm run lint` all pass.
- **User-experience acceptance (2026-12-06)**: isolated ports (UniAuth `19001`, RAG auto-fallback
  `18183`) ran a six-step real-Chromium walkthrough with all steps passing. Screenshots and
  `report.json` live in the [acceptance evidence directory](acceptance/2026-12-06-uniauth-ux/shots/);
  manual steps are in the [joint acceptance guide](user-guide/JOINT-E2E-ACCEPTANCE.md). The
  walkthrough exposed and fixed a callback CSRF token/hash mismatch, now covered by a regression test.
- **Known unverified items**: no live-IdP integration run and no real-PostgreSQL rehearsal of
  the V89 migration yet. Unit tests cover protocol and negative cases with injectable HTTP
  fixtures and synthetic RSA keys; see [host-layer OIDC SSO](sso-oidc.md).

## 10. Known Red / Skipped / Not Implemented (And Why)

| Item | Status | Reason / boundary | Where documented |
|------|--------|-------------------|------------------|
| MiniMax real success samples | Not obtained | external quota/allowance blocked (429); no stand-in data is passed off as success. Provider neutrality is covered by real LongCat failure semantics plus smoke | [multi-model-external-config.md](multi-model-external-config.md) |
| Cross-language / synonym query expansion | **Not implemented, terminated** | Chinese→English still relies on vectors only; `paraphrase-zh` is the weakest group (MRR `0.302`). Any restart must first prove Chinese gains without p95 regression | [quality-defaults.md](quality-defaults.md#real-embedding-retrieval-baseline-human-labeled-goldenset) |
| Upload parse p95 | Tightest capacity path | about `7.0s`, roughly `2.9×` headroom under the `20s` cap; first capacity-optimization priority | [capacity-and-scale.md](capacity-and-scale.md) |
| Two-column / table layouts | Heuristic, residual failing samples | all 48 goldenset queries locate their target this round, but arbitrary layouts are not promised; new samples can still misparse and need more corpus | [quality-defaults.md](quality-defaults.md#real-embedding-retrieval-baseline-human-labeled-goldenset) |
| Upload idempotency | No dedupe without a key | repeated uploads without `Idempotency-Key` create independent records; client retries must send the key | section 5 here + [rest-api.md](rest-api.md) |
| Unkeyed SSE cross-instance resume | Not supported | without `last-event-id` the whole turn is replayed; only keyed streams resume from persisted events | section 6.1 here + [multi-instance-semantics.md](multi-instance-semantics.md) |
| `alerts-real` / `rerank-document-diversity-real` | Skipped | need manual alert and rerank fixtures; nightly does not run them | section 5 here |
| Real-embedding goldenset, manual release, CodeQL, container | Not measured locally | paid / CI-only / needs a full release environment | sections 2 and 5 here |
| Sample size | Small | 32 documents / 48 queries make bootstrap intervals wide; group conclusions are directional only | [quality-defaults.md](quality-defaults.md) |
| Multi-tenancy: production-scale online index rebuild / batched backfill | Not measured | After the V78 `CONCURRENTLY` hang, the migration chain is transaction-only DDL; online lock windows on a million-row `rag_embeddings` need a dedicated rehearsal on an ops-owned database, not extrapolation from an empty DB | [upgrade rehearsal](drafts/MULTI_TENANCY_UPGRADE_REHEARSAL.md) |
| Multi-tenancy: mixed-corpus Recall@K | Not measured | The benchmark uses 2,000 synthetic rows with a sequential scan; it proves ANN index usability and the latency gate only. Global HNSW top-k crowding by other tenants still needs a production-scale retest | [progress ledger](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md) |
| Multi-tenancy: real external Provider callback | Not exercised | WP8 uses counters/probes to prove that an arbitrary task ID does not trigger a Provider; a real callback simulation remains a red-team follow-up | [progress ledger](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md) |
| Multi-tenancy: real-LLM local-runtime HTTP E2E | Skipped | `--with-local-runtime` needs `.env` credentials and a dedicated port 18081; explicitly opt-in, never substituted with mocks | section 6 here |
| Multi-tenancy SSE wiring scope | Single endpoint | Per-delivery reauthorization is implemented, but only `embedDocumentStream` is wired as a request-scoped short stream; there is no long-lived subscription registry | [SSE protocol](SSE-PROTOCOL.md#81-多租户逐次授权wp8) |
| Multi-tenancy: PG version-matrix script RLS assertion drift | Fixed | The matrix now checks `ENABLE + FORCE` and the single `tenant_isolation` policy for every `TENANT_PRIVATE` table and verifies `PLATFORM_GLOBAL` / `CREDENTIAL` exclusions. PG 16 is measured; PG 15/17/18 remain governed by nightly results | [PostgreSQL support matrix](postgres-support-matrix.md) |
| MCP Server | **Implemented, disabled by default** | Streamable HTTP `/mcp`; 6/6 protocol contract tests + 1/1 real STRICT E2E (disposable PG16+pgvector, `rag_app NOBYPASSRLS`, real RLS/GUC, real MCP SDK client, DB-driven revocation/suspension). Full `mvn verify` and ops-level service startup not yet run | [MCP Server](mcp-server.md) · [progress ledger](drafts/MCP_SERVER_IMPLEMENTATION_PROGRESS.md) |

## 11. Where To Push Next (Candidates, Not Commitments)

1. **paraphrase-zh / cross-language**: if restarted, only a deterministic glossary
   plus a bounded expansion budget, admitted only when Chinese improves and p95
   does not regress; no default-on LLM rewriting.
2. **Upload parse p95**: the tightest capacity path; prioritize streaming parsing,
   chunking, and timeout budgets.
3. **Two-column / table parsing**: freeze residual failing samples into the
   goldenset before changing the heuristic.
4. **Upload dedupe**: add an optional `Idempotency-Key` to upload (contract change,
   needs compatibility review).
5. **Unkeyed SSE cross-instance resume**: requires recoverable event storage and
   last-event-id semantics.
6. **Larger sample**: grow the goldenset enough to tighten bootstrap intervals
   before claiming group wins.
7. **Verification cost**: select deep gates by change surface (retrieval changes
   run the goldenset; upload changes run upload/perf) instead of rerunning nightly
   in full.
