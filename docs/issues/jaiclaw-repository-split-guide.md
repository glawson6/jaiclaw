# JaiClaw: Repository Split Implementation Guide

**Status:** Proposed engineering backlog, not started | **Date:** 2026-12-02 | **Baseline:** `d221f887` on `main` (v1.4.0 + 3 doc commits) | **Companion:** [`jaiclaw-enterprise-hardening-guide.md`](jaiclaw-enterprise-hardening-guide.md)

## 1. Objective, rules and evidence labels

Move groups of modules that the core reactor does not depend on into sibling repositories that build against **released** JaiClaw artifacts, and remove the build, release and documentation friction that a 173-module single reactor creates. A large part of JaiClaw must build together; that part stays in this repository.

This guide follows the hardening guide's rule (§1): *"Do not remove modules merely to reduce module count; measure the consumer dependency graph and maintenance burden first."* Every stage below is justified by a consumer-facing outcome — a release bundle Maven Central accepts, examples that prove a no-source-checkout consumer works, a smaller default starter graph — and starts and ends with a measurement (§4).

Evidence labels match the hardening guide: **V** = verified at `d221f887` against the file or a live URL on 2026-12-02; **A** = reported by an analysis agent during the 2026-12-02 study and not re-read line by line; **P** = proposed design or acceptance target. Re-run the discovery commands in §3 if `HEAD` has moved.

**Non-goals:** shrinking git history (examples are ~0.9 MB of pack history, examples + extensions ~3 MB — A); changing any security default (tool profiles, approval, webhook verification); splitting `channels/`, `docs/` or `releases/`.

**Hard rules for the implementing agent:**

- Confirm with the user before every `git push`, every `gh repo create`, every private→public visibility change and every release to Central or Nexus. Local commits per step are fine.
- New GitHub repositories are created **private**, reviewed, then made public (user decision, 2026-12-02).
- Stage S3 (the extensions repository) is **on hold**. Do not start it without a new user decision (§8).
- Commit messages follow the repo rules in `CLAUDE.md`.

## 2. How this maps to the hardening guide

| Stage (this guide) | Hardening guide IDs | Hardening guide phase (§12) |
|---|---|---|
| **S0** Prerequisites: publishing correctness, deploy-skip matrix, release hygiene, guards, snapshot path | **GOV-01** (release policy, compatibility checks, release evidence), **DEP-01** (BOM and root POM) | Phase 0 Baseline (inventory) and Phase 4 Adoption |
| **S1** Starter decoupling (no new repo) | **DEP-01** ("optional integrations do not appear in the minimal runtime"), **RT-03** practice (characterization first; `japicmp`/Revapi against the prior release) | Phase 4 Adoption |
| **S2** `jaiclaw-examples` repository | **DEV-01** (standalone quickstart, clean-room exercise), §7 and §11 ("separate repositories consuming released Maven artifacts … pin dependency versions … one-command smoke test and CI") | Phase 4 Adoption |
| **S3** `jaiclaw-extensions` repository — **on hold** | §11: *"Use module ownership and test coverage to decide which extensions to retain, graduate or archive."* | After Phase 4 evidence |
| **S4** `jaiclaw-pipeline-studio` and `jaiclaw-skills-marketplace` repositories | DEV-01, GOV-01 | Phase 4 Adoption |

**S2 is the template for the hardening guide's external labs.** The proposed `jaiclaw-reference-helpdesk`, `jaiclaw-benchmarks`, `jaiclaw-load-lab`, `jaiclaw-scale-lab` and `jaiclaw-security-lab` repositories (guide §7) need exactly the build model S2 establishes: an own parent that imports `jaiclaw-bom` at a pinned `jaiclaw.version`, Central-only resolution, a version-sync check and CI. Build S2 first and copy it; do not invent a second model.

**S1 does not change security defaults.** It moves Spring wiring between modules; tool-profile, approval and webhook defaults stay exactly as they are. The `default-tool-profile` flip to `MINIMAL` is a separate SEC-01 item owed for 1.5.0 per the 1.4.0 release notes.

