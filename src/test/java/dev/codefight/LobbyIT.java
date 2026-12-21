package dev.codefight;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers
@DirtiesContext
@SpringBootTest(properties = {"arena.origin=https://arena.test", "arena.worker=false",
        "arena.source-key=source-test-only-strong-key-12345678","arena.worker-token=worker-test-only-strong-key-12345678", "arena.case-key=integration-only-test-case-secret",
        "spring.datasource.hikari.connection-timeout=30000"})
@AutoConfigureMockMvc
class LobbyIT {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17-alpine");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void connect(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    @Autowired JdbcTemplate db;
    @Autowired MatchQueue queue;
    @Autowired Lobby lobby;
    @Autowired StringRedisTemplate redis;
    @Autowired MockMvc api;
    @Autowired RateLimiter limiter;
    @Autowired Rounds rounds;
    @Autowired JudgeQueue jobs;
    @Autowired ProblemBank bank;
    @Autowired RoomViews views;

    @BeforeEach
    void resetIsolatedContainers() {
        db.execute("TRUNCATE judge_outbox, submission, mock_submission, invite, seat, arena_match, guest");
        try (var connection = redis.getConnectionFactory().getConnection()) {
            connection.serverCommands().flushDb();
        }
    }

    private List<UUID> guests(int count) {
        return db.queryForList("""
                INSERT INTO guest(id,handle,token_digest,expires_at)
                SELECT gen_random_uuid(), 'user_'||n, sha256(int4send(n)), now()+interval '2 hours'
                FROM generate_series(1,?) n RETURNING id
                """, UUID.class, count);
    }

    private MockHttpServletRequestBuilder write(String path) {
        return post("/api" + path).header("Origin", "https://arena.test")
                .header("X-Code-Fight", "1").contentType("application/json");
    }

