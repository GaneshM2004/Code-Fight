# Code Fight · Roadmap after Milestone 4

**Milestones 5 through 8 are implemented.** The numbers here are starting choices, not measured capacity. Keep one-click 1v1 as the default. Add private group rooms first so a small community can organize games without splitting the public queue.

| Lobby choice | Players | Editor and scoring | Communication |
| --- | --- | --- | --- |
| Quick duel | 2 | Private drafts, first accepted submission wins | Existing progress and verdicts |
| Group race | 2–8 by invitation | Private drafts, one common problem, live standings | Lobby and post-round chat |
| Practice together | 2–6 by invitation | One shared solution, no individual winner | Room chat throughout, request control and hand off |

A host can reuse a room for another round, switch difficulty or move from a race to practice. Require fresh confirmation from everyone before collaboration begins. Always start practice with a clean starter. Never copy a competitive draft, replay or compiler diagnostic into a group room.

## 5 · More problems, selectable difficulty and fewer repeats

### Build the catalog offline

The [catalog](src/main/resources/db/migration/V6__duel_refinements.sql) has 30 playable tasks. [ProblemBank](src/main/java/dev/codefight/ProblemBank.java) separates the **problem** a player remembers from its **revision** and the **test batch** for a particular match.

1. Author each problem as one versioned package. Include a stable ID, revision, title, statement, tier, topic, input/output contract, constraints, samples, generator, trusted reference solver, independent small-input checker, provenance and review status. Keep executable generators and solvers in reviewed Java. The database stores allowlisted references.
2. Draft original tasks in batches. AI can help brainstorm, write examples and suggest edge cases offline. A second reviewer should solve the task from the statement alone. Reject duplicate tasks that only change names or stories.
3. For each revision, recompute samples, compare the fast solver with the independent checker on at least 1,000 small random inputs, and run known wrong solutions. Include boundary, overflow and large performance cases. Verify the same seed reproduces the same batch. For future releases aim to run a known correct submission per task on each supported toolchain. Milestone 5 checks all solvers and samples independently and uses Peak Window to test the common starters on all five toolchains.
4. Gate publication on clear wording, verified rights, unique semantics and a passing test report. Promote approved revisions into PostgreSQL. Keep old revisions available to in-flight jobs. Disable a bad revision for new matches without editing history.
5. Serve matches entirely from the local catalog. Keep the existing ten tests per problem and one identical batch for everyone in a round. Never call an outside API or an AI model on the matchmaking or judging path.

### Which outside sources make sense?

