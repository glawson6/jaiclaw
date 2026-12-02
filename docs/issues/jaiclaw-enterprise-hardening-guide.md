# JaiClaw: Enterprise Hardening and Validation Implementation Guide

**Status:** Proposed engineering backlog \| **Date:** 2026-12-01 \| **Scope:** Runtime, security, reliability, developer experience and independently reproducible evidence

## 1. Objective and evidence rules

Make JaiClaw a credible, embeddable enterprise agent runtime without requiring consumers to adopt its entire ecosystem. Prioritize security, bounded execution, recovery and measurable integration savings over feature expansion. Do not remove modules merely to reduce module count; measure the consumer dependency graph and maintenance burden first.

Evidence labels: **V** = verified repository location or metadata; **A** = observation from the preceding assessment, requiring confirmation against the pinned revision; **P** = proposed design or acceptance target, not an existing capability or measured result. The public main branch now shows 371 commits and AgentRuntime.java shows 906 lines (822 LOC), so earlier counts are already stale. Pin a commit before implementation. No build, security test or benchmark has been executed for this guide.

## 2. Baseline and source discovery

``` bash
git clone https://github.com/glawson6/jaiclaw.git
cd jaiclaw
git rev-parse HEAD | tee baseline-commit.txt
java -version
./mvnw -version
./mvnw -B verify
./mvnw -B -pl core/jaiclaw-agent -am verify
rg -n 'newCachedThreadPool|ExecutorService|CompletableFuture|ThreadLocal' core extensions
rg -n 'Approval|ToolProfile|TenantContext|Webhook|Audit|Idempotency' core channels extensions apps
rg -n 'ConditionalOn|AutoConfiguration|@Stable|@Experimental' core jaiclaw-starters jaiclaw-spring-boot-starter
```

Commands are proposed discovery steps; confirm wrapper availability, required profiles and external service prerequisites. Record failed/skipped tests rather than silently excluding them. Use `git ls-files` to resolve exact class paths before opening tickets. The repository roots `core`, `channels`, `extensions`, `apps`, `e2e`, `jaiclaw-examples`, `jaiclaw-bom`, `jaiclaw-starters`, `.github`, `docs` and `releases` are verified (V).

## 3. Prioritized implementation backlog

  ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
  ID             Priority       Target                                                                      Required deliverable                                     Acceptance evidence
  -------------- -------------- --------------------------------------------------------------------------- -------------------------------------------------------- -----------------------------------------------------
  SEC-01         P0             Tool policy / approval / starter defaults (A)                               Deny-by-default side effects; explicit grants            Negative authorization suite passes

  SEC-02         P0             Tenant resolver, repositories, caches, async execution (A)                  Tenant-scoped access enforcement                         Zero cross-tenant reads/writes in adversarial suite

  RT-01          P0             `core/jaiclaw-agent/src/main/java/io/jaiclaw/agent/AgentRuntime.java` (V)   Bounded concurrency, deadlines, cancellation             Overload and cancellation tests

  RT-02          P0             Session, approval and tool persistence (A)                                  Durable state transitions and replay safety              Crash/restart and duplicate delivery tests

  SEC-03         P0             Channel adapters, webhook and admin routes (A)                              Authentication, replay protection, RBAC                  Contract tests per supported channel

  RT-03          P1             AgentRuntime.java (V)                                                       Extract cohesive policies and lifecycle services         Characterization tests and API compatibility

  OBS-01         P1             Runtime, gateway, provider and storage instrumentation (P)                  Metrics, traces, structured logs                         Dashboard and fault attribution

  DEP-01         P1             BOM, starters and root POM                                                  Minimal runnable distribution and compatibility matrix   External consumer builds

  BENCH-01       P1             External performance suite                                                  Repeatable load and scaling results                      Raw data, manifests, scripts and report

  DEV-01         P1             Examples, docs, public APIs                                                 Small standalone quickstart and migration guide          Clean-room developer exercise

  GOV-01         P2             CI, release policy, security policy                                         Compatibility checks, SBOM, lifecycle policy             Release evidence bundle
  ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------

## 4. Runtime refactoring playbook

### RT-01: Execution limits and resource ownership

Inspect AgentRuntime.java first. The earlier review reported a static cached executor and a large constructor; confirm whether either remains. A thread pool alone is not proof of a defect. Trace admission controls and all asynchronous call sites before changing behavior.

