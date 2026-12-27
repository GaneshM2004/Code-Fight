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
    @Autowired CodeRuns runs;
    @Autowired WorkerApi workerApi;

    @Test
    void privateRunsNeverChangePublicProgressOrRevealHiddenCases() {
        var users = guests(3);
        UUID match = live(users);
        var frame = views.read(match);
        var author = users.getFirst();
        var request = new CodeRuns.Request(Judge.Language.python3,"print(987654321)",null);
        assertThatThrownBy(() -> runs.start(match,users.getLast(),request)).isInstanceOf(LobbyFailure.class);
        UUID job = runs.start(match,author,request).id();
        assertThatThrownBy(() -> runs.start(match,author,request)).isInstanceOf(LobbyFailure.class);
        assertThat(runs.read(match,author,job).status()).isEqualTo("RUNNING");
        assertThatThrownBy(() -> runs.read(match,users.get(1),job)).isInstanceOf(LobbyFailure.class);
        var task = workerApi.take(true);
        assertThat(task.id()).isEqualTo(job);
        assertThat(task.input()).isEqualTo(frame.problem().input().strip()+"\n").startsWith("2\n");
        assertThat(task.source()).isEqualTo(request.source().getBytes());
        assertThat(workerApi.take(true)).isNull();
        var result = new Judge.Result(Judge.Signal.OUTPUT,"987654321\n".getBytes(),"",0,0);
        assertThat(workerApi.report(true,new Judge.Report(job,UUID.randomUUID(),"run","",result))).isFalse();
        var report = new Judge.Report(job,task.lease(),task.entry(),"",result);
        assertThat(workerApi.report(true,report)).isTrue();
        assertThat(workerApi.report(true,report)).isFalse();
        assertThat(runs.read(match,author,job).output()).isEqualTo("987654321\n");
        assertThatThrownBy(() -> runs.read(match,users.get(1),job)).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(() -> runs.read(UUID.randomUUID(),author,job)).isInstanceOf(LobbyFailure.class);
        assertThat(db.queryForObject("SELECT source_enc IS NULL AND stdin_enc IS NULL FROM code_run",Boolean.class)).isTrue();
        assertThat(views.read(match).revision()).isEqualTo(frame.revision());
        assertThat(views.read(match).players()).isEqualTo(frame.players());
        assertThat(db.queryForObject("SELECT count(*) FROM submission",Integer.class)).isZero();
        assertThat(rounds.submit(match,author,request("c","AC")).ordinal()).isEqualTo(1);
        db.update("UPDATE code_run SET expires_at=now()-interval '1 second'");
        assertThatThrownBy(() -> runs.read(match,author,job)).isInstanceOf(LobbyFailure.class);
    }

    @Test
    void customRunsUseOneCaseAndScoredJobsHavePriority() {
        var users = guests(2);
        UUID match = live(users);
        var kind = views.read(match).problem().inputKind();
        String values = kind.text() ? "abc" : "1 2 3";
        var scratch = new CodeRuns.Request(Judge.Language.cpp20,"bad",
                new CodeRuns.Custom(values, kind.parameter() ? 2 : null));
        var user = users.getFirst();
        var id = runs.start(match,user,scratch).id();
        rounds.submit(match,users.get(1),request("c","WA"));
        jobs.publish();
        assertThat(workerApi.take(true).id()).isNotEqualTo(id);
        var task = workerApi.take(true);
        assertThat(task.input()).isEqualTo("1\n3"+(kind.parameter() ? " 2" : "")+"\n"+values+"\n");
        var ce = new Judge.Result(Judge.Signal.CE,new byte[0],"line 1 error",0,0);
        assertThat(workerApi.report(true,new Judge.Report(id,task.lease(),task.entry(),"",ce))).isTrue();
        assertThat(runs.read(match,user,id)).isEqualTo(new CodeRuns.Feedback("CE","line 1 error",false));
        runs.start(match,user,scratch);
        rounds.leave(user,match);
        assertThat(workerApi.take(true)).isNull();
        assertThatThrownBy(() -> runs.start(match,user,scratch)).isInstanceOf(LobbyFailure.class);
    }

    @Test
    void customInputFollowsEachStarterSignature() {
        assertThat(CodeRuns.stdin(ProblemBank.Input.ARRAY_K,new CodeRuns.Custom("[4, -5, 9]",2)))
                .isEqualTo("1\n3 2\n4 -5 9\n");
        assertThat(CodeRuns.stdin(ProblemBank.Input.ARRAY,new CodeRuns.Custom("1\n 3",null)))
                .isEqualTo("1\n2\n1 3\n");
        assertThat(CodeRuns.stdin(ProblemBank.Input.STRING_K,new CodeRuns.Custom("anna",1)))
                .isEqualTo("1\n4 1\nanna\n");
        assertThat(CodeRuns.stdin(ProblemBank.Input.STRING,new CodeRuns.Custom("abc",null)))
                .isEqualTo("1\n3\nabc\n");
        for (String bad : List.of("[]","1,,3","2147483648","1 ".repeat(6001)))
            assertThatThrownBy(() -> CodeRuns.stdin(ProblemBank.Input.ARRAY,new CodeRuns.Custom(bad,null)))
                    .isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(() -> CodeRuns.stdin(ProblemBank.Input.ARRAY_K,new CodeRuns.Custom("1",null)))
                .isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(() -> CodeRuns.stdin(ProblemBank.Input.STRING,new CodeRuns.Custom("a\nb",null)))
                .isInstanceOf(LobbyFailure.class);
    }

    @Autowired RoomViews views;

    @BeforeEach
    void resetIsolatedContainers() {
        db.execute("TRUNCATE practice_job, practice_edit, practice, code_run, race_invite, race_member, race_room, replay_chunk, judge_outbox, submission, mock_submission, invite, seat, arena_match, guest");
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
        api.perform(write("/queue").cookie(session).content("{\"difficulty\":\"expert\"}"))
                .andExpect(status().isBadRequest());
        api.perform(write("/invites").cookie(session).content("{\"minutes\":90}"))
                .andExpect(status().isBadRequest());
        db.update("UPDATE guest SET expires_at=now()+interval '5 minutes'");
        api.perform(write("/queue").cookie(session)).andExpect(status().isOk())
                .andExpect(cookie().maxAge(Sessions.COOKIE,7200))
                .andExpect(jsonPath("$.state").value("QUEUED")).andExpect(jsonPath("$.ticket").isString())
                .andExpect(jsonPath("$.tokenDigest").doesNotExist());
        assertThat(db.queryForObject("SELECT expires_at>now()+interval '75 minutes' FROM guest",Boolean.class)).isTrue();
        api.perform(write("/invites").cookie(session)).andExpect(status().isConflict());
        db.update("UPDATE guest SET expires_at=now()");
        api.perform(get("/api/lobby").cookie(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void catalogSamplesAndTierCounts() {
        var rows=db.queryForList("SELECT * FROM problem_revision WHERE published");
        assertThat(rows).hasSize(30);
        for (String tier:List.of("EASY","MEDIUM","HARD"))
            assertThat(rows).filteredOn(r->tier.equals(r.get("difficulty"))).hasSize(10);
        assertThat(rows).extracting(r->r.get("generator_ref")).doesNotHaveDuplicates();
        for (var row:rows) {
            var g=ProblemBank.Generator.valueOf((String)row.get("generator_ref"));
            var kind=ProblemBank.Input.valueOf((String)row.get("input_kind"));
            assertThat((String)row.get("explanation")).contains(" | ");
            assertThat((String)row.get("constraints_text")).doesNotContain("unused");
            var input=new java.util.Scanner((String)row.get("sample_input"));
            var output=new java.util.Scanner((String)row.get("sample_output"));
            for (int t=input.nextInt();t>0;t--) {
                int[] a=new int[input.nextInt()];
                int k=kind.parameter() ? input.nextInt() : 0;
                if (kind.text()) {
                    var s=input.next();
                    assertThat(s).matches("[a-z]+").hasSize(a.length);
                    java.util.Arrays.setAll(a,i->s.charAt(i)-'a');
                } else java.util.Arrays.setAll(a,i->input.nextInt());
                long expected=SmallOracle.solve(g,a,k);
                assertThat(output.nextLong()).as("%s",g).isEqualTo(expected);
                assertThat(g.answer(a,k)).isEqualTo(expected);
            }
            assertThat(input.hasNext() || output.hasNext()).isFalse();
        }
    }

    @Test
    void incompatibleLanesWaitAndAnyTakesOldestCompatibleTicket() {
        var p=guests(4);
        lobby.join(p.get(0),Difficulty.HARD);
        lobby.join(p.get(0),Difficulty.EASY);
        lobby.join(p.get(1),Difficulty.EASY);
        assertThat(queue.read(10000)).isEmpty();
        lobby.join(p.get(2));
        lobby.join(p.get(3),Difficulty.EASY);
        var proposals=queue.read(10000);
        assertThat(proposals).hasSize(2);
        assertThat(proposals.getFirst().first()).isEqualTo(p.getFirst());
        assertThat(proposals.getFirst().second()).isEqualTo(p.get(2));
        assertThat(proposals.getFirst().difficulty()).isEqualTo(Difficulty.HARD);
        assertThat(proposals.getLast().difficulty()).isEqualTo(Difficulty.EASY);
        for (var proposal:proposals) {
            lobby.accept(proposal);
            lobby.accept(proposal);
            assertThat(db.queryForObject("SELECT difficulty FROM arena_match WHERE id=?",String.class,proposal.id()))
                    .isEqualTo(proposal.difficulty().name());
        }
    }

    private void checkClock(ArenaFrame frame) {
        long minutes=switch (frame.problem().difficulty()) {
            case "EASY" -> 10;
            case "MEDIUM" -> 30;
            case "HARD" -> 60;
            default -> throw new AssertionError("Clock needs a concrete difficulty");
        };
        assertThat(frame.deadline()-frame.startsAt()).isEqualTo(minutes*60_000);
        assertThat(db.queryForObject("SELECT minutes FROM arena_match WHERE id=?",Long.class,frame.id()))
                .isEqualTo(minutes);
    }

    @Test
    void automaticRandomClocksAndPrivateOverrides() {
        var players=guests(2);
        for (var tier : Difficulty.values()) {
            lobby.join(players.getFirst(),Difficulty.ANY);
            lobby.join(players.getLast(),tier);
            var proposal=queue.read(10000).getFirst();
            lobby.accept(proposal);
            queue.acknowledge(proposal);
            players.forEach(p->rounds.ready(proposal.id(),p));
            var frame=views.read(proposal.id());
            checkClock(frame);
            if (tier!=Difficulty.ANY) assertThat(frame.problem().difficulty()).isEqualTo(tier.name());
            lobby.leave(players.getFirst(),proposal.id());
        }
        var settings=new Lobby.Settings(Difficulty.HARD,20);
        var token=lobby.host(players.getFirst(),settings).fragment().substring(8);
        assertThat(lobby.preview(token)).isEqualTo(settings);
        lobby.redeem(players.getLast(),token);
        var match=db.queryForObject("SELECT id FROM arena_match WHERE ended_at IS NULL",UUID.class);
        players.forEach(p->rounds.ready(match,p));
        var frame=views.read(match);
        assertThat(frame.deadline()-frame.startsAt()).isEqualTo(1_200_000L);
    }

    private String play(List<UUID> users,Difficulty tier) {
        var options=new Lobby.Settings(tier,null);
        String token=lobby.host(users.getFirst(),options).fragment().substring(8);
        assertThat(lobby.preview(token)).isEqualTo(options);
        lobby.redeem(users.getLast(),token);
        assertThatThrownBy(()->lobby.preview(token)).isInstanceOf(LobbyFailure.class);
        UUID id=db.queryForObject("SELECT id FROM arena_match WHERE ended_at IS NULL",UUID.class);
        users.forEach(user->rounds.ready(id,user));
        var frame=views.read(id);
        checkClock(frame);
        if (tier!=Difficulty.ANY) assertThat(frame.problem().difficulty()).isEqualTo(tier.name());
        lobby.leave(users.getFirst(),id);
        return frame.problem().title();
    }

    @Test
    void fixedPairExhaustsEachTierBeforeCycling() {
        var users=guests(2);
        for (var tier:List.of(Difficulty.EASY,Difficulty.MEDIUM,Difficulty.HARD)) {
            var history=new ArrayList<String>();
            for (int i=0;i<10;i++) history.add(play(users,tier));
            assertThat(history).doesNotHaveDuplicates();
            assertThat(play(users,tier)).isEqualTo(history.getFirst());
        }
    }

    @Test
    void considersBothHistoriesAndHandlesOneRemainingTask() {
        var users=guests(4);
        try {
            db.update("UPDATE problem_revision SET published=false WHERE published AND generator_ref<>'TOP'");
            var first=play(users.subList(0,2),Difficulty.ANY);
            assertThat(play(users.subList(0,2),Difficulty.ANY)).isEqualTo(first);
            db.update("UPDATE problem_revision SET published=generator_ref='ABOVE' WHERE explanation IS NOT NULL");
            var second=play(users.subList(2,4),Difficulty.ANY);
            db.update("UPDATE problem_revision SET published=true WHERE explanation IS NOT NULL AND generator_ref IN ('TOP','GAP')");
            assertThat(play(List.of(users.get(0),users.get(2)),Difficulty.ANY)).isNotIn(first,second);
        } finally {
            db.update("UPDATE problem_revision SET published=true WHERE explanation IS NOT NULL");
        }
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
        checkClock(countdown);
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
        var problem = db.queryForObject("SELECT problem_id FROM arena_match WHERE id=?",String.class,id);
        var ref = db.queryForObject("SELECT generator_ref FROM problem_revision WHERE id=?",String.class,problem);
        var cases = bank.generate(id,problem,ProblemBank.Generator.valueOf(ref),views.read(id).problem().inputKind());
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

    @Autowired ReplayStore replays;
    @Autowired ReplayPolicy policy;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    private ReplayPolicy.Event event(int ms, String kind, int at, int remove, String text) {
        return new ReplayPolicy.Event(ms,ReplayPolicy.Kind.valueOf(kind),
                kind.equals("OPEN") ? Judge.Language.python3 : null,at,remove,text);
    }

    private String starter(ProblemBank.Input kind) throws Exception {
        try (var in = getClass().getResourceAsStream("/starters.json")) {
            return json.readTree(in).get(kind.name()).get("python3").asText();
        }
    }

    @Test
    void privateReplayRetriesBoundsUnicodeReloadAndExpiry() throws Exception {
        var players = guests(3);
        var id = live(players);
        var owner = players.getFirst();
        String path = "/matches/"+id+"/replay";
        var start = starter(views.read(id).problem().inputKind());
        var draft = "# \uD83D\uDE80\n"+start;
        var first = new ReplayStore.Batch(1,List.of(event(0,"OPEN",0,0,start),event(1,"VISIBLE",0,0,""),
                event(100,"PASTE",0,0,"# \uD83D\uDE80\n"),event(300,"UNDO",0,5,"")));
        var second = new ReplayStore.Batch(5,List.of(event(450,"REDO",0,0,"# \uD83D\uDE80\n"),
                event(1500,"OPEN",0,0,draft), event(5000,"SUBMIT",0,0,"")));
        var token = Tokens.issue();
        db.update("UPDATE guest SET token_digest=? WHERE id=?",Tokens.digest(token),owner);
        var cookie = new Cookie(Sessions.COOKIE,token);
        api.perform(get("/api"+path)).andExpect(status().isUnauthorized());
        api.perform(write(path).cookie(cookie).content(json.writeValueAsBytes(first)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.through").value(4));
        assertThat(replays.append(id,owner,first).through()).isEqualTo(4);
        assertThatThrownBy(() -> replays.append(id,players.getLast(),first)).isInstanceOf(LobbyFailure.class);
        for (var bad : List.of(new ReplayStore.Batch(1,second.events()),new ReplayStore.Batch(6,second.events()),
                new ReplayStore.Batch(5,List.of(event(301,"EDIT",99999,0,""))),
                new ReplayStore.Batch(5,List.of(event(0,"EDIT",0,0,""))))) {
            assertThatThrownBy(() -> replays.append(id,owner,bad)).isInstanceOf(LobbyFailure.class);
        }
        assertThat(replays.append(id,owner,second).through()).isEqualTo(7);
        assertThat(db.queryForObject("SELECT count(*) FROM replay_chunk",Integer.class)).isEqualTo(2);
        api.perform(get("/api"+path).cookie(cookie)).andExpect(status().isNotFound());
        rounds.submit(id,owner,new Judge.Request(UUID.randomUUID(),Judge.Language.python3,draft,7));
        assertThat(deliver(take(),Judge.Signal.OUTPUT,correct(id))).isTrue();
        api.perform(get("/api"+path).cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.badge").value("CLEAN_SOLVE"))
                .andExpect(jsonPath("$.events[5].text").value(draft));
        api.perform(get("/api/replays").cookie(cookie)).andExpect(jsonPath("$[0].id").value(id.toString()));
        assertThatThrownBy(() -> replays.watch(id,players.get(1))).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(() -> replays.watch(id,players.getLast())).isInstanceOf(LobbyFailure.class);
        assertThat(replays.history(players.get(1))).isEmpty();
        assertThat(redis.opsForHash().get("room:{"+id+"}:snapshot","frame").toString())
                .doesNotContain("replay","badge","PASTE","def solve");
        db.update("UPDATE replay_chunk SET created_at=now()-interval '1 minute'");
        assertThat(replays.watch(id,owner).badge()).isEqualTo("UNVERIFIED");
        db.update("UPDATE guest SET expires_at=now()-interval '1 second' WHERE id=?",owner);
        api.perform(get("/api"+path).cookie(cookie)).andExpect(status().isUnauthorized());
        replays.purge();
        assertThat(db.queryForObject("SELECT count(*) FROM replay_chunk",Integer.class)).isZero();
    }

    @Test
    void missingEvidenceAndPolicyThresholdsNeverInventACleanSolve() throws Exception {
        String start=starter(ProblemBank.Input.ARRAY_K);
        for (int size : new int[]{80,81}) {
            var paste="a".repeat(size);
            var solve = new ReplayPolicy.Solve(4,Judge.Language.python3,Tokens.digest(paste+start),500);
            var events = List.of(event(0,"OPEN",0,0,start),event(0,"VISIBLE",0,0,""),event(100,"PASTE",0,0,paste),
                    event(500,"SUBMIT",0,0,""),event(600,"EDIT",0,0,"ignored"));
            assertThat(policy.badge(events,solve,ProblemBank.Input.ARRAY_K)).isEqualTo(size==80 ? "CLEAN_SOLVE":"OUTSIDE_POLICY");
            assertThat(policy.badge(events.subList(0,2),solve,ProblemBank.Input.ARRAY_K)).isEqualTo("UNVERIFIED");
            var missingVisibility=new ArrayList<>(events);
            missingVisibility.set(1,event(0,"PULSE",0,0,""));
            assertThat(policy.badge(missingVisibility,solve,ProblemBank.Input.ARRAY_K)).isEqualTo("UNVERIFIED");
            assertThat(policy.badge(events,new ReplayPolicy.Solve(4,Judge.Language.python3,Tokens.digest(start),500),ProblemBank.Input.ARRAY_K))
                    .isEqualTo("UNVERIFIED");
        }
        for (int duration : new int[]{10000,10001}) {
            var solve = new ReplayPolicy.Solve(7,Judge.Language.python3,Tokens.digest("x"+start),11000);
            var events = List.of(event(0,"OPEN",0,0,start),event(0,"VISIBLE",0,0,""),event(30,"EDIT",0,0,"x"),
                    event(100,"HIDDEN",0,0,""),event(5100,"PULSE",0,0,""),
                    event(100+duration,"VISIBLE",0,0,""),event(11000,"SUBMIT",0,0,""));
            assertThat(policy.badge(events,solve,ProblemBank.Input.ARRAY_K)).isEqualTo(duration==10000 ? "CLEAN_SOLVE":"OUTSIDE_POLICY");
        }
    }

    @Test
    void replayAcceptsTheEndOfAnHour() {
        assertThat(event(3_600_000,"PULSE",0,0,"").validate(10,3_595_000)).isEqualTo(10);
        assertThatThrownBy(()->event(3_700_000,"PULSE",0,0,"").validate(10,0)).isInstanceOf(LobbyFailure.class);
    }

    @Test
    void fivefoldSubmissionBurstSurvivesLostStreamAndDrains() throws Exception {
        // Exercise admission, durable hand-off and settlement. No language containers in this probe.
        var guests=guests(60);
        for (int count : new int[]{5,25}) {
            var people=guests.subList(count==5 ? 0 : 10,count==5 ? 10 : 60);
            List<Callable<Rounds.Receipt>> calls=new ArrayList<>();
            for (int i=0;i<count;i++) {
                UUID a=people.get(i*2), b=people.get(i*2+1);
                var link=lobby.host(a);
                lobby.redeem(b,link.fragment().substring(8));
                var id=db.queryForObject("SELECT match_id FROM seat WHERE guest_id=?",UUID.class,a);
                rounds.ready(id,a);
                rounds.ready(id,b);
                db.update("UPDATE arena_match SET starts_at=now()-interval '1 second' WHERE id=?",id);
                rounds.tick(id);
                calls.add(()->rounds.submit(id,a,request("python3","print(1)")));
            }
            jobs.heartbeat();
            long start=System.nanoTime();
            assertThat(race(calls)).hasSize(count);
            jobs.publish();
            jobs.publish();
            assertThat(redis.opsForStream().size(JudgeQueue.STREAM)).isEqualTo(count);
            redis.delete(JudgeQueue.STREAM);
            db.update("UPDATE judge_outbox SET due_at=now()");
            jobs.publish();
            jobs.publish();
            long oldest = db.queryForObject("SELECT extract(epoch FROM now()-min(received_at))*1000 FROM submission WHERE status='RUNNING'",Long.class);
            for (int i=0;i<count;i++) {
                var task=rounds.claim(jobs.take());
                UUID match=db.queryForObject("SELECT match_id FROM submission WHERE id=?",UUID.class,task.id());
                assertThat(deliver(task,Judge.Signal.OUTPUT,correct(match))).isTrue();
                jobs.acknowledge(task.entry());
            }
            assertThat(jobs.take()).isNull();
            assertThat(activeSeats()).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM judge_outbox",Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM arena_match WHERE winner IS DISTINCT FROM 1",Integer.class)).isZero();
            long p95=db.queryForObject("""
                    SELECT percentile_disc(0.95) WITHIN GROUP(ORDER BY extract(epoch FROM finished_at-received_at)*1000)
                    FROM (SELECT * FROM submission ORDER BY received_at DESC LIMIT ?) AS burst
                    """, Long.class, count);
            System.out.printf("Synthetic burst jobs=%d oldestMs=%d p95Ms=%d totalMs=%d%n",
                    count,oldest,p95,(System.nanoTime()-start)/1000000);
        }
    }

    @Autowired RaceRooms races;
    @Autowired Groups groups;

    private RaceRooms.Ticket together(List<UUID> users) {
        var ticket=races.create(users.getFirst(),Difficulty.EASY,4,true);
        for (var user:users.subList(1,users.size())) races.join(user,ticket.fragment().substring(6));
        for (var user:users) command(ticket.id(),user,RaceRooms.Action.consent,0);
        command(ticket.id(),users.getFirst(),RaceRooms.Action.begin,0);
        return ticket;
    }

    private Groups.Command change(Groups.Draft d,String text,UUID target) {
        return new Groups.Command(d.session(),d.generation(),d.revision(),text,Judge.Language.python3,
                target,null,null,null);
    }

    @Test
    void practiceFencesOldWritersAndJudgesOnlyAcknowledgedRevisions() {
        var users=guests(4);
        var a=users.get(0);
        var b=users.get(1);
        var ticket=together(users.subList(0,3));
        var room=ticket.id();
        var d=groups.state(room,a).draft();
        assertThat(d.source()).contains("int main");
        assertThatThrownBy(()->groups.state(room,users.get(3))).isInstanceOf(LobbyFailure.class);
        races.join(users.get(3),ticket.fragment().substring(6));
        assertThat(groups.state(room,users.get(3)).draft()).isNull();
        var write=change(d,"shared code",null);
        assertThatThrownBy(()->groups.act(room,b,Groups.Action.edit,write)).isInstanceOf(LobbyFailure.class);
        groups.act(room,a,Groups.Action.edit,write);
        assertThatThrownBy(()->groups.act(room,a,Groups.Action.edit,write)).isInstanceOf(LobbyFailure.class);
        var saved=groups.state(room,b).draft();
        assertThat(saved.source()).isEqualTo("shared code");
        groups.act(room,b,Groups.Action.ask,write);
        groups.act(room,a,Groups.Action.give,change(saved,null,groups.state(room,b).me()));
        assertThatThrownBy(()->groups.act(room,a,Groups.Action.edit,change(saved,"stale",null))).isInstanceOf(LobbyFailure.class);
        var fresh=groups.state(room,b).draft();
        jobs.heartbeat();
        groups.act(room,b,Groups.Action.submit,change(fresh,null,null));
        var task=workerApi.take(true);
        assertThat(task.source()).isEqualTo("shared code".getBytes());
        assertThat(task.input()).startsWith("10\n");
        groups.act(room,b,Groups.Action.edit,change(fresh,"new draft",null));
        assertThat(workerApi.report(true,new Judge.Report(task.id(),task.lease(),task.entry(),"",
                new Judge.Result(Judge.Signal.OUTPUT,task.input().getBytes(),"",0,0)))).isTrue();
        var after=groups.state(room,a).draft();
        assertThat(after.result().revision()).isEqualTo(fresh.revision());
        assertThat(after.result().output()).isEmpty();
        assertThat(after.result().status()).isEqualTo("WA");
        assertThat(after.source()).isEqualTo("new draft");
        assertThat(db.queryForObject("SELECT count(*) FROM submission",Integer.class)).isZero();
        db.update("UPDATE practice SET lease_until=now()-interval '1 second'");
        assertThatThrownBy(()->groups.act(room,b,Groups.Action.edit,change(after,"late",null))).isInstanceOf(LobbyFailure.class);
        groups.act(room,a,Groups.Action.claim,change(after,null,null));
        groups.act(room,a,Groups.Action.vote,write);
        groups.act(room,b,Groups.Action.vote,write);
        assertThat(groups.state(room,a).draft().session()).isNotEqualTo(d.session());
        assertThat(db.queryForObject("SELECT count(*) FROM practice_edit",Integer.class)).isZero();
        db.update("UPDATE practice SET expires_at=now()-interval '1 minute'");
        races.sweep();
        assertThat(groups.state(room,b).draft()).isNull();
    }

    private Groups.Command message(String text) {
        return new Groups.Command(null,0,0,null,null,null,UUID.randomUUID(),text,null);
    }

    @Test
    void chatRespectsMembershipModerationRetryLimitsAndExpiry() {
        var users=guests(3);
        var room=together(users).id();
        var host=users.getFirst();
        var guest=users.get(1);
        String key="group:{"+room+"}:chat";
        redis.execute(new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
                redis.call('XADD',KEYS[1],'1-0','old','expired')
                return 1
                """,Long.class),List.of(key));
        assertThat(groups.state(room,guest).messages()).isEmpty();
        var html=message("<b>hello</b>");
        groups.act(room,guest,Groups.Action.chat,html);
        groups.act(room,guest,Groups.Action.chat,html);
        var state=groups.state(room,guest);
        assertThat(state.messages()).hasSize(1);
        assertThat(state.messages().getFirst().text()).isEqualTo(html.text());
        var line=new Groups.Command(null,0,0,null,null,null,null,null,state.messages().getFirst().id());
        groups.act(room,users.getLast(),Groups.Action.report,line);
        assertThat(groups.state(room,host).messages().getFirst().reported()).isTrue();
        assertThatThrownBy(()->groups.act(room,guest,Groups.Action.remove,line)).isInstanceOf(LobbyFailure.class);
        groups.act(room,host,Groups.Action.remove,line);
        assertThat(groups.state(room,guest).messages()).isEmpty();
        assertThatThrownBy(()->groups.act(room,guest,Groups.Action.chat,message("a".repeat(501)))).isInstanceOf(LobbyFailure.class);
        for (int i=0;i<5;i++) groups.act(room,host,Groups.Action.chat,message("hello"));
        assertThatThrownBy(()->groups.act(room,host,Groups.Action.chat,message("flood"))).isInstanceOf(LobbyFailure.class);
        var target=change(state.draft(),null,state.me());
        groups.act(room,host,Groups.Action.silence,target);
        assertThatThrownBy(()->groups.act(room,guest,Groups.Action.chat,html)).isInstanceOf(LobbyFailure.class);
        groups.act(room,host,Groups.Action.kick,target);
        assertThatThrownBy(()->groups.state(room,guest)).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(()->groups.act(room,guest,Groups.Action.chat,html)).isInstanceOf(LobbyFailure.class);
        db.update("UPDATE guest SET expires_at=now()-interval '1 second' WHERE id=?",users.getLast());
        assertThatThrownBy(()->groups.state(room,users.getLast())).isInstanceOf(LobbyFailure.class);
        command(room,host,RaceRooms.Action.leave,0);
        assertThat(redis.hasKey("group:{"+room+"}:chat")).isFalse();
        assertThat(db.queryForObject("SELECT count(*) FROM practice",Integer.class)).isZero();
    }

    @Test
    void liveRacesFreezeChatAndRequireFreshConsentToPractice() {
        var users=guests(2);
        var host=users.getFirst();
        var ticket=races.create(host,Difficulty.EASY,4);
        races.join(users.getLast(),ticket.fragment().substring(6));
        var room=ticket.id();
        groups.act(room,host,Groups.Action.chat,message("ready"));
        var match=startRace(room,users,0);
        assertThat(groups.state(room,host).locked()).isTrue();
        assertThatThrownBy(()->groups.act(room,host,Groups.Action.chat,message("hint"))).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(()->command(room,host,RaceRooms.Action.practice,1)).isInstanceOf(LobbyFailure.class);
        rounds.submit(match,host,request("c","private competitive code"));
        rounds.leave(host,match);
        rounds.leave(users.getLast(),match);
        groups.act(room,host,Groups.Action.chat,message("well played"));
        command(room,host,RaceRooms.Action.practice,1);
        command(room,host,RaceRooms.Action.consent,1);
        assertThatThrownBy(()->command(room,host,RaceRooms.Action.begin,1)).isInstanceOf(LobbyFailure.class);
        command(room,users.getLast(),RaceRooms.Action.consent,1);
        command(room,host,RaceRooms.Action.begin,1);
        assertThat(groups.state(room,host).draft().source()).contains("int main").doesNotContain("private competitive code");
    }

    private RaceRooms.Snapshot command(UUID room,UUID guest,RaceRooms.Action action,int round) {
        return races.update(room,guest,action,new RaceRooms.Command(round,"EASY"));
    }

    private UUID startRace(UUID room,List<UUID> players,int previous) {
        players.forEach(g->command(room,g,RaceRooms.Action.ready,previous));
        var state=command(room,players.getFirst(),RaceRooms.Action.start,previous);
        var match=state.match();
        assertThat(state.playing()).isTrue();
        players.forEach(g->rounds.ready(match,g));
        checkClock(views.read(match));
        db.update("UPDATE arena_match SET starts_at=now()-interval '1 second' WHERE id=?",match);
        rounds.tick(match);
        jobs.heartbeat();
        return match;
    }

    @Test
    void raceCapacityAndInviteRotationAreSerialized() throws Exception {
        var players=guests(10);
        var host=players.getFirst();
        var link=races.create(host,Difficulty.EASY,8);
        String token=link.fragment().substring(6);
        var calls=new ArrayList<Callable<Boolean>>();
        for (var g:players.subList(1,10)) calls.add(()->{
            try { races.join(g,token); return true; }
            catch (LobbyFailure e) { assertThat(e.getMessage()).contains("full"); return false; }
        });
        assertThat(race(calls)).filteredOn(Boolean::booleanValue).hasSize(7);
        assertThat(races.join(host,token).id()).isEqualTo(link.id());
        assertThat(races.preview(token).members()).isEqualTo(8);
        assertThatThrownBy(()->lobby.join(host)).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(()->lobby.host(host)).isInstanceOf(LobbyFailure.class);
        var next=command(link.id(),host,RaceRooms.Action.rotate,0);
        assertThatThrownBy(()->races.preview(token)).isInstanceOf(LobbyFailure.class);
        command(link.id(),host,RaceRooms.Action.revoke,0);
        assertThatThrownBy(()->races.preview(next.fragment().substring(6))).isInstanceOf(LobbyFailure.class);
        assertThat(next.members()).extracting(RaceRooms.Member::slot).doesNotHaveDuplicates();
    }

    @Test
    void hostTransferRequiresAbsenceAndRoomAdmissionExcludesQueue() throws Exception {
        var p=guests(4);
        var link=races.create(p.getFirst(),Difficulty.EASY,4);
        var id=link.id();
        var token=link.fragment().substring(6);
        races.join(p.get(1),token);
        races.join(p.get(2),token);
        assertThatThrownBy(()->command(id,p.get(1),RaceRooms.Action.start,0)).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(()->command(id,p.get(3),RaceRooms.Action.sync,0)).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(()->command(id,p.getFirst(),RaceRooms.Action.start,0)).isInstanceOf(LobbyFailure.class);
        var guest=p.get(3);
        var attempts=race(List.<Callable<Boolean>>of(
            ()->{try {lobby.join(guest);return true;} catch (LobbyFailure e){return false;}},
            ()->{try {races.join(guest,token);return true;} catch (LobbyFailure e){return false;}}));
        assertThat(attempts).containsExactlyInAnyOrder(true,false);
        db.update("UPDATE race_member SET seen_at=now()-interval '31 seconds' WHERE guest_id=?",p.getFirst());
        races.sweep();
        var state=command(id,p.get(1),RaceRooms.Action.sync,0);
        assertThat(state.members()).anyMatch(m->m.me() && m.host());
        assertThat(state.linkExpiry()).isNull();
        assertThatThrownBy(()->command(id,p.getFirst(),RaceRooms.Action.rotate,0)).isInstanceOf(LobbyFailure.class);
    }

    @Test
    void reverseVerdictsWithdrawAndRematchWithLateArrival() throws Exception {
        var p=guests(4);
        var link=races.create(p.getFirst(),Difficulty.EASY,4);
        var id=link.id();
        for (var g:p.subList(1,3)) races.join(g,link.fragment().substring(6));
        var match=startRace(id,p.subList(0,3),0);
        races.join(p.getLast(),link.fragment().substring(6));
        var late=command(id,p.getLast(),RaceRooms.Action.sync,1);
        assertThat(late.playing()).isTrue();
        assertThat(late.seat()).isNull();
        assertThat(views.participant(match,p.getLast())).isFalse();
        assertThatThrownBy(()->command(id,p.getFirst(),RaceRooms.Action.difficulty,1)).isInstanceOf(LobbyFailure.class);
        assertThatThrownBy(()->rounds.submit(match,p.getLast(),request("python3","late"))).isInstanceOf(LobbyFailure.class);
        for (var g:p.subList(0,3)) rounds.submit(match,g,request("python3","privateMarker"));
        var one=take();
        var two=take();
        assertThat(jobs.take()).isNull();
        assertThat(one.input()).isEqualTo(two.input());
        var answer=correct(match);
        assertThat(deliver(two,Judge.Signal.OUTPUT,answer)).isTrue();
        var interim=views.read(match);
        assertThat(interim.winner()).isNull();
        assertThat(interim.players().get(1).provisional()).isTrue();
        assertThatThrownBy(()->rounds.submit(match,p.get(1),request("c","try"))).isInstanceOf(LobbyFailure.class);
        assertThat(json.writeValueAsString(interim)).doesNotContain("privateMarker","diagnostic","language","digest","source");
        var three=take();
        assertThat(deliver(one,Judge.Signal.OUTPUT,answer)).isTrue();
        assertThat(views.read(match).phase()).isEqualTo("LIVE");
        assertThat(views.read(match).winner()).isEqualTo(1);
        rounds.leave(p.get(2),match);
        assertThat(deliver(three,Judge.Signal.OUTPUT,answer)).isFalse();
        var result=views.read(match);
        assertThat(result.phase()).isEqualTo("FINISHED");
        assertThat(result.players().get(1).place()).isEqualTo(2);
        assertThat(result.players().get(2).withdrawn()).isTrue();
        assertThat(activeSeats()).isZero();
        var again=startRace(id,p,1);
        assertThat(again).isNotEqualTo(match);
        assertThat(views.read(again).players()).hasSize(4);
        assertThat(views.read(again).problem().title()).isNotEqualTo(result.problem().title());
        assertThatThrownBy(()->command(id,p.getFirst(),RaceRooms.Action.ready,1)).isInstanceOf(LobbyFailure.class);
    }

    @Test
    void solvedHostCanLeaveWithoutLosingFirstPlace() {
        var p=guests(2);
        var link=races.create(p.getFirst(),Difficulty.EASY,2);
        races.join(p.getLast(),link.fragment().substring(6));
        var match=startRace(link.id(),p,0);
        assertThatThrownBy(()->command(link.id(),p.getFirst(),RaceRooms.Action.leave,1)).isInstanceOf(LobbyFailure.class);
        rounds.submit(match,p.getFirst(),request("c","solver"));
        deliver(take(),Judge.Signal.OUTPUT,correct(match));
        command(link.id(),p.getFirst(),RaceRooms.Action.leave,1);
        assertThat(activeSeats()).isOne();
        assertThat(command(link.id(),p.getLast(),RaceRooms.Action.sync,1).members().getFirst().host()).isTrue();
        lobby.join(p.getFirst());
        rounds.leave(p.getLast(),match);
        assertThat(views.read(match).winner()).isEqualTo(1);
    }

    @Test
    void raceDeadlineDrainsPendingVerdictsAndNeverAwardsPassCounts() {
        var p=guests(2);
        var link=races.create(p.getFirst(),Difficulty.EASY,2);
        races.join(p.getLast(),link.fragment().substring(6));
        var id=startRace(link.id(),p,0);
        rounds.submit(id,p.getFirst(),request("python3","partial"));
        var task=take();
        db.update("UPDATE arena_match SET deadline=now() WHERE id=?",id);
        rounds.tick(id);
        assertThat(views.read(id).phase()).isEqualTo("SETTLING");
        assertThatThrownBy(()->rounds.submit(id,p.getLast(),request("c","late"))).isInstanceOf(LobbyFailure.class);
        assertThat(deliver(task,Judge.Signal.OUTPUT,correct(id).lines().findFirst().orElseThrow())).isTrue();
        var frame=views.read(id);
        assertThat(frame.players().getFirst().passed()).isEqualTo(1);
        assertThat(frame.reason()).isEqualTo("NO_SOLVES");
        assertThat(frame.winner()).isNull();
        var again=startRace(link.id(),p,1);
        rounds.leave(p.getFirst(),again);
        assertThat(views.read(again).phase()).isEqualTo("LIVE");
        rounds.leave(p.getLast(),again);
        assertThat(views.read(again).winner()).isNull();
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CHECK_SANDBOX",matches="1")
    void eightRacersSubmitTogetherThroughRealPythonSandboxes() throws Exception {
        var players=guests(8);
        var link=races.create(players.getFirst(),Difficulty.EASY,8);
        for (var guest:players.subList(1,8)) races.join(guest,link.fragment().substring(6));
        db.update("UPDATE problem_revision SET published=false WHERE published AND generator_ref<>'ABOVE'");
        try (var pool=new DockerPool()) {
            var match=startRace(link.id(),players,0);
            String source="""
                    for _ in range(int(input())):
                        n,k=map(int,input().split())
                        print(sum(x>k for x in map(int,input().split())))
                    """;
            List<Callable<Rounds.Receipt>> calls=new ArrayList<>();
            for (var guest:players) calls.add(()->rounds.submit(match,guest,request("python3",source)));
            long start=System.nanoTime();
            assertThat(race(calls)).extracting(Rounds.Receipt::ordinal).doesNotHaveDuplicates();
            for (int i=0;i<4;i++) {
                var pair=List.of(take(),take());
                assertThat(jobs.take()).isNull();
                List<Callable<Boolean>> judges=new ArrayList<>();
                for (var task:pair) judges.add(()->{
                    var result=pool.execute(task.language(),task.source(),task.input(),ignored->{});
                    assertThat(result.status()).isEqualTo(Judge.Signal.OUTPUT);
                    var recorded=rounds.report(new Judge.Report(task.id(),task.lease(),task.entry(),"docker-test",result));
                    jobs.acknowledge(task.entry());
                    return recorded;
                });
                assertThat(race(judges)).containsOnly(true);
            }
            var frame=views.read(match);
            assertThat(frame.phase()).isEqualTo("FINISHED");
            assertThat(frame.players()).hasSize(8).allSatisfy(p->{
                assertThat(p.status()).isEqualTo("AC");
                assertThat(p.place().longValue()).isEqualTo(p.ordinal());
                assertThat(p.provisional()).isFalse();
            });
            assertThat(frame.winner()).isEqualTo(frame.players().stream()
                    .filter(p->p.ordinal()==1).findFirst().orElseThrow().seat());
            System.out.printf("Eight-player Docker burst %d ms%n",(System.nanoTime()-start)/1_000_000);
        } finally {
            db.update("UPDATE problem_revision SET published=true WHERE explanation IS NOT NULL");
        }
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
