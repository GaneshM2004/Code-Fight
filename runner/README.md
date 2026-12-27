# Local execution worker

Start with the [project instructions](../README.md). Run the API and worker as separate processes from the repository root. The worker needs access to a local Linux x86-64 Docker engine with cgroup v2, the five images, both seccomp profiles and its private API credential. The API process needs PostgreSQL, Redis and application secrets. The worker has two execution slots. A second worker can poll the same internal API.

## Trust boundary

Use this configuration for controlled local tests. Keep all three ports on loopback. Do not expose this Docker Desktop setup to anonymous Internet traffic. Docker shares its Linux kernel and Docker control is highly privileged. The sandbox does not mount the host filesystem or Docker socket. For public rollout, put the supervisor and daemon on separate disposable worker hosts away from the API and databases, deny unnecessary host egress and metadata access, use a stronger kernel boundary such as a per-job microVM, test the actual profiles and add independent process and disk monitoring. Validate the image supply chain before release. Docker base images are digest-pinned, Debian packages are resolved at build time, and the worker resolves each local image tag to an immutable image ID at startup.

The local API creates a random bearer credential in `.local/judge-token` on first start. Restrict filesystem access to this path. Start the API first. Outside local development set the same high-entropy ARENA_WORKER_TOKEN on the API and worker. JUDGE_API defaults to http://127.0.0.1:8080. Use a private HTTPS endpoint and mutual TLS at the service boundary for remote workers. Do not expose `/internal/judge/*` through the frontend. The built-in HTTP client uses bearer authentication. A trusted worker can access queued submissions, so keep this credential away from jobs and never log request bodies. Configure independent random ARENA_CASE_KEY and ARENA_SOURCE_KEY values on the API. The checked-in development keys are unsuitable for deployment.

## Submission lifecycle

1. The API validates the session, room membership, clock, language, UTF-8 size and rate limit. One pending job per seat is allowed. An idempotency key binds a retry to its original language and source. A missing worker heartbeat or a backlog of 128 entries pauses admission.
2. Within the match lock, PostgreSQL assigns an ordinal and stores a submission and durable outbox entry. The source envelope uses AES-GCM with the job UUID as associated data. The relay appends only UUIDs to the Redis stream. Duplicate deliveries are safe. The API mediates stream access so a worker never needs database or Redis credentials.
3. Each worker checks in every three seconds. Heartbeats expire after twelve seconds. A delivery grants a 42-second lease with a new token. The API regenerates and verifies the hidden batch, then provides the source and input. Expected answers stay with the API. No request can supply a shell command, Docker flag, environment variable, compiler option or image.
4. The worker sends source through stdin. Compiled languages use a separate build container. Only a bounded native executable or a stored ZIP of class files crosses to the runtime. Native executables use sealed anonymous files. The runtime receives a single batch with a leading case count. Complete lines may produce intermediate public progress. Programs that buffer stdout may jump directly to their final count.
5. The API checks the lease before applying a report and compares ordered integer lines against the private answers. Acceptance requires a successful exit and exactly one correct record per test. CE, RE, TLE, MLE, OLE and WA are distinct. A cgroup OOM kill counts as MLE. Allocation failures handled inside a runtime may instead show up as runtime errors. Python syntax failures show a generic message. Compiler messages are bounded and author-only. Raw runtime stdout and stderr never appear in opponent frames.
6. A final decision clears the encrypted source and outbox row, records CPU and peak memory, and settles the match in admission order. The API acknowledges the Redis delivery after commit. The digest, metrics and private compiler messages can remain in PostgreSQL. Compiler messages can contain snippets. The API clears diagnostics older than two hours in bounded sweeps. Review all other retention requirements before public deployment.
7. Idle pending stream entries become reclaimable after 45 seconds. The outbox republishes every 46 seconds until settlement. An infrastructure error retries once. A second error or 95-second unresolved attempt voids the round. Stale lease reports cannot replace newer results. Leaving cancels outstanding work in PostgreSQL. An already executing process can continue until its sandbox deadline and its later report is ignored.

## Sandbox budgets

The worker maintains one fresh standby container per language and phase. The eight waiting containers are single-use. Each verifies the effective resource limits and isolation before accepting bytes. A container exits after a single job or ten minutes of idle time. Restart the worker to pick up new images or policy changes.