-   Define global, per-tenant and per-provider concurrency budgets; separately cap queued work and outstanding tool calls. Reject or defer excess work with explicit retry semantics. Use fair scheduling so one tenant cannot monopolize capacity.
-   Inject an application-managed executor; use a bounded queue and rejection policy, or virtual threads with explicit semaphore admission limits. Do not use virtual threads as a substitute for resource limits. Avoid CallerRunsPolicy on reactive/event-loop threads.
-   Propagate a deadline and cancellation token through model, tool and storage calls. Distinguish caller cancellation from confirmed cancellation of an external side effect.
-   Centralize per-run budgets: maximum model turns, tool steps, token expenditure, wall time and output bytes. Ensure all permits are released on error and cancellation.
-   Implement graceful shutdown: stop admission, drain until deadline, persist recoverable work and close owned executors. Never shut down an executor owned by the host application.

Tests: saturate every limit independently; inject provider hangs; cancel before and during tool execution; verify permit conservation after 10,000 mixed failures; verify thread/queue counts plateau; verify tenant context survives async boundaries without leaking to reused workers.

### RT-03: Extract responsibilities, not layers for their own sake

Keep AgentRuntime as the public facade initially. The following names are proposed, not existing classes. Map each extraction to existing collaborators and avoid duplicate abstractions.

  ---------------------------------------------------------------------------------------------------------------------
  Proposed component        Responsibility                                   Verification
  ------------------------- ------------------------------------------------ ------------------------------------------
  RunAdmissionPolicy        Quotas, deadlines, cancellation, admission       Deterministic saturation tests

  AgentExecutionEngine      Model/tool iteration and step transitions        Scripted model loop tests

  ToolAuthorizationPolicy   Principal, tenant, tool and argument decisions   Denial and approval binding tests

  SessionCoordinator        Session versioning and ownership                 Concurrent update and stale writer tests

  RunRecoveryCoordinator    Checkpoint, recovery, retry policy               Kill/restart tests

  AgentLifecycleHooks       Ordered extension callbacks and error policy     Hook ordering and failure isolation
  ---------------------------------------------------------------------------------------------------------------------

Sequence: capture behavior using fake model and tools; extract pure policies; extract state management; isolate execution loop; remove nullable collaborator branching with explicit disabled implementations or typed capabilities where appropriate; preserve existing constructors via delegating adapters until documented deprecation. Do not replace an oversized constructor with an opaque service locator. Use architecture tests to prevent domain packages depending on Spring/provider/channel types. Enforce API and binary compatibility with Revapi or japicmp against the prior release.

## 5. Security and tenant isolation

### SEC-01: Authorization

Default new deployments to read-only or no tools until explicitly enabled. Deny on missing policy, unknown permission or evaluation error. Authenticate principal and resolve tenant server-side; never trust tenant ID or permissions suggested by a model. Recheck authorization immediately before side effects. Bind approvals to tenant, principal, tool, canonical argument digest, expiry and run/step ID. Consume approval atomically; reject mutated, expired or replayed approvals. Persist approvals and restrict operator channel visibility. Audit allow/deny decisions without leaking arguments or credentials. Provide a documented compatibility migration for existing permissive deployments.

### SEC-02: Isolation matrix

Test every storage/query path (sessions, vector memory, caches, jobs, files, approvals, audit and tool credentials) with tenants A and B using overlapping object IDs. Include guessed IDs, altered headers, stale cache keys, background jobs, streaming responses, concurrent requests and administrative endpoints. Use separate tenant principals and seeded canary data; assert no canary appears in another tenant's responses, traces, logs or retrieval results. Validate row-level restrictions or equivalent storage-level enforcement where supported. Treat cross-tenant leakage as release blocking.

### SEC-03: Trust boundaries

Validate webhook signatures over raw bytes with provider-specific canonicalization, timestamp/replay windows and constant-time comparisons where relevant. Reject missing secret configuration at startup for public endpoints. If a channel lacks cryptographic verification, document its trusted ingress requirement and disable public exposure by default. Verify admin scope on every route. For tools that access networks/files, apply least privilege, egress policy, SSRF defenses, workspace restrictions and scoped credentials. Test prompt injection in retrieved documents and tool outputs: untrusted text must never grant permissions. Run dependency, secret, container and SBOM scans; triage findings with owners and expiration dates.

