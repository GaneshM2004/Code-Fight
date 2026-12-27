# Code Fight

Code Fight is a real-time coding arena built with Java 21, Spring Boot, PostgreSQL, Redis and Next.js. Pick a temporary handle and a difficulty to play a 1v1 duel, invite up to eight players to a race or solve a problem together in a private practice room. Competitive rounds start with a three-second countdown once the editors load.

**Local development only.** Use **Submit code** to compile and run C17, C++20, OpenJDK 21, CPython 3 or PyPy3 against the shared hidden batch. The first accepted submission by server order wins. Competitive compiler diagnostics are private to the author. Practice teammates share code and diagnostics. See [judge operations](runner/README.md) for isolation, budgets, queue recovery and deployment limits.

## Milestones

| Source snapshot | What you can try |
| --- | --- |
| [1 · Matchmaking](https://github.com/GaneshM2004/Code-Fight/tree/milestone-1) | Pair two guests through the Redis queue or redeem a private link. |
| [2 · Live arena](https://github.com/GaneshM2004/Code-Fight/tree/milestone-2) | Open Monaco in both windows, simulate a verdict and watch progress over WebSockets. |
| [3 · Docker judge](https://github.com/GaneshM2004/Code-Fight/tree/milestone-3) | Submit code to an isolated worker and compare results against ten generated cases. |
| [4 · Private replay](https://github.com/GaneshM2004/Code-Fight/tree/milestone-4) | Scrub through your own edits and see whether an accepted solution earned Clean Solve. |
| [5 · Problem catalog](https://github.com/GaneshM2004/Code-Fight/tree/milestone-5) | Choose from three tiers, play 30 problems, and set the length of private duels. |
| [5.1 · Duel refinements](https://github.com/GaneshM2004/Code-Fight/tree/milestone-5.1) | Play timed rounds by difficulty, read worked examples, and use starters tailored to each problem. |
| [5.2 · Individual examples](https://github.com/GaneshM2004/Code-Fight/tree/milestone-5.2) | See the input, one expected output and the explanation together for each example. |
| [6 · Private group races](https://github.com/GaneshM2004/Code-Fight/tree/milestone-6) | Invite 2–8 players, compare live standings and play a rematch in the same group. |
| [6.1 · Run code](https://github.com/GaneshM2004/Code-Fight/tree/milestone-6.1) | Test both public examples or try custom input privately before submitting. |
| [6.1.1 · Run code startup check](https://github.com/GaneshM2004/Code-Fight/tree/milestone-6.1.1) | Detect an outdated local API and explain how to restore test runs. |
| [7 · Shared practice and chat](https://github.com/GaneshM2004/Code-Fight/tree/milestone-7) | Take turns coding in Monaco, chat, run examples, submit as a team and vote on the next question. |
| [8 · Workspace redesign](https://github.com/GaneshM2004/Code-Fight/tree/milestone-8) | Resize the problem and editor panes, run tests alongside your code and use group chat beside the roster on wider screens. |
| [8.1 · Practice reconnects](https://github.com/GaneshM2004/Code-Fight/tree/milestone-8.1) | Keep typing through long practice sessions and recover the editor and chat after a brief connection loss. |
| [8.2 · Steady practice controls](https://github.com/GaneshM2004/Code-Fight/tree/milestone-8.2) | Run or submit immediately after typing. The action waits for the shared draft to save. |

The first two snapshots were reconstructed when the project moved to GitHub and checked against the archived backend builds. Each tag includes its own setup instructions. Use a fresh development database when trying an older version. The [architecture draft](BLUEPRINT.md) also covers planned work.

## Coding workspace

Drag the divider between the problem and Monaco to give either pane more room. With the divider focused, use the left and right arrow keys to adjust the width by two percentage points. Double-click the divider or press Enter to restore the default 37% problem width. Your browser remembers the split locally. On screens up to 720 pixels wide, the problem and editor stack vertically.

Open **Public tests** to compare your output with both examples or **Custom input** to try your own case. **Run code** runs the selected tests. **Submit code** still checks the ten hidden tests.

Milestone 8 uses the Milestone 7 API and database unchanged. The local launcher installs the new Inter font dependency if needed. For a manual upgrade, run `npm.cmd ci` in `web` before starting the frontend.

## Difficulty and round length

| Difficulty | Automatic clock |
| --- | --- |
| Easy | 10 minutes |
| Medium | 30 minutes |
| Hard | 60 minutes |
| Any | Uses the chosen problem's difficulty when the roster is ready |

- **Find opponent** uses the automatic clock. Any accepts all tiers. Easy, Medium and Hard each match their own tier or Any. **Switch to Any** cancels a waiting ticket and joins the broader queue. A seat already reserved takes precedence.
- **Create private room** defaults to **Auto**. Hosts may choose a fixed time of 10, 20, 30 or 60 minutes. Changing the tier restores Auto. The guest sees both settings before joining. The invite expires after ten minutes regardless of round length. The host must keep the tab open.
- **Pause radar** stops the visual sweep without leaving the queue. The browser remembers your choice. Reduced motion slows the sweep and disables the pulsing dots.
- The [catalog](src/main/resources/db/migration/V6__duel_refinements.sql) has ten tasks per tier. Each has two examples with explanations. The starter reads an array or lowercase string and only reads a parameter when the problem uses one. At reveal, the server prefers tasks neither guest has seen this session. If all eligible tasks have been played, it avoids both previous tasks where possible, then picks the least recently seen. A revealed task counts even if a player leaves. Guests starting new sessions get fresh histories.
- Both players see the same statement and difficulty. Their submissions run against the same ten [generated cases](src/main/java/dev/codefight/ProblemBank.java). Samples and generators are versioned locally. The [roadmap](ROADMAP.md) covers content sourcing, private races and group practice.

The existing POST endpoints accept optional JSON. Send `{"difficulty":"MEDIUM"}` to `/api/queue`, or `{"difficulty":"HARD","minutes":30}` to `/api/invites`. Omitted settings default to `ANY` and an automatic clock. POST the invite token in the body of `/api/invites/preview` to check settings without consuming it. Keep the token out of query strings and logs.

## Run code before submitting

During a live duel or group race, use **Run code** to try both examples in the Docker sandbox. **Public tests (2)** shows each input, expected answer, actual output and pass or fail result. Each starter calls `solve` once per case. If the program prints extra lines, the panel shows its full output up to the display limit so you can find stray debug prints.

Choose **Custom input** to try one case. Enter an array such as `[4, -2, 7, 1]` or a lowercase word such as `banana`, plus an integer `k` if shown. Code Fight supplies the case count and length. Follow the problem constraints. Custom runs display your program's output without assigning a verdict for correctness.

Only you can see your test results. The clock keeps running. **Submit code** is the only action that checks the ten hidden tests and changes standings. A test run never awards a Clean Solve badge.

## Private group races

1. Choose **Group race**, enter a handle, select the difficulty and choose a limit of 2 to 8 players. **Create race** makes you the host. A race uses the difficulty clock, including when Any picks the problem.
2. Open the race link in separate browser profiles. The default localhost link works on the same computer. Everyone needs a separate cookie. The local profile allows 12 guest entries per IP per 30 seconds. The default profile allows five. The link accepts new members for 15 minutes or until the group fills. Replacing or revoking a link invalidates it immediately. A new host can create a fresh link.
3. Choose **Ready up**. The host can start with at least two ready members, including the host. Everyone else waits for the next round. Changing difficulty between rounds resets readiness. The server locks the roster before revealing the task. Editors have 30 seconds to connect.
4. Watch the standings as submissions finish. An earlier pending submission can change a provisional place. The lowest accepted submission number wins, regardless of worker completion time. Solvers retain their places while other players keep coding. The race ends when all players have solved or withdrawn, or when time expires and the remaining verdicts arrive. Passing some tests earns no place.
5. Refresh an active race to reconnect without resetting the timer. **Withdraw** cancels your outstanding attempt and gives up your place. **Back to race room** returns to the group after the result. Ready up again and use **Start rematch** to play another problem in the same room.

The [room service](src/main/java/dev/codefight/RaceRooms.java) serializes roster changes on a PostgreSQL room row. Active members keep their room alive. After 30 seconds without a heartbeat, another active member can take over as host in join order. A handoff revokes the old link. Offline members without active seats are cleaned up after two minutes. Empty rooms close. Set `ARENA_RACES_ENABLED=false` to pause new race admissions while existing rooms finish. The default is enabled.

**Upgrading from a version before Milestone 7** requires restarting the API, judge and UI together. Finish active rounds and stop older matchmaking workers before the upgrade. On Windows use `stop.bat` followed by `start.bat`. Flyway applies pending migrations automatically, including [V7 for races](src/main/resources/db/migration/V7__private_races.sql), [V8 for private runs](src/main/resources/db/migration/V8__private_code_runs.sql) and [V9 for practice](src/main/resources/db/migration/V9__group_practice.sql). Previous revisions, existing deadlines and private timers are retained. Guest sessions last two hours. If fewer than 75 minutes remain, entering a queue, queue heartbeats or joining or creating a private room renews the cookie and session for two hours.

## Practice together

1. Choose **Practice**, pick a difficulty and set a limit of 2 to 6 players. Choose **Create practice** and send the 15-minute link to your teammates. For local testing, open the link in separate browser profiles. The host can replace or revoke the link from **Invite**.
2. Everyone chooses **I agree to share**. Once everyone confirms and at least two players are online, the host chooses **Start practice**. A late arrival must also confirm sharing to see the draft. Practice has no competitive timer, ranking, replay or Clean Solve badge.
3. The host edits first. Teammates see the code live and can **Request control**. The editor or host can **Give control**. The host can reclaim control immediately. A 15-second editing lease renews every five seconds. If it expires, another member can take over. Each language keeps its own draft.
4. **Run examples** shows the team's output for the two examples. **Submit as team** checks the ten hidden cases. Results show the exact saved revision and language, even if you keep typing. Only public runs return program output. The current editor can run code. All confirmed teammates see the results.
5. **Next question** starts a fresh problem when a majority of online, confirmed teammates vote for it, with at least two online. Switching questions clears all drafts for the previous problem. The deciding voter edits first. **End practice** clears the drafts and returns everyone to the group for a new sharing check.

The header shows **Connected** during routine autosaves. Hover over it to check the last saved revision. **Saving…** appears in the header if a save takes longer than 1.5 seconds. You can click **Run examples**, **Submit as team**, or **Give control** immediately after typing. The action waits for the server to confirm the current draft. If the save fails, check the editor before trying again.

During **Reconnecting**, the editor stays read-only. Keep the tab open while the browser reconnects and fetches the current draft and chat. A queued edit can resume if you still control the same draft. Before reloading or leaving, check that the connection tooltip shows **Synced**. Unsaved edits can be lost if a save fails, control changes or you close the tab.

A race host can **Switch to practice** between rounds if all members occupy seats 1 to 6. This retires the race link and keeps the group. Create a fresh link for new teammates. Every language starts from the catalog starter. Competitive drafts, diagnostics and replays stay private.

### Room chat and data lifetime

Chat is available during practice and in a race lobby before and after competition. The server pauses race chat from roster lock through final settlement. Duels have no chat. On narrow screens the practice **Chat** button opens a drawer with an unread count. The server assigns handles and seat numbers. Text is limited to 500 characters, five messages per guest and 20 messages per room per ten seconds. Report a message to flag it to the host. Under **Members & moderation**, mute a member locally, or as host silence a sender or remove a member. Removal revokes the invite link. Hosts can also delete messages.

Redis keeps up to 100 recent messages for up to two hours. New arrivals can see the retained history. Practice stores up to five encrypted revisions per language in PostgreSQL. A question expires after two hours even if members stay online. The room worker clears expired work and closes rooms after inactive memberships expire. Closing the room clears shared work and chat. Avoid including secrets in code or messages.

Practice and chat are enabled by default. Set `ARENA_PRACTICE_ENABLED=false` to pause collaboration. Group admission also requires `ARENA_RACES_ENABLED`. Configure these settings consistently on all API instances.

## Run locally

Use JDK 21, Maven 3.9+, Docker with Compose and Linux x86-64 containers using cgroup v2, and Node.js 24 with npm.

### Windows shortcuts

Double-click [start.bat](start.bat) in the project root. It selects JDK 21 for Code Fight, starts Docker Desktop if needed, checks the runner images, starts PostgreSQL, Redis, the API and judge, then opens [localhost:3000](http://localhost:3000) when the web app is ready. A second launch checks that the running API supports **Run code** and the group API before reopening the lobby. If the server is outdated, finish any live games, run `stop.bat`, then `start.bat`. Use an InPrivate or Incognito window for the other player.

Double-click [stop.bat](stop.bat) to stop this launcher's services. It leaves Docker Desktop, existing database volumes and any Compose services that were already running in place. For manually launched servers, use Ctrl+C in their own terminals.

The launcher looks for JDK 21 in `JAVA_HOME` and `%ProgramFiles%\Java`. It rebuilds a missing or outdated application JAR and installs missing web dependencies on first use. Run `npm.cmd ci` in `web` after changing the lockfile, and rerun `.\runner\build.ps1` after changing the runner. Logs are in `.local\launcher.log`, `.local\api.log`, `.local\judge.log` and `.local\web.log`. Set `CODE_FIGHT_NONINTERACTIVE=1` to skip browser launch and error pauses.

### Manual startup

In PowerShell, set JAVA_HOME to your JDK 21 directory if Maven defaults to a different JDK.

From the project root, build the runner images once and again after changing the runner. Start the databases and API.

```powershell
.\runner\build.ps1
docker compose up -d --wait
mvn.cmd package -DskipTests
java -jar target/code-fight-0.6.0-SNAPSHOT.jar --spring.profiles.active=local
```

In a second terminal at the project root, start the execution worker after the API is running. Wait for the sandbox preflight message. The local API generates a shared credential in the ignored .local directory.

```powershell
java -jar target/code-fight-0.6.0-SNAPSHOT.jar judge
```

In a third terminal, start the lobby.

```powershell
Set-Location web
npm.cmd ci
npm.cmd run dev
```

Open [localhost:3000](http://localhost:3000) in a regular window and a separate private window. Tabs in one browser profile share the same guest cookie. Try **Find opponent** in both, or open a host's private link in the other window. The lobby uses the exact origin above for write requests. The [API health endpoint](http://127.0.0.1:8080/actuator/health) checks the backing services.

The web build bundles Monaco and its worker under `web/public/monaco`. The editor works without a CDN. Each language keeps its own draft in the current tab's session storage up to 65,536 UTF-16 units. Reload the tab during a duel to rejoin. Closing the tab loses local drafts. Leaving before the start cancels the match. Leaving a live match forfeits it. Disconnecting alone lets the clock continue.

Stop the worker and both servers with Ctrl+C. Run `docker compose stop` to stop the backing services and keep the local volumes. PostgreSQL and Redis bind to loopback ports 55432 and 56379.

## Private replay and Clean Solve

1. Check **Save my private replay** in the lobby before joining. Recording defaults to off. The choice stays in that tab until you change it or close the tab.
2. Play a round. Try changing languages, undoing an edit or refreshing. After the result, open **My replay**. Drag the slider, play through edits or jump to the accepted attempt. Playback skips long idle periods.
3. Return to the lobby and open **My replays** to revisit the last 20 recorded matches during the same guest session. The opponent sees only the regular progress frame.

The solution editor blocks paste and drop operations from the first attempt and shows a warning, even when replay is off. Blocked text stays out of the draft and replay. This is a browser restriction. Modified clients can still submit code directly.

The [recorder](web/app/recorder.ts) captures Monaco operations with UTF-16 ranges, inserted text, relative times, language switches, composition events, undo/redo, visibility transitions and five-second pulses. It never reads the clipboard directly or logs system keys. The median gap uses positive intervals between ordinary edits and composition updates. A replay can contain deleted code. Avoid typing secrets in the editor.

Each second, after 32 operations or at submission, the browser sends a private batch. It retains unacknowledged operations in session storage for reloads. A submit marker travels independently of the judge request so recording cannot hold up admission. The server serializes writes per seat, acknowledges exact retries, rejects gaps, validates edit bounds and allows 15 seconds to finish uploading after the round. Caps per seat are 12,000 events, 3,800 chunks and 1 MiB of serialized event data. The guest limits are 60 uploads and 12 reads per 30 seconds.

[ReplayStore](src/main/java/dev/codefight/ReplayStore.java) compresses each chunk with GZIP before AES-GCM encryption. Playback rebuilds checkpoints in the browser every 15 seconds of recorded activity or 100 operations. Only the guest who played that seat can retrieve a replay after the match. The guest cookie expires two hours after creation. Every minute a bounded sweep deletes expired guests' chunks and chunks older than two hours, and clears compiler diagnostics older than two hours. A backlog can delay physical deletion. Browser drafts stay local until the tab closes.

**Clean Solve v1** requires an accepted submission, a matching language and source digest reconstructed from the [shared starters](web/app/starters.json), an initial visibility signal and continuous event coverage through submission. The first event must arrive on the replay timeline within three seconds of the start. Gaps over ten seconds, unexplained model replacements, ordinary insertions over 80 UTF-16 units, missing data or a submit marker more than three seconds from admission make the solve unverified. Both the marker timestamp and the server receipt of its batch are checked. A recorded paste over 80 UTF-16 units or more than ten consecutive seconds hidden falls outside the policy. Later edits have no bearing on the badge. Client events can be forged and the policy never changes a winner or imposes a penalty.

Upgrading from Milestone 3 requires the API and frontend from the same checkout. Flyway applies [V4](src/main/resources/db/migration/V4__private_replays.sql) at startup. Keep the existing database volumes and runner images.

## Verify

```powershell
$env:CHECK_SANDBOX = "1"
mvn.cmd verify
```

CHECK_SANDBOX enables the real toolchain fixtures and needs the five local images. The Maven integration suite launches its own disposable PostgreSQL 17 and Redis 7.4 containers. It requires Docker and never targets the Compose data. The concurrency case releases 1,000 distinct service calls plus 50 duplicate calls through a common gate, then drains proposals and checks all 500 matches. The test allows 30 seconds to obtain a JDBC connection on slower Docker hosts. This checks correctness under contention, not an HTTP latency target.

For the UI, run the following in `web` after installing dependencies. Run the browser tests with the API, judge worker and lobby up. For a production preview stop the dev server before building, then run `npm.cmd run start` in another terminal.

```powershell
npm.cmd run typecheck
npm.cmd run build
$env:CHROME_CHANNEL = "chrome"
npm.cmd run test:e2e
```

With no installed Chrome, use `npx.cmd playwright install chromium` and leave CHROME_CHANNEL unset. The tests run two browser profiles through random and private duel flows, forfeit, draft restoration, public progress, a deliberately dropped verdict and recovery on the next sync. They also verify Clean Solve, private replay access, scrubbing, recovery after reload and opt-out. The Java suite compares all 30 reference solvers against independent small-input checks on 1,000 random cases each. It verifies every published sample, tier exhaustion, mixed histories, single-task fallback, timing, replay policy, purge and queue recovery. With CHECK_SANDBOX enabled, all five real language starters run a correct window-sum solution on the same generated batch and verify input handling for arrays and strings with and without a parameter.

The multiplayer tests check nine simultaneous join attempts for seven remaining seats, duplicate joins, queue exclusion, link revocation, host handoff, late arrivals, withdrawal, reverse verdict order, rematches and deadline settlement. The Chrome race test uses three browser profiles, a mobile viewport, a real solve and a reload.

With CHECK_SANDBOX enabled, the eight-player test admits eight concurrent Python submissions for one problem. It runs pairs of jobs through the Docker pool and checks places against PostgreSQL submission ordinals. Two local runs took 4.48 and 4.66 seconds for all eight results. Each measurement covers service admission, Redis delivery, execution and settlement. It excludes HTTP, browser rendering and the standalone worker polling loop.

## Local operations and measurements

Run the [read-only SQL dashboard](ops/overview.sql) against local Compose to inspect queue age, leases, per-language p95 verdict time, settlement order, resource use and replay storage.

```powershell
Get-Content ops/overview.sql | docker compose exec -T postgres psql -U codefight -v ON_ERROR_STOP=1
```

The Milestone 4 integration test releases one simultaneous submission per room, deletes the Redis job stream in a disposable instance, makes the PostgreSQL outbox immediately due and drains it with synthetic correct responses. This tests queue recovery and settlement. It bypasses the normal 46-second retry delay and excludes compilation, Docker execution and browser traffic.

| Concurrent jobs | Oldest pending after recovery | p95 admission to verdict | Total to drain |
| ---: | ---: | ---: | ---: |
| 5 | 119 ms | 335 ms | 392 ms |
| 25 | 269 ms | 973 ms | 1,142 ms |

These figures come from one local run on Docker Desktop. Both waves drained completely. A separate test verifies that an earlier accepted submission beats a faster later one.

In a separate four-match Chrome run against the real worker, two games had judged submissions. Those two games averaged 71.49 ms of reported judge CPU per game and 10.82 MiB of peak memory. The other games ended by leaving. The dashboard reported zero ordering errors. Six replay chunks used 2,348 encrypted bytes for 5,484 bytes of event JSON. This small sample excludes idle pool and infrastructure costs. A monetary cost per match needs host prices, throughput and utilization measurements.

## API

All paths below are under `/api`. Writes require an exact allowed Origin, the header `X-Code-Fight: 1` and JSON bodies. Send `{}` for actions with no parameters. The browser sends the HttpOnly session cookie automatically. Never put the session cookie or an invite token in a query string.

| Method | Route | Contract |
|---|---|---|
| POST | `/guests` | Send `{"handle":"byte_ninja"}`. Sets a 2-hour session or keeps the existing valid guest. |
| GET | `/lobby` | Own state and current ticket, host invite ID or paired room. |
| GET | `/groups` | Whether shared practice and chat are enabled. |
| POST | `/races/{id}/practice`, `/consent`, `/begin` or `/finish` | Convert a race, confirm sharing, start a shared question or end practice. Send the group round and difficulty. |
| WS | `/group-ws/{id}` | Receive member-specific snapshots including permitted chat and shared drafts. Send SYNC to recover after missed updates. |
| POST | `/groups/{id}/{action}` | Use chat, report, remove, silence or kick for chat. For practice send the session ID, generation and revision with edit, renew, claim, ask, give, language, run, submit or vote. |
| GET | `/races` | Whether new races and admissions are enabled. |
| POST | `/races` | Send `{"capacity":4,"difficulty":"EASY"}`. Add `"practice":true` for a practice group. Returns the group ID and invite fragment. |
| POST | `/races/preview` or `/races/join` | Send `{"token":"..."}` to inspect the race settings or join the group. |
| POST | `/races/{id}/sync` | Refresh presence and return the current roster, round number, own active seat and previous results between rounds. |
| POST | `/races/{id}/ready`, `/unready` or `/start` | Send the current round and difficulty, for example `{"round":0,"difficulty":"EASY"}`. Only the host can start. |
| POST | `/races/{id}/difficulty` | Host sends the current round and the new difficulty between rounds. |
| POST | `/races/{id}/rotate`, `/revoke` or `/leave` | Host can replace or revoke the current link. Members can leave between rounds, after solving or after withdrawing. |
| POST | `/queue` | Enqueue or recover the current queue ticket. |
| POST | `/queue/{ticket}/heartbeat` or `/queue/{ticket}/cancel` | Renew the 15-second lease or cancel only that ticket. |
| POST | `/invites` | Create a 10-minute private invite. Returns its ID and URL fragment once. |
| POST | `/invites/{id}/heartbeat` or `/invites/{id}/cancel` | Renew host readiness for 15 seconds or close the invite. |
| POST | `/invites/redeem` | Send `{"token":"..."}` after extracting the fragment in the browser. |
| POST | `/matches/{id}/leave` | Cancel a duel before the start, forfeit a live duel or withdraw a race seat. |
| GET (upgrade) | `/ws/{id}` | Authenticated WebSocket. Send plain text READY after editor initialization and SYNC to refresh. |
| POST | `/matches/{id}/runs` | Send language and source for the two public examples. Add `"custom":{"values":"4 -2 7 1","k":2}` for one case. Omit k for one-argument problems. Returns a private run ID. |
| GET | `/matches/{id}/runs/{run}` | Poll for status, output and truncation flag. Only the author can read the result within 60 seconds of admission. |
| POST | `/matches/{id}/submissions` | Send a UUID requestId, language (c, cpp20, java21, python3, pypy3) and UTF-8 source up to 64 KiB. |
| GET | `/matches/{id}/submissions/{ordinal}` | Author-only compiler feedback, total CPU microseconds and peak phase memory in bytes. |
| POST | `/matches/{id}/replay` | Send a 1-based first sequence and up to 32 events. Returns the last contiguous sequence in `through`. The submission accepts an optional `replaySeq`. |
| GET | `/matches/{id}/replay` | Own post-match events, policy version, badge and accepted sequence when available. |
| GET | `/replays` | Recent recorded matches for the current guest. |

Lobby states are IDLE, QUEUED, PAIRING, HOSTING, PAIRED and RACING. RACING returns a persistent raceId. Poll the group and use the match socket for the active round. Heartbeat every five seconds while waiting. After PAIRED, lobby polling stops and a room socket takes over. The server derives the guest and seat from the cookie and match membership.

## Round lifecycle

- In duels, PREPARING waits up to two minutes for the first editor. The other has ten seconds after the first READY. Duplicate READY messages are safe.
- READY shares a database start timestamp and deadline. LIVE accepts one outstanding submission per player. Retries with the same request ID, language and source return the same ordinal.
- Races stop admission at the deadline. Duels also stop at the first accepted result. SETTLING drains any earlier pending verdicts. The smallest accepted server ordinal wins. FINISHED or VOID releases all remaining seats in the same transaction. The outbox dispatches at most the first two outstanding jobs from each match to the worker pool.
- [ProblemBank](src/main/java/dev/codefight/ProblemBank.java) deterministically generates ten cases from a server key, match ID and immutable problem revision. The database holds the manifest digest. The API compares each output record with the reference answer. The batch must exit successfully with exactly ten signed integer lines for acceptance. The cases, seed and oracle never enter the public [frame](src/main/java/dev/codefight/ArenaFrame.java).
- [Rounds](src/main/java/dev/codefight/Rounds.java) locks the match for transitions. Replicas claim due timers using PostgreSQL row locks with SKIP LOCKED. After commit, [RoomTransport](src/main/java/dev/codefight/RoomTransport.java) advances the cached revision and publishes the public snapshot atomically through Redis. The browser discards older frames. Initial connection and four-second SYNC read PostgreSQL to cover missed Pub/Sub updates.

## Ownership and recovery

- [Sessions](src/main/java/dev/codefight/Sessions.java) uses Spring Data JPA. Guest and invite credentials are 256-bit random values. Only SHA-256 digests are stored server-side. The host browser retains the share link in session storage for reloads.
- [MatchQueue](src/main/java/dev/codefight/MatchQueue.java) runs [bounded Redis scripts](src/main/resources/redis). A FIFO sorted set and a separate expiry index track waiting guests. All matchmaking keys share the same cluster hash tag. The limiter uses Redis time and integer token credits.
- [Lobby](src/main/java/dev/codefight/Lobby.java) uses SQL inside Spring transactions for ordered guest row locks, invite redemption and seat writes. A [partial unique index](src/main/resources/db/migration/V1__lobby.sql) is the final guard against duplicate active seats.
- [PairWorker](src/main/java/dev/codefight/PairWorker.java) consumes proposals from one stream group. A crash before acknowledgement leaves pending work for XAUTOCLAIM after 10 seconds. The proposal UUID is the database match ID. Reprocessing observes the original decision, including VOID. Redis clears the matching reservation and acknowledges the entry atomically after commit. PostgreSQL owns active seats from that point. There is no separate release outbox in this milestone.
- Session lookups and private room readiness use PostgreSQL. Active matches survive a Redis reset. Lost waiting tickets require rejoining. Expired unused guests are removed and historic handles anonymized after a one-day grace period.

## Deployment boundaries

The local profile uses a loopback-only API, local credentials and an HTTP-compatible cookie. For deployment omit the local profile and supply DB_URL, DB_USER, DB_PASSWORD, REDIS_HOST, REDIS_PORT and ARENA_ORIGIN (the exact HTTPS origin without a trailing slash). Set ARENA_CASE_KEY to a high-entropy secret of at least 32 characters, identical on all replicas. Avoid rotation during live rounds. Enable WebSocket upgrades for both /api/ws/ and /api/group-ws/. Configure Redis credentials and TLS using Spring Data Redis properties. Use dedicated persistent Redis with no eviction. Restrict access to backing services.

Route the application and `/api` through the same HTTPS origin. The Next.js rewrite assumes a co-located API on loopback. Configure an edge proxy for separate hosts. Enforce IP admission and request size limits at the edge. Allow up to 400,000 bytes of JSON on submission and replay routes and 2 KiB for other lobby writes. The API uses the direct peer address by default. A shared proxy must sanitize forwarding headers and configure trusted proxy handling before enabling public traffic, otherwise clients behind it share one IP quota. The default entry budget is 5 sessions per IP per 30 seconds. The loopback development profile allows 12 to fit a full local race and retries. Admissions are limited separately to 5 per guest per 30 seconds.

Use independent high-entropy ARENA_SOURCE_KEY and ARENA_WORKER_TOKEN secrets outside the local profile. Keep /internal/judge/ private. Public rollout requires a dedicated hardened execution environment, isolation validation and load tests.
