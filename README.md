# Code Fight

Enter a temporary handle, then join a random opponent or invite a friend with a single-use private link. Each player needs a separate browser profile.

## Milestone 2 · Live duels

When both Monaco editors are ready, a shared countdown starts a ten-minute round. Pick a simulated verdict and click **Simulate** to see your progress in the other window. Try a wrong answer and then an accepted solution. The first accepted submission by server order wins.

The mock judge exercises the round lifecycle without compiling code. Drafts stay in this tab. See the [architecture draft](BLUEPRINT.md) for the planned judge.

## Run locally

Use JDK 21, Maven 3.9+, Docker with Compose and Node.js 24 with npm. Start with a separate local database for this snapshot. Later milestones add database migrations.

From the project root in PowerShell, start the databases and API.

```powershell
docker compose up -d --wait
mvn.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

In a second terminal, start the lobby.

```powershell
Set-Location web
npm.cmd ci
npm.cmd run dev
```

Open [localhost:3000](http://localhost:3000) in a regular window and a separate private window. Tabs in one browser profile share the same guest cookie. Try **Find opponent** in both, or open a host's private link in the other window. The lobby uses the exact origin above for write requests. The [API health endpoint](http://127.0.0.1:8080/actuator/health) checks the backing services.

The web build bundles Monaco and its worker under `web/public/monaco`. The editor works without a CDN. Each language keeps its own draft in the current tab's session storage up to 65,536 UTF-16 units. Reload the tab during a duel to rejoin. Closing the tab loses local drafts. Leaving before the start cancels the match. Leaving a live match forfeits it. Disconnecting alone lets the clock continue.

Stop the servers with Ctrl+C. Run `docker compose stop` to keep the local volumes.

## Verify

Run `mvn.cmd verify` at the project root with Docker running. The integration tests use disposable PostgreSQL and Redis containers.

With the API and lobby running, use the following commands in `web` to run the browser tests with installed Chrome.

```powershell
npm.cmd run typecheck
$env:CHROME_CHANNEL = "chrome"
npm.cmd run test:e2e
```

## API

All paths below are under `/api`. Writes require an exact allowed Origin, the header `X-Code-Fight: 1` and JSON bodies. Send `{}` for actions with no parameters. The browser sends the HttpOnly session cookie automatically. Never put the session cookie or an invite token in a query string.

| Method | Route | Contract |
|---|---|---|
| POST | `/guests` | Send `{"handle":"byte_ninja"}`. Sets a 2-hour session or keeps the existing valid guest. |
| GET | `/lobby` | Own state and current ticket, host invite ID or paired room. |
| POST | `/queue` | Enqueue or recover the current queue ticket. |
| POST | `/queue/{ticket}/heartbeat` or `/queue/{ticket}/cancel` | Renew the 15-second lease or cancel only that ticket. |
| POST | `/invites` | Create a 10-minute private invite. Returns its ID and URL fragment once. |
| POST | `/invites/{id}/heartbeat` or `/invites/{id}/cancel` | Renew host readiness for 15 seconds or close the invite. |
| POST | `/invites/redeem` | Send `{"token":"..."}` after extracting the fragment in the browser. |
| POST | `/matches/{id}/leave` | Cancel before the start or forfeit while live. |
| GET (upgrade) | `/ws/{id}` | Authenticated WebSocket. Send plain text READY after editor initialization and SYNC to refresh. |
| POST | `/matches/{id}/submissions` | Send a UUID requestId, language (c, cpp20, java21, python3, pypy3) and scenario (WA, TLE, CE, AC). |

Lobby states are IDLE, QUEUED, PAIRING, HOSTING and PAIRED. Heartbeat every five seconds while waiting. After PAIRED, lobby polling stops and a room socket takes over. The server derives the guest and seat from the cookie and match membership.

## Ownership and recovery

- [Sessions](src/main/java/dev/codefight/Sessions.java) uses Spring Data JPA. Guest and invite credentials are 256-bit random values. Only SHA-256 digests are stored server-side. The host browser retains the share link in session storage for reloads.
- [MatchQueue](src/main/java/dev/codefight/MatchQueue.java) runs [bounded Redis scripts](src/main/resources/redis). A FIFO sorted set and a separate expiry index track waiting guests. All matchmaking keys share the same cluster hash tag. The limiter uses Redis time and integer token credits.
- [Lobby](src/main/java/dev/codefight/Lobby.java) uses SQL inside Spring transactions for ordered guest row locks, invite redemption and seat writes. A [partial unique index](src/main/resources/db/migration/V1__lobby.sql) is the final guard against duplicate active seats.
- [PairWorker](src/main/java/dev/codefight/PairWorker.java) consumes proposals from one stream group. A crash before acknowledgement leaves pending work for XAUTOCLAIM after 10 seconds. The proposal UUID is the database match ID. Reprocessing observes the original decision, including VOID. Redis clears the matching reservation and acknowledges the entry atomically after commit. PostgreSQL owns active seats from that point. There is no separate release outbox in this milestone.
- Session lookups and private room readiness use PostgreSQL. Active matches survive a Redis reset. Lost waiting tickets require rejoining. Expired unused guests are removed and historic handles anonymized after a one-day grace period.