Audit integrity: verify modification, reordering and truncation detection separately. If truncation detection is promised, anchor signed checkpoints outside the writable audit store. Compliance profiles are configuration aids, not certification; publish precise control coverage and residual risks.

## 6. Durable execution and failure semantics (RT-02)

Document a state machine such as ACCEPTED -\> RUNNING -\> WAITING_APPROVAL -\> RUNNING -\> SUCCEEDED/FAILED/CANCELLED; include UNKNOWN_SIDE_EFFECT for ambiguous external outcomes. Persist transitions with optimistic version checks. Use tenant-scoped unique run and step identifiers. For external writes, propagate stable idempotency keys; use transactional outbox/inbox or equivalent deduplication when applicable. Never promise exactly-once external effects when the target API cannot support them. Reconcile ambiguous operations instead of blindly retrying.

Specify session consistency: serialize conflicting turns or reject stale writes; use leases with fencing tokens for distributed ownership if needed. A lease alone cannot prevent a paused worker from writing after expiration. Persist checkpoints and approval state across restarts. Retry transient read-only failures with capped exponential backoff and jitter, respecting deadlines and provider retry hints. Do not retry non-idempotent actions blindly.

Failure tests: kill worker before tool call, after external commit but before checkpoint, during approval, and during streaming; restart storage; partition network; expire a lease with first worker paused; redeliver messages; roll out mixed application versions. Assert no unauthorized or duplicate committed side effects, explicit status for ambiguous outcomes and recovery within the agreed SLO.

## 7. External validation portfolio

Create separate repositories consuming released Maven artifacts, not local source internals. Pin dependency versions; provide Docker Compose, Kubernetes manifests, seeded fixtures, a one-command smoke test and CI. Keep benchmark tools outside the production runtime.

  --------------------------------------------------------------------------------------------------------------------------------------------------------------------
  Proposed repository            Purpose                                              Stack / outputs
  ------------------------------ ---------------------------------------------------- --------------------------------------------------------------------------------
  `jaiclaw-benchmarks`           Framework overhead and comparative implementations   JMH, scripted OpenAI-compatible model server, JFR, CSV/JSON

  `jaiclaw-load-lab`             HTTP/SSE load, queue and quota behavior              k6 or Gatling, Prometheus, Grafana, Compose

  `jaiclaw-scale-lab`            Multi-replica Kubernetes and failure recovery        kind for functional tests; dedicated cluster for capacity; Helm, fault scripts

  `jaiclaw-security-lab`         Adversarial tenant, tool and channel validation      JUnit, Testcontainers, HTTP contract tests, synthetic canaries

  `jaiclaw-reference-helpdesk`   Realistic multi-channel agent application            REST + one messaging adapter, ticket tools, memory, approval, tenant auth
  --------------------------------------------------------------------------------------------------------------------------------------------------------------------

The helpdesk app is the shared business workload. Simulate ticket lookup, knowledge retrieval, creating tickets and approval-gated changes. Use fake customer data. Add a scenario with long-running asynchronous tasks and restart recovery. The benchmark suite should compare the exact same externally observable contract across JaiClaw, Spring AI, LangChain4j and Embabel where feasible. Record custom infrastructure each baseline requires; mark unsupported parity explicitly, not as zero cost.

## 8. Reproducible benchmark protocol (BENCH-01)

Use two tracks: deterministic fake model (isolates runtime) and real model (user-visible performance, quality and cost). Fake model scripts: immediate response; 200 ms model delay; three tool iterations; streaming chunks; 429/503 responses; delayed or stalled tools. Ensure equivalent tool payloads, history, retrieval dataset, security and persistence semantics. Verify response correctness before counting throughput. Real-model runs use the same model/version, prompt, token limits, temperature and provider region; report variability and request cost, not just means.

Record Git SHA, artifact versions, Java vendor/version, JVM/GC flags, CPU model, CPU/RAM limits, OS, container images, DB/cache versions, topology, dataset seed, network placement and load generator version. Warm up 5--10 minutes, measure at least 15 minutes, run at least three independent trials, publish all runs and report median and spread; use longer runs for stable tail estimates. Avoid comparing cold and warm caches. Run generator off the target host for capacity tests. Monitor generator saturation and dropped iterations.