## 3. Baseline and discovery

```bash
cd /Users/tap/dev/workspaces/openclaw/jaiclaw
git rev-parse HEAD | tee /tmp/split-baseline.txt          # compare with d221f887
export JAVA_HOME=/Users/tap/.sdkman/candidates/java/21.0.9-oracle
./mvnw -o -B install -DskipTests                          # record module count (173 at baseline)
./mvnw -o -B test                                         # record tests/failures/skips (5,388 / 0 / 11 at 1.4.0 prep)
for d in core channels extensions apps tools jaiclaw-starters jaiclaw-examples; do printf '%s ' $d; grep -c '<module>' $d/pom.xml; done
rg -n 'io\.jaiclaw' --glob 'pom.xml' -g '!**/target/**'   # dependency edges; regenerate §9 if anything changed
git ls-files | cut -d/ -f1 | sort | uniq -c | sort -rn
```

Baseline counts (V): core 12, channels 12, extensions 53, apps 7, tools 5, starters 30, examples 43; 173 reactor modules; 3,088 tracked files; 371 commits.

## 4. Measurements before and after (DEP-01 evidence)

Take these at the baseline and again after each stage; publish them in the stage's commit message or a short results file next to this guide.

- **Minimal consumer graph** (guide §11): a throwaway project outside the repo importing `jaiclaw-bom` and depending on `jaiclaw-spring-boot-starter` only. Capture `mvn dependency:tree -Dverbose`, `mvn dependency:analyze`, jar count on the runtime classpath, startup time and RSS of a hello-world app.
- **Build cost:** wall time of `./mvnw -o install -DskipTests` and `./mvnw -o test` in each repository.
- **Release cost:** file count and size of the Central bundle from `maven-central-deploy/dry-run.sh`; wall time of `release.sh` Central and Nexus passes (1.4.0: 12m18s and 4m31s — V, from the release log).
- **Drift:** output of the S0 guard scripts (§6, S0-05).

## 5. Verdicts

| Candidate | Verdict | Reason |
|---|---|---|
| `jaiclaw-examples/` (43) | **Split (S2)** | Nothing depends on examples (A). All 35 io.jaiclaw artifacts they use are in `jaiclaw-bom` (A) and on Central at 1.4.0, including `jaiclaw-maven-plugin`, `jaiclaw-project-scaffolder`, `jaiclaw-prompt-analyzer` (V, HTTP 200 on repo1). |
| `extensions/` (53) | **Not as a whole. On hold (S3).** | The starter compiles against `audit`, `compaction`, `voice`, `video-generation`, `identity` (V) and the apps need `identity`, `code`, `cron`, `cron-manager`, `tools-github`, `docs`, `pipeline` (+ `camel`, `audit`, `tasks`) (A). About 40 could move after S1. |
| `channels/` (12) | **Stay** | `JaiClawChannelAutoConfiguration` constructs every adapter's config and adapter classes (V); `jaiclaw-starter-gateway` requires 9 adapters (A). |
| `tools/` (5) | **No tools repo** | `jaiclaw-maven-plugin` depends on `jaiclaw-project-scaffolder` and `jaiclaw-prompt-analyzer` (`jaiclaw-maven-plugin/pom.xml:68,93` — V); `ScaffoldMojo` defaults `jaiclawVersion` to `${project.version}` (`ScaffoldMojo.java:48` — V), so the plugin's version *is* the JaiClaw version it scaffolds. `perplexity`, `skill-creator`, `rest-cli-architect` would go with extensions if S3 resumes. |
| `apps/jaiclaw-pipeline-studio` | **Split (S4)** | One Java class with no io.jaiclaw imports; unused `jaiclaw-core` dependency; nothing depends on it; 189 MB untracked `node_modules` (A). |
| Skill packs (`core/jaiclaw-ascii-render/skill-pack`, `core/jaiclaw-skills/skill-pack`) | **Split (S4)** | ascii-render JBang scripts already pin Maven coordinates; skill-security uses relative `//SOURCES` into the reactor (A). |
| `docs/`, `releases/` | **Stay** | CI already path-ignores `docs/**`; `publish-central.yml` requires `releases/release-X.Y.Z.md` at the tag commit; the PR template couples docs to code (A). |
| `apps/jaiclaw-cli` | **Stay at repo root** | Its docker/k8s profiles read `${project.basedir}/../..`, `../../bin`, `../../scripts` (`apps/jaiclaw-cli/pom.xml:168,217,225` — A). |

