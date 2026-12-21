# Code Fight | Architecture decision draft

Build one Java 21 / Spring Boot 3.x application with modules for guests, pairing, matches, judging and replay. Run the Docker supervisor as a separately deployed worker on isolated Linux hosts. Scale WebSocket replicas by connections and outbound delay, workers by queued work and available CPU. Keep JPA transactions short and off socket I/O threads. Use Spring Data Redis for scripts, streams and fan-out.

## 1. Request path and trust boundaries

```text
 Next.js + Monaco A                         Next.js + Monaco B
          | HTTPS / WSS                           | HTTPS / WSS
          +------------- edge / LB ---------------+
                   origin checks, IP limits
                            |
       +--------------------v-----------------------+
       | Spring Boot replicas, raw Spring WebSocket |
       | guest + pairing | match owner | replay     |
       | submit endpoint | outbox relay | verdicts  |
       +------+-----------------+---------------+---+
              |                 |               |
              v                 v               v
       PostgreSQL          Redis live       Redis work
       seats, clock,       FIFO + leases    pair proposals
       tests, attempts,    snapshots        judge jobs by language
       outbox, replay      Pub/Sub -> WS    consumer groups
              ^                                 |
              |                                 v
       trusted judge API <--- mTLS --- worker supervisors (bounded)
       input + comparison                |          |
       progress + verdict        one-use build   one-use run
                                   Docker   ->    Docker
                                   no network in either
```

Redis live and work are logical roles. Keep the FIFO and its pair stream on the same Redis primary. At launch use one dedicated, persistent, no-eviction Redis deployment with memory alarms. Separate other work streams later if needed. A WebSocket stays on its accepting replica. A reconnect can land anywhere.