Microbenchmarks: use JMH with 3 forks, 5 warmup and 10 measurement iterations (initial configuration). Measure tool dispatch, policy decision, session lookup, message serialization and orchestration loop excluding external I/O; report allocation rate and operation latency. Use JFR/async-profiler for hotspots. Example command after building a dedicated JMH artifact: `java -jar target/benchmarks.jar -f 3 -wi 5 -i 10 -rf json -rff results.json`.

Macrobenchmarks: measure accepted/completed turns per second, offered load, p50/p95/p99 end-to-end and time-to-first-token latency, queue delay, errors by type, rejection rate, correctness, model/tool calls, tokens, cost per successful task, process RSS, heap, GC pause, CPU, connections, queue depth, startup time and image size. Count HTTP 200 responses containing failed agent runs as failures. Separate user-visible latency from framework self-time; do not subtract unrelated percentile values.

Developer productivity: same contract, experienced developers, time-boxed implementation, record elapsed engineering time, application-owned LOC (exclude generated/vendor code), configuration LOC, deployable dependencies, integration test effort and implementation omissions. Publish working code for each baseline. Proposed value hypothesis: at least 30% less application-owned infrastructure code or engineering effort without worse correctness or materially worse resource cost. This is a target, not an existing result.

## 9. Load, scaling and resilience matrix

Initial test envelope (P): 2 vCPU / 2 GiB per application replica, dedicated storage sized and recorded, 200 ms scripted model latency, 20 ms scripted tool latency. These are starting lab assumptions, not production capacity claims. A turn may contain multiple model calls. Active sessions, concurrent in-flight turns and arrival rate are different quantities; report all three.

  -----------------------------------------------------------------------------------------------------------------------------------------------------
  ID             Scenario             Offered workload                                    Minimum duration   Validate
  -------------- -------------------- --------------------------------------------------- ------------------ ------------------------------------------
  L01            Baseline             1, 5, 10 turns/s; 1 replica                         15 min/stage       Latency, footprint, correctness

  L02            Ramp to saturation   10, 25, 50, 100, 200 turns/s until safe ceiling     10 min/stage       Capacity knee, bounded queues

  L03            Burst                10 -\> 100 turns/s for 60 s -\> 10                  5 cycles           Explicit overload, recovery

  L04            Many sessions        10k seeded sessions, 100 tenants; 25 turns/s        30 min             Storage, cache, isolation

  L05            Noisy neighbor       Tenant A 80% load; B--J remaining load              30 min             Fairness, per-tenant SLO

  L06            Soak                 60--70% of measured sustainable capacity            24 h               Leaks, heap/RSS trends, pool stability

  L07            Streaming            100, 500, 1000 concurrent streams; reconnects       15 min/stage       TTFT, connection caps, cleanup

  L08            Tool-heavy           3 model rounds, 2 tools/turn; inject slow tool      30 min             Step budgets, cancellation

  S01            Fixed replicas       1, 2, 4, 8 replicas; sweep arrival rate             15 min/stage       Scaling efficiency, shared bottlenecks

  S02            HPA                  1--8 replicas; step load across measured capacity   30 min             Scale latency, backlog, stabilization

  S03            Pod loss             Kill 1 of 4 replicas at 60% cluster capacity        10 repetitions     Recovery, duplicate effects

  S04            Rolling deploy       4 replicas under load, N to N+1                     3 rollouts         Drain, mixed-version state

  S05            Dependency fault     Provider 429/503, storage latency/partition         5 min each         Retry budget, circuit behavior, recovery

  S06            Approval recovery    1k pending approvals; restart all workers           3 repetitions      Durable approvals, no replay

  S07            Scale down           8 -\> 2 replicas with in-flight and queued work     5 cycles           Safe draining, no lost accepted work
  -----------------------------------------------------------------------------------------------------------------------------------------------------

### Initial acceptance gates (proposed, revise before testing)

