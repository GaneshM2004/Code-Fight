package dev.codefight;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;

@Component
class RoomViews {
    private final JdbcTemplate db;

    RoomViews(JdbcTemplate db) { this.db = db; }

    boolean participant(UUID room, UUID guest) {
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT FROM seat WHERE match_id=? AND guest_id=?)", Boolean.class, room, guest));
    }

    private static Long millis(ResultSet rs, String field) throws SQLException {
        var time = rs.getTimestamp(field);
        return time == null ? null : time.getTime();
    }

    static ArenaFrame.Problem problem(ResultSet rs) throws SQLException {
        return rs.getString("title") == null ? null : new ArenaFrame.Problem(
                rs.getString("difficulty"), rs.getString("title"), rs.getString("statement"), rs.getString("constraints_text"),
                rs.getString("sample_input"), rs.getString("sample_output"), ProblemBank.Input.valueOf(rs.getString("input_kind")),
                rs.getString("explanation"));
    }

    // A single MVCC snapshot prevents blending scores from different revisions.
    ArenaFrame read(UUID id) {
        return db.query("""
                SELECT m.revision,m.phase,clock_timestamp() AS server_time,m.starts_at,m.deadline,m.winner,m.reason,
                    p.difficulty,p.title,p.statement,p.constraints_text,p.sample_input,p.sample_output,p.input_kind,p.explanation,
                    s.seat_no,g.handle,s.ready,s.withdrawn,last_attempt.ordinal,last_attempt.passed,last_attempt.status,
                    CASE WHEN m.race_id IS NOT NULL AND m.phase<>'VOID' AND last_attempt.status='AC'
                        THEN (count(*) FILTER (WHERE last_attempt.status='AC') OVER by_submission)::integer END AS place,
                    (last_attempt.status='AC' AND count(*) FILTER (WHERE last_attempt.status='RUNNING')
                        OVER by_submission > 0) AS provisional
                FROM arena_match m JOIN seat s ON s.match_id=m.id JOIN guest g ON g.id=s.guest_id
                LEFT JOIN problem_revision p ON p.id=m.problem_id
                LEFT JOIN LATERAL (
                    SELECT ordinal,passed,status FROM submission
                    WHERE match_id=s.match_id AND seat_no=s.seat_no ORDER BY ordinal DESC LIMIT 1
                ) last_attempt ON true
                WHERE m.id=?
                WINDOW by_submission AS (ORDER BY last_attempt.ordinal ROWS UNBOUNDED PRECEDING)
                ORDER BY s.seat_no
                """, rs -> {
            if (!rs.next()) throw new LobbyFailure(org.springframework.http.HttpStatus.NOT_FOUND, "Room not found");
            var problem = problem(rs);
            var players = new ArrayList<ArenaFrame.Player>(2);
            var frame = new ArenaFrame(id, rs.getLong("revision"), rs.getString("phase"),
                    millis(rs, "server_time"), millis(rs, "starts_at"), millis(rs, "deadline"),
                    rs.getObject("winner") == null ? null : rs.getInt("winner"), rs.getString("reason"),
                    problem, players, ProblemBank.TOTAL);
            do {
                players.add(new ArenaFrame.Player(rs.getInt("seat_no"), rs.getString("handle"),
                        rs.getBoolean("ready"), rs.getObject("ordinal", Long.class),
                        rs.getInt("passed"), rs.getString("status"),rs.getObject("place",Integer.class),
                        rs.getBoolean("provisional"),rs.getBoolean("withdrawn")));
            } while (rs.next());
            return frame;
        }, id);
    }
}
