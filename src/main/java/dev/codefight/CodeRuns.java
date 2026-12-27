package dev.codefight;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.HttpStatus.*;

/** Private scratch runs never use submissions, hidden manifests or room events. */
@Service
@Transactional
class CodeRuns {
    record Custom(@NotBlank @Size(max=65536) String values, Integer k) {}
    record Request(@NotNull Judge.Language language, @NotBlank @Size(max=65536) String source,
                   @Valid Custom custom) {}
    record Ticket(UUID id) {}
    record Feedback(String status, String output, boolean truncated) {}
    private record Problem(String phase, boolean active, String sample, String kind) {}

    private final JdbcTemplate db;
    private final SourceVault vault;
    private final JudgeQueue queue;

    CodeRuns(JdbcTemplate db, SourceVault vault, JudgeQueue queue) {
        this.db = db;
        this.vault = vault;
        this.queue = queue;
    }

    static String stdin(ProblemBank.Input kind, Custom custom) {
        String values = custom.values().strip();
        if (kind.parameter() != (custom.k() != null))
            throw new LobbyFailure(BAD_REQUEST, kind.parameter() ? "Enter an integer for k." : "Omit k for this problem.");
        int n;
        if (kind.text()) {
            if (!values.matches("[a-z]{1,6000}"))
                throw new LobbyFailure(BAD_REQUEST, "Enter 1 to 6000 lowercase letters.");
            n = values.length();
        } else {
            if (values.startsWith("[") && values.endsWith("]"))
                values = values.substring(1, values.length()-1).strip();
            String[] items = values.split(values.contains(",") ? "," : "\\s+", -1);
            if (items.length > 6000) throw new LobbyFailure(BAD_REQUEST, "Use at most 6000 integers.");
            try {
                for (int i=0; i<items.length; i++) items[i] = Integer.toString(Integer.parseInt(items[i].strip()));
            } catch (NumberFormatException invalid) {
                throw new LobbyFailure(BAD_REQUEST, "Enter 32-bit integers separated by spaces or commas.");
            }
            n = items.length;
            values = String.join(" ", items);
        }
        return "1\n" + n + (kind.parameter() ? " " + custom.k() : "") + "\n" + values + "\n";
    }

    Ticket start(UUID match, UUID guest, Request request) {
        byte[] source = request.source().getBytes(UTF_8);
        if (source.length > 65536) throw new LobbyFailure(PAYLOAD_TOO_LARGE, "Maximum source size is 64 KiB");
        var problem = db.query("""
                SELECT m.phase, s.released_at IS NULL AND NOT s.withdrawn
                    AND clock_timestamp()>=m.starts_at AND clock_timestamp()<m.deadline
                    AND NOT EXISTS (SELECT FROM submission a WHERE a.match_id=m.id
                        AND a.seat_no=s.seat_no AND a.status='AC'),
                    p.sample_input,p.input_kind
                FROM arena_match m JOIN seat s ON m.id=s.match_id
                LEFT JOIN problem_revision p ON m.problem_id=p.id
                WHERE m.id=? AND s.guest_id=? FOR UPDATE OF m
                """, (rs,i) -> new Problem(rs.getString(1),rs.getBoolean(2),rs.getString(3),rs.getString(4)),
                match, guest).stream().findFirst().orElseThrow(() -> new LobbyFailure(NOT_FOUND, "Room not found"));
        if (!problem.phase().equals("LIVE") || !problem.active())
            throw new LobbyFailure(CONFLICT, "You can run code only while competing in a live round.");
        String input = request.custom() == null ? problem.sample().strip() + "\n"
                : stdin(ProblemBank.Input.valueOf(problem.kind()),request.custom());
        if (!queue.available() || db.queryForObject("""
                SELECT count(*) FROM code_run WHERE status='RUNNING' AND expires_at>now()
                """, Integer.class) >= 32)
            throw new LobbyFailure(SERVICE_UNAVAILABLE,"Judge busy. Try again shortly.");
        db.update("DELETE FROM code_run WHERE guest_id=? AND expires_at<=now()", guest);
        UUID id = UUID.randomUUID();
        int added = db.update("""
                INSERT INTO code_run(id,match_id,guest_id,language,source_enc,stdin_enc)
                VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """, id,match,guest,request.language().name(),vault.seal(id,source),vault.seal(id,input.getBytes(UTF_8)));
        if (added == 0) throw new LobbyFailure(CONFLICT, "A test run is already in progress.");
        return new Ticket(id);
    }

    // Called only when the scored queue has no delivery. Single-use lease, no automatic retries.
    Judge.Task take() {
        UUID lease = UUID.randomUUID();
        return db.query("""
                UPDATE code_run SET lease=? WHERE id=(
                    SELECT r.id FROM code_run r JOIN arena_match m ON m.id=r.match_id
                    JOIN seat s ON s.match_id=m.id AND s.guest_id=r.guest_id
                    WHERE r.lease IS NULL AND r.status='RUNNING' AND r.expires_at>now()
                        AND m.phase='LIVE' AND now()<m.deadline AND s.released_at IS NULL
                    ORDER BY r.created_at LIMIT 1 FOR UPDATE OF r SKIP LOCKED)
                RETURNING id,language,source_enc,stdin_enc
                """, (rs,i) -> {
            UUID id = rs.getObject(1,UUID.class);
            return new Judge.Task(id,lease,"run",Judge.Language.valueOf(rs.getString(2)),
                    vault.open(id,rs.getBytes(3)),new String(vault.open(id,rs.getBytes(4)),UTF_8));
        }, lease).stream().findFirst().orElse(null);
    }

    boolean report(Judge.Report report) {
        var result = report.result();
        if (result.status() == Judge.Signal.PROGRESS)
            return Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT FROM code_run WHERE id=? AND lease=? AND expires_at>now())
                    """,Boolean.class,report.id(),report.lease()));
        byte[] output = switch (result.status()) {
            case CE -> result.diagnostic().getBytes(UTF_8);
            case OUTPUT -> result.data();
            default -> new byte[0];
        };
        int limit = 16384;
        byte[] shown = output.length > limit ? Arrays.copyOf(output, limit) : output;
        return db.update("""
                UPDATE code_run SET status=?,output_enc=?,truncated=?,source_enc=NULL,stdin_enc=NULL,lease=NULL
                WHERE id=? AND lease=? AND status='RUNNING' AND expires_at>now()
                """, result.status().name(),vault.seal(report.id(),shown),output.length>limit,
                report.id(),report.lease()) == 1;
    }

    @Transactional(readOnly=true)
    Feedback read(UUID match, UUID guest, UUID id) {
        return db.query("""
                SELECT status,output_enc,truncated FROM code_run
                WHERE match_id=? AND guest_id=? AND id=? AND expires_at>now()
                """, (rs,i) -> {
            byte[] data = rs.getBytes(2);
            String text = data == null ? "" : new String(vault.open(id,data),UTF_8)
                    .replaceAll("[\\p{Cntrl}&&[^\\n\\t\\r]]","�");
            return new Feedback(rs.getString(1),text,rs.getBoolean(3));
        },match,guest,id).stream().findFirst().orElseThrow(() -> new LobbyFailure(NOT_FOUND,"Run expired or unavailable."));
    }
}