    @Test
    void browserContract() throws Exception {
        api.perform(get("/api/lobby")).andExpect(status().isUnauthorized());
        api.perform(post("/api/guests")).andExpect(status().isForbidden());
        api.perform(post("/api/guests").header("Origin", "https://evil.test")
                .header("X-Code-Fight", "1")).andExpect(status().isForbidden());
        api.perform(write("/guests").content("{\"handle\":\"<bad>\"}")).andExpect(status().isBadRequest());
        var result = api.perform(write("/guests").content("{\"handle\":\"coder_1\"}"))
                .andExpect(status().isNoContent()).andExpect(cookie().httpOnly(Sessions.COOKIE, true))
                .andExpect(cookie().secure(Sessions.COOKIE, true))
                .andExpect(cookie().sameSite(Sessions.COOKIE, "Strict")).andReturn();
        Cookie session = result.getResponse().getCookie(Sessions.COOKIE);
        api.perform(write("/queue").cookie(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("QUEUED")).andExpect(jsonPath("$.ticket").isString())
                .andExpect(jsonPath("$.tokenDigest").doesNotExist());
        api.perform(write("/invites").cookie(session)).andExpect(status().isConflict());
        db.update("UPDATE guest SET expires_at=now()");
        api.perform(get("/api/lobby").cookie(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void tokenBucketLimitsEachGuestAndExpires() {
        for (int i = 0; i < 5; i++) assertThat(limiter.allow("a", 5, 30)).isTrue();
        assertThat(limiter.allow("a", 5, 30)).isFalse();
        assertThat(limiter.allow("b", 5, 30)).isTrue();
        assertThat(redis.getExpire("rl:a")).isBetween(58L, 60L);
    }

    @Test
    void queueIgnoresStaleCancellationAndSkipsExpiredHead() {
        var players = guests(3);
        UUID a = players.getFirst();
        lobby.join(a);
        String original = queue.status(a);
        lobby.join(a);
        assertThat(queue.status(a)).isEqualTo(original);
        UUID old = UUID.fromString(original.substring(2));
        lobby.updateQueue(a, old, true);
        lobby.join(a);
        assertThatThrownBy(() -> lobby.updateQueue(a, old, true)).isInstanceOf(LobbyFailure.class);
        redis.opsForZSet().add("mm:{in}:expiry", a.toString(), 0);
        lobby.join(players.get(1));
        lobby.join(players.get(2));
        assertThat(queue.status(a)).isEqualTo("IDLE");
        var p = queue.read(10000).getFirst();
        assertThat(p.first()).isEqualTo(players.get(1));
        assertThat(p.second()).isEqualTo(players.get(2));
    }

    @Test
    void cancellationAndClaimAreMutuallyExclusive() throws Exception {
        var ids = guests(2);
        var first = ids.getFirst();
        var second = ids.getLast();
        var ticket = UUID.randomUUID();
        queue.apply(MatchQueue.Action.JOIN, first, ticket);
        queue.apply(MatchQueue.Action.JOIN, second, UUID.randomUUID());
        race(List.of(() -> queue.apply(MatchQueue.Action.CANCEL, first, ticket),
                () -> { queue.pair(1); return "DONE"; }));
        var pairs = queue.read(10000);
        if (pairs.isEmpty()) {
            assertThat(queue.status(first)).isEqualTo("IDLE");
            assertThat(queue.status(second)).startsWith("Q:");
        } else {
            assertThat(pairs).hasSize(1);
            String reservation = "P:" + pairs.getFirst().id();
            assertThat(queue.status(first)).isEqualTo(reservation);
            assertThat(queue.status(second)).isEqualTo(reservation);
        }
    }

    @Test
    void expiredGuestBeforeCommitReleasesTheOtherPlayer() {
        var users = guests(2);
        users.forEach(lobby::join);
        var proposal = queue.read(10000).getFirst();
        db.update("UPDATE guest SET expires_at=now() WHERE id=?", proposal.first());
        lobby.accept(proposal);
        queue.acknowledge(proposal);
        assertThat(activeSeats()).isZero();
        assertThat(queue.status(proposal.second())).isEqualTo("IDLE");
        assertThat(db.queryForObject("SELECT phase FROM arena_match", String.class)).isEqualTo("VOID");
    }

    @Test
    void commitBeforeAckCanReplayEvenAfterLeave() throws Exception {
        var users = guests(3);
        lobby.join(users.get(0));
        lobby.join(users.get(1));
        var p = queue.read(10000).getFirst();
        lobby.accept(p);
        assertThat(queue.read(10000)).isEmpty();
        assertThatThrownBy(() -> lobby.leave(users.getLast(), p.id())).isInstanceOf(LobbyFailure.class);
        lobby.leave(p.first(), p.id());
        Thread.sleep(20);
        var recovered = queue.read(1).getFirst();
        assertThat(recovered).isEqualTo(p);
        lobby.accept(recovered);
        queue.acknowledge(recovered);
        assertThat(activeSeats()).isZero();
        assertThat(queue.status(p.first())).isEqualTo("IDLE");
        assertThat(queue.read(1)).isEmpty();
        lobby.join(p.first());
        queue.acknowledge(p);
        assertThat(queue.status(p.first())).startsWith("Q:");
    }

    @Test
    void staleHostAndSelfCannotRedeem() {
        var users = guests(2);
        UUID host = users.getFirst();
        var link = lobby.host(host);
        String token = link.fragment().substring(8);
        assertThatThrownBy(() -> lobby.redeem(host, token)).isInstanceOf(LobbyFailure.class);
        db.update("UPDATE invite SET ready_until=now()-interval '1 minute'");
        assertThatThrownBy(() -> lobby.redeem(users.getLast(), token)).isInstanceOf(LobbyFailure.class);
        lobby.updateInvite(host, link.inviteId(), false);
        lobby.redeem(users.getLast(), token);
        assertThat(activeSeats()).isEqualTo(2);
        db.update("UPDATE arena_match SET created_at=now()-interval '3 minutes'");
        lobby.expire();
        assertThat(activeSeats()).isZero();
    }

    @Test
    void singleUseInviteAndRandomJoinRace() throws Exception {
        var users = guests(18);
        UUID host = users.getFirst();
        String token = lobby.host(host).fragment().substring(8);
        var calls = new ArrayList<Callable<Boolean>>();
        for (UUID user : users.subList(1, users.size())) {
            calls.add(() -> {
                try { lobby.redeem(user, token); return true; }
                catch (LobbyFailure expected) { return false; }
            });
        }
        calls.add(() -> {
            try { lobby.join(users.getLast()); }
            catch (LobbyFailure expected) { /* the private seat won */ }
            return false;
        });
        assertThat(race(calls)).filteredOn(Boolean::booleanValue).hasSize(1);
        assertThat(activeSeats()).isEqualTo(2);
        assertThatThrownBy(() -> lobby.join(host)).isInstanceOf(LobbyFailure.class);
    }

    @Test
    void thousandSimultaneousJoinsProduceExactlyFiveHundredMatches() throws Exception {
        var users = guests(1000);
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (var id : users) calls.add(() -> { lobby.join(id); return true; });
        for (var id : users.subList(0, 50)) calls.add(() -> { lobby.join(id); return true; });
        race(calls);
        var worker = new PairWorker(queue, lobby);
        for (int n = 0; n < 20 && activeSeats() < 1000; n++) worker.drain();
        assertThat(activeSeats()).isEqualTo(1000);
        assertThat(db.queryForObject("SELECT count(DISTINCT guest_id) FROM seat", Integer.class)).isEqualTo(1000);
        assertThat(db.queryForObject("SELECT count(*) FROM arena_match", Integer.class)).isEqualTo(500);
        assertThat(redis.opsForHash().size("mm:{in}:state")).isZero();
    }

    private UUID match(List<UUID> users) {
        var link = lobby.host(users.getFirst());
        lobby.redeem(users.get(1), link.fragment().substring(8));
        return db.queryForObject("SELECT id FROM arena_match", UUID.class);
    }

    private UUID live(List<UUID> users) {
        jobs.heartbeat();
        var id = match(users);
        rounds.ready(id, users.getFirst());
        rounds.ready(id, users.getFirst());
        assertThat(views.read(id).phase()).isEqualTo("PREPARING");
        rounds.ready(id, users.get(1));
        var countdown = views.read(id);
        assertThat(countdown.phase()).isEqualTo("READY");
        assertThat(countdown.deadline() - countdown.startsAt()).isEqualTo(600000L);
        assertThatThrownBy(() -> rounds.submit(id, users.getFirst(), request("c","AC")))
                .isInstanceOf(LobbyFailure.class);
        db.update("UPDATE arena_match SET starts_at=now()-interval '5 seconds'");
        rounds.tick(id);
        assertThat(views.read(id).phase()).isEqualTo("LIVE");
        return id;
    }

    private Judge.Request request(String lang, String source) {
        return new Judge.Request(UUID.randomUUID(), Judge.Language.valueOf(lang), source);
    }

    private Judge.Task take() {
        jobs.publish();
        return rounds.claim(jobs.take());
    }

    private String correct(UUID id) {
        var problem = bank.choose(id);
        var cases = bank.generate(id,problem,problem.equals("peak-v1")
                ? ProblemBank.Generator.WINDOW : ProblemBank.Generator.PAIRS);
        return cases.cases().stream().map(test -> test.answer() + "\n")
                .collect(java.util.stream.Collectors.joining());
    }

    private boolean deliver(Judge.Task task, Judge.Signal status, String data) {
        return rounds.report(new Judge.Report(task.id(),task.lease(),task.entry(),"test",
                new Judge.Result(status,data.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        status == Judge.Signal.CE ? "private compiler detail" : "",100L,200L)));
    }

    @Test
    void leaseRecoveryRejectsStaleOutputAndPurgesSource() {
        var users = guests(2);
        var id = live(users);
        var source = "print('private draft')";
        rounds.submit(id,users.getFirst(),request("python3",source));
        var first = take();
        assertThat(first.source()).isEqualTo(source.getBytes());
        assertThat(db.queryForObject("SELECT source_enc FROM submission",byte[].class)).isNotEqualTo(first.source());
        db.update("UPDATE submission SET lease_until=now()-interval '1 second'");
        db.update("UPDATE judge_outbox SET due_at=now()");
        var retry = take();
        assertThat(retry.lease()).isNotEqualTo(first.lease());
        assertThat(deliver(first,Judge.Signal.OUTPUT,correct(id))).isFalse();
        assertThat(deliver(retry,Judge.Signal.OUTPUT,correct(id)+"999\n")).isTrue();
        assertThat(views.read(id).players().getFirst().status()).isEqualTo("WA");
        assertThat(db.queryForObject("SELECT source_enc FROM submission",byte[].class)).isNull();
        assertThat(db.queryForObject("SELECT count(*) FROM judge_outbox",Integer.class)).isZero();
    }

    @Test
    void unavailableWorkerInputLimitsAndMachineAuthentication() throws Exception {
        api.perform(post("/internal/judge/next")).andExpect(status().isForbidden());
        api.perform(write("/internal/judge/next")).andExpect(status().isNotFound());
        var users = guests(2);
        var id = live(users);
        assertThatThrownBy(() -> rounds.submit(id,users.getFirst(),request("c","é".repeat(40000))))
                .isInstanceOf(LobbyFailure.class).hasMessageContaining("64 KiB");
        redis.delete(JudgeQueue.ONLINE);
        assertThatThrownBy(() -> rounds.submit(id,users.getFirst(),request("c","x")))
                .isInstanceOf(LobbyFailure.class).hasMessageContaining("unavailable");
    }

    @Test
    void infrastructureFailureRetriesThenVoidsWithoutAwardingOpponent() {
        var users = guests(2);
        var id = live(users);
        rounds.submit(id,users.getFirst(),request("c","x"));
        deliver(take(),Judge.Signal.ERROR,"");
        assertThat(views.read(id).phase()).isEqualTo("LIVE");
        deliver(take(),Judge.Signal.ERROR,"");
        assertThat(views.read(id).reason()).isEqualTo("JUDGE_ERROR");
        assertThat(views.read(id).winner()).isNull();
        assertThat(activeSeats()).isZero();
    }

    @Test
    void earlierCorrectSubmissionBeatsFasterVerdictAndRetriesAreIdempotent() {
        var users = guests(3);
        var id = live(users);
        var first = request("java21","AC");
        assertThat(views.participant(id, users.getLast())).isFalse();
        assertThatThrownBy(() -> rounds.submit(id, users.getLast(), first)).isInstanceOf(LobbyFailure.class);
        assertThat(rounds.submit(id, users.getFirst(), first).ordinal()).isOne();
        assertThatThrownBy(() -> rounds.submit(id, users.getFirst(), request("c","AC")))
                .isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(() -> rounds.submit(id, users.getFirst(),
                new Judge.Request(first.requestId(), first.language(), "changed")))
                .isInstanceOf(LobbyFailure.class);
        var earlier = take();
        rounds.submit(id, users.get(1), request("python3","AC"));
        deliver(take(), Judge.Signal.OUTPUT, correct(id));
        assertThat(views.read(id).phase()).isEqualTo("SETTLING");
        assertThat(views.read(id).players().getLast().status()).isEqualTo("AC");
        deliver(earlier, Judge.Signal.OUTPUT, correct(id));
        assertThat(views.read(id).winner()).isOne();
        assertThat(views.read(id).phase()).isEqualTo("FINISHED");
        assertThat(rounds.submit(id, users.getFirst(), first).ordinal()).isOne();
        assertThat(activeSeats()).isZero();
        assertThat(redis.opsForHash().get("room:{" + id + "}:snapshot","frame").toString())
                .contains("FINISHED").doesNotContain("scenario","token","manifest","language","guestId");
    }

    @Test
    void readyTimeoutVoidsAndReleases() {
        var users = guests(2);
        var id = match(users);
        rounds.ready(id, users.getFirst());
        db.update("UPDATE arena_match SET wake_at=now()-interval '1 second'");
        rounds.tick(id);
        assertThat(views.read(id).reason()).isEqualTo("NOT_READY");
        assertThat(activeSeats()).isZero();
    }

    @Test
    void deadlineRejectsLateEntriesAndSettlesPendingFailuresAsDraw() {
        var users = guests(2);
        var id = live(users);
        rounds.submit(id, users.getFirst(), request("c","TLE"));
        var first = take();
        rounds.submit(id, users.getLast(), request("cpp20","CE"));
        var second = take();
        db.update("UPDATE arena_match SET deadline=now()");
        assertThatThrownBy(() -> rounds.submit(id, users.getFirst(), request("c","AC")))
                .isInstanceOf(LobbyFailure.class);
        rounds.tick(id);
        assertThat(views.read(id).phase()).isEqualTo("SETTLING");
        String sample = correct(id).lines().limit(3).collect(java.util.stream.Collectors.joining("\n"))+"\n";
        deliver(first,Judge.Signal.PROGRESS,sample);
        deliver(first,Judge.Signal.TLE,"");
        deliver(second,Judge.Signal.CE,"");
        assertThat(rounds.feedback(id, users.getLast(),2).diagnostic()).contains("private compiler detail");
        assertThatThrownBy(() -> rounds.feedback(id, users.getFirst(),2)).isInstanceOf(LobbyFailure.class);
        var frame = views.read(id);
        assertThat(frame.players()).extracting(ArenaFrame.Player::status).containsExactly("TLE","CE");
        assertThat(frame.players()).extracting(ArenaFrame.Player::passed).containsExactly(3,0);
        assertThat(frame.winner()).isNull();
        assertThat(frame.reason()).isEqualTo("TIME");
        assertThat(activeSeats()).isZero();
    }

    private int activeSeats() {
        return db.queryForObject("SELECT count(*) FROM seat WHERE released_at IS NULL", Integer.class);
    }

    private <T> List<T> race(List<Callable<T>> calls) throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = calls.stream().map(call -> executor.submit(() -> {
                gate.await();
                return call.call();
            })).toList();
            gate.countDown();
            var results = new ArrayList<T>();
            for (var task : tasks) results.add(task.get(60, TimeUnit.SECONDS));
            return results;
        }
    }
}