-   At declared sustainable capacity: \>=99.5% successful valid turns, p95 \<=1 s for single-round fake model workload, p99 \<=2 s; framework self-time p95 \<=100 ms for that profile. Publish absolute achieved throughput rather than pretending the load levels above are guaranteed.
-   No unauthorized side effects, cross-tenant leakage or duplicate committed effects in controlled fault and adversarial tests. Zero observed failures does not prove impossibility; report trial counts.
-   At overload: queue stays within configured bound; excess requests receive documented rejection/defer results; healthy tenants retain \>=90% of their baseline throughput within their allocation; backlog drains within 120 s after load normalizes (initial target).
-   At 4 replicas, target \>=3x single-replica sustainable throughput under equivalent latency/error gates; scaling efficiency = capacity(N)/(N\*capacity(1)). If storage/provider caps dominate, identify the bottleneck rather than hiding it.
-   During soak: no OOM, no monotonic retained-heap growth after warmup, no accumulating sessions/threads/connections beyond expected live state; compare post-GC retained heap over time, investigate \>10% increase with stable dataset.
-   After pod loss: recover accepted durable work within 60 s when dependencies remain healthy; mixed-version release preserves state. Explicitly document non-durable work if supported.

### Illustrative k6 open-loop workload

Implement a benchmark adapter endpoint `/bench/turn` in the external lab; this is NOT a claim about existing JaiClaw routes. It accepts authenticated synthetic tenant/session IDs and returns completion status after a turn. Use pre-issued test tokens and fixture sessions. Add separate SSE and async job tests rather than treating an acceptance response as completion.

``` javascript
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
const failed = new Counter('failed_turns');
export const options = {
  scenarios: { turns: { executor: 'constant-arrival-rate',
    rate: Number(__ENV.RATE || 25), timeUnit: '1s',
    duration: __ENV.DURATION || '15m', preAllocatedVUs: 100, maxVUs: 1000 } },
  thresholds: { http_req_duration: ['p(95)<1000','p(99)<2000'],
    checks: ['rate>=0.995'], dropped_iterations: ['count==0'] }
};
export default function () {
  const r = http.post(`${__ENV.BASE_URL}/bench/turn`, JSON.stringify({
    sessionId: `session-${__VU}`, message: 'lookup ticket 123'
  }), {headers: {'Content-Type':'application/json', Authorization:`Bearer ${__ENV.TEST_TOKEN}`}, timeout:'5s'});
  const ok = check(r, {'completed turn': x => {
    try { return x.status === 200 && x.json('status') === 'SUCCEEDED'; }
    catch (_) { return false; }
  }});
  if (!ok) failed.add(1);
}
```

Example: `RATE=25 DURATION=15m BASE_URL=http://localhost:8080 TEST_TOKEN=... k6 run --summary-export=summary.json turn.js`. Use synthetic tokens only; do not commit secrets. For overload tests, replace steady-state thresholds with explicit admission, fairness and recovery assertions. Distribute tenants using per-tenant tokens in an extended harness. Monitor dropped iterations separately to detect generator limits.

### Kubernetes lab implementation

Deploy app, shared session/approval store, mock model, tool simulator, metrics collector and load generator. Begin with HPA disabled to measure fixed-replica scaling. Use resource requests/limits, readiness/startup probes, graceful termination and a PodDisruptionBudget appropriate to replica count. Then enable HPA using queue age/in-flight work or CPU when validated; choose stabilization windows to avoid thrashing. Document whether session affinity is required and test without it if claiming stateless replicas. Run fault injection only in disposable environments. Record commands such as `kubectl scale deployment/agent --replicas=4`, `kubectl rollout status deployment/agent`, `kubectl top pods`, and controlled deletion of a selected test pod. Deployment name is illustrative.

## 10. Observability and agent quality

Instrument via OpenTelemetry/Micrometer: run admission, queue age, step duration, provider and tool calls, approval wait, retry count, cancellations, storage contention, active sessions and recovery outcomes. Trace run/step correlation across channels and workers. Avoid raw prompts, credentials and high-cardinality tenant/session IDs as metric labels; protect trace access and apply redaction. Dashboards: SLO, resources, tenant fairness (bounded aggregation), provider dependency and recovery.

Create versioned evaluation fixtures for correct tool selection, arguments, abstention, policy refusal, multi-turn memory, retrieval grounding, approval handling and task completion. Use deterministic tests for authorization and side effects; for real model quality report sample sizes, model, judge rubric and human-reviewed subset. Suggested initial task completion target \>=95% on a curated helpdesk suite; publish failures and compare baselines. Do not use an LLM judge as the sole security oracle.

## 11. Dependency and developer experience validation

