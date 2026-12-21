package dev.codefight;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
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

    Rounds(JdbcTemplate db, ProblemBank problems, RoomViews views, ApplicationEventPublisher events) {
        this.db = db;
        this.problems = problems;
        this.views = views;
        this.events = events;
    }

    record Receipt(long ordinal) {}
    private record Round(String phase, String problem, byte[] digest, Timestamp starts, Timestamp deadline) {
        boolean terminal() { return phase.equals("VOID") || phase.equals("FINISHED"); }
    }

    private Round lock(UUID id) {
        var rows = db.query("""
                SELECT phase,problem_id,manifest_digest,starts_at,deadline
                FROM arena_match WHERE id=? FOR UPDATE
                """, (rs, i) -> new Round(rs.getString(1), rs.getString(2), rs.getBytes(3),
                rs.getTimestamp(4), rs.getTimestamp(5)), id);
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
        String generator = db.queryForObject("SELECT generator_ref FROM problem_revision WHERE id=?",
                String.class, revision);
        return problems.generate(id, revision, ProblemBank.Generator.valueOf(generator));
    }

    private void changed(UUID id) {
        db.update("UPDATE arena_match SET revision=revision+1 WHERE id=?", id);
        events.publishEvent(views.read(id));
    }

    void ready(UUID id, UUID guest) {
        var room = lock(id);
        int number = seat(id, guest);
        if (!room.phase.equals("PREPARING")) return;
        if (db.update("UPDATE seat SET ready=true WHERE match_id=? AND seat_no=? AND NOT ready",
                id, number) == 0) return;
        int count = db.queryForObject("SELECT count(*) FROM seat WHERE match_id=? AND ready", Integer.class, id);
        if (count == 1) {
            db.update("UPDATE arena_match SET wake_at=clock_timestamp()+interval '10 seconds' WHERE id=?", id);
        } else {
            var problem = problems.choose(id);
            var manifest = cases(id, problem);
            int started = db.update("""
                    UPDATE arena_match SET phase='READY',problem_id=?,manifest_digest=?,
                        starts_at=statement_timestamp()+interval '3 seconds',
                        deadline=statement_timestamp()+interval '603 seconds',
                        wake_at=statement_timestamp()+interval '3 seconds'
                    WHERE id=? AND wake_at>clock_timestamp()
                    """, problem, manifest.digest(), id);
            if (started == 0) {
                end(id, null, "NOT_READY", true);
                return;
            }
        }
        changed(id);
    }

    Receipt submit(UUID id, UUID guest, MockJudge.Request request) {
        var room = lock(id);
        int number = seat(id, guest);
        var previous = db.query("""
                SELECT ordinal,language,scenario FROM mock_submission
                WHERE match_id=? AND seat_no=? AND request_id=?
                """, (rs, i) -> {
            if (!request.language().name().equals(rs.getString(2)) || !request.scenario().name().equals(rs.getString(3)))
                throw new LobbyFailure(CONFLICT, "Request ID already used for another submission");
            return new Receipt(rs.getLong(1));
        }, id, number, request.requestId());
        if (!previous.isEmpty()) return previous.getFirst();
        Timestamp now = clock();
        if (!room.phase.equals("LIVE") || now.before(room.starts) || !now.before(room.deadline))
            throw new LobbyFailure(CONFLICT, "Round is not accepting submissions");
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM mock_submission WHERE match_id=? AND seat_no=? AND status='RUNNING')
                """, Boolean.class, id, number))) throw new LobbyFailure(CONFLICT, "Submission still running");

        var manifest = cases(id, room.problem);
        if (!Arrays.equals(room.digest, manifest.digest()))
            throw new LobbyFailure(SERVICE_UNAVAILABLE, "Case configuration changed");
        int target = MockJudge.evaluate(request.scenario(), manifest);
        long ordinal = db.queryForObject("""
                UPDATE arena_match SET next_ordinal=next_ordinal+1, wake_at=clock_timestamp()
                WHERE id=? RETURNING next_ordinal-1
                """, Long.class, id);
        db.update("""
                INSERT INTO mock_submission(match_id,ordinal,seat_no,request_id,language,scenario,target_passes,
                    received_at,status) VALUES (?,?,?,?,?,?,?,?,'RUNNING')
                """, id, ordinal, number, request.requestId(), request.language().name(),
                request.scenario().name(), target, now);
        changed(id);
        return new Receipt(ordinal);
    }

    private record Attempt(long ordinal, MockJudge.Language language, MockJudge.Scenario scenario,
                           int target, long received, int passed) {}

    private boolean advance(UUID id, Timestamp now) {
        var running = db.query("""
                SELECT ordinal,language,scenario,target_passes,received_at,passed
                FROM mock_submission WHERE match_id=? AND status='RUNNING'
                """, (rs, i) -> new Attempt(rs.getLong(1), MockJudge.Language.valueOf(rs.getString(2)),
                MockJudge.Scenario.valueOf(rs.getString(3)), rs.getInt(4), rs.getTimestamp(5).getTime(),
                rs.getInt(6)), id);
        boolean dirty = false;
        for (var attempt : running) {
            var result = MockJudge.advance(attempt.language, attempt.scenario, attempt.target,
                    Math.max(0, now.getTime() - attempt.received));
            if (attempt.passed == result.passed() && result.status().equals("RUNNING")) continue;
            db.update("UPDATE mock_submission SET passed=?,status=? WHERE match_id=? AND ordinal=?",
                    result.passed(), result.status(), id, attempt.ordinal);
            dirty = true;
        }
        return dirty;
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

        boolean dirty = advance(id, now);
        // The earliest still viable ordinal must resolve before any later AC can win.
        List<Integer> contenders = db.queryForList("""
                SELECT CASE WHEN status='AC' THEN seat_no ELSE 0 END FROM mock_submission
                WHERE match_id=? AND status IN ('AC','RUNNING') ORDER BY ordinal
                """, Integer.class, id);
        boolean accepted = contenders.stream().anyMatch(n -> n > 0);
        if (accepted && contenders.getFirst() > 0) {
            end(id, contenders.getFirst(), "SOLVED", false);
        } else if (contenders.isEmpty() && !now.before(room.deadline)) {
            end(id, null, "TIME", false);
        } else {
            String phase = accepted || !now.before(room.deadline) ? "SETTLING" : "LIVE";
            db.update("""
                    UPDATE arena_match SET phase=?,wake_at=CASE WHEN ? THEN deadline
                    ELSE clock_timestamp()+interval '200 milliseconds' END WHERE id=?
                    """, phase, contenders.isEmpty(), id);
            if (dirty || !room.phase.equals(phase)) changed(id);
        }
    }

    void leave(UUID guest, UUID id) {
        var room = lock(id);
        int number = seat(id, guest);
        if (room.terminal()) return;
        if (room.phase.equals("SETTLING") || room.deadline != null && !clock().before(room.deadline))
            throw new LobbyFailure(CONFLICT, "Waiting for the last verdict");
        if (room.phase.equals("LIVE")) end(id, 3 - number, "FORFEIT", false);
        else end(id, null, "LEFT", true);
    }

    private void end(UUID id, Integer winner, String reason, boolean cancel) {
        db.update("""
                UPDATE arena_match SET phase=?,ended_at=clock_timestamp(),winner=?,reason=?,wake_at=NULL WHERE id=?
                """, cancel ? "VOID" : "FINISHED", winner, reason, id);
        db.update("UPDATE mock_submission SET status='CANCELED' WHERE match_id=? AND status='RUNNING'", id);
        db.update("UPDATE seat SET released_at=clock_timestamp() WHERE match_id=?", id);
        changed(id);
    }
}