1. **Enter.** Load Monaco and starter buffers while entering a handle. POST a validated handle and issue a random, opaque guest credential in a Secure, HttpOnly, SameSite cookie. Store only its digest. A handle is display text. Authorize every operation by guest and seat, validate Origin and CSRF for writes, bound message sizes and serialize socket sends. See [OWASP WebSocket guidance](https://cheatsheetseries.owasp.org/cheatsheets/WebSocket_Security_Cheat_Sheet.html) and [Spring WebSocket sessions](https://docs.spring.io/spring-framework/reference/web/websocket/server.html).
2. **Pair.** For random play, enqueue after the socket is ready and immediately try to pair. For a private link use a 128-bit random invite in the URL fragment, redeem via POST and clear the fragment. Lock the invite row, check expiry, distinct guest, host readiness and unused status, then consume it in the same transaction as seat creation. Opening a preview never consumes a seat. Both paths use the same unique active-seat rule.
3. **Start.** PREPARING -> READY -> LIVE -> SETTLING -> FINISHED, with VOID for abandoned starts or unrecoverable failures. Choose an immutable problem revision. A trusted, versioned generator uses a fresh secret seed to produce a fixed mix of boundary, adversarial and random inputs. Validate constraints, compute answers with the reference solver once, seal the manifest and share it across both seats and all retries. No executable generator uploaded through the database. Precompute single-use manifests ahead of demand if generation dominates start time. Send both clients the same server start and deadline after both acknowledge readiness. Abort an unready pair after 10 s and offer the waiting player a requeue.
4. **Judge.** POST code privately with an idempotency key. Lock the match row, check LIVE and database time, assign the next ordinal and atomically insert submission plus outbox row. Return 202 with the submission ID. The relay enqueues only opaque references. A worker claims an attempt lease from the judge API, fetches source, then requests input for that attempt. Keep expected answers on the trusted side. Compare bounded outputs there. Return a verdict with attempt number and monotonically increasing event sequence. Discard stale attempts.
5. **Watch.** Authorize room membership server-side. Publish a complete public progress frame with room revision, seat, submission ordinal, passed, total and status. Example below. Deliver bounded compiler diagnostics privately to the author. Never relay hidden input, stdout, stderr, stack traces, source, replay operations or test IDs to the opponent. Expose raw output only for public samples. Cap attempts and aggregate progress to reduce probing.

```json
{"type":"progress","rev":42,"seat":2,"ordinal":7,"passed":6,"total":10,"status":"TLE"}
```

6. **Decide fairly.** First fully correct submission in server admission order wins. The match lock serializes admission. When an AC arrives, stop admitting later attempts and settle all earlier pending ordinals before awarding the win. At deadline settle every timely attempt. A later fast compile cannot overtake an earlier correct answer. If neither solves, draw. Retry infrastructure errors with a fresh lease, then void if an unresolved attempt could change the winner. Record the winner, release both seats and write the final event in one conditional transaction. Use a server clock throughout. Never trust a browser timestamp to break a tie.
7. **Recover.** On every public change update a versioned room snapshot and publish it atomically in Redis. Apply only newer revisions, and reject old attempt events. On connect subscribe first, buffer events, fetch the snapshot and apply newer events. Refresh on gaps, heartbeat revision mismatch or cache miss. Reconstruct from PostgreSQL, including last checkpointed progress. Pub/Sub is [at most once](https://redis.io/docs/latest/develop/pubsub/). Final verdicts always come from committed state.

**Spike policy.** Keep a small bounded send queue per socket, coalesce superseded progress and resync slow clients. Prefer live matches over new starts. Enforce one outstanding submission per seat, per-language scheduling with reserved capacity, and a hard backlog budget. Throttle new matches first. If the platform cannot judge existing matches fairly, pause admission for both seats and extend the match clock equally or void. Never silently drop an accepted attempt. Estimate cores as submissions/s times mean CPU-seconds per submission divided by target utilization. At 60/s, 0.45 CPU-s each and 65% utilization, budget at least 42 cores before failover and memory headroom. This is a sizing example.

## 2. PostgreSQL and Redis contracts

### PostgreSQL

Draft DDL for a migration. UUIDs come from the application. Use UTC instants, explicit migrations and JPA schema validation. Encrypt private payloads with a service-managed key and authenticated encryption. Store key version and nonce in each envelope. Restrict roles so the WebSocket broadcast path cannot read private payloads.

```sql
CREATE TABLE guest (
  id uuid PRIMARY KEY, token_digest bytea UNIQUE NOT NULL,
  handle varchar(24) NOT NULL, expires_at timestamptz NOT NULL
);
CREATE TABLE problem_revision (
  id uuid PRIMARY KEY, slug text NOT NULL, revision int NOT NULL,
  statement text NOT NULL, samples jsonb NOT NULL, starters jsonb NOT NULL,
  generator_ref text NOT NULL, generator_config jsonb NOT NULL,
  oracle_ref text NOT NULL, checker_ref text NOT NULL, limits jsonb NOT NULL,
  UNIQUE (slug, revision)
);
CREATE TABLE arena_match (
  id uuid PRIMARY KEY, problem_id uuid NOT NULL REFERENCES problem_revision,
  phase text NOT NULL CHECK (phase IN
    ('PREPARING','READY','LIVE','SETTLING','FINISHED','VOID')),
  starts_at timestamptz, deadline timestamptz, ended_at timestamptz,
  next_ordinal bigint NOT NULL DEFAULT 1, revision bigint NOT NULL DEFAULT 0,
  winner_seat smallint, CHECK (deadline > starts_at),
  CHECK (winner_seat IS NULL OR phase = 'FINISHED')
);
CREATE TABLE seat (
  match_id uuid REFERENCES arena_match, seat_no smallint CHECK (seat_no IN (1,2)),
  guest_id uuid NOT NULL REFERENCES guest, released_at timestamptz,
  badge text NOT NULL DEFAULT 'UNVERIFIED', badge_policy int,
  PRIMARY KEY (match_id, seat_no), UNIQUE (match_id, guest_id)
);
CREATE UNIQUE INDEX one_active_match ON seat(guest_id) WHERE released_at IS NULL;
CREATE INDEX guest_history ON seat(guest_id, released_at DESC);
ALTER TABLE arena_match ADD CONSTRAINT winner_is_participant
  FOREIGN KEY (id, winner_seat) REFERENCES seat(match_id, seat_no);
CREATE TABLE invite (
  token_digest bytea PRIMARY KEY, host uuid NOT NULL REFERENCES guest,
  expires_at timestamptz NOT NULL, redeemed_match uuid UNIQUE REFERENCES arena_match
);
CREATE TABLE case_manifest (
  match_id uuid PRIMARY KEY REFERENCES arena_match, seed_enc bytea NOT NULL,
  tests_enc bytea NOT NULL, digest bytea NOT NULL, total int NOT NULL CHECK (total > 0)
);
CREATE TABLE submission (
  id uuid PRIMARY KEY, match_id uuid NOT NULL, seat_no smallint NOT NULL,
  ordinal bigint NOT NULL, request_id uuid NOT NULL, received_at timestamptz NOT NULL,
  language text NOT NULL CHECK (language IN ('c','cpp20','java21','python3','pypy3')),
  image_digest text NOT NULL, source_enc bytea, source_digest bytea NOT NULL,
  replay_seq bigint CHECK (replay_seq >= 0),
  status text NOT NULL, passed int NOT NULL DEFAULT 0 CHECK (passed >= 0),
  attempt int NOT NULL DEFAULT 0, event_seq bigint NOT NULL DEFAULT 0,
  lease_until timestamptz, cpu_us bigint, peak_bytes bigint, finished_at timestamptz,
  FOREIGN KEY (match_id, seat_no) REFERENCES seat,
  UNIQUE (match_id, ordinal), UNIQUE (match_id, seat_no, request_id)
);
CREATE UNIQUE INDEX one_inflight ON submission(match_id, seat_no)
  WHERE finished_at IS NULL;
CREATE INDEX lease_scan ON submission(lease_until) WHERE finished_at IS NULL;
CREATE TABLE replay_chunk (
  match_id uuid NOT NULL, seat_no smallint NOT NULL, first_seq bigint NOT NULL,
  last_seq bigint NOT NULL CHECK (last_seq >= first_seq), start_ms int NOT NULL,
  checkpoint boolean NOT NULL, format_version int NOT NULL, zstd_enc bytea NOT NULL,
  expires_at timestamptz NOT NULL, PRIMARY KEY (match_id, seat_no, first_seq),
  FOREIGN KEY (match_id, seat_no) REFERENCES seat
);
CREATE INDEX replay_expiry ON replay_chunk(expires_at);
CREATE TABLE outbox (
  id uuid PRIMARY KEY, topic text NOT NULL, aggregate_id uuid NOT NULL,
  payload jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
  published_at timestamptz
);
CREATE INDEX pending_events ON outbox(created_at) WHERE published_at IS NULL;
```

Insert two seats in deterministic guest-ID order within one transaction. Require two ready seats and a sealed manifest before LIVE. The [partial unique index](https://www.postgresql.org/docs/current/indexes-partial.html) protects against invite/random races and Redis failover. Resolve idempotent retries before checking the in-flight limit. On conflicting payloads with the same request ID return 409. Use immutable image digests for generator, checker and oracle references. Purge source and manifest payloads after the dispute window, retain aggregate match history and anonymize expired guests.

### Redis

Start with one regional random pool across all languages to maximize pairing probability. Use server-assigned guest IDs, ticket UUIDs and proposal UUIDs. No client may choose a Redis key. All five matchmaking keys use the same [cluster hash tag](https://redis.io/docs/latest/operate/oss_and_stack/reference/cluster-spec/). The scripts use Redis server time and bounded work because [Lua blocks other commands while executing](https://redis.io/docs/latest/develop/programmability/eval-intro/).

| Key or channel | Type and content | Lifetime or cleanup |
|---|---|---|
| guest:<digest> | String, guest ID | 2 h absolute, refresh credential for active games before expiry |
| mm:{in}:fifo | ZSET guest -> increasing counter | Remove on cancel, expiry or pair |
| mm:{in}:state | HASH guest -> Q:ticket or P:match | Q expires logically with lease, P cleared by matching ID after rejection or match end |
| mm:{in}:expiry | ZSET guest -> expiry ms | 15 s lease, renew every 5 s, sweep each second |
| mm:{in}:seq | String counter | No TTL |
| mm:{in}:pairs | Stream, pending pair proposals | ACK after DB decision and cleanup, trim acknowledged entries only |
| `presence:<guest>` | String, connection generation | 15 s, refresh every 5 s, compare generation on disconnect |
| room:{id}:snapshot | String, latest public state | Refresh through deadline + 10 min |
| room:{id}:events | Pub/Sub channel | No history |
| `judge:<language>` | Stream, submission ID and event ID | Consumer group, ACK after committed result, trim safe prefix |
| `lock:repair:<id>` | String, random owner token | SET NX PX 5000, compare token on release |
| `rl:<action>:<subject>` | HASH, tokens and refill time | Atomic refill/debit, expire after 2 full refill periods |

Example admission rates per guest are a burst of 2 submissions with 1 token every 3 s, and 5 joins per 30 s. Add looser IP limits for shared networks. Use a [short lock](https://redis.io/docs/latest/develop/clients/patterns/distributed-locks/) only to reduce duplicate repair work. Conditional DB updates enforce correctness even after a lock expires.

#### Script A, queue lifecycle

KEYS in order are fifo, state, expiry, seq. ARGV are action, authenticated guest ID and ticket ID. JOIN is idempotent while queued. Only a current ticket may renew or cancel. The gateway serializes commands for one guest and discards old connection generations. Issue a fresh ticket on explicit rejoin.

```lua
local q, state, exp, seq = KEYS[1], KEYS[2], KEYS[3], KEYS[4]
local op, g, ticket = ARGV[1], ARGV[2], ARGV[3]
if op ~= 'JOIN' and op ~= 'BEAT' and op ~= 'CANCEL' then
  return redis.error_reply('invalid action')
end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local s = redis.call('HGET', state, g)
if s and string.sub(s, 1, 2) == 'P:' then return s end
if s and tonumber(redis.call('ZSCORE', exp, g) or '0') <= now then
  redis.call('ZREM', q, g)
  redis.call('ZREM', exp, g)
  redis.call('HDEL', state, g)
  s = false
end
local wanted = 'Q:' .. ticket
if s and s ~= wanted then return 'STALE' end
if not s and op ~= 'JOIN' then return 'GONE' end
if op == 'CANCEL' then
  redis.call('ZREM', q, g)
  redis.call('ZREM', exp, g)
  redis.call('HDEL', state, g)
  return 'CANCELLED'
end
if not s then
  redis.call('ZADD', q, redis.call('INCR', seq), g)
  redis.call('HSET', state, g, wanted)
end
redis.call('ZADD', exp, now + 15000, g)
return 'QUEUED'
```

#### Script B, claim a pair and publish a recoverable proposal

KEYS are fifo, state, expiry, pairs. ARGV[1] is a fresh server UUID for this call. Invoke after JOIN and from a periodic drain. Repeat on MORE or PAIRED with a new UUID and a bounded per-tick budget. An expired guest cannot be paired even when the sweep falls behind.

```lua
local q, state, exp, stream = KEYS[1], KEYS[2], KEYS[3], KEYS[4]
local id = ARGV[1]
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local dead = redis.call('ZRANGEBYSCORE', exp, '-inf', now, 'LIMIT', 0, 32)
for _, g in ipairs(dead) do
  redis.call('ZREM', q, g)
  redis.call('ZREM', exp, g)
  local s = redis.call('HGET', state, g) or ''
  if string.sub(s, 1, 2) == 'Q:' then redis.call('HDEL', state, g) end
end
if #dead == 32 then return {'MORE'} end
local p = redis.call('ZRANGE', q, 0, 1)
if #p < 2 then return {'WAIT'} end
for _, g in ipairs(p) do
  local s = redis.call('HGET', state, g) or ''
  if string.sub(s, 1, 2) ~= 'Q:' or not redis.call('ZSCORE', exp, g) then
    redis.call('ZREM', q, g)
    redis.call('ZREM', exp, g)
    if string.sub(s, 1, 2) == 'Q:' then redis.call('HDEL', state, g) end
    return {'MORE'}
  end
end
redis.call('XADD', stream, '*', 'id', id, 'a', p[1], 'b', p[2])
redis.call('HSET', state, p[1], 'P:' .. id, p[2], 'P:' .. id)
redis.call('ZREM', q, p[1], p[2])
redis.call('ZREM', exp, p[1], p[2])
return {'PAIRED', id, p[1], p[2]}
```

#### Script C, conditional release

KEYS[1] is state. ARGV are match ID and both guest IDs taken from the authoritative result. Repeat safely after crashes.

```lua
local n = 0
for i = 2, 3 do
  if redis.call('HGET', KEYS[1], ARGV[i]) == 'P:' .. ARGV[1] then
    n = n + redis.call('HDEL', KEYS[1], ARGV[i])
  end
end
return n
```

**Recovery contract.** A proposal is provisional. Consume with XREADGROUP. Insert the proposed match UUID once, checking for previous processing before creating seats. Persist rejected proposals as VOID without seats, using a savepoint on an active-seat conflict. Release only the rejected reservation and notify the free guest. A pending cancellation that lost to pairing enters the ready/abort path. Commit an outbox event for each release. Reclaim stale messages with [XAUTOCLAIM](https://redis.io/docs/latest/commands/xautoclaim/). Reconcile stranded P entries against PostgreSQL and the proposal stream. After Redis loss, restore active matches from PostgreSQL and ask connected waiting guests to rejoin. Redis script isolation does not cover PostgreSQL. Keep key types fixed and alert on script errors.

For judge jobs, the relay may publish twice. A conditional update grants one live lease and increments attempt. Heartbeat the lease, fence all callbacks by attempt and sequence, and only ACK terminal or already completed work. A DB sweeper republishes stalled queued jobs and expired leases even after stream loss. Trim below the oldest pending or undelivered entry across groups. Measure queue age, duplicate claims and outstanding outbox age.

## 3. Execution and latency

### Worker boundary

Run hostile submissions only on dedicated, replaceable Linux worker VMs. For public traffic add a stronger isolation layer such as [gVisor with Docker](https://gvisor.dev/docs/architecture_guide/security/) or a per-job microVM. Validate the selected runtime against every toolchain and policy before admitting jobs. Containers alone share a kernel. Keep the Docker API local to a narrowly scoped supervisor. Deny access to host mounts, Docker sockets, cloud credentials and metadata from jobs. Grant the supervisor only its work stream and scoped judge API. Block general host egress. Keep runners separate from the application, PostgreSQL and Redis hosts.

1. **Admit** one UTF-8 source file up to 64 KiB, a fixed language enum and the current problem revision. Map the enum to a pinned image digest, fixed filename and argument array. Never interpolate a user command or permit packages, compiler flags, arbitrary paths or build scripts.
2. **Build** inside a disposable sandbox with its own cgroup. Feed source via a bounded pipe to a trusted launcher. For Java disable annotation processing. Capture at most 16 KiB of compiler diagnostics for the author. Stop on compiler error or build resource limit. Label these separately from runtime TLE. For interpreted languages skip compilation and map syntax errors consistently.
3. **Transfer** only the expected executable or bounded class files through a trusted file broker after all build processes exit. Reject links, devices, traversal, unexpected paths and oversized artifacts. Treat bytes as hostile. Never execute or load them on the supervisor. Supply the artifact to a new minimal runtime sandbox with read-only executable storage. No writable workspace shared across jobs.
4. **Run** a single batch for each submission. Design v1 problems with a leading count T and one independently checkable output record per case. A contestant can read that batch. Keep answers, seed, generators and other submissions outside. For tasks needing independent per-case limits or input isolation, launch fresh sandboxes per case and benchmark separately. With batch mode enforce aggregate CPU and wall limits, count only complete validated records and require a clean exit with exactly T records for AC. A buffered program may jump directly from 0 to 10. Never simulate progress.
5. **Compare** using a bounded trusted checker with strict token, length and numeric rules. Limit total output, for example 256 KiB stdout and 16 KiB stderr, and kill on overflow. Drain both concurrently. Send progress at most 5 times/s and terminal status immediately. Use WA, CE, TLE, MLE, RE, OLE, AC and a distinct infrastructure failure. Distinguish cgroup OOM from process errors using kernel counters. Do not infer MLE solely from exit code 137.
6. **Destroy** the entire job cgroup on completion, timeout, cancellation or lease loss. Verify it is empty and remove scratch storage. Quarantine a worker that cannot clean up. A host watchdog reaps orphans even if the supervisor dies.

### Initial limits for a short problem

Each phase gets at most one vCPU. Values are starting policies to benchmark with equivalent accepted solutions. MiB covers the entire cgroup, including scratch charged to it. Wall time starts at phase launch, excludes queue wait and includes language startup.

| Language | Fixed toolchain | Build CPU / wall / MiB | Batch CPU / wall / MiB |
|---|---|---|---|
| C | gcc -std=c17 -O2 main.c -o main | 2 s / 4 s / 512 | 0.6 s / 1.2 s / 256 |
| C++ | g++ -std=c++20 -O2 main.cpp -o main | 5 s / 8 s / 1024 | 0.6 s / 1.2 s / 256 |
| Java | javac -proc:none --release 21 Main.java | 4 s / 6 s / 768 | 1.2 s / 2 s / 512 |
| CPython | python3 -I -B main.py | None | 1.8 s / 3 s / 256 |
| PyPy | pypy3 -I -B main.py | None | 1.8 s / 3 s / 384 |

Use OpenJDK 21 with an initial runtime policy of `-Xms16m -Xmx256m -Xss512k -XX:MaxMetaspaceSize=64m -XX:MaxDirectMemorySize=32m -XX:ReservedCodeCacheSize=48m -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError`. Allow room for native allocations, thread stacks, JIT and libraries. Limit javac independently, e.g. `-J-Xmx384m`. A 256 MiB Java heap and a 256 MiB C++ cgroup have different effective usable memory. Calibrate with reference workloads and track peak usage. See [Java 21 VM options](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html) and [javac](https://docs.oracle.com/en/java/javase/21/docs/specs/man/javac.html).

**Enforce the following at launch and verify observed limits.** Fail closed if required controllers or profiles are missing.

- Use `--network none --read-only --user 65532:65532 --cap-drop ALL --security-opt no-new-privileges=true --security-opt seccomp=<profile> --pids-limit 64 --cpus=1`. Set both `--memory` and `--memory-swap` to the same phase cap to disable swap. Use private PID, mount and IPC namespaces, no additional devices, low open-file and file-size limits and zero core dumps. Limit writable scratch to small nosuid,nodev,noexec tmpfs mounts. Use an explicit read-only path for executable artifacts. See [Docker flags](https://docs.docker.com/reference/cli/docker/container/run/), [network isolation](https://docs.docker.com/engine/network/drivers/none/) and [resource limits](https://docs.docker.com/engine/containers/resource_constraints/).
- Maintain tested default-deny [seccomp profiles](https://docs.docker.com/engine/security/seccomp/) per build/runtime and language. Permit required compiler subprocesses and JVM threads. Deny unnecessary network, namespace creation, mount, tracing, BPF and kernel administration calls. Add AppArmor or SELinux. Test actual enforcement with the chosen isolation runtime. Never switch to unconfined to fix a failing image.
- Cgroup v2 cpu.max throttles usage rate. Measure the delta of cpu.stat usage_usec over the entire process tree and terminate at the cumulative CPU budget. Independently enforce a monotonic wall timeout for sleepers and deadlocks. Check memory.max, memory.swap.max, pids.max and memory.events on the worker. Use a small sampling interval and measure overshoot. See [kernel cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html) and [rootless delegation requirements](https://docs.docker.com/engine/security/rootless/tips/).

### Latency and capacity

Pool pristine, pre-created single-use sandboxes separately by image, profile and phase. Keep images resident, warm filesystem caches, replenish asynchronously and bound idle reservations. Never recycle a JVM, interpreter, filesystem or container after receiving code. Benchmark trusted precompiled headers for common C++ includes. No cross-user source cache. Keep Java build and run capacity independent so a compile burst cannot block completed builds.

| Target | Metric and conditions |
|---|---|
| Below 3 s p95 | Handle submit to playable editor when both guests are available and ready. Report unmatched wait separately, including private host wait. |
| Below 150 ms p95 | Submission to durable acknowledgement under rated load. |
| Below 1.5 s p95 | Warm typical submission to final verdict, measured per language including queue time. Example budget is 100 ms queue, 100 ms sandbox dispatch, 700 ms build, 450 ms execution, 100 ms compare and delivery, 50 ms margin. |

These targets need measurements. Cold pulls, heavy C++ headers, Java startup, slow programs and intentional timeouts can exceed 1.5 seconds. Report p50/p95/p99 separately for all submissions, warm reference solutions, cold jobs and overload. Break down queue, compile, startup, runtime and fan-out. A queued or compiling event is useful feedback but never counts as a verdict.

### Replay and Clean Solve

Disclose recording before play. Capture Monaco model changes only inside the arena and document visibility transitions. Store relative monotonic time, sequence, UTF-16 offset, deleted length, inserted text, edit origin and paste length. Derive cadence from intervals. Never record raw system keys, clipboard contents outside inserted edits or other tabs. Normalize multi-edit ordering and line endings. Record language, starter revision, undo/redo changes, composition and model switches.

Batch edits every second or 32 operations over a private authenticated channel. Limit bytes per batch and match, validate sequence, bounds and decompressed size, ACK the highest contiguous sequence and deduplicate retries. Store periodic full checkpoints every 15 s and compress chunks with Zstandard before encryption. Scrub from the nearest checkpoint. At submission bind the final sequence and the normalized source digest to the attempt. Show replay to its owner only after match completion. Require explicit opt-in before sharing. Default to 7-day replay retention and purge source on the same schedule.

Clean Solve means the observed session met a published policy. Example v1 requires AC, complete replay matching the submitted source, no external paste over 80 characters and no hidden interval over 10 s during the solve. Classify missing data as unverified. Allow for IMEs, accessibility tooling, auto-completion and formatting. Client signals are forgeable. Never change the winner or issue bans from them.

## 4. Delivery and acceptance gates

| Milestone | Deliverable | Acceptance gate |
|---|---|---|
| M1. Guest and pairing | Spring Boot modules, migrations, guest cookie, invite and random APIs, Lua, seat transaction, minimal Next.js lobby | Testcontainers Redis and PostgreSQL. Race 1,000 joins with duplicates, cancellations, stale sockets, invite redemptions and crash after DB commit. Verify unique active seats, no self-pairs and eventual recovery. |
| M2. Live arena | Monaco, WebSockets, generator registry, sealed manifests, versioned snapshots, countdown, fake deterministic judge and ordered settlement | Two replicas and two browsers. Kill one replica, lose a Pub/Sub update, reconnect, reorder verdicts and inspect opponent frames for leaks. Measure ready-pair p95 below 3 s. Property-test generator bounds and oracle determinism. |
| M3. Isolated judge | Outbox, streams, leased workers, pinned toolchains, sandbox policies, comparison and telemetry | Dedicated Linux test hosts. Verify all languages on correct, wrong, compile, timeout, memory, output and process-limit fixtures. Check network and write restrictions, no residue, worker crash recovery and stale callback rejection. Publish per-language latency and peak memory distributions. |
| M4. Replay and launch | Private replay scrubber, badge policy, expiry, abuse controls, dashboards and capacity tests | Reconstruct exact code after Unicode, paste, undo and reconnect. Verify access denial and purge. Run a 5x arrival burst, Redis recovery and worker drain. Publish queue age, verdict latency, fairness and cost per match. |

Recommended order is M1 through M4. Run a small M3 latency experiment early if sub-1.5-second compiled submissions are a launch requirement. Keep public untrusted execution disabled until isolation tests pass.