Disk is not a motive: the 9.1 GB working tree is 9.0 GB of `target/` fat jars that `release.sh` rebuilds in place (A); `./mvnw clean` reclaims it.

## 6. Backlog

| ID | Pri | Target | Deliverable | Acceptance evidence |
|---|---|---|---|---|
| S0-01 | P0 | Central release reactor | Only intended artifacts published to Central | `dry-run.sh` bundle has no `jaiclaw-example-*`, no fat apps; includes plugin + scaffolder + prompt-analyzer |
| S0-02 | P0 | Nexus deploy-skip matrix | Everything a SNAPSHOT consumer needs is deployable | `help:evaluate -Dexpression=maven.deploy.skip` prints `false` for scaffolder, prompt-analyzer, shell-commands |
| S0-03 | P0 | `release.sh`, `deploy-nexus.sh` | Mandatory args; no fat-jar rebuild on the Nexus pass | Release dry run; `target/` stays thin after a Nexus deploy |
| S0-04 | P0 | `install.sh` release mode | CLI download works | `install.sh` release mode installs `jaiclaw-cli` exec jar |
| S0-05 | P1 | Guards | BOM membership and module-count drift fail CI | Both scripts pass; a deliberate drift fails the workflow |
| S0-06 | P1 | Snapshot publishing | Nexus carries `-SNAPSHOT` from `main` | `maven-metadata.xml` for `jaiclaw-core/1.5.0-SNAPSHOT` returns 200 |
| S1-01…06 | P1 | `jaiclaw-spring-boot-starter`, compaction, voice, video-generation, audit, cron-manager, `TenantIsolationGuardSpec` | Starter compiles only against core, web-errors, identity and channels | §7 S1 gates; minimal consumer graph smaller (§4) |
| S2-01…05 | P1 | `jaiclaw-examples` repository | Standalone examples built from Central | §7 S2 gates |
| S4-01 | P2 | `jaiclaw-pipeline-studio` repository | SPA built and versioned independently against a contract artifact | §7 S4 gates |
| S4-02 | P2 | `jaiclaw-skills-marketplace` repository | Both Claude Code plugins installable from one marketplace | §7 S4 gates |
| S3 | — | `jaiclaw-extensions` repository | **On hold** | §8 entry criteria |

**Recommended order:** S0 → S1 → `git mv` the docs server (S2-01) → release 1.5.0 (user go-ahead) → S2 → S4. S2 can build against 1.4.0 if the release slips; the examples compile against both.

Every ticket carries the hardening guide's §12 fields: baseline SHA, owner, affected code, gap, decision, implementation, regression test, rollout/rollback, acceptance measurement, evidence link.

## 7. Stage playbooks

### S0 — prerequisites in this repository