Create a standalone Maven Central consumer outside the monorepo for minimal REST agent, persistent agent and full runtime. For each, capture `mvn dependency:tree -Dverbose`, `mvn dependency:analyze`, startup time, artifact/image size and RSS. Test BOM alignment against explicitly supported combinations of Java, Spring Boot, Spring AI, Camel and Embabel. Use Maven Enforcer for convergence where practical; do not force unsupported versions. Publish compatibility matrix with tested / unsupported / untested distinctions. Validate that optional integrations do not appear in the minimal runtime unless necessary.

Provide quickstart requiring no source checkout, one custom tool, one test, and one external channel example. Test onboarding with developers unfamiliar with JaiClaw. Keep a consumer-owned AgentPort interface and application-owned tools so migration remains possible. Publish a minimal distribution, recommended starter sets and clear stable/experimental API classifications. Use module ownership and test coverage to decide which extensions to retain, graduate or archive.

## 12. CI, rollout and release gate

  -----------------------------------------------------------------------------------------------------------------------------------------------------------
  Phase                   Work                                                                         Exit gate
  ----------------------- ---------------------------------------------------------------------------- ------------------------------------------------------
  0: Baseline             Pin sources, inventory modules, tests, dependency graph, existing controls   Reproducible build or documented blockers

  1: Safety               SEC-01/02/03, RT-01                                                          Negative security tests and bounded execution pass

  2: Reliability          RT-02, RT-03, OBS-01                                                         Characterization, crash recovery and API checks pass

  3: Evidence             External labs, comparative benchmark, soak, scaling                          Raw results and reproducible manifests published

  4: Adoption             DEP-01, DEV-01, GOV-01                                                       Standalone consumer builds and release evidence
  -----------------------------------------------------------------------------------------------------------------------------------------------------------

PR CI: unit/architecture tests, deterministic security regressions, minimal consumer compile, dependency scan. Nightly: Testcontainers integration, multi-tenant and recovery tests, short load smoke. Release: full supported compatibility matrix, SBOM, signed/checksummed artifacts where supported, external benchmark suite, 24-hour soak and security review. Re-run relevant gates on upstream dependency upgrades. No new production-grade, scaling or compliance claims without matching evidence. Ship security default changes with migration instructions; never use compatibility flags silently to disable checks.

Every ticket must specify baseline SHA, owner, affected code, failing test or evidence gap, design decision, implementation, regression test, rollout/rollback, acceptance measurement and evidence link. Estimates and staffing are intentionally not assumed.

## 13. Results template (fill after execution)

``` yaml
commit: TBD
artifact_version: TBD
scenario: L01
environment_manifest: TBD
replicas: 1
offered_turns_per_second: TBD
completed_turns_per_second: TBD
success_rate: TBD
p95_ms: TBD
p99_ms: TBD
framework_self_time_p95_ms: TBD
peak_rss_mib: TBD
cpu_cores: TBD
queue_peak: TBD
rejections: TBD
cross_tenant_leaks: TBD
duplicate_committed_effects: TBD
raw_results: TBD
verdict: NOT_RUN
```

Publish failures alongside successes, including generator limitations, skipped tests, costs and bottlenecks. Maintain a claim-to-evidence table for each advertised feature: claim, supported configuration, test ID, revision, result, known limitations. A benchmark is not an independent audit merely because it lives in a separate repository; invite third-party replication.

## 14. Source references and limitations

-   Repository and verified directory layout: https://github.com/glawson6/jaiclaw
-   Verified runtime file: https://github.com/glawson6/jaiclaw/blob/main/core/jaiclaw-agent/src/main/java/io/jaiclaw/agent/AgentRuntime.java
-   Release notes to reconcile before implementing security tickets: https://github.com/glawson6/jaiclaw/tree/main/releases
-   Tool documentation: https://grafana.com/docs/k6/ ; https://github.com/openjdk/jmh ; https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/ ; https://opentelemetry.io/docs/ ; https://java.testcontainers.org/

This guide translates the prior architecture assessment into proposed implementation work. Exact symbols beyond AgentRuntime and verified repository roots have not been re-audited; use discovery commands before editing. Existing fixes may satisfy tickets and should be validated rather than rewritten. No proposed thresholds are measured JaiClaw performance. Scripts and deployment interfaces are illustrative scaffolds, not tested deliverables. External projects are specifications, not created repositories. A full source audit and executable validation remain necessary.