| Toolchain | Build CPU / wall / MiB | Runtime CPU / wall / MiB |
|---|---|---|
| GCC C17 | 2 s / 4 s / 512 | 0.6 s / 1.2 s / 256 |
| G++ C++20 | 5 s / 8 s / 1024 | 0.6 s / 1.2 s / 256 |
| OpenJDK 21 | 4 s / 6 s / 768 | 1.2 s / 2 s / 512 |
| CPython 3 | — | 1.8 s / 3 s / 256 |
| PyPy3 | — | 1.8 s / 3 s / 384 |

All phases use one CPU, no swap, 64 tasks, a read-only root filesystem, two 32 MiB noexec scratch mounts, no additional capabilities, no privilege escalation and network isolation. The Python monitor reads cgroup CPU deltas and OOM events approximately every ten milliseconds. CPU termination has sampling overhead and the worker enforces an independent outer deadline. Resource limits include monitor overhead. Stdout is capped at 256 KiB and stderr at 16 KiB. The executable or class bundle cannot exceed 2 MiB. The Java heap cap is 256 MiB with separate native headroom. GCC precompiles the standard C++ umbrella header during image build.

## Validation

From the repository root after building images, run the following with JDK 21 and Docker available. Stop running copies of the packaged JAR before packaging again on Windows.

```powershell
$env:CHECK_SANDBOX = "1"
mvn.cmd verify "-Djudge.samples=5"
docker ps --filter label=codefight.sandbox=true
```

The fixture suite includes accepted input/output for every toolchain, compiler errors, process limits, CPU and sleeping timeouts, memory exhaustion, excess output, socket denial, root write denial and scratch isolation. The warm timing rows contain language, elapsed milliseconds, CPU microseconds and peak bytes. These measure a small program from pool acquisition to the worker receiving the verdict. They exclude HTTP admission, queueing and WebSocket delivery. A production latency claim requires representative workloads under concurrent traffic.

## Local measurements

Docker Desktop, Linux x86-64, December 20, 2026. Five sequential warm trials per language used the integer echo fixture in [DockerIT](../src/test/java/dev/codefight/DockerIT.java). Times include compilation where applicable. The C++ fixture includes the precompiled standard header. The Java build container initializes the JDK compiler with a trusted probe before announcing readiness, then compiles exactly one submission and exits. This moves initialization CPU and memory cost to pool replenishment.

| Toolchain | Minimum | Median | Maximum | Largest phase memory peak |
|---|---:|---:|---:|---:|
| c | 329 ms | 395 ms | 805 ms | 14.1 MiB |
| cpp20 | 959 ms | 1153 ms | 1530 ms | 66.4 MiB |
| java21 | 715 ms | 732 ms | 1011 ms | 69.6 MiB |
| python3 | 151 ms | 165 ms | 178 ms | 11.4 MiB |
| pypy3 | 183 ms | 203 ms | 222 ms | 26.8 MiB |

The 1.5-second end-to-end p95 objective remains unverified. One C++ sample exceeded that threshold in the worker alone. Queue wait, depleted standby capacity, larger programs and intentional timeouts need separate load tests.

## Private test runs

When no scored delivery is available, the worker can claim a [private run](../src/main/java/dev/codefight/CodeRuns.java) directly from PostgreSQL. These short-lived jobs use the same sandbox limits and a separate single-use lease. They never load a hidden manifest or publish progress. Public runs use the selected revision's sample input. Custom runs accept one array or lowercase word with up to 6,000 elements and the problem's optional k argument. The browser compares public outputs with the visible examples.

The API allows five starts per guest per 30 seconds and one pending run per guest. It checks for a backlog of 32 runs before admission. The encrypted source and input are cleared on completion. The API returns up to 16 KiB of output or a compiler diagnostic to the author. Results expire 60 seconds after admission and the round worker sweeps expired rows every five seconds. If a worker dies, the run expires and the player can try again. Scored submissions have their own queue and rate limit.

## Team execution

The [team judge](../src/main/java/dev/codefight/TeamJudge.java) claims an encrypted copy of the acknowledged shared draft when no scored or personal test job is available. The current editor can enqueue one job per question at a time. The existing Docker pool compiles and runs it with the same language profiles as competitive attempts. Jobs expire after 60 seconds. Changing questions or ending practice deletes the job and late worker reports are rejected.

Team submissions use a hidden manifest generated from the practice question UUID and problem revision. Only the verdict and pass count are returned for a completed hidden batch. Example runs expose up to 4,096 characters of stdout to confirmed teammates. Compilation errors are shared. The latest result carries the language and document revision. Practice does not insert competitive submissions or publish their frames.