**S0-01 Central publishing.** `central-publishing-maven-plugin` 0.12.0 has `skipPublishing` and `excludeArtifacts` parameters and **no** `maven.deploy.skip` support (A, read from the plugin's `plugin.xml`). No pom sets either, so every reactor module reached Central for 1.4.0, including `jaiclaw-example-hello-world`, `jaiclaw-gateway-app` and `jaiclaw-pipeline-studio` (V, repo1 HTTP 200). The comments at `maven-central-deploy/release.sh:106` and `dry-run.sh:34-41` claim a `<skipPublishing>` the poms do not contain (V for release.sh:106).

- Adopt the untracked draft `docs/dev/CENTRAL-PUBLISHING-LIMITS-2026-12-01.md` (V, exists): a `non-central-modules` profile active on `!central.publish` that holds the excluded modules; release commands pass `-Dcentral.publish=true`. It avoids two failure modes: `skipPublishing` on the last reactor module can skip the whole upload, and Central's file quota (3,450 files needed vs 1,167 free per month — A, from the draft) forces excluding fat apps and examples.
- **Correction to the draft:** keep `tools/jaiclaw-prompt-analyzer` and `tools/jaiclaw-project-scaffolder` in the Central reactor. Exclude only `perplexity`, `skill-creator`, `rest-cli-architect`, the fat apps (`gateway-app`, `shell`, `cron-manager-app`, `pipeline-studio`) and examples.
- Fix the comments in `release.sh`, `dry-run.sh`, `DEPLOY-TO-MAVEN-CENTRAL.md`; add `-Dcentral.publish=true` to `.github/workflows/publish-central.yml:101` (V: currently `./mvnw -B -Prelease deploy -DskipTests`).
- BOM: add `jaiclaw-shell-commands`, `jaiclaw-cli`, `jaiclaw-cli-github`, `jaiclaw-maven-plugin` (published but missing — A); remove artifacts that stop being published.

**S0-02 Nexus deploy-skip matrix.** Nexus honours `maven.deploy.skip`. Today `tools/pom.xml:18`, `apps/pom.xml:18`, `jaiclaw-examples/pom.xml:19` and `apps/jaiclaw-shell-commands/pom.xml:18` set it to `true` (V), so a Nexus SNAPSHOT of `jaiclaw-maven-plugin` would be unresolvable and `jaiclaw-cli` (deploy re-enabled at `apps/jaiclaw-cli/pom.xml:18` — V) depends on an undeployed `shell-commands`. Set `<maven.deploy.skip>false</maven.deploy.skip>` in `tools/jaiclaw-project-scaffolder`, `tools/jaiclaw-prompt-analyzer` and `apps/jaiclaw-shell-commands`.

**S0-03 Release script hygiene.** `release.sh:27-28` fall back to `RELEASE_VERSION`/`NEXT_VERSION` from `.env` (V); that fallback bumped 1.4.0 to `0.9.1-SNAPSHOT` on release day. Make both arguments mandatory (`${1:?}`, `${2:?}`), delete the `.env` fallback and the auto-increment block. The Nexus pass (`release.sh:121` — V, no `clean`, no `-Prelease`) repackages every fat jar into `target/`; add `-Dspring-boot.repackage.skip=true` and a separate `-pl :jaiclaw-cli` deploy so the exec jar is still produced. Apply the same to `deploy-nexus.sh`.

**S0-04 `install.sh` release mode.** `install.sh:55` defaults `JAICLAW_CLI_BASE_URL` to repo1 (V). Central has only the thin `jaiclaw-cli-1.4.0.jar`; `jaiclaw-cli-1.4.0-exec.jar` is 404 on Central and 200 on Nexus (A). Point the default at `https://tooling.taptech.net/repository/maven-public/io/jaiclaw/jaiclaw-cli`.

**S0-05 Guards.** No enforcer or BOM-membership check exists (A); `bom-version-guard.yml` compares three version properties only (A). Add two bash scripts and run them from `bom-version-guard.yml` with its trigger widened to `**/pom.xml`:

- `scripts/check-bom-membership.sh`: non-aggregator reactor artifactIds vs `jaiclaw-bom/pom.xml` vs root `<dependencyManagement>`; allowlist `jaiclaw-bom/not-in-bom.txt` for intentionally unpublished artifacts.
- `scripts/check-module-docs.sh`: `<module>` counts per aggregator vs the numbers in `README.md`, `docs/dev/ARCHITECTURE.md` (line 145 says "32 standalone example applications" — V, stale), `.github/workflows/build.yml:12` ("168 modules" — V, stale) and `.claude/agents/jaiclaw-maven-deployer.md`; `--fix` rewrites them.

**S0-06 Snapshot path.** No workflow deploys snapshots and Nexus has never held a `1.5.0-SNAPSHOT` (A). Add a push-to-`main` `deploy` job to `build.yml` (self-hosted runner, repackage skipped). Same-machine iteration needs nothing: `./mvnw install` then the sibling on `-SNAPSHOT` resolves from `~/.m2`.

### S1 — decouple `jaiclaw-spring-boot-starter` (no new repository)

The starter's optional dependencies are compile-time. Code references exist for channels, `audit`, `compaction`, `voice`, `video-generation` and `identity`; there are none for `media`, `web-errors-*` or `rest-cli-architect` (V, by grep of `jaiclaw-spring-boot-starter/src`). The target pattern is proven: 50 modules already ship their own `org.springframework.boot.autoconfigure.AutoConfiguration.imports`, and 20 source files order against starter auto-configs by **string** name (`@AutoConfigureAfter(name = "io.jaiclaw.autoconfigure.…")`) without compiling against the starter (V).

Characterize first (RT-03 practice): before each move, capture a `gateway-app --debug` condition report and the module's tests; after, diff them.

| ID | Change | Location (V) |
|---|---|---|
| S1-01 | Drop dead optional deps `jaiclaw-media`, `jaiclaw-rest-cli-architect` | `jaiclaw-spring-boot-starter/pom.xml:143`, `:153` |
| S1-02 | Move `contextCompactor` bean into the existing `CompactionAutoConfiguration` in `extensions/jaiclaw-compaction`; drop the dep | `JaiClawMemoryAutoConfiguration.java:136-144`; `pom.xml:148` |
| S1-03 | Move `ElevenLabsTtsAutoConfiguration`, `DeepgramSttAutoConfiguration` into a new `io.jaiclaw.voice.VoiceAutoConfiguration`, and `VideoGenerationAutoConfiguration` into a new `io.jaiclaw.video.VideoGenerationAutoConfiguration`, each with an imports file and `@AutoConfigureAfter(name = "io.jaiclaw.autoconfigure.JaiClawToolsAutoConfiguration")`; drop deps | `JaiClawToolsAutoConfiguration.java:204`, `:218`, `:234`; `pom.xml:163`, `:168` |
| S1-04 | Move the `InMemoryAuditLogger` fallback into a new `io.jaiclaw.audit.AuditAutoConfiguration`; drop the dep | `JaiClawChannelAutoConfiguration.java:146-152`; `pom.xml:138` |
| S1-05 | Replace `jaiclaw-spring-boot-starter` in `extensions/jaiclaw-cron-manager` with `jaiclaw-core`, `jaiclaw-agent`, `jaiclaw-tools`, `jaiclaw-config` (its sources import nothing else — A). Breaks the starter↔extensions cycle | `extensions/jaiclaw-cron-manager/pom.xml:21` |
| S1-06 | `TenantIsolationGuardSpec` fails on a missing directory instead of `continue`, so moving modules cannot silently shrink coverage | `core/jaiclaw-core/src/test/groovy/io/jaiclaw/core/tenant/TenantIsolationGuardSpec.groovy:112` |

`identity` stays a starter dependency (apps need it); `web-errors-*` stay as pure aggregation. Add `japicmp` (or Revapi) for `core/*` and the starter against the previous release in the `release` profile.

**Gates:** `./mvnw -o install -DskipTests` and `test` green; module tests for starter, compaction, voice, video-generation, audit, cron-manager; `apps/jaiclaw-gateway-app --debug` lists the moved auto-configs as positive matches and no `ClassNotFoundException`; examples `voice-call-demo`, `travel-planner`, `pipeline-e2e`, `compliance-checker`, `research-assistant` boot; e2e scenarios 1–5; minimal-consumer measurement (§4) shows the removed artifacts gone.

### S2 — `glawson6/jaiclaw-examples`

**S2-01 Keep the docs MCP server here.** `git mv jaiclaw-examples/mcp-docs-server apps/jaiclaw-docs-server` (user decision). It is this repository's Claude Code docs server behind `.mcp.json`; Central has only its thin jar. Update the module list in `apps/pom.xml` and the local CLAUDE.md MCP section (build `-pl :jaiclaw-docs-server -am`, jar under `apps/jaiclaw-docs-server/target/`).

**S2-02 Build model for the new repository** (P):

- Root `pom.xml`: groupId `io.jaiclaw.examples` (never collides with the published `io.jaiclaw:jaiclaw-example-*:1.4.0`), artifactId `jaiclaw-examples-parent`, version `1.0.0-SNAPSHOT`, property `jaiclaw.version` pinned to the latest release.
- **Import, do not inherit.** Import `io.jaiclaw:jaiclaw-bom:${jaiclaw.version}` first, then `spring-boot-dependencies` and `embabel-agent-dependencies`. The BOM imports only `spring-ai-bom` (V, `jaiclaw-bom/pom.xml:58,102`). Do **not** use `io.jaiclaw:jaiclaw-parent` as `<parent>`: the root pom manages every io.jaiclaw artifact as `${project.version}`, which a child with its own version would silently resolve to the wrong version.
- Hand-synced properties (Boot 4.1.3, Embabel 1.5.4, Camel 4.23.0, Spock `2.5-groovy-5.0`, Groovy 5.1.3, github-api, objenesis, compiler/surefire plugin versions), checked by `scripts/check-versions.sh` against `jaiclaw-parent-${jaiclaw.version}.pom` on repo1.
- One `pluginManagement`/`plugins` block (compiler 21, surefire `**/*Spec`, spring-boot repackage, gmavenplus, `jaiclaw-maven-plugin:${jaiclaw.version}` with the `analyze` execution) replaces 42 per-example copies. `kanban-demo` opts out with `<jaiclaw.analyze.skip>true</jaiclaw.analyze.skip>` (property at `AnalyzeMojo.java:35` — V).
- No `<repositories>` by default (Central has everything); an opt-in `-Pjaiclaw-snapshot` profile switches `jaiclaw.version` to the current SNAPSHOT and adds Nexus `maven-public`.
- Child poms: rewrite `<parent>` coordinates; delete the per-module `spring-boot-maven-plugin` and `jaiclaw-maven-plugin` blocks. artifactIds unchanged, so `-pl :jaiclaw-example-x` keeps working.

**S2-03 History.** `git subtree split --prefix=jaiclaw-examples -b examples-split` (built in; `git filter-repo` is not installed — V), pull into a fresh repository, add the scaffolding commit, create `glawson6/jaiclaw-examples` **private**, review, then make it public. Tags are not carried over; the main-repo removal commit records the split SHA.

**S2-04 What moves with it.** e2e scenario 6 (`run_scenario_6` at `e2e/run-e2e-tests.sh:798` — V) becomes `e2e/run-pipeline-e2e.sh` in the new repo; `.claude/skills/kanban-e2e` and `agentmind-e2e` (tracked there); the example-authoring rules from CLAUDE.md. README fixes: `../../mvnw` → `../mvnw`, `../../docs|extensions` links → absolute GitHub URLs, stale jar names; `system-monitor/run.sh` paths. CI: `build.yml` (verify on push/PR), `nightly-snapshot.yml` (after S0-06), `pipeline-e2e.yml` (dispatch/weekly; needs `OP_SERVICE_ACCOUNT_TOKEN`).

**S2-05 Removal from this repository** (only after the new repo's CI is green): remove `<module>jaiclaw-examples</module>` (`pom.xml:48` — V); delete scenario 6 and drop it from the default `E2E_SCENARIOS` (`e2e/run-e2e-tests.sh:1231` — V: `1,2,3,4,6`); `e2e/Dockerfile:26` (V); `.dockerignore:26` (V); `e2e-tests.yml` comments; rewrite README and `docs/**` links to `https://github.com/glawson6/jaiclaw-examples/tree/main/…`; `docs/dev/ARCHITECTURE.md:145`; `check-module-docs.sh --fix`. Then the local sweep (§10).

**Accepted trade-off:** an API change breaks an example at the next `jaiclaw.version` bump or in the nightly SNAPSHOT job, not on the main-repo PR. State this in the new repo's README.

**Gates:** in the new repo, `./mvnw -B verify -Dmaven.repo.local=$(mktemp -d)` online (proves Central resolution), then `./mvnw -o verify`; kanban-demo shows no `analyze` execution; hello-world boots; the two e2e skills pass; `grep -rn '\.\./\.\./' --include='*.md' --include='*.sh' .` → 0; pre-push secret scan of `git log -p` and `git ls-files`. In this repo, `./mvnw -o install -DskipTests` lists 130 modules; full test; docs server jar starts and the `jaiclaw-docs` MCP connects; `E2E_SCENARIOS=2,3,4 e2e/run-e2e-tests.sh`; `./e2e/build.sh`.

### S4 — non-Maven repositories

**S4-01 `glawson6/jaiclaw-pipeline-studio`** (P). Move `apps/jaiclaw-pipeline-studio`; drop its unused `jaiclaw-core` dependency; own version line starting at 1.0.0. Contract with `extensions/jaiclaw-pipeline-authoring` (`/api/pipeline-studio/*`): a Spock spec there serializes each request/response record to golden JSON, attached to the authoring artifact with classifier `contract`; the studio repo fetches it and a vitest test asserts `frontend/src/types/pipeline.ts` accepts every sample. Publishing the resources jar uses the same S2 build model.

**S4-02 `glawson6/jaiclaw-skills-marketplace`** (P). Move both skill packs under one `.claude-plugin/marketplace.json`. All JBang scripts use `//DEPS io.jaiclaw:<artifact>:<released version>` and drop `//REPOS` and the relative `//SOURCES` in `SkillScan.java`; `build-skill-zip.sh` loses its vendoring step. Re-point or replace the gitignored `.claude/skills/skill-security-scan` symlink (install from the marketplace instead).

**Docs stay, with one fix** (P): `extensions/jaiclaw-docs` serves a committed 27-file snapshot from `src/main/resources/docs/` instead of `docs/` (A). Replace it with a `maven-resources-plugin` `copy-resources` execution from `${project.basedir}/../../docs` with an explicit include list, so the MCP docs server serves live documentation.

## 8. S3 — extensions repository (ON HOLD)

**Why on hold:** the boundary is clear but the payoff and the extension portfolio are not settled. The hardening guide (§11) says to decide which extensions to retain, graduate or archive from module ownership and test coverage; that decision should precede moving them.

**Boundary, for when it resumes** (A, re-verify): this repository would keep 76 modules — root parent and BOM; core 12; channels 12; `jaiclaw-spring-boot-starter`; extensions `web-errors-{core,mvc,webflux}`, `identity`, `code`, `cron`, `cron-manager`, `tools-github`, `docs`, `camel`, `pipeline`, `audit`, `tasks`; 16 starters (anthropic, openai, ollama, gemini, bedrock, deepseek, mistral, gateway, shell, personal-assistant, secrets, cron, camel, whatsapp, pipeline, tasks); 6 apps; `jaiclaw-maven-plugin`, `project-scaffolder`, `prompt-analyzer`. About 60 modules would move to **one** `jaiclaw-extensions` repository (agentmind, pipeline authoring/dashboard/processors/documents/blueprints, knowledge, kanban/learning/subscription/calendar/email/messaging, compliance/observability/security, integrations), plus their 14 starters, the three remaining tools and a `jaiclaw-extensions-bom` that imports `jaiclaw-bom`. One repository, not several, because intra-extension edges cross every theme.

**Known blockers:** `pipeline` is pinned by `apps/jaiclaw-shell-commands` via `PipelineCommand.java` (439 lines — V); freeing the pipeline family is a product decision. The extensions repository would need its own release process publishing under `io.jaiclaw`.

**Entry criteria to resume:** S0, S1 and S2 done and stable for one release; extension ownership and coverage review (guide §11) completed; core snapshots published nightly (S0-06); `japicmp` in place on core and the starter; an auto-config smoke test design for the moved modules; explicit user approval.

## 9. Dependency facts (condensed)

- All io.jaiclaw edges are compile scope; there are no test-jars and no odd parents (A).
- Starter dependencies (V): required `core, config, agent, tools, skills, plugin-sdk, memory, channel-api, web-errors-mvc, web-errors-webflux`; optional `gateway, security`, ten channel adapters, `audit, media, compaction, rest-cli-architect, identity, voice, video-generation`.
- `jaiclaw-maven-plugin` → `project-scaffolder`, `prompt-analyzer` (V); `project-scaffolder`, `skill-creator` → `jaiclaw-starter-shell` (A); 42 of 43 examples bind `jaiclaw-maven-plugin:analyze` at `${project.version}` (A).
- `channel-whatsapp` → extension `camel`; `discord-tools` / `slack-tools` → their channel adapters (A).
- `extensions/jaiclaw-cron-manager` → `jaiclaw-spring-boot-starter` (V, `pom.xml:21`); `jaiclaw-messaging` standalone profile → starter (A).
- Root `dependencyManagement` and `jaiclaw-bom` already disagree on membership; no enforcer plugin (A).
- Downstream TapTech projects import the BOM but mostly track SNAPSHOTs through Nexus; only `containeriq` pins a release; no git submodules anywhere (A).

## 10. Documentation and tooling sweep (every stage)

Run after each move: `scripts/check-module-docs.sh --fix`; `README.md` badges, module tree and Examples section; `docs/dev/ARCHITECTURE.md`; local, gitignored `CLAUDE.md` / `AGENTS.md` directory layout and MCP section; `.claude/skills/{e2e-test,kanban-e2e,agentmind-e2e,pipeline-author,security-scan,dep-check,feature-parity,maven-deploy}` and agents `jaiclaw-maven-deployer`, `jaiclaw-website-sync`, `e2e-tester`; mirrored copies under `.agents/skills/` and `.codex/agents/`; the developer guide's Module Quick Reference (`/Users/tap/dev/docs/jaiclaw/JAICLAW-DEVELOPER-GUIDE.md`); `jaiclaw.io/src/config/constants.js:7` (`GITHUB_EXAMPLES_URL` — V); `.github/workflows/security-deps.yml:99` minimum-dependency baseline comment (V); `coverage.yml` hardcoded module list (A).

## 11. Risks and irreversible steps

- **Pushing a new repository** publishes history. Create private, run the secret scan, review on GitHub, then make public.
- **The removal commit** in this repository is revertible; record the split SHA in its message and do it only after the sibling's CI is green, so the code is never unbuildable anywhere.
- **Nothing already on Central can be removed.** `io.jaiclaw:jaiclaw-example-*:1.4.0` stays published; new example coordinates use `io.jaiclaw.examples`.
- **Silent drift** between repositories (string-named auto-config ordering, no enforcer): mitigated by the S0 guards, the nightly SNAPSHOT builds and `japicmp`.
- **Release overhead** grows with each publishing repository; S2 and S4-02 publish nothing to Central, which keeps the release count at one until S3.

## 12. References

- [`jaiclaw-enterprise-hardening-guide.md`](jaiclaw-enterprise-hardening-guide.md) — §1 rule, §7 external repositories, §11 DEP-01/DEV-01, §12 ticket fields and phases.
- `docs/dev/CENTRAL-PUBLISHING-LIMITS-2026-12-01.md` — untracked draft adopted by S0-01 with the tools correction.
- `security-report-2026-11-30.md`, `dependency-update-report.md` — gitignored reports at the repo root (local only).
- [`releases/release-1.4.0.md`](../../releases/release-1.4.0.md) — the deferred `default-tool-profile` flip and Spring AI 2.0.3 trial (not part of this guide).
- Study notes and full agent findings: `/Users/tap/.claude/plans/ok-lets-do-the-nifty-rabin.md` (local).

This guide is a specification. No split has been performed, no repository created, and no measurement in §4 has been taken yet.
