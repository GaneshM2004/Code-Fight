package dev.codefight;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
@Transactional
class Rounds {
    private final JdbcTemplate db;
    private final ProblemBank problems;
    private final RoomViews views;
    private final ApplicationEventPublisher events;

    private final SourceVault vault;
    private final JudgeQueue queue;

    Rounds(JdbcTemplate db, ProblemBank problems, RoomViews views, ApplicationEventPublisher events,
           SourceVault vault, JudgeQueue queue) {
        this.vault = vault;
        this.queue = queue;
        this.db = db;
        this.problems = problems;
        this.views = views;
        this.events = events;
    }

    record Receipt(long ordinal) {}
    private record Round(String phase, String problem, byte[] digest, Timestamp starts, Timestamp deadline, boolean race) {
        boolean terminal() { return phase.equals("VOID") || phase.equals("FINISHED"); }
    }

    private Round lock(UUID id) {
        var rows = db.query("""
                SELECT phase,problem_id,manifest_digest,starts_at,deadline,race_id IS NOT NULL
                FROM arena_match WHERE id=? FOR UPDATE
                """, (rs, i) -> new Round(rs.getString(1), rs.getString(2), rs.getBytes(3),
                rs.getTimestamp(4), rs.getTimestamp(5), rs.getBoolean(6)), id);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    private int seat(UUID id, UUID guest) {
        var seats = db.queryForList("SELECT seat_no FROM seat WHERE match_id=? AND guest_id=?",
                Integer.class, id, guest);
        if (seats.isEmpty()) throw missing();
        return seats.getFirst();
    }

    private LobbyFailure missing() { return new LobbyFailure(NOT_FOUND, "Room not found"); }

    private Timestamp clock() { return db.queryForObject("SELECT clock_timestamp()", Timestamp.class); }

    private ProblemBank.Manifest cases(UUID id, String revision) {
        return db.queryForObject("SELECT generator_ref,input_kind FROM problem_revision WHERE id=?",
                (rs,i) -> problems.generate(id, revision, ProblemBank.Generator.valueOf(rs.getString(1)),
                        ProblemBank.Input.valueOf(rs.getString(2))), revision);
    }

    private void changed(UUID id) {
        db.update("UPDATE arena_match SET revision=revision+1 WHERE id=?", id);
        events.publishEvent(views.read(id));
    }

    void ready(UUID id, UUID guest) {
        var room = lock(id);
        int number = seat(id, guest);
        if (!room.phase.equals("PREPARING")) return;
        if (db.update("UPDATE seat SET ready=true WHERE match_id=? AND seat_no=? AND NOT withdrawn AND NOT ready",
                id, number) == 0) return;
        prepare(id,room);
    }

    private void prepare(UUID id, Round room) {
        boolean waiting = Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM seat WHERE match_id=? AND NOT withdrawn AND NOT ready)
                """,Boolean.class,id));
        if (waiting) {
            if (!room.race)
                db.update("UPDATE arena_match SET wake_at=clock_timestamp()+interval '10 seconds' WHERE id=?", id);
        } else {
            var problem = problems.choose(id, db);
            var manifest = cases(id, problem);
            var tier = Difficulty.valueOf(db.queryForObject("SELECT difficulty FROM problem_revision WHERE id=?",
                    String.class, problem));
            int started = db.update("""
                    UPDATE arena_match SET phase='READY',problem_id=?,manifest_digest=?,
                        starts_at=statement_timestamp()+interval '3 seconds',
                        deadline=statement_timestamp()+interval '3 seconds'+coalesce(minutes,?)*interval '1 minute',
                        difficulty=?, minutes=coalesce(minutes,?),
                        wake_at=statement_timestamp()+interval '3 seconds'
                    WHERE id=? AND wake_at>clock_timestamp()
                    """, problem, manifest.digest(), tier.minutes, tier.name(), tier.minutes, id);
            if (started == 0) {
                end(id, null, "NOT_READY", true);
                return;
            }
        }
        changed(id);
    }

    Receipt submit(UUID id, UUID guest, Judge.Request request) {
        byte[] source = request.source().getBytes(StandardCharsets.UTF_8);
        if (source.length > 65536) throw new LobbyFailure(PAYLOAD_TOO_LARGE, "Maximum source size is 64 KiB");
        var room = lock(id);
        int number = seat(id, guest);
        byte[] digest = Tokens.digest(request.source());
        var previous = db.query("""
                SELECT ordinal,language,digest FROM submission
                WHERE match_id=? AND seat_no=? AND request_id=?
                """, (rs, i) -> {
            if (!request.language().name().equals(rs.getString(2)) || !Arrays.equals(digest, rs.getBytes(3)))
                throw new LobbyFailure(CONFLICT, "Request ID already used for another submission");
            return new Receipt(rs.getLong(1));
        }, id, number, request.requestId());
        if (!previous.isEmpty()) return previous.getFirst();
        if (room.race && Boolean.TRUE.equals(db.queryForObject("""
                SELECT withdrawn OR EXISTS(SELECT FROM submission a WHERE a.match_id=s.match_id
                      AND a.seat_no=s.seat_no AND a.status='AC')
                FROM seat s WHERE match_id=? AND seat_no=?
                """,Boolean.class,id,number)))
            throw new LobbyFailure(CONFLICT,"Your race is over");
        Timestamp now = clock();
        if (!room.phase.equals("LIVE") || now.before(room.starts) || !now.before(room.deadline))
            throw new LobbyFailure(CONFLICT, "Round is not accepting submissions");
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM submission WHERE match_id=? AND seat_no=? AND status='RUNNING')
                """, Boolean.class, id, number))) throw new LobbyFailure(CONFLICT, "Submission still running");
        if (!queue.available()) throw new LobbyFailure(SERVICE_UNAVAILABLE, "Judge unavailable or busy. Try again shortly.");
        long ordinal = db.queryForObject("""
                UPDATE arena_match SET next_ordinal=next_ordinal+1,wake_at=clock_timestamp()
                WHERE id=? RETURNING next_ordinal-1
                """, Long.class, id);
        UUID job = UUID.randomUUID();
        db.update("""
                INSERT INTO submission(id,match_id,ordinal,seat_no,request_id,language,digest,source_enc,
                    received_at,status,replay_seq) VALUES (?,?,?,?,?,?,?,?,?,'RUNNING',?)
                """, job,id,ordinal,number,request.requestId(),request.language().name(),digest,
                vault.seal(job, source),now,request.replaySeq());
        db.update("INSERT INTO judge_outbox(job_id) VALUES (?)",job);
        changed(id);
        return new Receipt(ordinal);
    }

    record Feedback(String diagnostic, Long cpuMicros, Long peakBytes) {}

    @Transactional(readOnly=true)
    Feedback feedback(UUID match, UUID guest, long ordinal) {
        var rows = db.query("""
                SELECT diagnostic,cpu_us,peak_bytes FROM submission
                WHERE match_id=? AND seat_no=? AND ordinal=?
                """, (rs,i) -> new Feedback(rs.getString(1),rs.getObject(2,Long.class),
                rs.getObject(3,Long.class)), match, seat(match,guest), ordinal);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    private UUID roomOf(UUID job) {
        return db.queryForList("SELECT match_id FROM submission WHERE id=?",UUID.class,job)
                .stream().findFirst().orElse(null);
    }

    Judge.Task claim(JudgeQueue.Delivery delivery) {
        UUID job = delivery.job();
        UUID id = roomOf(job);
        if (id == null) return null;
        Round room = lock(id);
        if (room.terminal()) return null;
        UUID lease = UUID.randomUUID();
        var rows = db.query("""
                UPDATE submission SET attempt=attempt+1,lease=?,lease_until=clock_timestamp()+interval '42 seconds'
                WHERE id=? AND status='RUNNING' AND attempt<2
                AND (lease IS NULL OR lease_until<=clock_timestamp())
                RETURNING language,source_enc
                """, (rs,i) -> new Judge.Task(job,lease,delivery.entry(),Judge.Language.valueOf(rs.getString(1)),
                vault.open(job,rs.getBytes(2)),""),lease,job);
        if (rows.isEmpty()) return null;
        var manifest = cases(id, room.problem);
        if (!Arrays.equals(room.digest,manifest.digest())) {
            end(id,null,"JUDGE_ERROR",true);
            return null;
        }
        var row = rows.getFirst();
        return new Judge.Task(job,lease,delivery.entry(),row.language(),row.source(),Judge.stdin(manifest));
    }

    // Lock the same parent row as admission, deadline and forfeit before touching the attempt.
    boolean report(Judge.Report report) {
        UUID job = report.id();
        UUID id = roomOf(job);
        if (id == null) return false;
        Round room = lock(id);
        if (room.terminal()) return false;
        var leases = db.queryForList("""
                SELECT attempt FROM submission WHERE id=? AND lease=? AND status='RUNNING'
                    AND lease_until>clock_timestamp()
                """,Integer.class,job,report.lease());
        if (leases.isEmpty()) return false;
        var result = report.result();
        if (result.status() == Judge.Signal.ERROR) {
            if (leases.getFirst() >= 2) {
                end(id,null,"JUDGE_ERROR",true);
            } else {
                db.update("UPDATE submission SET lease=NULL,lease_until=NULL WHERE id=?",job);
                db.update("UPDATE judge_outbox SET due_at=now() WHERE job_id=?",job);
            }
            return true;
        }
        var manifest = cases(id, room.problem);
        if (!Arrays.equals(room.digest,manifest.digest())) {
            end(id,null,"JUDGE_ERROR",true);
            return false;
        }
        var score = Judge.compare(manifest,result);
        if (result.status() == Judge.Signal.PROGRESS) {
            if (db.update("UPDATE submission SET passed=? WHERE id=? AND passed<?",
                    score.passed(),job,score.passed()) > 0) changed(id);
            return true;
        }
        String diagnostic = result.status() == Judge.Signal.CE
                ? result.diagnostic().replaceAll("[\\p{Cntrl}&&[^\\n\\t]]","") : null;
        db.update("""
                UPDATE submission SET status=?,passed=GREATEST(passed,?),diagnostic=?,cpu_us=?,peak_bytes=?,
                    images=?,source_enc=NULL,lease=NULL,lease_until=NULL,finished_at=clock_timestamp()
                WHERE id=?
                """, score.status(),score.passed(),diagnostic,result.cpu(),result.peak(),report.image(),job);
        db.update("DELETE FROM judge_outbox WHERE job_id=?",job);
        settle(id,room,clock(),true);
        return true;
    }

    void tick(UUID id) {
        var room = lock(id);
        if (room.terminal()) return;
        Timestamp now = clock();
        if (room.phase.equals("PREPARING")) {
            if (Boolean.TRUE.equals(db.queryForObject("SELECT wake_at<=clock_timestamp() FROM arena_match WHERE id=?",
                    Boolean.class, id))) end(id, null, "NOT_READY", true);
            return;
        }
        if (now.before(room.starts)) return;

        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM submission WHERE match_id=? AND status='RUNNING'
                  AND received_at<clock_timestamp()-interval '95 seconds')
                """, Boolean.class,id))) {
            end(id,null,"JUDGE_ERROR",true);
            return;
        }
        settle(id,room,now,false);
    }

    private void settle(UUID id, Round room, Timestamp now, boolean dirty) {
        // The earliest still viable ordinal must resolve before any later AC can win.
        List<Integer> contenders = db.queryForList("""
                SELECT CASE WHEN status='AC' THEN seat_no ELSE 0 END FROM submission
                WHERE match_id=? AND status IN ('AC','RUNNING') ORDER BY ordinal
                """, Integer.class, id);
        if (room.race) {
            settleRace(id,room,now,dirty,contenders);
            return;
        }
        boolean accepted = contenders.stream().anyMatch(n -> n > 0);
        if (accepted && contenders.getFirst() > 0) {
            end(id, contenders.getFirst(), "SOLVED", false);
        } else if (contenders.isEmpty() && !now.before(room.deadline)) {
            end(id, null, "TIME", false);
        } else {
            String phase = accepted || !now.before(room.deadline) ? "SETTLING" : "LIVE";
            db.update("""
                    UPDATE arena_match SET phase=?,wake_at=CASE WHEN ? THEN deadline
                    ELSE clock_timestamp()+interval '1 second' END WHERE id=?
                    """, phase, contenders.isEmpty(), id);
            if (dirty || !room.phase.equals(phase)) changed(id);
        }
    }

    private void settleRace(UUID id, Round room, Timestamp now, boolean dirty, List<Integer> contenders) {
        boolean pending = contenders.contains(0);
        boolean expired = !now.before(room.deadline);
        Integer winner = contenders.isEmpty() || contenders.getFirst()==0 ? null : contenders.getFirst();
        if (!pending && (expired || contenders.size()==remaining(id))) {
            end(id,winner,winner==null ? "NO_SOLVES" : "SOLVED",false);
            return;
        }
        String phase = expired ? "SETTLING" : "LIVE";
        db.update("""
                UPDATE arena_match SET phase=?,winner=?,wake_at=CASE WHEN ?
                    THEN clock_timestamp()+interval '1 second' ELSE deadline END WHERE id=?
                """,phase,winner,pending,id);
        if (dirty || !room.phase.equals(phase)) changed(id);
    }

    private int remaining(UUID id) {
        return db.queryForObject("SELECT count(*) FROM seat WHERE match_id=? AND NOT withdrawn",Integer.class,id);
    }

    private void withdraw(UUID id, int number, Round room) {
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM submission WHERE match_id=? AND seat_no=? AND status='AC')
                """,Boolean.class,id,number))) throw new LobbyFailure(CONFLICT,"Your place is already recorded");
        if (db.update("""
                UPDATE seat SET withdrawn=true,released_at=clock_timestamp()
                WHERE match_id=? AND seat_no=? AND NOT withdrawn
                """,id,number)==0) return;
        db.update("""
                DELETE FROM judge_outbox WHERE job_id IN (
                    SELECT id FROM submission WHERE match_id=? AND seat_no=?)
                """,id,number);
        db.update("""
                UPDATE submission SET status='CANCELED',source_enc=NULL,lease=NULL,lease_until=NULL,
                    finished_at=clock_timestamp() WHERE match_id=? AND seat_no=? AND status='RUNNING'
                """,id,number);
        db.update("""
                DELETE FROM code_run WHERE match_id=? AND status='RUNNING'
                AND guest_id=(SELECT guest_id FROM seat WHERE match_id=? AND seat_no=?)
                """, id,id,number);
        if (room.phase.equals("LIVE")) settle(id,room,clock(),true);
        else if (remaining(id)<2) end(id,null,"LEFT",true);
        else if (room.phase.equals("PREPARING")) prepare(id,room);
        else changed(id);
    }

    void leave(UUID guest, UUID id) {
        var room = lock(id);
        int number = seat(id, guest);
        if (room.terminal()) return;
        if (room.phase.equals("SETTLING") || room.deadline != null && !clock().before(room.deadline))
            throw new LobbyFailure(CONFLICT, "Waiting for the last verdict");
        if (room.race) {
            withdraw(id,number,room);
            return;
        }
        if (room.phase.equals("LIVE")) end(id, 3 - number, "FORFEIT", false);
        else end(id, null, "LEFT", true);
    }

    private void end(UUID id, Integer winner, String reason, boolean cancel) {
        db.update("""
                UPDATE arena_match SET phase=?,ended_at=clock_timestamp(),winner=?,reason=?,wake_at=NULL WHERE id=?
                """, cancel ? "VOID" : "FINISHED", winner, reason, id);
        db.update("DELETE FROM code_run WHERE match_id=? AND status='RUNNING'",id);
        db.update("DELETE FROM judge_outbox WHERE job_id IN (SELECT id FROM submission WHERE match_id=?)",id);
        db.update("""
                UPDATE submission SET status=?,source_enc=NULL,lease=NULL,lease_until=NULL,finished_at=clock_timestamp()
                WHERE match_id=? AND status='RUNNING'
                """, "JUDGE_ERROR".equals(reason) ? "ERROR" : "CANCELED",id);
        db.update("UPDATE seat SET released_at=clock_timestamp() WHERE match_id=? AND released_at IS NULL", id);
        changed(id);
    }
}