| Source | Recommended use |
| --- | --- |
| [Exercism problem specifications](https://github.com/exercism/problem-specifications) | Pilot a few compatible exercises. The [MIT license](https://github.com/exercism/problem-specifications/blob/main/LICENSE) permits adaptation with the required notices. Check the selected files and any separately sourced material. Pin the upstream commit and keep attribution. Optional canonical test data can seed regression tests. Add fresh hidden cases and an independent reference solver. |
| [Codeforces problemset API](https://codeforces.com/apiHelp/methods#problemset.problems) | Use the [metadata](https://codeforces.com/apiHelp/objects#Problem) for topic coverage, ratings where available and links to practice on Codeforces. API access alone is insufficient to republish statements, tests or solutions. |
| [LeetCode](https://leetcode.com/terms/) | Its terms prohibit scraping. Keep its content out of the importer. |
| Community submissions | Accept proposed packages via pull requests. Require a rights declaration, review and automated verification. Never execute imported code inside the API process. |

Start with original questions. Add imports only when the format and licensing save real authoring time. Catalog entries should distinguish original, adapted and external-link-only material. Only reviewed, locally judgeable entries enter a match.

### First 30 tasks

The two existing tasks count toward the 30. Version 5.1 adds worked examples and four starter formats across all five language options. Each problem takes an array or a lowercase string, with an optional parameter, and returns one integer. The table groups them by initial difficulty.

| Tier | First four | Next six |
| --- | --- | --- |
| Easy | **Best Sales Window**, count values above k, longest run equal to k, sum of the k largest values | First repeated value's index, maximum adjacent gap, count distinct values, minimum replacements to alternate even and odd values, equilibrium index, count strict local peaks |
| Medium | **Ticket Pairs**, count subarrays summing to k, longest segment with at most k distinct values, minimum feasible largest sum across k contiguous partitions of nonnegative values | Next-greater distance sum, count inversions, longest increasing subsequence length, distinct absolute-difference pairs, minimum swaps to group values at most k, maximum sum of two disjoint length-k windows |
| Hard | Shortest subarray reaching k with signed values, count subarrays with exactly k distinct values, sum of length-k window maxima, maximum minimum distance for k placements | Count subarrays with median at least k, sum of subarray minima, k-th smallest pair distance, maximum sum of k disjoint segments, count increasing subsequences of length k modulo a fixed prime, minimum cost to merge adjacent piles |

For example, an easy task could ask for the number of readings above k, while a medium task asks for the number of contiguous ranges summing to k. A hard task could require the shortest contiguous range with sum at least k when readings can be negative. These share a parser while exercising three distinct algorithms. Include zeros, repeated values and negative prefixes so shortcuts fail predictably.

Use per-task constraints and remove unused parameters when introducing new input formats. Tier labels are hypotheses. Recalibrate from first-attempt acceptance, median solve time and abandonment after enough sessions. For the next expansion, add grids and graphs via explicit input formats, rendering and checker rules. The [current judge](src/main/java/dev/codefight/Judge.java) expects integer output lines. Check total serialized input size against the [runner](runner/guard.py), particularly for ten large cases.

### Choose a fair problem quickly

- Offer **Any**, **Easy**, **Medium** and **Hard** in the lobby. Use 10, 30 and 60 minutes respectively for Easy, Medium and Hard. Let private hosts override the automatic timer. Any can pair with a specific tier. Never silently widen a specific request. When a queue is slow, offer a switch to Any. For a private room show the host's tier and round time before entry.
- Extend [MatchQueue](src/main/java/dev/codefight/MatchQueue.java) and the queue, pair and read Lua scripts together. Keep one ticket per guest and the existing shared Redis hash tag. Compare the oldest viable queue heads, atomically reserve two compatible tickets and record the resolved tier on the proposal. Carry it through retries into the committed match. Preserve lease expiry, cancellation and duplicate-join behavior.
- At round start choose from approved revisions in the agreed tier. Prefer tasks unseen by every participant in this session. When that set is empty, avoid everyone's immediately previous task if possible, then choose the task whose most recent exposure across the group is oldest. Break ties with a deterministic match seed. Exclude stable task IDs, so a wording revision never resets history.
- Record exposure when the problem is first revealed, including abandoned rounds. Read recent history through guest seats, with an optional Redis cache bounded by session expiry. No fingerprinting. A new guest session starts fresh. Offer deliberate repeats in practice.
- Persist the chosen revision, tier and manifest digest once under the match lock. Show difficulty in [ArenaFrame](src/main/java/dev/codefight/ArenaFrame.java) and the arena header. Keep algorithm hints and topic tags out of competitive play until the result.

**Release checks** — Run compatible and incompatible queue races, retries and invite joins. Verify both players get the same problem and manifest. Cycle a fixed pair through each tier without repetition until exhaustion. Test disjoint histories and a one-item pool. Replace the two-title assumptions in [LobbyIT](src/test/java/dev/codefight/LobbyIT.java) and [Playwright](web/tests/lobby.spec.ts) with deterministic fixtures.

## 6 · Private multiplayer races

### Room flow

Create room → choose difficulty and capacity → invite friends → ready check → lock roster → countdown → race → results → rematch.

- A room persists across rounds. A match is a single scored round with immutable participants and problem revision. Keep existing one-use duel invitations. Group links are expiring, revocable and usable until capacity. Rotate a leaked link. Show handles, seat numbers, readiness and host status.
- The host starts with at least two ready players. A late join waits for the next round. Give a disconnected host 30 seconds to reconnect before handing control to the longest-present active member. A host cannot change a live problem, remove a competitor for a win or alter the timer.
- Rank accepted solutions by the server's submission ordinal. The first accepted submission wins. Let others finish until the deadline or all players are done. If a slower worker is judging an earlier attempt, show provisional standings. At timeout, drain already admitted work under the existing judge timeout. Mark unsolved players as unfinished. Pass counts show progress and never decide the winner.
- Keep the existing duel behavior. In group races, leaving withdraws that seat. Do not award a win by calculating the other seat. A temporary disconnect leaves the clock running. If nobody solves, report no winner.

### Backend changes

Extend the Spring application with PostgreSQL room, membership and invite records. Store membership separately from round seats. Keep room activity (race or practice) separate from how participants entered (random or private). Enforce capacity under a room row lock and retain the unique active-match constraint. Guard against simultaneous queue and room admission. Upgrade the current two-seat constraint in a new Flyway migration and validate per-mode limits transactionally.

[The lobby](src/main/java/dev/codefight/Lobby.java) returns either a duel opponent or a persistent race room ID. [Rounds](src/main/java/dev/codefight/Rounds.java) starts after two ready players and ends a duel on the first settled acceptance. Split duel and race rules before expanding the roster. Add a participant list and standings view without breaking existing duel clients. Reuse the private judge pipeline and revisioned public frames. Give each player one pending job and bound each room's share of worker capacity.

**Release checks** — Race nine simultaneous joins for eight seats. Exercise duplicate invites, a host disconnect, a late join, withdrawal, a rematch and reconnect after lost Pub/Sub updates. Submit in one order and finish in reverse. Verify placement, deadline handling and zero private payloads in other players' frames. Load-test concurrent eight-player bursts with the real judge before increasing capacity.

## 7 · Collaborative practice and room chat

### Solve together

Start with one shared Monaco document and one active editor. Everyone sees edits and can request control, suggest changes in chat and see shared run results. The host can pass control and recover it after a disconnect. Make the active editor and current language visible. Switching languages keeps a separate shared draft per language. Begin with untimed practice, sample runs, team submissions and a next-question vote. Keep the paste block by default. Competitive replays, badges and rankings stay off in practice.

- Give editing control a short renewable lease and a monotonically increasing generation. Validate membership, generation and base document revision on every edit. Reject stale writers, send a snapshot on gaps and resynchronize before accepting more edits. Submit an acknowledged document revision and attach results to that revision, even if the draft changes while judging.
- Store the current shared document and recent edits privately with a two-hour maximum lifetime. Clear them when the room closes. Use a dedicated practice channel. Broadcast only to authorized practice members. Require explicit confirmation that teammates can see drafts, source and diagnostics. Never send these through competitive progress frames.
- If teams need simultaneous typing later, prototype [Yjs with y-monaco](https://github.com/yjs/y-monaco) for concurrent edits and visible cursors. Validate convergence and access revocation before enabling it.

### Chat behavior and safety

Show chat beside the editor on desktop and in a drawer with an unread count on mobile. Use a room-scoped WebSocket channel for text, presence and system events. In practice, chat is always available. In races, allow chat before the countdown and after final settlement. Enforce this on the server. Disable chat in public random duels initially.

- The server derives room membership, sender and display identity from the authenticated guest. Recheck authorization on every write and revoke subscriptions on removal or session expiry. Disambiguate duplicate handles by seat.
- Start with plain text, 500 characters per message, five messages per ten seconds per guest and a room-level cap. Escape content, disable uploads and previews, and provide mute, host moderation and rate-limited reporting. Bound queues for slow clients.
- Give messages server sequence IDs and deduplicate client retries. Keep the last 100 messages in a capped Redis stream with a two-hour maximum age. Trim by age and count, expire idle keys, and clear room data when the room closes. Use Pub/Sub for live delivery and the stream for reconnect catch-up. Keep chat out of replay logs and competitive frames.

**Release checks** — Run three browsers with a shared document. Transfer control during a network interruption, reject stale edits, reconnect to matching text and verify the judged revision. Test outsider reads, removed members, message flooding, HTML input, duplicate sends, session expiry and cleanup. Confirm that a race-to-practice transition never imports anyone's private source.

## 8 · Workspace redesign

The lobby, duels, races and practice rooms share a dark theme and consistent controls. On desktop, players can resize the problem and editor panes without losing the active Monaco draft. On phones the panels stack so the test console and submission controls remain accessible. The layout preference stays in the browser.

## Rollout and measurement

Ship each milestone behind a separate switch. Preserve the original duel path throughout. For each release, update setup instructions, run backend and browser suites, review changes and publish a new annotated milestone tag only after verification.

| Milestone | Measure before expanding |
| --- | --- |
| 5 | Repeat rate within each tier, compatible queue wait p50/p95, solve rate and time by revision |
| 6 | Join-to-ready latency, oldest judge job, verdict p95 by language, incorrect placements, disconnect recovery |
| 7 | Edit propagation p95, resync count, conflicting writers, duplicate messages, unauthorized deliveries and expired data |

Milestone 7 uses the existing roster and catalog. See [practice instructions](README.md#practice-together) and [team execution](runner/README.md#team-execution) for the shipped behavior. Concurrent typing remains a future experiment.
